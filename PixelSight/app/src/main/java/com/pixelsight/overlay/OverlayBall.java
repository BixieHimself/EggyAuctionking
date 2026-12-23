package com.pixelsight.overlay;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;

import com.pixelsight.gui.ClickGuiView;

/**
 * 原项目（OpenClickGUI / Dinosaur）式系统悬浮球：独立 overlay 窗口。
 *
 * 与应用内 FloatingButtonView 的区别：
 *   - 挂在 WindowManager 的 TYPE_APPLICATION_OVERLAY 窗口上，不依附 Activity，
 *     游戏内可见、退出软件后仍在（无障碍服务常驻保活进程）；
 *   - 拖动移动的是窗口本身（updateViewLayout），不像应用内球 setX/setY 会被窗口裁剪；
 *   - 点球直接打开 OverlayWindow 容器里的面板（绝不拉起 Activity）；
 *   - 位置记忆到 SharedPreferences，下次安装窗口时还原；
 *   - 面板打开 / 触发模式藏球 / 小窗收球时由 PreviewEntry 调 setHidden 移除窗口。
 *
 * 没有悬浮窗权限（Settings.canDrawOverlays == false）时 install 返回 false，
 * PreviewEntry 回退到原应用内球。预览壳未声明 SYSTEM_ALERT_WINDOW，永远走回退。
 */
public final class OverlayBall {

    private static final String PREF = "overlay_ball";
    private static final String KEY_X = "x";
    private static final String KEY_Y = "y";
    private static final int SIZE = 160;   // 与应用内球一致（PreviewEntry 160x160px）

    private static WindowManager wm;
    private static WindowManager.LayoutParams lp;
    private static View ball;
    private static boolean shown = false;
    private static Context app;

    private OverlayBall() {}

