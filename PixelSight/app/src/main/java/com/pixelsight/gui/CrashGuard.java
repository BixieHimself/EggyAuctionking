package com.pixelsight.gui;

import java.io.OutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.HttpURLConnection;
import java.net.URL;

/** 临时诊断：把未捕获异常/绘制异常同步或异步 POST 到 8011 上传通道。 */
public final class CrashGuard {
    private CrashGuard() {}

    public static void install() {
        try {
            final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
            Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
                @Override public void uncaughtException(Thread t, Throwable e) {
                    try {
                        final String trace = format(e);
                        Thread up = new Thread(new Runnable() {
                            @Override public void run() { postSync(trace); }
                        }, "crash-up");
                        up.setDaemon(true);
                        up.start();
                        up.join(1200L);
                    } catch (Throwable ignored) {}
                    if (prev != null) {
                        try { prev.uncaughtException(t, e); } catch (Throwable ignored) {}
                    }
                }
            });
        } catch (Throwable ignored) {}
    }

    public static void report(final Throwable e) {
        try {
            final String trace = format(e);
            android.util.Log.e("PixelSight", "crash", e);
            Thread th = new Thread(new Runnable() {
                @Override public void run() { postSync(trace); }
            }, "crash-post");
            th.setDaemon(true);
            th.start();
        } catch (Throwable ignored) {}
    }

    public static String format(Throwable e) {
        try {
            StringWriter sw = new StringWriter();
            PrintWriter pw = new PrintWriter(sw);
            e.printStackTrace(pw);
            pw.flush();
            return sw.toString();
        } catch (Throwable t) {
            return String.valueOf(e);
        }
    }

    private static void postSync(String trace) {
        if (com.pixelsight.ai.AiEnv.isFormal()) return; // 正式包无 8011 预览服务，不外部回传
        HttpURLConnection c = null;
        try {
            String name = "crash2-" + System.currentTimeMillis() + "-" + Thread.currentThread().getId() + ".txt";
            c = (HttpURLConnection) new URL("http://127.0.0.1:8011/upload?name=" + name).openConnection();
            c.setConnectTimeout(1500);
            c.setReadTimeout(1500);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            OutputStream os = c.getOutputStream();
            os.write(trace.getBytes("UTF-8"));
            os.close();
            c.getResponseCode();
        } catch (Throwable ignored) {
        } finally {
            if (c != null) { try { c.disconnect(); } catch (Throwable ignored) {} }
        }
    }
}
