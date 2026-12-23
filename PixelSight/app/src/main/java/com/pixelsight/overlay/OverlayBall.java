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
 *   - 球常驻不摘：GUI 打开时由面板窗口挂载后 bringToFront 提到最上层（原版 LiquidPE 做法）；
 *     仅在悬浮窗权限被撤销 / 服务销毁时移除。
 *
 * 窗口只有 160x160（FLAG_NOT_TOUCH_MODAL 让球外触摸直接落到下层），不使用全屏透明
 * 容器，也不需要任何 @hide API / 反射来"放行"触摸。点球直接在系统层开面板，不跳转。
 *
 * 没有悬浮窗权限（Settings.canDrawOverlays == false）时 install 返回 false，
 * PreviewEntry 回退到原应用内球；该结论不缓存，授权回来后可随时重检重挂。
 * 预览壳未声明 SYSTEM_ALERT_WINDOW，永远走回退。
 */
public final class OverlayBall {

    private static final String PREF = "overlay_ball";
    private static final String KEY_X = "x";
    private static final String KEY_Y = "y";
    private static final int SIZE = 160;   // 与应用内球一致（PreviewEntry 160x160px）

    private static WindowManager wm;
    private static WindowManager.LayoutParams lp;
    private static View ball;
    private static boolean shown = false;   // 仅供内部记账，真实挂挂载状态以 attached() 为准
    private static Context app;

    private OverlayBall() {}

    /** 有权限且窗口挂载成功返回 true；已装过时幂等返回 true。授权状态变化后可再次调用。 */
    public static synchronized boolean install(Context ctx) {
        try {
            if (ctx == null) return false;
            if (isInstalled()) return true;
            // 每次实时查，绝不把"没权限"缓存成永久结论
            if (!Settings.canDrawOverlays(ctx)) return false;
            if (app == null) app = ctx.getApplicationContext();
            if (wm == null) wm = (WindowManager) app.getSystemService(Context.WINDOW_SERVICE);
            if (ball == null) {
                lp = new WindowManager.LayoutParams(
                        SIZE, SIZE, overlayType(),
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                                | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                        PixelFormat.TRANSLUCENT);
                lp.gravity = Gravity.TOP | Gravity.START;
                ball = new BallView(app);
            }
            restorePos(lp);
            wm.addView(ball, lp);
            shown = true;
            return true;
        } catch (Throwable t) {
            // addView 失败（多为权限状态尚未同步）时保留已建对象，下次重检直接重挂
            shown = false;
            return false;
        }
    }

    /**
     * 球窗口是否真的挂在 WindowManager 上。
     * addView/removeView 会同步设置/清除 View 的 parent，用它比显式 shown 标志可靠：
     * 权限被撤销时系统会自行摘除 overlay 窗口，shown 仍为 true 会让 install 误判"已装好"，
     * 权限再授权回来后球永远不重挂。
     */
    private static boolean attached() {
        return ball != null && (ball.getParent() != null || ball.getWindowToken() != null);
    }

    public static synchronized boolean isInstalled() { return attached(); }

    /**
     * 系统悬浮球机制是否可用：权限在、对象已就绪。
     * 与 isInstalled 的区别：球可能暂时被 removeView 再 addView（提层瞬间），
     * 但机制仍在，此时不能把应用内球放出来，否则两个球同时出现。
     */
    public static synchronized boolean isAvailable() {
        try {
            return attached() && app != null && wm != null && lp != null
                    && Settings.canDrawOverlays(app);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 把球窗口提到同类型窗口最上层。HUD 常驻窗口后创建会压在球上面，
     * 参照原版 LiquidPE 的 bringButtonToFront 做法重新 addView 一次。
     * 仅在球当前处于显示态时执行，GUI 打开（球已隐藏）时不动。
     */
    public static synchronized void bringToFront() {
        try {
            if (!isInstalled()) return;
            wm.removeView(ball);
            shown = false;
            // 不重置位置：沿用当前 lp.x/lp.y，与原版 LiquidPE 的 bringButtonToFront 一致
            wm.addView(ball, lp);
            shown = true;
        } catch (Throwable ignored) {
            shown = false;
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
            if (wm == null || ball == null) return;
            boolean isShown = isInstalled();   // 权限撤销后系统会自行摘除，这里能自愈
            if (hide == isShown) {             // 需要隐藏且当前显示 / 需要显示且当前未挂
                if (hide) {
                    wm.removeView(ball);
                    shown = false;
                } else {
                    if (app == null || !Settings.canDrawOverlays(app)) return;
                    restorePos(lp);
                    wm.addView(ball, lp);
                    shown = true;
                }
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

        /** 点球：直接在系统层打开面板，绝不拉起 Activity、不跳转。 */
        private void launchPanel() {
            if (OverlayWindow.showPanel(app)) return;
            scheduleOpen(0);   // 界面代码还没装配（如首次冷启动）时稍后重试，仍不跳转
        }

        /** 沿用原轮询思路等面板装配好再开（壳代码不动，全程不 startActivity）。 */
        private void scheduleOpen(final int n) {
            new Handler(Looper.getMainLooper()).postDelayed(() -> {
                try {
                    if (OverlayWindow.showPanel(app)) return;
                    if (n < 12) scheduleOpen(n + 1);
                } catch (Throwable ignored) {}
            }, 300);
        }
    }
}
