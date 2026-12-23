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
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;

import com.pixelsight.gui.ClickGuiView;
import com.pixelsight.gui.SolsticeGuiView;

/**
 * 与 OverlayBall 同一套 TYPE_APPLICATION_OVERLAY / WindowManager 机制的窗口组：
 *
 * 1) HUD 常驻窗口：承载灵动岛 / 通知 / ArrayList 等纯显示 HUD，退出软件后仍在桌面或其他
 *    App 上可见。参照 OpenClickGUI 原版 Sapphire / Fabric 的做法：FLAG_NOT_TOUCHABLE +
 *    窗口级 alpha 不超过系统允许的最大遮挡不透明度，让 Android 12+ 放行穿透，不吞点击。
 * 2) 面板显示窗口 container：只在 GUI 打开时 addView，关闭动画结束即 removeView。
 * 3) 小窗输入窗口：AI 小窗模式下 container 转为纯显示（NOT_TOUCHABLE + 合规 alpha），
 *    另挂一个仅覆盖小窗矩形的可交互窗口，把触摸按偏移转发给 ClickGuiView。
 *    这样小窗可以拖动/缩放/点按，小窗以外的屏幕区域点击照常落到下层（桌面 / 游戏 / 其他 App）。
 *    与原版 Fabric 的「全屏 HUD_ONLY_FLAGS 显示窗 + PANEL_INPUT_FLAGS 紧凑输入窗」同构。
 *
 * 窗口挂载状态一律用显式布尔标志记录，跟原版 LiquidPE 的 buttonAttached / clickGuiAttached、
 * Sapphire 的 windowsAttached 一致。不能用 isAttachedToWindow() 在 addView 后立刻判断：
 * attach 回调是异步的，刚加完常返回 false，会把 UI 装错地方、点球开不了面板。
 *
 * 全程不使用 @hide API、反射、动态代理或 dispatchTouchEvent 吞事件。
 */
public final class OverlayWindow {

    /** 与 ClickGuiView.closeGui / SolsticeGuiView.closeGui 的动画时长一致。 */
    private static final int CLOSE_ANIM_MS = 250;
    /** 留出一点安全余量，避免不同 ROM 的合成口径差异。 */
    private static final float TOUCH_PASSTHROUGH_SAFETY_RATIO = 0.95f;

    private static WindowManager wm;
    private static WindowManager.LayoutParams lp;
    private static FrameLayout container;          // 面板显示窗口（按需挂载）
    private static WindowManager.LayoutParams hudLp;
    private static FrameLayout hudContainer;       // HUD 窗口（常驻）
    private static WindowManager.LayoutParams inputLp;
    private static MiniInputView inputView;        // 小窗输入窗口（按需挂载）
    private static final RectF miniRect = new RectF();
    private static boolean panelAdded = false;
    private static boolean hudAdded = false;
    private static boolean inputAdded = false;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Runnable DETACH = () -> detachPanel();

