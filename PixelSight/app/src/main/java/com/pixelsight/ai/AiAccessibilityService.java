package com.pixelsight.ai;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Path;
import android.os.Build;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayDeque;

/** 供正式包清单声明的无障碍服务；开启后 AI 才能把点击/输入落到实际界面。 */
public class AiAccessibilityService extends AccessibilityService {

    /** X7 卡 AiActionPoller 通过 get() 拿到实例后调用 performTouch；onServiceConnected 赋值、onDestroy/onUnbind 清空。 */
    static volatile AiAccessibilityService instance;

    public static AiAccessibilityService get() {
        return instance;
    }

    // ================= X1 卡：电源键代理急停接收器 =================
    /** 防重复注册/注销的幂等标志（volatile：注册在生命周期线程、注销在广播/解绑线程）。 */
    private volatile boolean receiverRegistered = false;
    /** 熄屏/亮屏代理接收器：电源键熄屏触发急停，亮屏仅幂等兜底。 */
    private BroadcastReceiver powerReceiver;

    @Override public void onAccessibilityEvent(AccessibilityEvent event) {}
    @Override public void onInterrupt() {}

    @Override protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        // 无障碍服务由系统绑定，可能早于 Activity 起来；此时 AiEnv 尚未 init，
        // isFormal() 恒为 false，会把正式包误判成预览壳去轮询 127 桥。
        // 先自举：初始化环境判定、启动内嵌 Python 引擎与被动事件轮询。
        try { AiTools.ensureRuntime(this); } catch (Throwable ignored) {}
        // 启动 /actions/poll 轮询（仅预览壳使用本机桥；正式包自包含，不经 127 桥）
        if (!AiEnv.isFormal()) {
            try {
                AiActionPoller.start();
            } catch (Throwable ignored) {}
        }
        // 服务起来即开始监听熄屏代理（注册失败不影响无障碍主链路）
        registerPowerReceiver();
    }

    @Override public void onDestroy() {
        unregisterPowerReceiver();
        instance = null;
        super.onDestroy();
    }

    @Override public boolean onUnbind(android.content.Intent intent) {
        unregisterPowerReceiver();
        instance = null;
        return super.onUnbind(intent);
    }

    /**
     * 注册电源键代理急停接收器（ACTION_SCREEN_OFF 主信号 + ACTION_SCREEN_ON 幂等兜底）。
     * 该广播只能动态注册（API 26+ 隐式广播静态声明无效），用 ContextCompat 带导出标志兼容 API 33+。
     * 全程 try/catch 吞异常：注册失败不影响无障碍主链路；receiverRegistered 防重复注册。
     */
    private void registerPowerReceiver() {
        if (receiverRegistered) return;
        try {
            if (powerReceiver == null) {
                powerReceiver = new BroadcastReceiver() {
                    @Override public void onReceive(Context ctx, Intent intent) {
                        onPowerKeyProxy(intent);
                    }
                };
            }
            IntentFilter filter = new IntentFilter();
            filter.addAction(Intent.ACTION_SCREEN_OFF);
            filter.addAction(Intent.ACTION_SCREEN_ON);
            // API 33+ 动态注册必须显式给出导出标志；旧版本用两参重载。
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(powerReceiver, filter, Context.RECEIVER_EXPORTED);
            } else {
                registerReceiver(powerReceiver, filter);
            }
            receiverRegistered = true;
        } catch (Throwable ignored) {}
    }

    /** 注销接收器：receiverRegistered 标志 + try/catch IllegalArgumentException 防重复注销崩溃。 */
    private void unregisterPowerReceiver() {
        if (!receiverRegistered) return;
        try {
            unregisterReceiver(powerReceiver);
        } catch (IllegalArgumentException ignored) {
            // 已注销或未注册：忽略
        } catch (Throwable ignored) {
            // 其余异常一律吞掉，不影响销毁/解绑链路
        } finally {
            receiverRegistered = false;
            powerReceiver = null;
        }
    }

    /**
     * 电源键代理急停四步（同步、幂等、不弹窗/不写日志/不联网/不做耗时操作）。
     * 熄屏为主信号，亮屏仅作幂等兜底（重复调用不报错）。顺序：
     * ① ClickGuiView.emergencyStopAllAi() 先熔断会话 → ② AiActionPoller.stop() 停轮询
     * → ③ instance=null 断外界入口 → ④ disableSelf()（API 24+ 守卫，低版本只做前三步）。
     * 全程 try/catch(Throwable) 吞异常。
     */
    private void onPowerKeyProxy(Intent intent) {
        try {
            // ① 先熔断所有 AI 会话与工具线程
            try {
                com.pixelsight.gui.ClickGuiView.emergencyStopAllAi();
            } catch (Throwable ignored) {}
            // ② 停轮询（含中断 worker、清队列，允许后续幂等再起）
            try {
                AiActionPoller.stop();
            } catch (Throwable ignored) {}
            // ②b 停被动事件轮询并结束录屏采集服务（电源键急停后不再继续采帧/识图）
            try {
                AiTools.stopPassiveEvents();
            } catch (Throwable ignored) {}
            try {
                com.pixelsight.shell.AiCaptureService.stop(getApplicationContext());
            } catch (Throwable ignored) {}
            // ③ 断掉全库唯一无障碍实例入口（权限门不依赖 instance，双保险）
            instance = null;
            // ④ 释放无障碍开关（API 24+ 才有 disableSelf；低版本只做前三步）
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                try {
                    disableSelf();
                } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {}
    }

    // ================= Y1 卡：语义树导出（screen_nodes 的 Android 侧数据源） =================

    /** maxNodes 默认值与钳位上限（契约：1..120，默认 60）。 */
    private static final int DUMP_NODES_DEFAULT = 60;
    private static final int DUMP_NODES_MAX = 120;
    /** 非密码节点文本截断长度（字符）。 */
    private static final int DUMP_TEXT_MAX = 80;

    /**
     * 导出当前活跃窗口的语义树节点（BFS 先序，ref 从 1 稳定递增）。
     * 由 AiActionPoller 的轮询线程调用（不会走主线程，避免与 dispatchGesture 抢主线程）。
     * 契约：返回 org.json.JSONArray；任何异常都吞掉并返回已收集的部分数组，绝不向外抛。
     * 安全窗口（FLAG_SECURE / API 33+ AccessibilityWindowInfo.isSecure()）整窗跳过，不返回任何节点文本。
     */
    public JSONArray dumpNodes(int maxNodes) {
        JSONArray out = new JSONArray();
        int limit = maxNodes;
        if (limit <= 0) limit = DUMP_NODES_DEFAULT;
        if (limit > DUMP_NODES_MAX) limit = DUMP_NODES_MAX;
        try {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            // 悬浮窗（面板/小窗）成为活动窗口时，getRootInActiveWindow 会返回我们自己的节点；
            // 此时改取目标应用窗口的根，保证 AI 读到的始终是游戏界面。
            if (root == null || isOwnPackage(String.valueOf(root.getPackageName()))) {
                root = targetWindowRoot();
            }
            if (root == null) {
                return out;
            }
            // 不 recycle root，也不 recycle 遍历中取到的子节点：节点由系统/调用方持有，
            // 本方法只是借用读取，回收会影响系统与其他调用方（try/finally 仅保证异常路径也不回收）。
            try {
                bfsCollect(root, limit, out);
            } finally {
                // 故意留空：不 recycle(root)，避免影响系统。保留 finally 以固化该约定。
            }
        } catch (Throwable ignored) {
            // 异常一律返回已收集数组，不抛
        }
        return out;
    }

    /** BFS 遍历：ArrayDeque 队列，子节点走 getChild(i)/getChildCount()；超 limit 即停。 */
    private void bfsCollect(AccessibilityNodeInfo root, int limit, JSONArray out) {
        ArrayDeque<AccessibilityNodeInfo> queue = new ArrayDeque<AccessibilityNodeInfo>();
        queue.add(root);
        int ref = 0;
        while (!queue.isEmpty() && ref < limit) {
            AccessibilityNodeInfo node = queue.pollFirst();
            if (node == null) continue;
            if (isSecureNodeWindow(node)) {
                // 安全窗口整窗跳过：不下钻、不输出任何字段
                continue;
            }
            ref++;
            out.put(buildNodeJson(node, ref));
            int childCount = node.getChildCount();
            for (int i = 0; i < childCount && ref < limit; i++) {
                AccessibilityNodeInfo child = null;
                try {
                    child = node.getChild(i);
                } catch (Throwable ignored) {}
                if (child != null) {
                    queue.addLast(child);
                }
            }
        }
    }

    /** 单节点 → JSON：ref/type/text/bounds/center/clickable + 可选 view_id、password。 */
    private JSONObject buildNodeJson(AccessibilityNodeInfo node, int ref) {
        JSONObject o = new JSONObject();
        try {
            o.put("ref", ref);
            o.put("type", shortClassName(node.getClassName()));
            boolean password = false;
            try {
                password = node.isPassword();
            } catch (Throwable ignored) {}
            String text = null;
            try {
                CharSequence t = node.getText();
                if (t != null) text = t.toString();
            } catch (Throwable ignored) {}
            if (password) {
                // 密码节点：文本一律置空，只用 password:true 标记，绝不回传掩码字符
                o.put("text", "");
                o.put("password", true);
            } else {
                if (text != null && text.length() > DUMP_TEXT_MAX) {
                    text = text.substring(0, DUMP_TEXT_MAX);
                }
                o.put("text", text == null ? "" : text);
            }
            android.graphics.Rect bounds = new android.graphics.Rect();
            try {
                node.getBoundsInScreen(bounds);
            } catch (Throwable ignored) {}
            o.put("bounds", new int[]{bounds.left, bounds.top, bounds.right, bounds.bottom});
            o.put("center", new int[]{(bounds.left + bounds.right) / 2, (bounds.top + bounds.bottom) / 2});
            boolean clickable = false;
            try {
                clickable = node.isClickable();
            } catch (Throwable ignored) {}
            o.put("clickable", clickable);
            try {
                o.put("editable", node.isEditable());
            } catch (Throwable ignored) {}
            try {
                String viewId = node.getViewIdResourceName();
                if (viewId != null && viewId.length() > 0) {
                    o.put("view_id", viewId);
                }
            } catch (Throwable ignored) {}
            if (!password) {
                // 与 Operit createNode 的 content-desc 对齐：点控件可用 content_desc 选择器
                try {
                    CharSequence cd = node.getContentDescription();
                    if (cd != null && cd.length() > 0) {
                        String v = cd.toString();
                        o.put("content_desc", v.length() > DUMP_TEXT_MAX
                                ? v.substring(0, DUMP_TEXT_MAX) : v);
                    }
                } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {}
        return o;
    }

    /** className 取最后一段短名：android.widget.Button → Button；取不到则回原值或空串。 */
    private static String shortClassName(CharSequence className) {
        if (className == null) return "";
        String s = className.toString();
        int idx = s.lastIndexOf('.');
        if (idx >= 0 && idx < s.length() - 1) {
            return s.substring(idx + 1);
        }
        return s;
    }

    /**
     * 判断节点所属窗口是否安全窗口（FLAG_SECURE）。整窗跳过。
     * getWindow() 本身 API 21+，isSecure() 为 API 33+，故对 isSecure 单独做版本守卫，
     * 低版本不去硬调高 API 方法（低版本按“非安全”处理，与 H5 裁定一致：仅能判定时才跳过）。
     */
    private boolean isSecureNodeWindow(AccessibilityNodeInfo node) {
        try {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) return false;
            AccessibilityWindowInfo win = node.getWindow();
            if (win == null) return false;
            if (Build.VERSION.SDK_INT >= 33) {
                // 构建用 android-all 未含 API 33 isSecure()，运行时按版本反射调用。
                Object secure = AccessibilityWindowInfo.class.getMethod("isSecure").invoke(win);
                return Boolean.TRUE.equals(secure);
            }
        } catch (Throwable ignored) {}
        return false;
    }

    /**
     * 按 spec 派发一段手势。spec 字段（与 X7 的 AiActionPoller /actions/poll 对齐，不改名）：
     * id, action(tap|swipe|long_press), x1,y1,x2,y2, duration_ms。
     * 返回是否已成功提交给系统（不代表手势最终完成；完成/取消走 GestureResultCallback → AiActionPoller.reportResult）。
     */
    public boolean performTouch(JSONObject spec) {
        if (spec == null) return false;
        final String id = spec.optString("id", null);
        // API 24+ 才有 dispatchGesture；minSdk 21 需守卫，低版本直接回执失败
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            AiActionPoller.reportResult(id, false);
            return false;
        }
        setHostPassthrough(true);
        try {
            String action = spec.optString("action", "tap");
            float x1 = (float) spec.optDouble("x1", 0.0);
            float y1 = (float) spec.optDouble("y1", 0.0);
            float x2 = (float) spec.optDouble("x2", x1);
            float y2 = (float) spec.optDouble("y2", y1);

            Path path = new Path();
            long durationMs;
            if ("swipe".equals(action)) {
                // 滑动：moveTo 起点 → lineTo 终点，duration_ms 越小越快
                path.moveTo(x1, y1);
                path.lineTo(x2, y2);
                durationMs = spec.optLong("duration_ms", 300L);
            } else if ("long_press".equals(action)) {
                // 长按：单点路径（零长度 stroke 视为不移动的按压），duration_ms 为按压时长
                path.moveTo(x1, y1);
                durationMs = spec.optLong("duration_ms", 600L);
            } else {
                // tap：单点短按，duration_ms 默认 16ms
                path.moveTo(x1, y1);
                durationMs = spec.optLong("duration_ms", 16L);
            }
            if (durationMs < 1L) durationMs = 1L; // StrokeDescription 时长必须为正

            GestureDescription.StrokeDescription stroke =
                    new GestureDescription.StrokeDescription(path, 0, durationMs);
            GestureDescription gd = new GestureDescription.Builder().addStroke(stroke).build();

            boolean submitted = dispatchGesture(gd, new AccessibilityService.GestureResultCallback() {
                @Override public void onCompleted(GestureDescription gestureDescription) {
                    setHostPassthrough(false);
                    AiActionPoller.reportResult(id, true);
                }
                @Override public void onCancelled(GestureDescription gestureDescription) {
                    setHostPassthrough(false);
                    AiActionPoller.reportResult(id, false);
                }
            }, null);
            if (!submitted) {
                setHostPassthrough(false);
                AiActionPoller.reportResult(id, false);
            }
            return submitted;
        } catch (Throwable t) {
            setHostPassthrough(false);
            AiActionPoller.reportResult(id, false);
            return false;
        }
    }

    /** Operit 模式：点击穿透——宿主活动窗口（若在前台）在手势下发期间设为 NOT_TOUCHABLE，
     *  注入触摸落到下层应用（游戏），用户仍能看到全部悬浮 UI；手势结束立即恢复。 */
    private android.view.Window hostWindow() {
        try {
            android.view.View cv = com.pixelsight.gui.ClickGuiView.instance;
            if (cv == null) return null;
            android.content.Context c = cv.getContext();
            int hop = 0;
            while (c != null && !(c instanceof android.app.Activity) && c instanceof android.content.ContextWrapper && hop++ < 5) {
                c = ((android.content.ContextWrapper) c).getBaseContext();
            }
            return (c instanceof android.app.Activity) ? ((android.app.Activity) c).getWindow() : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private void setHostPassthrough(final boolean on) {
        try {
            final android.view.Window w = hostWindow();
            if (w == null) return;
            Runnable r = new Runnable() { @Override public void run() {
                try {
                    if (on) w.addFlags(android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);
                    else w.clearFlags(android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);
                } catch (Throwable ignored) {}
                // 面板/HUD 是 TYPE_APPLICATION_OVERLAY 系统窗口，不属于 Activity 的 Window：
                // 桌面/其他 App 上注入手势时，只改 Activity 窗口等于没改，注入的点击会被自家
                // 面板吃掉（照 Operit 点击前 hideImmediately 的口径，让自家窗口也让出触摸）。
                try { com.pixelsight.overlay.OverlayWindow.setGesturePassthrough(on); }
                catch (Throwable ignored) {}
            } };
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) { r.run(); return; }
            final boolean[] done = new boolean[]{false};
            new android.os.Handler(android.os.Looper.getMainLooper()).post(new Runnable() { @Override public void run() {
                r.run();
                synchronized (done) { done[0] = true; done.notifyAll(); }
            } });
            synchronized (done) {
                long deadline = System.currentTimeMillis() + 300L;
                while (!done[0] && System.currentTimeMillis() < deadline) {
                    try { done.wait(80L); } catch (InterruptedException e) { break; }
                }
            }
        } catch (Throwable ignored) {}
    }

    /**
     * 同步手势（正式版原生工具直连）：等待系统手势完成回调，不经轮询桥。
     * 返回是否完成（提交失败/被取消/超时均为 false）。
     */
    public boolean performTouchSync(JSONObject spec) {
        if (spec == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false;
        setHostPassthrough(true);
        try {
            String action = spec.optString("action", "tap");
            float x1 = (float) spec.optDouble("x1", 0.0);
            float y1 = (float) spec.optDouble("y1", 0.0);
            float x2 = (float) spec.optDouble("x2", x1);
            float y2 = (float) spec.optDouble("y2", y1);
            Path path = new Path();
            long durationMs;
            if ("swipe".equals(action)) {
                path.moveTo(x1, y1);
                path.lineTo(x2, y2);
                durationMs = spec.optLong("duration_ms", 300L);
            } else if ("long_press".equals(action)) {
                path.moveTo(x1, y1);
                durationMs = spec.optLong("duration_ms", 600L);
            } else {
                path.moveTo(x1, y1);
                durationMs = spec.optLong("duration_ms", 16L);
            }
            if (durationMs < 1L) durationMs = 1L;
            GestureDescription.StrokeDescription stroke =
                    new GestureDescription.StrokeDescription(path, 0, durationMs);
            GestureDescription gd = new GestureDescription.Builder().addStroke(stroke).build();
            final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
            final boolean[] done = new boolean[]{false};
            boolean submitted = dispatchGesture(gd, new AccessibilityService.GestureResultCallback() {
                @Override public void onCompleted(GestureDescription g) { done[0] = true; latch.countDown(); }
                @Override public void onCancelled(GestureDescription g) { latch.countDown(); }
            }, null);
            if (!submitted) return false;
            latch.await(Math.max(1500L, durationMs + 1500L), java.util.concurrent.TimeUnit.MILLISECONDS);
            return done[0];
        } catch (Throwable t) {
            return false;
        } finally {
            setHostPassthrough(false);
        }
    }

    /**
     * 框架 input_text 动作落地：先按 point 点一下拿到输入焦点，再对焦点节点 SET_TEXT。
     * 与 performTouchSync 同口径（自家 overlay 窗口在手势期让出触摸），全文在后台线程调用。
     * 游戏自绘画面通常没有无障碍输入焦点节点：这种情况下返回 false，由调用方如实处理，
     * 不伪造"已输入"；数字键盘/出价走框架的按键点击动作，不依赖本方法。
     */
    public boolean performInputText(int x, int y, String text) {
        if (text == null || text.isEmpty() || Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false;
        try {
            JSONObject spec = new JSONObject();
            spec.put("action", "tap");
            spec.put("x1", x); spec.put("y1", y);
            spec.put("duration_ms", 16L);
            if (!performTouchSync(spec)) return false;
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null || isOwnPackage(String.valueOf(root.getPackageName()))) {
                root = targetWindowRoot();
            }
            if (root == null) return false;
            AccessibilityNodeInfo focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            if (focused == null) return false;
            android.os.Bundle b = new android.os.Bundle();
            b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
            return focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public JSONObject takeScreenshotSync() {
        return takeScreenshotSync(false);
    }

    /**
     * 原生截屏（API 30+ 无障碍 takeScreenshot）：返回 JPEG base64 的 JSON。
     * 低版本或失败返回 {"ok":false,"error":...}，不抛异常。
     * cropToGame=true 时把整屏裁剪到目标应用窗口区域：整屏里自家暗色背景/灵动岛
     * 会被 AI 当成画面主体，裁剪后只送游戏画面；找不到目标窗口则保持整屏。
     */
    public JSONObject takeScreenshotSync(boolean cropToGame) {
        JSONObject out = new JSONObject();
        try {
            if (Build.VERSION.SDK_INT < 30) {
                out.put("ok", false);
                out.put("error", "系统版本低于 Android 11，无法原生截屏；可改用 screen_nodes 读取界面控件");
                return out;
            }
            final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
            final Object[] holder = new Object[2];
            takeScreenshot(android.view.Display.DEFAULT_DISPLAY, new java.util.concurrent.Executor() {
                @Override public void execute(Runnable r) { r.run(); }
            }, new AccessibilityService.TakeScreenshotCallback() {
                @Override public void onSuccess(AccessibilityService.ScreenshotResult result) {
                    holder[0] = result;
                    latch.countDown();
                }
                @Override public void onFailure(int errorCode) {
                    holder[1] = errorCode;
                    latch.countDown();
                }
            });
            latch.await(3000L, java.util.concurrent.TimeUnit.MILLISECONDS);
            AccessibilityService.ScreenshotResult sr = (AccessibilityService.ScreenshotResult) holder[0];
            if (sr == null) {
                out.put("ok", false);
                out.put("error", "截屏失败（错误码 " + holder[1] + "）");
                return out;
            }
            android.hardware.HardwareBuffer hb = sr.getHardwareBuffer();
            android.graphics.Bitmap hw = android.graphics.Bitmap.wrapHardwareBuffer(hb, sr.getColorSpace());
            if (hw == null) {
                try { hb.close(); } catch (Throwable ignored) {}
                out.put("ok", false);
                out.put("error", "截屏位图解码失败");
                return out;
            }
            android.graphics.Bitmap sw = hw.copy(android.graphics.Bitmap.Config.ARGB_8888, false);
            hw.recycle();
            try { hb.close(); } catch (Throwable ignored) {}
            if (sw == null) {
                out.put("ok", false);
                out.put("error", "截屏位图复制失败");
                return out;
            }
            boolean cropped = false;
            if (cropToGame) {
                android.graphics.Rect gb = gameWindowBounds();
                if (gb != null) {
                    android.graphics.Rect clip = new android.graphics.Rect(gb);
                    if (clip.intersect(0, 0, sw.getWidth(), sw.getHeight())
                            && clip.width() > 8 && clip.height() > 8) {
                        android.graphics.Bitmap part = android.graphics.Bitmap.createBitmap(
                                sw, clip.left, clip.top, clip.width(), clip.height());
                        sw.recycle();
                        sw = part;
                        cropped = true;
                    }
                }
            }
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            sw.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, bos);
            String b64 = android.util.Base64.encodeToString(bos.toByteArray(), android.util.Base64.NO_WRAP);
            out.put("ok", true);
            out.put("image_base64", b64);
            out.put("mime", "image/jpeg");
            out.put("width", sw.getWidth());
            out.put("height", sw.getHeight());
            if (cropped) out.put("cropped_to_window", true);
            sw.recycle();
            return out;
        } catch (Throwable t) {
            try {
                JSONObject e = new JSONObject();
                e.put("ok", false);
                e.put("error", t.getClass().getSimpleName() + ": " + String.valueOf(t.getMessage()));
                return e;
            } catch (Throwable ignored) {
                return out;
            }
        }
    }

    /**
     * 安卓 14+ 窗口级截图（API 34 takeScreenshotOfWindow，反射调用）：
     * 只截目标应用窗口，不含绘制在其上的悬浮窗（面板/小窗），
     * 这样悬浮窗保持可见也能让 AI 看到真实游戏画面。
     */
    public JSONObject takeScreenshotOfWindowSync() {
        JSONObject out = new JSONObject();
        try {
            if (Build.VERSION.SDK_INT < 34) {
                out.put("ok", false);
                out.put("error", "窗口级截图需要 Android 14+");
                return out;
            }
            int wid = gameWindowId();
            if (wid < 0) {
                out.put("ok", false);
                out.put("error", "未找到可截图的目标应用窗口");
                return out;
            }
            final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
            final Object[] holder = new Object[2];
            java.lang.reflect.Method m = AccessibilityService.class.getMethod("takeScreenshotOfWindow",
                    int.class, java.util.concurrent.Executor.class, AccessibilityService.TakeScreenshotCallback.class);
            m.invoke(this, wid, new java.util.concurrent.Executor() {
                @Override public void execute(Runnable r) { r.run(); }
            }, new AccessibilityService.TakeScreenshotCallback() {
                @Override public void onSuccess(AccessibilityService.ScreenshotResult result) {
                    holder[0] = result;
                    latch.countDown();
                }
                @Override public void onFailure(int errorCode) {
                    holder[1] = errorCode;
                    latch.countDown();
                }
            });
            latch.await(3000L, java.util.concurrent.TimeUnit.MILLISECONDS);
            AccessibilityService.ScreenshotResult sr = (AccessibilityService.ScreenshotResult) holder[0];
            if (sr == null) {
                int ec = holder[1] instanceof Integer ? (Integer) holder[1] : -1;
                out.put("ok", false);
                out.put("error_code", ec);
                if (ec == 6) { // AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW（@hide 常量，取值 6）
                    out.put("secure", true);
                    out.put("error", "目标窗口开启了防截屏（FLAG_SECURE），系统拒绝窗口级截图");
                } else {
                    out.put("error", "窗口截图失败（错误码 " + ec + "）");
                }
                return out;
            }
            android.hardware.HardwareBuffer hb = sr.getHardwareBuffer();
            android.graphics.Bitmap hw = android.graphics.Bitmap.wrapHardwareBuffer(hb, sr.getColorSpace());
            if (hw == null) {
                try { hb.close(); } catch (Throwable ignored) {}
                out.put("ok", false);
                out.put("error", "窗口截图位图解码失败");
                return out;
            }
            android.graphics.Bitmap sw = hw.copy(android.graphics.Bitmap.Config.ARGB_8888, false);
            hw.recycle();
            try { hb.close(); } catch (Throwable ignored) {}
            if (sw == null) {
                out.put("ok", false);
                out.put("error", "窗口截图位图复制失败");
                return out;
            }
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            sw.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, bos);
            String b64 = android.util.Base64.encodeToString(bos.toByteArray(), android.util.Base64.NO_WRAP);
            out.put("ok", true);
            out.put("image_base64", b64);
            out.put("mime", "image/jpeg");
            out.put("width", sw.getWidth());
            out.put("height", sw.getHeight());
            out.put("window_scoped", true);
            sw.recycle();
            return out;
        } catch (Throwable t) {
            try {
                out.put("ok", false);
                out.put("error", t.getClass().getSimpleName() + ": " + String.valueOf(t.getMessage()));
            } catch (Throwable ignored) {}
            return out;
        }
    }

    /** 找最上层、非自身、非输入法、非无障碍悬浮层的应用窗口 id；找不到返回 -1。 */
    private int gameWindowId() {
        AccessibilityWindowInfo w = targetWindow();
        return w == null ? -1 : w.getId();
    }

    /** 目标应用窗口在屏幕上的区域；找不到或区域无效返回 null。（包内可见：AiNativeTools 裁剪映射帧用） */
    android.graphics.Rect gameWindowBounds() {
        AccessibilityWindowInfo w = targetWindow();
        if (w == null) return null;
        try {
            android.graphics.Rect r = new android.graphics.Rect();
            w.getBoundsInScreen(r);
            if (r.width() <= 0 || r.height() <= 0) return null;
            return r;
        } catch (Throwable t) {
            return null;
        }
    }

    private AccessibilityWindowInfo targetWindow() {
        try {
            java.util.List<AccessibilityWindowInfo> ws = getWindows();
            if (ws == null || ws.isEmpty()) return null;
            // 屏幕尺寸用于过滤“贴边窄条”：此前会选中系统通知条（如 2160x96）之类的小窗口，
            // 导致识图截图被裁成一条。真实游戏窗口面积必然占屏幕相当比例。
            android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
            final int sw = Math.max(1, dm.widthPixels);
            final int sh = Math.max(1, dm.heightPixels);
            final long minArea = (long) sw * sh / 8;   // 至少约 1/8 屏
            AccessibilityWindowInfo best = null;
            long bestArea = 0;
            android.graphics.Rect r = new android.graphics.Rect();
            for (int i = 0; i < ws.size(); i++) {
                AccessibilityWindowInfo w = ws.get(i);
                if (w == null) continue;
                try {
                    // 只认应用窗口：输入法 / 无障碍层 / 系统窗口（状态栏、通知条等）一律排除。
                    if (w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
                } catch (Throwable ignored) { continue; }
                try {
                    AccessibilityNodeInfo root = w.getRoot();
                    String pkg = root == null ? null : String.valueOf(root.getPackageName());
                    if (pkg != null && isOwnPackage(pkg)) continue;   // 自己的面板
                } catch (Throwable ignored) {}
                try {
                    r.setEmpty();
                    w.getBoundsInScreen(r);
                } catch (Throwable ignored) { continue; }
                if (r.isEmpty() || r.width() <= 0 || r.height() <= 0) continue;
                long area = (long) r.width() * r.height();
                if (area < minArea) continue;                          // 通知条、气泡等小窗口
                if (area > bestArea) { bestArea = area; best = w; }    // 取面积最大者（游戏通常全屏）
            }
            return best;
        } catch (Throwable ignored) {}
        return null;
    }

    private AccessibilityNodeInfo targetWindowRoot() {
        AccessibilityWindowInfo w = targetWindow();
        if (w == null) return null;
        try { return w.getRoot(); } catch (Throwable t) { return null; }
    }

    /** 是否本应用（含正式包 com.eggyauctionking 与预览包 com.pixelsight）的包名。 */
    private boolean isOwnPackage(String pkg) {
        if (pkg == null) return false;
        return pkg.equals(getPackageName())
                || pkg.startsWith("com.eggyauctionking") || pkg.startsWith("com.pixelsight");
    }

    /** 按 dumpNodes 的 ref 序号（同 BFS 顺序）定位节点并设置文本（ACTION_SET_TEXT）。 */
    public boolean setTextByRef(int ref, String text) {
        if (ref <= 0 || Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) return false;
        try {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null) return false;
            ArrayDeque<AccessibilityNodeInfo> queue = new ArrayDeque<>();
            queue.add(root);
            int idx = 0;
            while (!queue.isEmpty()) {
                AccessibilityNodeInfo node = queue.pollFirst();
                if (node == null) continue;
                if (isSecureNodeWindow(node)) continue;
                idx++;
                if (idx == ref) {
                    android.os.Bundle args = new android.os.Bundle();
                    args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text == null ? "" : text);
                    return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
                }
                int cc = node.getChildCount();
                for (int i = 0; i < cc; i++) {
                    AccessibilityNodeInfo c = null;
                    try { c = node.getChild(i); } catch (Throwable ignored) {}
                    if (c != null) queue.addLast(c);
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }
}
