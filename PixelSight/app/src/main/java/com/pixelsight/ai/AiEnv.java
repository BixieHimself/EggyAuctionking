package com.pixelsight.ai;

import android.content.Context;

/**
 * 运行环境判定：正式包（品牌包名 com.eggyauctionking、自包含）不再使用任何本机预览桥/服务（127.0.0.1）。
 * 预览壳（com.pixelsight.shell）仍走本机桥，供本机调试用。
 */
public final class AiEnv {
    private AiEnv() {}

    private static volatile boolean formal = false;
    private static volatile Context appContext;

    public static void init(Context ctx) {
        if (ctx == null) return;
        try {
            Context app = ctx.getApplicationContext();
            appContext = app;
            formal = app.getPackageName() != null && app.getPackageName().contains("eggyauctionking");
        } catch (Throwable ignored) {}
    }

    public static boolean isFormal() { return formal; }

    public static Context context() { return appContext; }
}
