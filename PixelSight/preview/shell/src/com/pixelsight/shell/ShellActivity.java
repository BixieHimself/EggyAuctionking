package com.pixelsight.shell;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.TextView;
import android.widget.Toast;

import com.pixelsight.preview.UiPlugin;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.ByteArrayOutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Arrays;
import java.util.Comparator;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import dalvik.system.DexClassLoader;

/**
 * 一次性安装的预览壳。
 *
 * 它自己不含任何界面代码，只做四件事：
 *   1. 启动时先加载本地缓存的 ui-*.dex（断网也能开）
 *   2. 每 1.2 秒问一次本地预览服务 /version
 *   3. 版本变了就下载 /ui.dex，用新的 DexClassLoader 实例化
 *   4. 调 UiPlugin.attach(activity) 换上界面；失败保留旧界面并提示
 *
 * 所以改 UI 只需要在电脑侧重新生成 ui.dex，永远不用重装。
 */
public class ShellActivity extends Activity {

    private static final String TAG = "PSPreview";
    private static final String ENTRY_CLASS = "com.pixelsight.preview.PreviewEntry";
    private static final String PREF = "preview";
    private static final String KEY_VERSION = "version";
    private static final String[] HOSTS = {
            "http://127.0.0.1:8011",
            "http://192.168.10.2:8011"
    };
    private static final int POLL_MS = 1200;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private volatile UiPlugin plugin;
    private volatile boolean running = true;
    private String base;
    private String version = "";
    private String failedVersion = "";
    private TextView status;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        // 自包含模式：正式版 APK 里界面类就在自己的 PathClassLoader 上（预览壳只有 UiPlugin，
        // Class.forName 找不到 PreviewEntry）。找到就直连装配，不再连 8011、不再热更。
        if (selfContained()) {
            try {
                UiPlugin p = (UiPlugin) Class.forName(ENTRY_CLASS).newInstance();
                plugin = p;
                setContentView(emptyBoot());
                p.attach(this);
                Log.i(TAG, "self-contained attach ok");
                return;
            } catch (Throwable t) {
                Log.e(TAG, "self-contained attach failed", t);
                // 装配失败不再静默落入预览轮询：正式包连不上 8011，黑屏白字会像“卡死”。
                setContentView(attachFailed(t));
                return;
            }
        }

        status = new TextView(this);
        status.setText("PixelSight 预览\n正在连接预览服务…");
        status.setTextColor(Color.parseColor("#EAEFF5"));
        status.setTextSize(16f);
        status.setGravity(Gravity.CENTER);
        status.setBackgroundColor(Color.parseColor("#0F1115"));
        setContentView(status);

        version = prefs().getString(KEY_VERSION, "");

        File cached = newestCache();
        if (cached != null) {
            if (apply(cached)) {
                Log.i(TAG, "loaded cached " + cached.getName());
            } else {
                version = "";
            }
        }

