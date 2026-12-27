package com.pixelsight.gui.theme;

import android.content.Context;
import android.graphics.Paint;
import android.graphics.Typeface;

/**
 * 全局字体：assets/fonts/HYYouShouYanW.ttf（汉仪有兽焉 W，单字重 Regular，10269 字形）。
 *
 * 界面里的字几乎全部是 Canvas 自绘（Paint.setTypeface），另有少量 EditText。
 * 这里做唯一入口：attach 时 init 一次拿 application context，之后所有 View 的
 * Paint / TextView 都走 get() / bold() / mono()，不再散用 Typeface.DEFAULT 等系统字体。
 * 单字重 TTF 的 bold() 交给 Typeface.create(font, BOLD) 合成，加载失败回退系统默认。
 */
public final class AppFont {
    private static final String PATH = "fonts/HYYouShouYanW.ttf";
    private static volatile Context app;
    private static volatile Typeface regular;
    private static volatile Typeface bold;

    /** 在界面装配最前调一次；拿 application context，避免持有 Activity。 */
    public static void init(Context ctx) {
        if (ctx == null) return;
        app = ctx.getApplicationContext();
        get();
    }

    public static Typeface get() {
        Typeface f = regular;
        if (f != null) return f;
        synchronized (AppFont.class) {
            if (regular == null) {
                Typeface loaded = null;
                try {
                    Context c = app;
                    if (c != null) loaded = Typeface.createFromAsset(c.getAssets(), PATH);
                } catch (Throwable ignored) {}
                regular = loaded != null ? loaded : Typeface.DEFAULT;
                Typeface b = null;
                try { b = Typeface.create(regular, Typeface.BOLD); } catch (Throwable ignored) {}
                bold = b != null ? b : regular;
            }
        }
        return regular;
    }

    /** 单字重字体的合成加粗；不改变字族。 */
    public static Typeface bold() { get(); return bold; }

    /** 等宽/次要风格也统一到同一款字体（用户要求全软件统一）。 */
    public static Typeface mono() { return get(); }

    public static void apply(Paint p, boolean isBold) {
        if (p == null) return;
        get();
        p.setTypeface(isBold ? bold : regular);
    }

    private AppFont() {}
}
