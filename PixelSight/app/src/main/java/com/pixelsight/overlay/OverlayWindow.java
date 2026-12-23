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
 * 与 OverlayBall 同一套 TYPE_APPLICATION_OVERLAY / WindowManager 机制的窗口组：
 *
 * 1) HUD 常驻窗口：承载灵动岛 / 通知 / ArrayList 等纯显示 HUD，退出软件后仍在桌面或其他
 *    App 上可见。FLAG_NOT_TOUCHABLE + 窗口级 alpha 不超过系统允许的最大遮挡不透明度，
 *    让 Android 12+ 放行穿透；它不参与触摸，屏幕其余区域的点击自然落到下层。
 * 2) 面板窗口 windowRoot：只在 GUI 打开时 addView，关闭动画结束即 removeView。
 *    - 大窗模式：MATCH_PARENT 全屏、可交互（用户主动点球打开，本就该接管触摸）。
 *    - 小窗模式：窗口直接缩到小窗矩形大小并定位到该矩形，是**正常的局部悬浮窗**，
 *      不是全屏透明穿透窗，也不需要额外的输入转发窗口。窗口边界就是小窗边界，
 *      窗口外没有可交互悬浮窗，点击正常落到桌面 / 游戏 / 其他 App。
 *    窗口根里放一个全屏尺寸的 host 画布并平移 -rect.left/-rect.top，使 ClickGuiView
 *    仍按原来的全屏坐标系绘制（小窗矩形、拖动条、缩放握把全部不用改），系统自动完成
 *    触摸坐标到 child 坐标系的换算，不存在手动 offsetLocation 转发造成的滑动漂移。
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
    private static FrameLayout windowRoot;         // 实际挂到 WindowManager 的窗口根
    private static FrameLayout host;               // 全屏尺寸画布，PreviewEntry 把 UI 装这里
    private static int screenW = 0, screenH = 0;
    private static WindowManager.LayoutParams hudLp;
    private static FrameLayout hudContainer;       // HUD 窗口（常驻）
    private static final RectF miniRect = new RectF();
    private static boolean panelAdded = false;
    private static boolean hudAdded = false;
    private static boolean boundsUpdatePending = false;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Runnable DETACH = () -> detachPanel();
    private static final Runnable APPLY_BOUNDS = () -> {
        boundsUpdatePending = false;
        applyWindowBoundsNow();
    };

    /** 由 PreviewEntry 注册：点球时确保面板 UI 已落在 host 里（权限后补装也能自愈）。 */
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
            android.util.DisplayMetrics dm = app.getResources().getDisplayMetrics();
            screenW = Math.max(1, dm.widthPixels);
            screenH = Math.max(1, dm.heightPixels);
            if (windowRoot == null) {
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
                windowRoot = new FrameLayout(app);
                host = new FrameLayout(app);
                // 固定全屏尺寸：小窗窗口只裁剪显示其中一块，坐标系不变
                windowRoot.addView(host, new FrameLayout.LayoutParams(screenW, screenH));
            }
            // 小窗矩形回调：绘制帧内推送，只注册一次
            ClickGuiView.onMiniRectChanged = r -> updateMiniRect(r);
            attachHud(app);
            // 返回"机制就绪"，不用 addView 后的异步 attach 状态当判据
            return windowRoot != null && host != null && wm != null;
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
            // 全屏 HUD 窗口后加会压在系统悬浮球上面，重新 addView 一次把 E 球提到最上层
            //（与原版 LiquidPE 的 bringButtonToFront 一致）。放到下一帧，避免打断本次触摸序列。
            MAIN.post(OverlayBall::bringToFront);
        } catch (Throwable ignored) {
            // 权限状态尚未同步时保留对象，下次重检直接重挂
            hudAdded = false;
        }
    }

    /** Android 12+ 系统允许的最大遮挡不透明度（纯显示窗口口径）。 */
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
    public static synchronized boolean isInstalled() { return panelAdded && windowRoot != null; }

    /** 供 PreviewEntry 装配面板 UI（ClickGUI / Solstice / 输入框）；返回全屏尺寸画布。 */
    public static synchronized FrameLayout container() { return host; }

    /** host 内 GUI 是否处于打开态（isVisible 为准，不用 GONE 判断，避免漏掉关闭动画窗口期）。 */
    private static boolean guiVisible() {
        if (host == null) return false;
        for (int i = 0; i < host.getChildCount(); i++) {
            View v = host.getChildAt(i);
            if (v instanceof ClickGuiView && ((ClickGuiView) v).isVisible) return true;
            if (v instanceof SolsticeGuiView && ((SolsticeGuiView) v).isVisible) return true;
        }
        return false;
    }

    /**
     * 小窗矩形由 ClickGuiView 绘制帧推送。小窗就按这个矩形把面板窗口改成正常局部窗口：
     * 窗口位置 = rect.left/top，窗口大小 = rect 宽高，host 反向平移，使画布坐标系不变。
     * 拖动时 rect 与窗口同步移动，两者抵消，内容跟手且不漂移。
     */
    private static synchronized void updateMiniRect(RectF r) {
        if (r == null || r.isEmpty()) miniRect.setEmpty();
        else miniRect.set(r);
        applyWindowBounds();
    }

    /**
     * 按当前小窗矩形设置面板窗口的位置/尺寸与 host 平移；非小窗恢复全屏。
     * 窗口参数不在触摸分发或绘制帧里同步改（那会造成坐标漂移），合并到下一帧执行。
     */
    private static synchronized void applyWindowBounds() {
        if (windowRoot == null || host == null || lp == null || wm == null) return;
        boolean mini = ClickGuiView.isMiniMode() && !miniRect.isEmpty();
        if (mini) {
            lp.x = Math.round(miniRect.left);
            lp.y = Math.round(miniRect.top);
            lp.width = Math.max(1, Math.round(miniRect.width()));
            lp.height = Math.max(1, Math.round(miniRect.height()));
            // host 平移是 View 属性，立即生效；窗口位置跟着 lp 在下一帧生效，二者同步
            host.setTranslationX(-miniRect.left);
            host.setTranslationY(-miniRect.top);
        } else {
            lp.x = 0;
            lp.y = 0;
            lp.width = WindowManager.LayoutParams.MATCH_PARENT;
            lp.height = WindowManager.LayoutParams.MATCH_PARENT;
            host.setTranslationX(0f);
            host.setTranslationY(0f);
        }
        if (!panelAdded || boundsUpdatePending) return;
        boundsUpdatePending = true;
        MAIN.post(APPLY_BOUNDS);
    }

    private static synchronized void applyWindowBoundsNow() {
        if (panelAdded && wm != null && windowRoot != null && lp != null) {
            try { wm.updateViewLayout(windowRoot, lp); } catch (Throwable ignored) {}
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
        if (windowRoot == null || lp == null || wm == null) return;
        if (guiVisible()) { syncState(); return; }
        MAIN.removeCallbacks(APPLY_BOUNDS);
        boundsUpdatePending = false;
        if (panelAdded) {
            try { wm.removeViewImmediate(windowRoot); } catch (Throwable ignored) {}
        }
        panelAdded = false;
        miniRect.setEmpty();
        // 复位，下次打开从大窗开始
        lp.x = 0; lp.y = 0;
        lp.width = WindowManager.LayoutParams.MATCH_PARENT;
        lp.height = WindowManager.LayoutParams.MATCH_PARENT;
        lp.alpha = 1f;
        lp.flags |= WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL;
        lp.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        if (host != null) { host.setTranslationX(0f); host.setTranslationY(0f); }
        // 悬浮窗真正关闭，恢复 E 球
        syncBallVisibility();
    }

    /** 打开 → 挂载可交互面板窗口；关闭 → 动画结束后移除窗口，下层触摸恢复。 */
    public static synchronized void syncState() {
        if (windowRoot == null || lp == null || wm == null) return;
        boolean open = guiVisible();
        MAIN.removeCallbacks(DETACH);
        MAIN.removeCallbacks(APPLY_BOUNDS);
        boundsUpdatePending = false;
        if (open) {
            // 面板窗口始终是可交互的正常窗口：不带 NOT_TOUCHABLE，也不做 alpha 穿透
            int flags = lp.flags & ~(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                    | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);
            if (!panelAdded) {
                try {
                    lp.flags = flags;
                    lp.alpha = 1f;
                    wm.addView(windowRoot, lp);
                    panelAdded = true;
                    MAIN.post(OverlayBall::bringToFront);
                } catch (Throwable ignored) {}
            } else if (lp.flags != flags) {
                lp.flags = flags;
                try { wm.updateViewLayout(windowRoot, lp); } catch (Throwable ignored) {}
            }
            windowRoot.invalidate();
        } else if (panelAdded) {
            MAIN.postDelayed(DETACH, CLOSE_ANIM_MS + 20);
        } else {
            lp.flags |= WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL;
        }
        // 打开态隐藏球，关闭动画窗口期保持隐藏，摘除后由 detachPanel 恢复
        syncBallVisibility();
        applyWindowBounds();
    }

    /** 点球直接打开面板：不拉起任何 Activity，不跳转。 */
    public static synchronized boolean showPanel(Context ctx) {
        if (!install(ctx)) return false;
        // 权限后补装 / 首次装配落到 Activity 的情况，点击时先把面板 UI 搬到 host
        if (preparePanelUi != null) {
            try { preparePanelUi.run(); } catch (Throwable ignored) {}
        }
        ClickGuiView g = ClickGuiView.instance;
        if (g == null || host == null) return false;
        if (g.getParent() != host) {
            // 兜底：即使 PreviewEntry 未注册回调，也把面板 View 迁进画布
            try {
                if (g.getParent() instanceof android.view.ViewGroup)
                    ((android.view.ViewGroup) g.getParent()).removeView(g);
                host.addView(g, new FrameLayout.LayoutParams(-1, -1));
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
                wm.addView(windowRoot, lp);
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

    /** 兼容旧联动钩子：小窗窗口边界由 applyWindowBounds 处理。 */
    public static void updateTouchableRegion(RectF r) { /* no-op by design */ }
}
