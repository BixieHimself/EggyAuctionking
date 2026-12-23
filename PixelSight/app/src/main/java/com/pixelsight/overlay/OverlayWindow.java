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
 * 两类窗口，职责不混：
 *
 * 1) 面板窗口 panelRoot：唯一可交互窗口，alpha=1、不带 NOT_TOUCHABLE。
 *    窗口的 x/y/width/height **严格等于 ClickGuiView 当前绘制的矩形**：
 *      - 大窗：MATCH_PARENT 全屏；
 *      - 小窗：等于小窗矩形（动画期间逐帧跟随插值矩形）。
 *    窗口边界外没有任何可交互悬浮窗，系统直接把那里的点击交给下层应用。
 *    窗口根里放一个"当前屏幕尺寸"的画布 canvasHost 并反向平移，让 ClickGuiView
 *    仍按原来的全屏坐标系绘制（小窗矩形、拖动条、缩放握把不用改），系统负责
 *    把窗口内触摸坐标换算到子 View 坐标系，不做任何手动事件转发。
 *    每次矩形变化，窗口参数与画布平移在同一个主线程帧里一起生效，避免错位漂移。
 *
 * 2) HUD 窗口 hudContainer：纯装饰、不参与交互。FLAG_NOT_TOUCHABLE +
 *    窗口级 alpha 不超过系统允许的最大遮挡不透明度，让 Android 12+ 放行穿透。
 *    它永远不是交互窗口，也不承担点击放行逻辑。
 *
 * 窗口挂载状态一律用显式布尔标志，跟原版 LiquidPE / Sapphire 一致；不用
 * isAttachedToWindow()（addView 后异步回调，立刻查常为 false）。
 * 全程不使用 @hide API、反射、动态代理或 dispatchTouchEvent 吞事件。
 */
public final class OverlayWindow {

    /** 与 ClickGuiView.closeGui / SolsticeGuiView.closeGui 的动画时长一致。 */
    private static final int CLOSE_ANIM_MS = 250;
    /** 留出一点安全余量，避免不同 ROM 的合成口径差异。 */
    private static final float TOUCH_PASSTHROUGH_SAFETY_RATIO = 0.95f;

    private static WindowManager wm;
    private static WindowManager.LayoutParams lp;
    private static FrameLayout panelRoot;         // 实际挂到 WindowManager 的窗口根（可交互）
    private static FrameLayout canvasHost;        // 当前屏幕尺寸画布，PreviewEntry 把 UI 装这里
    private static int screenW = 0, screenH = 0;
    private static WindowManager.LayoutParams hudLp;
    private static FrameLayout hudContainer;      // HUD 装饰窗口（常驻、不可交互）
    private static final RectF drawRect = new RectF();
    private static boolean panelAdded = false;
    private static boolean hudAdded = false;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Runnable DETACH = () -> detachPanel();
    /** 窗口参数与画布平移必须同帧生效；覆盖式 post，取最后一次状态。 */
    private static final Runnable APPLY_BOUNDS = OverlayWindow::applyBoundsNow;

    /** 由 PreviewEntry 注册：点球时确保面板 UI 已落在 canvasHost 里（权限后补装也能自愈）。 */
    public static Runnable preparePanelUi;

    private OverlayWindow() {}

    /** 有权限且窗口组准备完成返回 true；已装过时幂等返回 true。可重复调用。 */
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
            refreshScreenSize(app);
            if (panelRoot == null) {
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
                panelRoot = new FrameLayout(app);
                canvasHost = new FrameLayout(app);
                panelRoot.addView(canvasHost,
                        new FrameLayout.LayoutParams(screenW, screenH));
            } else {
                syncCanvasSize();
            }
            // 面板矩形回调：绘制帧内推送，只注册一次
            ClickGuiView.onMiniRectChanged = r -> updateDrawRect(r);
            attachHud(app);
            return panelRoot != null && canvasHost != null && wm != null;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 旋转/尺寸变化后刷新画布尺寸，保证大窗恢复时按当前屏幕比例自适应（不再残留 16:9）。 */
    private static void refreshScreenSize(Context app) {
        try {
            android.util.DisplayMetrics dm = app.getResources().getDisplayMetrics();
            screenW = Math.max(1, dm.widthPixels);
            screenH = Math.max(1, dm.heightPixels);
        } catch (Throwable ignored) {
            if (screenW <= 0) screenW = 1;
            if (screenH <= 0) screenH = 1;
        }
    }

    /** canvasHost 固定为当前屏幕尺寸：窗口裁剪只影响可见区域，不改变绘制坐标系。 */
    private static void syncCanvasSize() {
        if (canvasHost == null) return;
        FrameLayout.LayoutParams p = (FrameLayout.LayoutParams) canvasHost.getLayoutParams();
        if (p == null) {
            p = new FrameLayout.LayoutParams(screenW, screenH);
            canvasHost.setLayoutParams(p);
        } else if (p.width != screenW || p.height != screenH) {
            p.width = screenW;
            p.height = screenH;
            canvasHost.setLayoutParams(p);   // 触发一次重新测量
        }
    }

