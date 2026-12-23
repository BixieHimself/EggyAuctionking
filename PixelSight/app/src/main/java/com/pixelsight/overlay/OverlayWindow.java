package com.pixelsight.overlay;

import android.content.Context;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.hardware.input.InputManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;

import com.pixelsight.gui.ClickGuiView;
import com.pixelsight.gui.SolsticeGuiView;

/**
 * 与 OverlayBall 同一套 TYPE_APPLICATION_OVERLAY / WindowManager 机制的两个独立窗口：
 *
 * 1) HUD 常驻窗口：承载灵动岛 / 通知 / ArrayList 等纯显示 HUD，退出软件后仍在桌面或其他
 *    App 上可见。参照 OpenClickGUI 原版 Sapphire 的 touchPassthroughAlpha 做法：
 *    FLAG_NOT_TOUCHABLE + 窗口级 alpha 不超过系统允许的最大遮挡不透明度，
 *    让 Android 12+ 的「不受信任触摸拦截」放行穿透，同时不吞任何点击。
 *    只用一个 HUD 窗口，避免多个窗口的遮挡不透明度合成后超过上限。
 * 2) 面板窗口：只在 GUI 打开时 addView（可交互、软键盘可用），关闭动画结束即 removeView。
 *
 * 全程不使用 @hide API、反射、动态代理或 dispatchTouchEvent 吞事件。
 * 权限结论不缓存，授权/撤销后由 PreviewEntry 的生命周期回调重新检查。
 */
public final class OverlayWindow {

    /** 与 ClickGuiView.closeGui / SolsticeGuiView.closeGui 的动画时长一致。 */
    private static final int CLOSE_ANIM_MS = 250;
    /** 留出一点安全余量，避免不同 ROM 的合成口径差异。 */
    private static final float TOUCH_PASSTHROUGH_SAFETY_RATIO = 0.95f;

    private static WindowManager wm;
    private static WindowManager.LayoutParams lp;
    private static FrameLayout container;          // 面板窗口（按需挂载）
    private static WindowManager.LayoutParams hudLp;
    private static FrameLayout hudContainer;       // HUD 窗口（常驻）
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Runnable DETACH = () -> detachPanel();

    private OverlayWindow() {}

