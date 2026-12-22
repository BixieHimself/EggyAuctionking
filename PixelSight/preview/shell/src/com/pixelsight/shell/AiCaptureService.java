package com.pixelsight.shell;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.util.Base64;
import android.view.Display;
import android.view.WindowManager;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * 录屏推流前台服务：MediaProjection + ImageReader 跟随屏幕原生出帧节奏采集，
 * 不加任何手动帧率上限——帧率越高，模板匹配的时机越准；帧率低会让匹配出现延迟。
 * 唯一的取舍是丢积压：上一次推送还没发完时直接丢弃最新帧（不排队），
 * 采集节奏仍完全由系统出帧驱动。帧经 POST {bridge}/frame {image_base64} 喂给识图引擎。
 *
 * 这个类必须住在壳（宿主 ClassLoader）里：预览模式下 manifest 声明的组件
 * 由系统用宿主类加载器启动，热更 dex 里的类它看不到。
 */
public class AiCaptureService extends Service {
    private static final String CHANNEL = "ai_capture";
    private static final int NOTIF_ID = 9002;

    private MediaProjection projection;
    private VirtualDisplay vdisplay;
    private ImageReader reader;
    private HandlerThread readerThread;
    private Handler readerHandler;
    private Thread worker;
    private int width, height;
    private String bridge;

    /** 只保留一帧待发：生产者发现上一帧还没发完就丢弃本次（丢积压，不加节流计时）。 */
    private final Object lock = new Object();
    private byte[] pending;
    private boolean work;
    private volatile boolean running = false;

    private static volatile AiCaptureService instance;
    // AI 取帧槽：常驻最新一帧（RGBA），AI 识图经 takeAiFrame 取用，与推流互不影响
    private static volatile byte[] aiFrame;
    private static volatile int aiW, aiH;
    private static volatile long aiSeq;
    private static volatile boolean aiRequest;