    /** HUD 装饰窗口：FLAG_NOT_TOUCHABLE 让触摸交给下层，窗口级 alpha 保证系统放行穿透。 */
    private static void attachHud(Context app) {
        if (hudAdded) return;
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
            hudLp.alpha = maxObscuringAlpha(app);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                hudLp.layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            }
            hudContainer = new FrameLayout(app);
        }
        try {
            wm.addView(hudContainer, hudLp);
            hudAdded = true;
            // 全屏 HUD 窗口后加会压在系统悬浮球上面，重新 addView 一次把 E 球提到最上层。
            MAIN.post(OverlayBall::bringToFront);
        } catch (Throwable ignored) {
            hudAdded = false;   // 权限状态尚未同步时保留对象，下次重检直接重挂
        }
    }

    /** Android 12+ 系统允许的最大遮挡不透明度（仅用于纯装饰 HUD 窗口）。 */
    private static float maxObscuringAlpha(Context ctx) {
        if (ctx == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return 1f;
        try {
            InputManager im = (InputManager) ctx.getSystemService(Context.INPUT_SERVICE);
            float max = im == null ? 0.8f : im.getMaximumObscuringOpacityForTouch();
            return Math.max(0f, Math.min(1f, max * TOUCH_PASSTHROUGH_SAFETY_RATIO));
        } catch (Throwable t) {
            return 0.76f;
        }
    }

    public static synchronized boolean hudAttached() { return hudAdded && hudContainer != null; }

    /** 供 PreviewEntry 装配 HUD（灵动岛 / 通知 / ArrayList）。 */
    public static synchronized FrameLayout hudContainer() { return hudContainer; }

    /** 权限被撤销时释放 HUD 窗口，HUD 由 PreviewEntry 搬回 Activity 内。 */
    public static synchronized void releaseHud() {
        try {
            if (wm != null && hudContainer != null && hudAdded)
                wm.removeViewImmediate(hudContainer);
        } catch (Throwable ignored) {}
        hudAdded = false;
    }

    /** 面板窗口当前是否挂载（即 GUI 是否处于打开态）。 */
    public static synchronized boolean isInstalled() { return panelAdded && panelRoot != null; }

    /** 供 PreviewEntry 装配面板 UI；返回当前屏幕尺寸画布。 */
    public static synchronized FrameLayout container() { return canvasHost; }

    /** 画布内 GUI 是否处于打开态（isVisible 为准，不用 GONE 判断，避免漏掉关闭动画窗口期）。 */
    private static boolean guiVisible() {
        if (canvasHost == null) return false;
        for (int i = 0; i < canvasHost.getChildCount(); i++) {
            View v = canvasHost.getChildAt(i);
            if (v instanceof ClickGuiView && ((ClickGuiView) v).isVisible) return true;
            if (v instanceof SolsticeGuiView && ((SolsticeGuiView) v).isVisible) return true;
        }
        return false;
    }

    /**
     * ClickGuiView 绘制帧推送当前面板矩形。小窗时窗口就按这个矩形建成正常局部悬浮窗；
     * null 表示回到大窗，窗口恢复 MATCH_PARENT。旋转后画布尺寸在这里同步刷新。
     */
    private static synchronized void updateDrawRect(RectF r) {
        // 画布尺寸绝不在小窗状态里刷新：ClickGuiView 的所有布局都由 canvasHost 的固定
        // 尺寸推导，一旦这里随 metrics 变化，就形成「窗口尺寸→画布尺寸→绘制矩形→窗口尺寸」
        // 的反馈回路，表现为滑动乱飘、回大窗后比例变成横屏 16:9。
        if (r == null || r.isEmpty()) drawRect.setEmpty();
        else drawRect.set(r);
        scheduleApplyBounds();
    }

    /** 仅在大窗打开时按当前屏幕刷新画布尺寸，保证旋屏自适应；小窗态一律不动。 */
    private static synchronized void refreshCanvasForFullscreen() {
        if (ClickGuiView.isMiniMode()) return;
        Context app = OverlayBall.appContext();
        if (app == null) return;
        refreshScreenSize(app);
        syncCanvasSize();
    }

    /** 覆盖式 post：窗口参数与画布平移在同一帧一起改，避免一前一后造成漂移。 */
    private static void scheduleApplyBounds() {
        MAIN.removeCallbacks(APPLY_BOUNDS);
        MAIN.post(APPLY_BOUNDS);
    }

    /** 把 drawRect 同时写入窗口 lp 与画布平移；只用局部/全屏两种正常窗口形态。 */
    private static synchronized void applyBoundsNow() {
        if (panelRoot == null || canvasHost == null || lp == null || wm == null) return;
        boolean mini = ClickGuiView.isMiniMode() && !drawRect.isEmpty();
        if (mini) {
            lp.x = Math.round(drawRect.left);
            lp.y = Math.round(drawRect.top);
            lp.width = Math.max(1, Math.round(drawRect.width()));
            lp.height = Math.max(1, Math.round(drawRect.height()));
            canvasHost.setTranslationX(-drawRect.left);
            canvasHost.setTranslationY(-drawRect.top);
        } else {
            lp.x = 0;
            lp.y = 0;
            lp.width = WindowManager.LayoutParams.MATCH_PARENT;
            lp.height = WindowManager.LayoutParams.MATCH_PARENT;
            canvasHost.setTranslationX(0f);
            canvasHost.setTranslationY(0f);
        }
        // 面板窗口永远是可交互的正常窗口：不带 NOT_TOUCHABLE，不做 alpha 穿透
        lp.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        lp.alpha = 1f;
        if (panelAdded) {
            try { wm.updateViewLayout(panelRoot, lp); } catch (Throwable ignored) {}
        }
    }

    /**
     * E 球显隐与面板窗口状态绑定：窗口挂载期间（含小窗、关闭动画窗口期）隐藏，
     * 窗口真正摘除后恢复；触发模式非 0 时按原有语义继续藏球。
     */
    public static synchronized void syncBallVisibility() {
        try {
            OverlayBall.setHidden(panelAdded || ClickGuiView.triggerMode != 0);
        } catch (Throwable ignored) {}
    }

    /** 关闭动画结束后真正摘除面板窗口；若中途又被打开则跳过。 */
    private static synchronized void detachPanel() {
        if (panelRoot == null || lp == null || wm == null) return;
        if (guiVisible()) { syncState(); return; }
        MAIN.removeCallbacks(APPLY_BOUNDS);
        if (panelAdded) {
            try { wm.removeViewImmediate(panelRoot); } catch (Throwable ignored) {}
        }
        panelAdded = false;
        drawRect.setEmpty();
        lp.x = 0; lp.y = 0;
        lp.width = WindowManager.LayoutParams.MATCH_PARENT;
        lp.height = WindowManager.LayoutParams.MATCH_PARENT;
        lp.alpha = 1f;
        lp.flags |= WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL;
        lp.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        if (canvasHost != null) {
            canvasHost.setTranslationX(0f);
            canvasHost.setTranslationY(0f);
        }
        syncBallVisibility();
    }

    /** 打开 → 挂载可交互面板窗口；关闭 → 动画结束后移除窗口，下层触摸恢复。 */
    public static synchronized void syncState() {
        if (panelRoot == null || lp == null || wm == null) return;
        boolean open = guiVisible();
        MAIN.removeCallbacks(DETACH);
        if (open) refreshCanvasForFullscreen();
        if (open) {
            int flags = lp.flags & ~(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                    | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);
            if (!panelAdded) {
                try {
                    lp.flags = flags;
                    lp.alpha = 1f;
                    wm.addView(panelRoot, lp);
                    panelAdded = true;
                    MAIN.post(OverlayBall::bringToFront);
                } catch (Throwable ignored) {}
            } else if (lp.flags != flags) {
                lp.flags = flags;
                try { wm.updateViewLayout(panelRoot, lp); } catch (Throwable ignored) {}
            }
            panelRoot.invalidate();
        } else if (panelAdded) {
            MAIN.postDelayed(DETACH, CLOSE_ANIM_MS + 20);
        } else {
            lp.flags |= WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL;
        }
        syncBallVisibility();
        scheduleApplyBounds();
    }

    /** 点球直接打开面板：不拉起任何 Activity，不跳转。 */
    public static synchronized boolean showPanel(Context ctx) {
        if (!install(ctx)) return false;
        if (preparePanelUi != null) {
            try { preparePanelUi.run(); } catch (Throwable ignored) {}
        }
        ClickGuiView g = ClickGuiView.instance;
        if (g == null || canvasHost == null) return false;
        if (g.getParent() != canvasHost) {
            try {
                if (g.getParent() instanceof android.view.ViewGroup)
                    ((android.view.ViewGroup) g.getParent()).removeView(g);
                canvasHost.addView(g, new FrameLayout.LayoutParams(-1, -1));
            } catch (Throwable ignored) {
                return false;
            }
        }
        try {
            if (!panelAdded) {
                lp.flags &= ~(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);
                lp.alpha = 1f;
                wm.addView(panelRoot, lp);
                panelAdded = true;
                MAIN.post(OverlayBall::bringToFront);
            }
            if (!g.isVisible) g.openGui(0, 0);
            syncState();
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 兼容旧联动钩子：触摸放行由窗口边界本身决定。 */
    public static void updateTouchableRegion(RectF r) { /* no-op by design */ }
}