    /** 由 PreviewEntry 注册：点球时确保面板 UI 已落在 container 里（权限后补装也能自愈）。 */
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
            // 小窗矩形回调：绘制帧内推送，只注册一次
            ClickGuiView.onMiniRectChanged = r -> updateMiniRect(r);
            attachHud(app);
            // 返回"机制就绪"，不用 addView 后的异步 attach 状态当判据
            return container != null && wm != null;
        } catch (Throwable t) {
            return false;
        }
    }

    /** HUD 窗口常驻：FLAG_NOT_TOUCHABLE 让触摸交给下层，窗口级 alpha 保证系统放行穿透。 */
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
            // 不设 FLAG_DIM_BEHIND：暗化层会额外遮挡并导致穿透被系统丢弃。
            hudLp.alpha = hostAlpha(app);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                hudLp.layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            }
            hudContainer = new FrameLayout(app);
        }
        try {
            wm.addView(hudContainer, hudLp);
            hudAdded = true;
            // 全屏 HUD 窗口后加会压在系统悬浮球上面，重新 addView 一次把 E 球提到最上层
            //（与原版 LiquidPE 的 bringButtonToFront 一致）。放到下一帧，避免打断本次触摸序列。
            MAIN.post(OverlayBall::bringToFront);
        } catch (Throwable ignored) {
            // 权限状态尚未同步时保留对象，下次重检直接重挂
            hudAdded = false;
        }
    }

    /** Android 12+ 系统允许的最大遮挡不透明度（单窗口口径）。 */
    private static float maxObscuringAlpha(Context ctx) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return 1f;
        try {
            InputManager im = (InputManager) ctx.getSystemService(Context.INPUT_SERVICE);
            float max = im == null ? 0.8f : im.getMaximumObscuringOpacityForTouch();
            return Math.max(0f, Math.min(1f, max * TOUCH_PASSTHROUGH_SAFETY_RATIO));
        } catch (Throwable t) {
            return 0.76f;
        }
    }

    /** 全屏纯显示窗口的 alpha：小窗态两个全屏窗口叠加时各取一半，避免合成超限被系统拦截。 */
    private static float hostAlpha(Context app) {
        float a = maxObscuringAlpha(app);
        return ClickGuiView.isMiniMode() ? a * 0.5f : a;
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
        detachInput();
    }

    /** 面板显示窗口当前是否挂载（即 GUI 是否处于打开态）。 */
    public static synchronized boolean isInstalled() { return panelAdded && container != null; }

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

    /** 小窗矩形由 ClickGuiView 绘制帧推送；随后切换输入层。 */
    private static synchronized void updateMiniRect(RectF r) {
        if (r == null || r.isEmpty()) miniRect.setEmpty();
        else miniRect.set(r);
        applyMiniMode();
    }

    /**
     * 小窗模式：container 变纯显示窗口（NOT_TOUCHABLE + 合规 alpha），另挂紧凑输入窗口；
     * 大窗模式：container 恢复可交互，移除输入窗口。
     */
    private static synchronized void applyMiniMode() {
        if (container == null || lp == null || wm == null || !panelAdded) return;
        Context app = OverlayBall.appContext();
        boolean mini = ClickGuiView.isMiniMode() && !miniRect.isEmpty();
        if (mini) {
            lp.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                    | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL;
            lp.alpha = hostAlpha(app);
            try { wm.updateViewLayout(container, lp); } catch (Throwable ignored) {}
            if (hudLp != null && hudAdded) {
                hudLp.alpha = hostAlpha(app);
                try { wm.updateViewLayout(hudContainer, hudLp); } catch (Throwable ignored) {}
            }
            attachInput(app);
        } else {
            detachInput();
            lp.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            lp.alpha = 1f;
            try { wm.updateViewLayout(container, lp); } catch (Throwable ignored) {}
            if (hudLp != null && hudAdded) {
                hudLp.alpha = maxObscuringAlpha(app);
                try { wm.updateViewLayout(hudContainer, hudLp); } catch (Throwable ignored) {}
            }
        }
    }

    /** 挂载/更新只覆盖小窗矩形的输入窗口；窗口外点击自动落到下层。 */
    private static void attachInput(Context app) {
        if (app == null) return;
        if (inputView == null) {
            inputLp = new WindowManager.LayoutParams(
                    (int) miniRect.width(), (int) miniRect.height(),
                    OverlayBall.overlayType(),
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT);
            inputLp.gravity = Gravity.TOP | Gravity.START;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                inputLp.layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            }
            inputView = new MiniInputView(app);
        }
        inputLp.x = (int) miniRect.left;
        inputLp.y = (int) miniRect.top;
        inputLp.width = Math.max(1, (int) miniRect.width());
        inputLp.height = Math.max(1, (int) miniRect.height());
        try {
            if (!inputAdded) { wm.addView(inputView, inputLp); inputAdded = true; }
            else wm.updateViewLayout(inputView, inputLp);
        } catch (Throwable ignored) {
            inputAdded = false;
        }
    }

    private static synchronized void detachInput() {
        try {
            if (wm != null && inputView != null && inputAdded) wm.removeViewImmediate(inputView);
        } catch (Throwable ignored) {}
        inputAdded = false;
    }

    /** 把输入窗口的局部坐标换算成全屏 container 坐标后转交给 ClickGuiView。 */
    private static final class MiniInputView extends View {
        MiniInputView(Context c) { super(c); }

        @Override public boolean onTouchEvent(MotionEvent e) {
            ClickGuiView g = ClickGuiView.instance;
            if (g == null || !g.isVisible) return false;
            float ox, oy;
            synchronized (OverlayWindow.class) { ox = miniRect.left; oy = miniRect.top; }
            MotionEvent copy = MotionEvent.obtain(e);
            try {
                copy.offsetLocation(ox, oy);
                g.dispatchTouchEvent(copy);
            } catch (Throwable ignored) {
            } finally {
                copy.recycle();
            }
            return true;
        }
    }

    /**
     * E 球显隐与面板窗口（悬浮窗）状态绑定：
     *   - 面板窗口挂载期间（含小窗模式、关闭动画窗口期）→ 球隐藏；
     *   - 面板窗口真正摘除后 → 球恢复。
     * 只认 panelAdded 这个显式标志，不受 isMini / ballVisibleState 在小窗关闭后残留的影响；
     * 触发模式非 0（音量键 / 灵动岛长按）时按原有语义继续藏球。
     */
    public static synchronized void syncBallVisibility() {
        try {
            boolean hide = panelAdded || ClickGuiView.triggerMode != 0;
            OverlayBall.setHidden(hide);
        } catch (Throwable ignored) {}
    }

    /** 关闭动画结束后真正摘除面板窗口；若中途又被打开则跳过。 */
    private static synchronized void detachPanel() {
        if (container == null || lp == null || wm == null) return;
        if (guiVisible()) { syncState(); return; }
        detachInput();
        miniRect.setEmpty();
        if (panelAdded) {
            try { wm.removeViewImmediate(container); } catch (Throwable ignored) {}
        }
        panelAdded = false;
        lp.flags |= WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL;
        lp.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        lp.alpha = 1f;
        if (hudLp != null && hudAdded) {
            hudLp.alpha = maxObscuringAlpha(OverlayBall.appContext());
            try { wm.updateViewLayout(hudContainer, hudLp); } catch (Throwable ignored) {}
        }
        // 悬浮窗真正关闭，恢复 E 球
        syncBallVisibility();
    }

    /** 打开 → 挂载可交互面板窗口；关闭 → 动画结束后移除窗口，下层触摸恢复。 */
    public static synchronized void syncState() {
        if (container == null || lp == null || wm == null) return;
        boolean open = guiVisible();
        MAIN.removeCallbacks(DETACH);
        if (open) {
            int flags = lp.flags & ~(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL);
            flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            if (!panelAdded) {
                try {
                    lp.flags = flags;
                    lp.alpha = 1f;
                    wm.addView(container, lp);
                    panelAdded = true;
                    MAIN.post(OverlayBall::bringToFront);
                } catch (Throwable ignored) {}
            } else if (lp.flags != flags) {
                lp.flags = flags;
                try { wm.updateViewLayout(container, lp); } catch (Throwable ignored) {}
            }
            container.invalidate();
        } else if (panelAdded) {
            MAIN.postDelayed(DETACH, CLOSE_ANIM_MS + 20);
        } else {
            lp.flags |= WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL;
        }
        // 打开态隐藏球，关闭动画窗口期保持隐藏，摘除后由 detachPanel 恢复
        syncBallVisibility();
        applyMiniMode();
    }

    /** 点球直接打开面板：不拉起任何 Activity，不跳转。 */
    public static synchronized boolean showPanel(Context ctx) {
        if (!install(ctx)) return false;
        // 权限后补装 / 首次装配落到 Activity 的情况，点击时先把面板 UI 搬到 container
        if (preparePanelUi != null) {
            try { preparePanelUi.run(); } catch (Throwable ignored) {}
        }
        ClickGuiView g = ClickGuiView.instance;
        if (g == null || container == null) return false;
        if (g.getParent() != container) {
            // 兜底：即使 PreviewEntry 未注册回调，也把面板 View 迁进容器
            try {
                if (g.getParent() instanceof android.view.ViewGroup)
                    ((android.view.ViewGroup) g.getParent()).removeView(g);
                container.addView(g, new FrameLayout.LayoutParams(-1, -1));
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
                wm.addView(container, lp);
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

    /** 兼容旧联动钩子：触摸放行改由 FLAG_NOT_TOUCHABLE + 窗口级 alpha 实现。 */
    public static void updateTouchableRegion(RectF r) { /* no-op by design */ }
}