        new Thread(this::pollLoop, "ps-preview-poll").start();
    }

    @Override
    protected void onDestroy() {
        running = false;
        super.onDestroy();
    }

    /** 正式版 APK 里界面类就在宿主 ClassLoader 上；预览壳只有 UiPlugin，找不到 PreviewEntry。 */
    private boolean selfContained() {
        try { Class.forName(ENTRY_CLASS); return true; }
        catch (Throwable t) { return false; }
    }

    /** 自包含模式装配前的极简底色视图（attach 会立刻换上真实界面）。 */
    private TextView emptyBoot() {
        TextView tv = new TextView(this);
        tv.setBackgroundColor(Color.parseColor("#0F1115"));
        return tv;
    }

    /** 自包含装配失败页：显示异常摘要，点击整页重试。 */
    private TextView attachFailed(Throwable t) {
        TextView tv = new TextView(this);
        tv.setBackgroundColor(Color.parseColor("#0F1115"));
        tv.setTextColor(Color.parseColor("#EAEFF5"));
        tv.setTextSize(13f);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(48, 48, 48, 48);
        tv.setText("界面装配失败，点击本页重试\n\n" + Log.getStackTraceString(t));
        tv.setOnClickListener(v -> recreate());
        return tv;
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        UiPlugin p = plugin;
        if (p != null) {
            try { p.onActivityResult(this, requestCode, resultCode, data); } catch (Throwable t) {
                Log.w(TAG, "plugin onActivityResult failed", t);
            }
        }
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        UiPlugin p = plugin;
        if (p != null) {
            try {
                if (p.onKeyDown(this, keyCode, event)) return true;
            } catch (Throwable t) {
                Log.w(TAG, "plugin onKeyDown failed", t);
            }
        }
        return super.onKeyDown(keyCode, event);
    }

    // ---------------------------------------------------------------- polling

    private void pollLoop() {
        while (running) {
            try {
                String b = pickBase();
                if (b != null) {
                    String v = httpText(b + "/version", 1200);
                    if (v != null) {
                        v = v.trim();
                        if (!v.isEmpty() && !v.equals(version) && !v.equals(failedVersion)) {
                            fetchAndApply(b, v);
                        }
                    }
                } else if (plugin == null) {
                    showStatus("PixelSight 预览\n无法连接预览服务\n\n请在电脑侧运行：\npreview/server.mjs\n\n尝试过：\n"
                            + String.join("\n", HOSTS));
                }
            } catch (Throwable t) {
                Log.w(TAG, "poll failed", t);
            }
            try {
                Thread.sleep(POLL_MS);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    private String pickBase() {
        String cachedBase = base;
        if (cachedBase != null) {
            String v = httpText(cachedBase + "/health", 600);
            if (v != null) return cachedBase;
        }
        for (String h : HOSTS) {
            String v = httpText(h + "/health", 600);
            if (v != null) {
                base = h;
                return h;
            }
        }
        base = null;
        return null;
    }

    private void fetchAndApply(String b, String v) {
        File dir = getFilesDir();
        File tmp = new File(dir, "ui-" + safe(v) + ".dex.tmp");
        File dex = new File(dir, "ui-" + safe(v) + ".dex");
        if (!download(b + "/ui.dex", tmp)) {
            tmp.delete();
            failedVersion = v;
            toast("下载 ui.dex 失败");
            return;
        }
        if (!isDex(tmp)) {
            tmp.delete();
            failedVersion = v;
            toast("ui.dex 格式不对");
            return;
        }
        if (dex.exists()) dex.delete();
        if (!tmp.renameTo(dex)) {
            tmp.delete();
            failedVersion = v;
            toast("保存 ui.dex 失败");
            return;
        }
        if (apply(dex)) {
            version = v;
            prefs().edit().putString(KEY_VERSION, v).apply();
            cleanup(dex);
            Log.i(TAG, "applied " + v);
        } else {
            failedVersion = v;
            dex.delete();
        }
    }

    // ------------------------------------------------------------------- load

    private boolean apply(final File dexFile) {
        // 主线程调用（启动时加载缓存）必须同步执行，post + await 会自己等自己
        if (Looper.myLooper() == Looper.getMainLooper()) return applyOnMain(dexFile);

        final boolean[] ok = { false };
        final CountDownLatch latch = new CountDownLatch(1);

        ui.post(() -> {
            ok[0] = applyOnMain(dexFile);
            latch.countDown();
        });

        try {
            if (!latch.await(15, TimeUnit.SECONDS)) {
                Log.e(TAG, "apply timeout");
                return false;
            }
        } catch (InterruptedException e) {
            return false;
        }
        return ok[0];
    }

    /** 必须在主线程执行。 */
    private boolean applyOnMain(File dexFile) {
        try {
            DexClassLoader cl = new DexClassLoader(
                    dexFile.getAbsolutePath(),
                    getCodeCacheDir().getAbsolutePath(),
                    null,
                    ShellActivity.class.getClassLoader());
            Class<?> c = Class.forName(ENTRY_CLASS, true, cl);
            UiPlugin p = (UiPlugin) c.getDeclaredConstructor().newInstance();
            p.attach(this);
            plugin = p;
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "apply failed", t);
            toast("加载失败：" + t.getClass().getSimpleName() + " " + String.valueOf(t.getMessage()));
            return false;
        }
    }

    // ------------------------------------------------------------------ utils

    private SharedPreferences prefs() {
        return getSharedPreferences(PREF, MODE_PRIVATE);
    }

    private File newestCache() {
        File[] files = getFilesDir().listFiles((d, n) -> n.startsWith("ui-") && n.endsWith(".dex"));
        if (files == null || files.length == 0) return null;
        Arrays.sort(files, Comparator.comparingLong(File::lastModified).reversed());
        return files[0];
    }

    /** 只保留当前和上一个版本，避免占空间。 */
    private void cleanup(File keep) {
        File[] files = getFilesDir().listFiles((d, n) -> n.startsWith("ui-") && n.endsWith(".dex"));
        if (files == null) return;
        Arrays.sort(files, Comparator.comparingLong(File::lastModified).reversed());
        for (int i = 0; i < files.length; i++) {
            if (files[i].equals(keep)) continue;
            if (i >= 2) files[i].delete();
        }
        File[] tmps = getFilesDir().listFiles((d, n) -> n.endsWith(".tmp"));
        if (tmps != null) for (File f : tmps) f.delete();
    }

    private static String safe(String v) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < v.length() && sb.length() < 40; i++) {
            char ch = v.charAt(i);
            if ((ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z') || (ch >= '0' && ch <= '9')
                    || ch == '.' || ch == '_' || ch == '-') sb.append(ch);
        }
        return sb.length() == 0 ? "latest" : sb.toString();
    }

    private static boolean isDex(File f) {
        try (InputStream in = new java.io.FileInputStream(f)) {
            byte[] head = new byte[4];
            int n = in.read(head);
            return n == 4 && head[0] == 'd' && head[1] == 'e' && head[2] == 'x' && head[3] == '\n';
        } catch (Throwable t) {
            return false;
        }
    }

    private static String httpText(String url, int timeoutMs) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(timeoutMs);
            c.setReadTimeout(timeoutMs);
            c.setUseCaches(false);
            c.setRequestProperty("Connection", "close");
            if (c.getResponseCode() != 200) return null;
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[1024];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                return out.toString("UTF-8");
            }
        } catch (Throwable t) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static boolean download(String url, File dest) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(2000);
            c.setReadTimeout(4000);
            c.setUseCaches(false);
            c.setRequestProperty("Connection", "close");
            if (c.getResponseCode() != 200) return false;
            long total = 0;
            try (InputStream in = c.getInputStream(); FileOutputStream out = new FileOutputStream(dest)) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    total += n;
                }
            }
            return total > 64;
        } catch (Throwable t) {
            return false;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private void showStatus(final String text) {
        ui.post(() -> {
            if (status == null) return;
            status.setText(text);
            if (status.getParent() == null && plugin == null) setContentView(status);
        });
    }

    private void toast(final String msg) {
        ui.post(() -> Toast.makeText(this, msg, Toast.LENGTH_SHORT).show());
    }
}