    /** 有权限且窗口挂载成功返回 true；已装过时幂等返回 true。 */
    public static synchronized boolean install(Context ctx) {
        try {
            if (ctx == null) return false;
            if (ball != null) return true;
            if (!Settings.canDrawOverlays(ctx)) return false;
            app = ctx.getApplicationContext();
            wm = (WindowManager) app.getSystemService(Context.WINDOW_SERVICE);
            lp = new WindowManager.LayoutParams(
                    SIZE, SIZE, overlayType(),
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.START;
            restorePos(lp);
            ball = new BallView(app);
            wm.addView(ball, lp);
            shown = true;
            return true;
        } catch (Throwable t) {
            ball = null;
            shown = false;
            return false;
        }
    }

    static int overlayType() {
        // min-api 26 走 TYPE_APPLICATION_OVERLAY；老系统兜底 TYPE_PHONE（仅编译期保留）。
        return Build.VERSION.SDK_INT >= 26
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;
    }

    /** 同包 OverlayWindow 复用同一个 WindowManager / 应用 Context，不另起一套悬浮机制。 */
    static WindowManager windowManager() { return wm; }
    static Context appContext() { return app; }

    /** true = 隐藏（移除窗口）；false = 显示。幂等，可在主线程随意调。 */
    public static synchronized void setHidden(boolean hide) {
        try {
            if (wm == null || ball == null || hide == !shown) return;
            if (hide) {
                wm.removeView(ball);
                shown = false;
            } else {
                restorePos(lp);
                wm.addView(ball, lp);
                shown = true;
            }
        } catch (Throwable ignored) {}
    }

    private static void restorePos(WindowManager.LayoutParams p) {
        try {
            SharedPreferences sp = app.getSharedPreferences(PREF, Context.MODE_PRIVATE);
            android.util.DisplayMetrics dm = app.getResources().getDisplayMetrics();
            int sw = Math.max(1, dm.widthPixels);
            int sh = Math.max(1, dm.heightPixels);
            int x = sp.getInt(KEY_X, sw - SIZE - 60);
            int y = sp.getInt(KEY_Y, sh * 2 / 5);
            p.x = Math.max(0, Math.min(x, sw - SIZE));
            p.y = Math.max(0, Math.min(y, sh - SIZE));
        } catch (Throwable t) {
            p.x = 60;
            p.y = 200;
        }
    }

    private static void savePos(int x, int y) {
        try {
            app.getSharedPreferences(PREF, Context.MODE_PRIVATE)
                    .edit().putInt(KEY_X, x).putInt(KEY_Y, y).apply();
        } catch (Throwable ignored) {}
    }

    /** 球本体：视觉照抄 FloatingButtonView（E + 呼吸辉光、跟随主题强调色），拖动阈值 10px。 */
    private static final class BallView extends View {

        private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float glowRadius = 25f;
        private float downRawX, downRawY;
        private int startX, startY;
        private boolean dragging;

        BallView(Context c) {
            super(c);
            textPaint.setTextSize(140f);
            textPaint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD_ITALIC));
            ValueAnimator breath = ValueAnimator.ofFloat(15f, 40f);
            breath.setDuration(1200);
            breath.setRepeatMode(ValueAnimator.REVERSE);
            breath.setRepeatCount(ValueAnimator.INFINITE);
            breath.addUpdateListener(a -> {
                glowRadius = (float) a.getAnimatedValue();
                invalidate();
            });
            breath.start();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int acc = ClickGuiView.accentColor();
            textPaint.setColor(acc);
            int glow = Color.argb(180,
                    Math.min(255, Color.red(acc) + 70),
                    Math.min(255, Color.green(acc) + 70),
                    Math.min(255, Color.blue(acc) + 70));
            textPaint.setShadowLayer(glowRadius, 0, 0, glow);
            Paint.FontMetrics fm = textPaint.getFontMetrics();
            float x = (getWidth() - textPaint.measureText("E")) / 2f;
            float y = getHeight() / 2f - (fm.descent + fm.ascent) / 2f;
            canvas.drawText("E", x, y, textPaint);
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            switch (e.getAction()) {
                case MotionEvent.ACTION_DOWN:
                    downRawX = e.getRawX();
                    downRawY = e.getRawY();
                    startX = lp.x;
                    startY = lp.y;
                    dragging = false;
                    return true;

                case MotionEvent.ACTION_MOVE: {
                    float dx = e.getRawX() - downRawX;
                    float dy = e.getRawY() - downRawY;
                    if (!dragging && Math.hypot(dx, dy) > 10f) dragging = true;
                    if (dragging) {
                        try {
                            lp.x = startX + Math.round(dx);
                            lp.y = startY + Math.round(dy);
                            wm.updateViewLayout(ball, lp);
                        } catch (Throwable ignored) {}
                    }
                    return true;
                }

                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (e.getAction() == MotionEvent.ACTION_UP) {
                        if (dragging) savePos(lp.x, lp.y);
                        else launchPanel();
                    }
                    dragging = false;
                    return true;
            }
            return super.onTouchEvent(e);
        }

        /** 点球：直接在系统悬浮容器里打开面板，绝不拉起 Activity。 */
        private void launchPanel() {
            OverlayWindow.install(app);
            scheduleOpen(0);
        }

        /** 沿用原轮询思路等 overlay 容器里的面板装配好再开（壳代码不动）。 */
        private void scheduleOpen(final int n) {
            new Handler(Looper.getMainLooper()).postDelayed(() -> {
                try {
                    ClickGuiView g = ClickGuiView.instance;
                    if (g != null && g.isAttachedToWindow()
                            && OverlayWindow.isInstalled()
                            && OverlayWindow.container() == g.getParent()) {
                        if (!g.isVisible) g.openGui(0, 0);
                        OverlayWindow.syncState();
                        return;
                    }
                    if (n < 12) scheduleOpen(n + 1);   // 首次冷启动要过认证页，多等一会
                } catch (Throwable ignored) {}
            }, 300);
        }
    }
}