    /** 有权限且两个窗口准备完成返回 true；已装过时幂等返回 true。可重复调用。 */
    public static synchronized boolean install(Context ctx) {
        try {
            if (ctx == null) return false;
            // 每次实时查，绝不把"没权限"缓存成永久结论
            if (!Settings.canDrawOverlays(ctx)) return false;
            Context app = OverlayBall.appContext();
            if (app == null) app = ctx.getApplicationContext();
            if (wm == null) {
                WindowManager shared = OverlayBall.windowManager();
                wm = shared != null ? shared
                        : (WindowManager) app.getSystemService(Context.WINDOW_SERVICE);
            }
            if (container == null) {
                lp = new WindowManager.LayoutParams(
                        WindowManager.LayoutParams.MATCH_PARENT,
                        WindowManager.LayoutParams.MATCH_PARENT,
                        OverlayBall.overlayType(),
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                                | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                        PixelFormat.TRANSLUCENT);
                lp.gravity = Gravity.TOP | Gravity.START;
                lp.flags |= WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS;
                lp.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    lp.layoutInDisplayCutoutMode =
                            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
                }
                container = new FrameLayout(app);
            }
            attachHud(app);
            return hudAttached();
        } catch (Throwable t) {
            return false;
        }
    }

    /** HUD 窗口常驻：FLAG_NOT_TOUCHABLE 让触摸交给下层，窗口级 alpha 保证系统放行穿透。 */
    private static void attachHud(Context app) {
        if (hudAttached()) return;
        if (hudContainer == null) {
            hudLp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    OverlayBall.overlayType(),
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT);
            hudLp.gravity = Gravity.TOP | Gravity.START;
            // 不设 FLAG_DIM_BEHIND：暗化层会额外遮挡并导致穿透被系统丢弃。
            hudLp.alpha = touchPassthroughAlpha(app);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                hudLp.layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            }
            hudContainer = new FrameLayout(app);
        }
        try {
            wm.addView(hudContainer, hudLp);
            // 全屏 HUD 窗口后加会压在系统悬浮球上面，重新 addView 一次把 E 球提到最上层
            //（与原版 LiquidPE 的 bringButtonToFront 一致），否则 E 球会被盖住看不见。
            OverlayBall.bringToFront();
        } catch (Throwable ignored) {
            // 权限状态尚未同步时保留对象，下次重检直接重挂
        }
    }

    /** Android 12+ 用系统上限约束窗口级不透明度；View.setAlpha / 透明背景都不替代这个。 */
    private static float touchPassthroughAlpha(Context ctx) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return 1f;
        try {
            InputManager im = (InputManager) ctx.getSystemService(Context.INPUT_SERVICE);
            float max = im == null ? 0.8f : im.getMaximumObscuringOpacityForTouch();
            return Math.max(0f, Math.min(1f, max * TOUCH_PASSTHROUGH_SAFETY_RATIO));
        } catch (Throwable t) {
            return 0.76f;
        }
    }

    public static synchronized boolean hudAttached() {
        return hudContainer != null && hudContainer.isAttachedToWindow();
    }

    /** 供 PreviewEntry 装配 HUD（灵动岛 / 通知 / ArrayList）。 */
    public static synchronized FrameLayout hudContainer() { return hudContainer; }

    /** 权限被撤销时释放 HUD 窗口，HUD 由 PreviewEntry 搬回 Activity 内。 */
    public static synchronized void releaseHud() {
        try {
            if (wm != null && hudContainer != null && hudContainer.isAttachedToWindow())
                wm.removeView(hudContainer);
        } catch (Throwable ignored) {}
    }

    /** 面板窗口当前是否挂载（即 GUI 是否处于打开态）。 */
    public static synchronized boolean isInstalled() {
        return container != null && container.isAttachedToWindow();
    }

    /** 供 PreviewEntry 装配面板 UI（ClickGUI / Solstice / 输入框），窗口只在 GUI 打开时挂载。 */
    public static synchronized FrameLayout container() { return container; }

    /** 容器内 GUI 是否处于打开态（isVisible 为准，不用 GONE 判断，避免漏掉关闭动画窗口期）。 */
    private static boolean guiVisible() {
        if (container == null) return false;
        for (int i = 0; i < container.getChildCount(); i++) {
            View v = container.getChildAt(i);
            if (v instanceof ClickGuiView && ((ClickGuiView) v).isVisible) return true;
            if (v instanceof SolsticeGuiView && ((SolsticeGuiView) v).isVisible) return true;
        }
        return false;
    }

    /** 关闭动画结束后真正摘除面板窗口；若中途又被打开则跳过。 */
    private static synchronized void detachPanel() {
        if (container == null || lp == null || wm == null) return;
        if (guiVisible()) { syncState(); return; }
        if (isInstalled()) {
            try { wm.removeView(container); } catch (Throwable ignored) {}
        }
        lp.flags |= WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL;
    }

    /** 打开 → 挂载可交互面板窗口；关闭 → 动画结束后移除窗口，下层触摸恢复。 */
    public static synchronized void syncState() {
        if (container == null || lp == null || wm == null) return;
        boolean open = guiVisible();
        MAIN.removeCallbacks(DETACH);
        if (open) {
            int flags = lp.flags & ~(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL);
            if (!isInstalled()) {
                try {
                    lp.flags = flags;
                    wm.addView(container, lp);
                    OverlayBall.bringToFront();
                } catch (Throwable ignored) {}
            } else if (lp.flags != flags) {
                lp.flags = flags;
                try { wm.updateViewLayout(container, lp); } catch (Throwable ignored) {}
            }
            container.invalidate();
        } else if (isInstalled()) {
            MAIN.postDelayed(DETACH, CLOSE_ANIM_MS + 20);
        } else {
            lp.flags |= WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL;
        }
    }

    /** 点球直接打开面板：不拉起任何 Activity，不跳转。 */
    public static synchronized boolean showPanel(Context ctx) {
        if (!install(ctx)) return false;
        ClickGuiView g = ClickGuiView.instance;
        if (g == null || container == null || g.getParent() != container) return false;
        try {
            if (!isInstalled()) {
                lp.flags &= ~(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL);
                wm.addView(container, lp);
                OverlayBall.bringToFront();
            }
            if (!g.isVisible) g.openGui(0, 0);
            syncState();
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 兼容旧联动钩子：触摸放行改由 FLAG_NOT_TOUCHABLE + 窗口级 alpha 实现。 */
    public static void updateTouchableRegion(RectF r) { /* no-op by design */ }
}