    public static void start(Context ctx, int resultCode, Intent data) {
        try {
            Intent i = new Intent(ctx, AiCaptureService.class);
            i.putExtra("resultCode", resultCode);
            i.putExtra("data", data);
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i);
            else ctx.startService(i);
        } catch (Throwable ignored) {}
    }

    public static void stop(Context ctx) {
        try { ctx.stopService(new Intent(ctx, AiCaptureService.class)); } catch (Throwable ignored) {}
    }

    // ---- AI 取帧口：常驻最新帧槽 + 按需等新帧（AI 识图用，与录屏同源） ----

    /** 采集是否在跑（映射帧可用性判断）。 */
    public static boolean isActive() {
        AiCaptureService s = instance;
        return s != null && s.running;
    }

    /** AI 取一帧（RGBA 紧凑字节，宽高见 aiWidth()/aiHeight()）：最多等 timeoutMs 毫秒
     *  拿一帧新画面，等不到就返回常驻槽里的最近一帧（画面静止时 ImageReader 不出新帧）。
     *  未运行或从没出过帧返回 null。返回共享只读字节，调用方不得修改。 */
    public static byte[] takeAiFrame(long timeoutMs) {
        AiCaptureService s = instance;
        if (s == null || !s.running) return null;
        long start = aiSeq;
        aiRequest = true;
        long deadline = android.os.SystemClock.elapsedRealtime() + timeoutMs;
        while (aiSeq <= start && android.os.SystemClock.elapsedRealtime() < deadline) {
            try { Thread.sleep(20L); } catch (InterruptedException e) { break; }
        }
        return aiFrame;
    }

    public static int aiWidth() { return aiW; }
    public static int aiHeight() { return aiH; }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (projection != null) return START_NOT_STICKY;   // 已在推流：忽略重复授权回调
        goForeground();
        bridge = isFormal(this) ? null : readBridge(this);
        int resultCode = intent == null ? 0 : intent.getIntExtra("resultCode", 0);
        Intent data = intent == null ? null : intent.getParcelableExtra("data");
        if (data == null) { stopSelf(); return START_NOT_STICKY; }
        try {
            MediaProjectionManager mpm =
                    (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            projection = mpm.getMediaProjection(resultCode, data);
        } catch (Throwable t) { projection = null; }
        if (projection == null) { stopSelf(); return START_NOT_STICKY; }
        projection.registerCallback(new MediaProjection.Callback() {
            @Override public void onStop() { stopSelf(); }
        }, new Handler(getMainLooper()));
        beginCapture();
        return START_NOT_STICKY;
    }

    private void beginCapture() {
        WindowManager wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        Display d = wm.getDefaultDisplay();
        Point p = new Point();
        d.getRealSize(p);
        width = Math.max(1, p.x);
        height = Math.max(1, p.y);
        int dpi = getResources().getDisplayMetrics().densityDpi;

        readerThread = new HandlerThread("ai-capture-reader");
        readerThread.start();
        readerHandler = new Handler(readerThread.getLooper());
        reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3);
        reader.setOnImageAvailableListener(new ImageReader.OnImageAvailableListener() {
            @Override public void onImageAvailable(ImageReader r) {
                // 有帧没发完就直接清掉读队列里的这帧：不积压、不等待、不加计时器。
                synchronized (lock) {
                    if (pending != null) {
                        Image skip = null;
                        try { skip = r.acquireLatestImage(); } catch (Throwable ignored) {}
                        if (skip != null) try { skip.close(); } catch (Throwable ignored) {}
                        return;
                    }
                }
                Image img = null;
                try { img = r.acquireLatestImage(); } catch (Throwable ignored) { return; }
                if (img == null) return;
                byte[] rgba = readRgba(img);
                try { img.close(); } catch (Throwable ignored) {}
                if (rgba == null) return;
                if (aiRequest) {   // AI 在等帧：存进常驻槽（与推流共享同一份只读字节，互不影响）
                    aiFrame = rgba;
                    aiW = width;
                    aiH = height;
                    aiSeq++;
                    aiRequest = false;
                }
                synchronized (lock) {
                    if (pending != null) return;   // 期间又来新帧：丢弃这帧，保持实时
                    pending = rgba;
                    work = true;
                    lock.notifyAll();
                }
            }
        }, readerHandler);

        vdisplay = projection.createVirtualDisplay("ai-capture", width, height, dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.getSurface(), null, readerHandler);

        worker = new Thread(new Runnable() {
            @Override public void run() { pushLoop(); }
        }, "ai-capture-push");
        worker.setDaemon(true);
        worker.start();
        running = true;
        instance = this;
    }

    /** Image(RGBA_8888) → 紧凑 RGBA 字节（处理 rowStride 行尾填充）。 */
    private byte[] readRgba(Image img) {
        try {
            Image.Plane plane = img.getPlanes()[0];
            ByteBuffer buf = plane.getBuffer().order(ByteOrder.nativeOrder());
            int rowStride = plane.getRowStride();
            int pxStride = plane.getPixelStride();
            if (rowStride == width * 4 && pxStride == 4) {
                byte[] out = new byte[width * height * 4];
                buf.get(out, 0, Math.min(out.length, buf.remaining()));
                return out;
            }
            byte[] out = new byte[width * height * 4];
            for (int row = 0; row < height; row++) {
                buf.position(row * rowStride);
                buf.limit(row * rowStride + width * 4);
                buf.get(out, row * width * 4, width * 4);
            }
            return out;
        } catch (Throwable t) {
            return null;
        }
    }

    private void pushLoop() {
        while (true) {
            byte[] rgba;
            synchronized (lock) {
                while (!work) {
                    try { lock.wait(); } catch (InterruptedException e) { return; }
                }
                rgba = pending;
                pending = null;
                work = false;
            }
            if (rgba == null) continue;
            try { push(rgba); } catch (Throwable ignored) {}
        }
    }

    private void push(byte[] rgba) {
        Bitmap bmp = null;
        try {
            bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            bmp.copyPixelsFromBuffer(ByteBuffer.wrap(rgba));
            ByteArrayOutputStream jpg = new ByteArrayOutputStream();
            if (!bmp.compress(Bitmap.CompressFormat.JPEG, 85, jpg)) return;
            byte[] jpeg = jpg.toByteArray();
            if (isFormal(this)) {
                // 正式包：帧直接送进进程内嵌 Python 识图引擎，不经过任何本地端口。
                // 壳源码独立编译，这里用反射调用 app 侧 AiPython，缺失时静默丢弃。
                try {
                    Class<?> py = Class.forName("com.pixelsight.ai.AiPython");
                    py.getMethod("pushFrame", Context.class, byte[].class)
                            .invoke(null, this, jpeg);
                } catch (Throwable ignored) {}
                return;
            }
            if (bridge == null || bridge.trim().isEmpty()) return;
            String b64 = Base64.encodeToString(jpeg, Base64.NO_WRAP);
            JSONObject body = new JSONObject();
            body.put("image_base64", b64);
            byte[] out = body.toString().getBytes("UTF-8");
            HttpURLConnection conn = (HttpURLConnection) new URL(bridge + "/frame").openConnection();
            try {
                conn.setRequestMethod("POST");
                conn.setConnectTimeout(1500);
                conn.setReadTimeout(1500);
                conn.setDoOutput(true);
                conn.setFixedLengthStreamingMode(out.length);
                conn.setRequestProperty("Content-Type", "application/json");
                conn.getOutputStream().write(out);
                conn.getInputStream().close();
            } finally {
                try { conn.disconnect(); } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {
            // 桥不可用或帧无效：静默丢弃这一帧，采集节奏不受影响
        } finally {
            if (bmp != null) bmp.recycle();
        }
    }

    private static boolean isFormal(Context ctx) {
        try {
            return ctx != null && ctx.getPackageName() != null
                    && ctx.getPackageName().contains("eggyauctionking");
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void goForeground() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(new NotificationChannel(CHANNEL, "识图推流",
                    NotificationManager.IMPORTANCE_MIN));
        }
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
        b.setSmallIcon(android.R.drawable.ic_menu_camera)
                .setContentTitle("EggyAuctionking 识图推流")
                .setContentText("正在以屏幕原生帧率采集画面")
                .setOngoing(true);
        Notification n = b.build();
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else {
            startForeground(NOTIF_ID, n);
        }
    }

    private static String readBridge(Context ctx) {
        try {
            SharedPreferences sp = ctx.getApplicationContext()
                    .getSharedPreferences("pixelsight_ai", Context.MODE_PRIVATE);
            String u = sp.getString("tool_bridge_url", "");
            if (u != null && !u.trim().isEmpty()) return u.trim().replaceAll("/+$", "");
        } catch (Throwable ignored) {}
        return isFormal(ctx) ? null : "http://127.0.0.1:8012";
    }

    @Override public void onDestroy() {
        if (instance == this) instance = null;
        running = false;
        synchronized (lock) { lock.notifyAll(); }
        try { if (vdisplay != null) vdisplay.release(); } catch (Throwable ignored) {}
        try { if (reader != null) reader.close(); } catch (Throwable ignored) {}
        try { if (projection != null) projection.stop(); } catch (Throwable ignored) {}
        if (readerThread != null) readerThread.quitSafely();
        vdisplay = null; reader = null; projection = null; readerThread = null;
        // 采集服务停止即授权会话结束，清掉状态避免权限页误报已授权
        try {
            getSharedPreferences("pixelsight_ai", Context.MODE_PRIVATE).edit()
                    .putBoolean("screen_capture_granted", false).apply();
        } catch (Throwable ignored) {}
        super.onDestroy();
    }
}
