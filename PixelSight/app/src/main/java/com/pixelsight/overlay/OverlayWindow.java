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
 *      - 小窗：等于小窗矩形，并保留 NOT_TOUCH_MODAL，窗口外的点击交给下层应用。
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
    /** 小窗位置由拖动增量独立累积（Operit state.x/y 口径），不再由绘制矩形反推。 */
    private static float dragOffsetX = 0f, dragOffsetY = 0f;
    /** 小窗需要输入法时临时清 NOT_FOCUSABLE，照 Operit setFocusable(true/false) 双向切换。 */
    private static boolean imeFocus = false;
    private static Runnable imeRunnable;
    /** 截图/识图取帧期间把自家窗口临时透明，避免暗色面板被截进画面（AI 看到黑屏的根因）。 */
    private static boolean captureTransparent = false;
    /** dispatchGesture 注入期间自家 overlay 窗口让出触摸（照 Operit operationOverlay.hideImmediately 口径）。 */
    private static boolean gesturePassthrough = false;
    private static float savedPanelAlpha = 1f, savedHudAlpha = -1f;
    private static android.hardware.display.DisplayManager.DisplayListener displayListener;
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
                // 大窗是 MATCH_PARENT，系统旋转/返回桌面竖屏时会重新布局这个窗口，
                // 但 canvasHost 是固定像素画布，不会自己跟着变——必须在这里把新窗口尺寸
                // 同步给画布，否则内容仍按打开时的横屏坐标系绘制（竖屏里看到强制横屏）。
                panelRoot.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, orr, ob) ->
                        onPanelRootLayoutChanged(r - l, b - t));
                // 小窗输入态点了窗口外面：收起键盘并恢复不可聚焦（Operit WATCH_OUTSIDE_TOUCH 语义）
                panelRoot.setOnTouchListener((v, e) -> {
                    if (e.getAction() == android.view.MotionEvent.ACTION_OUTSIDE && imeFocus)
                        setFocusable(false);
                    return false;
                });
            } else if (!ClickGuiView.isMiniMode()) {
                // 小窗态画布尺寸恒定，install 每次权限重检也会走到这里，不能刷新，
                // 否则重新形成「窗口尺寸→画布尺寸→绘制矩形→窗口尺寸」的反馈回路
                if (panelAdded && panelRoot != null && panelRoot.getWidth() > 0) {
                    screenW = panelRoot.getWidth();
                    screenH = panelRoot.getHeight();
                }
                syncCanvasSize();
            }
            // 面板矩形回调：绘制帧内推送，只注册一次
            ClickGuiView.onMiniRectChanged = r -> updateDrawRect(r);
            // 小窗拖动增量直接喂窗口参数，不再改绘制矩形：窗口移动与画布反向平移
            // 叠加会形成两个坐标系互相补偿，时序差就是"一滑就乱飘"
            ClickGuiView.onMiniDrag = (dx, dy) -> movePanel(dx, dy);
            registerDisplayListener(app);
            // 缩放走同一条同步窗口参数路径，不再由绘制帧异步推矩形
            ClickGuiView.onMiniResize = OverlayWindow::resizePanel;
            attachHud(app);
            return panelRoot != null && canvasHost != null && wm != null;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 注册显示变化监听：部分 ROM 旋转时不给 MATCH_PARENT overlay 窗口重新布局，作为兜底。 */
    private static void registerDisplayListener(Context app) {
        if (displayListener != null || app == null) return;
        displayListener = new android.hardware.display.DisplayManager.DisplayListener() {
            @Override public void onDisplayAdded(int id) {}
            @Override public void onDisplayRemoved(int id) {}
            // 必须显式限定外部类：匿名类自身已有同名 onDisplayChanged(int)，
            // 简单名调用会只在该类里找 0 参版本而编译失败
            @Override public void onDisplayChanged(int id) { OverlayWindow.onDisplaySizeChanged(); }
        };
        try {
            android.hardware.display.DisplayManager dm =
                    (android.hardware.display.DisplayManager)
                            app.getSystemService(Context.DISPLAY_SERVICE);
            if (dm != null) dm.registerDisplayListener(displayListener, MAIN);
        } catch (Throwable ignored) {}
    }

    /** 窗口真实尺寸变化（旋转/切桌面/分屏）：把新尺寸同步给固定像素画布。 */
    private static synchronized void onPanelRootLayoutChanged(int w, int h) {
        if (w <= 0 || h <= 0 || !panelAdded || ClickGuiView.isMiniMode()) return;
        // 小窗态画布恒定，不能刷新（尺寸反馈回路）；大窗 MATCH_PARENT 下窗口尺寸即屏幕尺寸
        if (screenW != w || screenH != h) { screenW = w; screenH = h; }
        syncCanvasSize();   // 内部判重，尺寸一致时不会重复 requestLayout
    }

    /** DisplayManager 兜底路径：按真实窗口度量刷新后再同步画布。 */
    private static synchronized void onDisplaySizeChanged() {
        if (!panelAdded || ClickGuiView.isMiniMode()) return;
        Context app = OverlayBall.appContext();
        if (app != null) refreshScreenSize(app);
        syncCanvasSize();
    }

    /** 旋转/尺寸变化后刷新画布尺寸，保证大窗恢复时按当前屏幕比例自适应（不再残留 16:9）。 */
    private static void refreshScreenSize(Context app) {
        // app Context 的 resources.displayMetrics 不随 Activity 配置/旋转更新，且 Activity 被
        // 强制 landscape，曾导致从桌面竖屏回大窗时画布被刷成横屏 16:9。用 WindowManager 的
        // 真实窗口度量（跟随当前旋转），拿不到再退回 app metrics。
        try {
            if (wm != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    android.graphics.Rect b = wm.getMaximumWindowMetrics().getBounds();
                    screenW = Math.max(1, b.width());
                    screenH = Math.max(1, b.height());
                    return;
                }
                android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
                wm.getDefaultDisplay().getRealMetrics(dm);
                screenW = Math.max(1, dm.widthPixels);
                screenH = Math.max(1, dm.heightPixels);
                return;
            }
        } catch (Throwable ignored) {}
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

    /** 权限被撤销时释放所有系统窗口，HUD/面板由 PreviewEntry 搬回 Activity 内。 */
    public static synchronized void releaseHud() {
        try {
            if (wm != null && hudContainer != null && hudAdded)
                wm.removeViewImmediate(hudContainer);
        } catch (Throwable ignored) {}
        hudAdded = false;
        releasePanel();
    }

    /**
     * 权限撤销（或系统自行摘除 overlay 窗口）后复位显式状态。
     * 以前只释放 HUD，panelAdded 残留 true，权限恢复后 syncState 以为窗口还挂着，
     * 不再 addView，面板永远出不来。
     */
    private static synchronized void releasePanel() {
        MAIN.removeCallbacks(DETACH);
        MAIN.removeCallbacks(APPLY_BOUNDS);
        if (panelAdded && wm != null && panelRoot != null) {
            try { wm.removeViewImmediate(panelRoot); } catch (Throwable ignored) {}
        }
        panelAdded = false;
        drawRect.setEmpty();
        resetInteractionState();
        if (lp != null) {
            lp.x = 0; lp.y = 0;
            lp.width = WindowManager.LayoutParams.MATCH_PARENT;
            lp.height = WindowManager.LayoutParams.MATCH_PARENT;
            lp.flags = panelFlags(false);
            lp.alpha = captureAlpha();
        }
        if (canvasHost != null) {
            canvasHost.setTranslationX(0f);
            canvasHost.setTranslationY(0f);
        }
        syncBallVisibility();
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
     * null 表示回到大窗，窗口恢复 MATCH_PARENT。画布尺寸只在大窗打开时按真实窗口度量刷新。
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
        if (panelAdded && panelRoot != null && panelRoot.getWidth() > 0) {
            screenW = panelRoot.getWidth();
            screenH = panelRoot.getHeight();
            syncCanvasSize();
            return;
        }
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

    /**
     * 自家面板是否全屏遮挡画面（大窗打开）。映射采集是 AUTO_MIRROR 整屏镜像，
     * 会把 TYPE_APPLICATION_OVERLAY 一起收进帧里；大窗开着时帧内没有游戏画面，
     * 逐帧模板匹配只会产生误匹配，此时 AiCaptureService 跳过喂帧。
     * 小窗/关闭态返回 false，帧照常驱动框架。
     */
    public static synchronized boolean isPanelOccluding() {
        return panelAdded && !ClickGuiView.isMiniMode();
    }

    /**
     * 手势注入期间让自家 overlay 窗口不吃触摸，手势完成立刻恢复。
     * Operit 用 operationOverlay.hideImmediately() 隐藏指示器；我们的面板是
     * TYPE_APPLICATION_OVERLAY 系统窗口，Activity 窗口的 FLAG_NOT_TOUCHABLE 管不到它，
     * 必须在窗口 lp.flags 上做。只改 flags，不动位置/尺寸/alpha/画布坐标系。
     */
    public static synchronized void setGesturePassthrough(boolean on) {
        if (gesturePassthrough == on) return;
        gesturePassthrough = on;
        if (!panelAdded || lp == null || wm == null || panelRoot == null) return;
        final int flags = panelFlags(ClickGuiView.isMiniMode());
        if (Looper.myLooper() == Looper.getMainLooper()) {
            lp.flags = flags;
            try { wm.updateViewLayout(panelRoot, lp); } catch (Throwable ignored) {}
        } else {
            // 手势发起在 AI 工具线程，窗口参数更新必须回主线程且等生效后再注入
            final boolean[] done = new boolean[]{false};
            MAIN.post(() -> {
                lp.flags = flags;
                try { wm.updateViewLayout(panelRoot, lp); } catch (Throwable ignored) {}
                synchronized (done) { done[0] = true; done.notifyAll(); }
            });
            synchronized (done) {
                long deadline = System.currentTimeMillis() + 300L;
                while (!done[0] && System.currentTimeMillis() < deadline) {
                    try { done.wait(80L); } catch (InterruptedException e) { break; }
                }
            }
        }
    }

    /** 截图期间面板窗口目标 alpha：透明让合成画面不含自家窗口，平时恒为 1。 */
    private static float captureAlpha() { return captureTransparent ? 0f : 1f; }

    /**
     * 截图/识图取帧前调用：仅大窗全屏遮挡态把自家窗口级 alpha 临时置 0。
     * 无障碍 takeScreenshot / MediaProjection 镜像都会把全屏暗色大窗一起合成进去，
     * 模型拿到的是一整张近黑图；仅换窗口参数、不摘窗口、不动画布坐标系，取完恢复。
     *
     * 小窗态一律不动：小窗是用户放在游戏画面空闲区、用来实时看 AI 调用哪些工具的观察窗，
     * AI 看和点都不管那块（空闲区没有模板、没有可点控件，框架逐帧匹配自然不命中）。
     * 若为了看图把它透明掉，用户眼前会闪一下，反而破坏"实时看着做到哪了"的交互。
     * 映射帧里带小窗也没关系，由模型自行忽略那块区域，不需要代码层面裁剪或隐藏。
     * 幂等、可重入；endCapture 与 captureTransparent 配对。
     */
    public static synchronized void beginCapture() {
        if (captureTransparent || !isPanelOccluding()) return;
        captureTransparent = true;
        if (panelAdded && lp != null && wm != null && panelRoot != null) {
            savedPanelAlpha = lp.alpha;
            lp.alpha = 0f;
            try { wm.updateViewLayout(panelRoot, lp); } catch (Throwable ignored) {}
        }
        if (hudAdded && hudLp != null && wm != null && hudContainer != null) {
            savedHudAlpha = hudLp.alpha;
            hudLp.alpha = 0f;
            try { wm.updateViewLayout(hudContainer, hudLp); } catch (Throwable ignored) {}
        }
    }

    /** 截图/识图取帧后调用：恢复窗口原始 alpha。必须成对调用（try/finally）。 */
    public static synchronized void endCapture() {
        if (!captureTransparent) return;
        captureTransparent = false;
        if (panelAdded && lp != null && wm != null && panelRoot != null && savedPanelAlpha >= 0f) {
            lp.alpha = savedPanelAlpha;
            try { wm.updateViewLayout(panelRoot, lp); } catch (Throwable ignored) {}
        }
        if (hudAdded && hudLp != null && wm != null && hudContainer != null && savedHudAlpha >= 0f) {
            hudLp.alpha = savedHudAlpha;
            try { wm.updateViewLayout(hudContainer, hudLp); } catch (Throwable ignored) {}
        }
        savedPanelAlpha = 1f;
        savedHudAlpha = -1f;
    }

    /**
     * 面板窗口 flags：
     * - 小窗必须带 NOT_TOUCH_MODAL（窗口外触摸交给下层）与 NOT_FOCUSABLE；
     *   之前打开面板时把这两个 flag 一起清掉，窗口变成 focusable+modal，
     *   即便窗口只有小窗那么大，窗口外的触摸也会被它吃掉，正是"整屏不能点"的根因。
     * - 大窗全屏、本就该接管触摸，去掉 NOT_FOCUSABLE 让输入法能正常弹起。
     * 两种形态都不带 NOT_TOUCHABLE、alpha=1，不做任何透明穿透。
     */
    private static int panelFlags(boolean mini) {
        int f = WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS;
        // 手势注入期间整窗不可触摸：否则大窗/小窗会吃掉 dispatchGesture 注入的点击
        if (gesturePassthrough) f |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        if (mini) {
            f |= WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL;
            if (imeFocus) f |= WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH;
            else f |= WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
        }
        return f;
    }

    /**
     * 小窗拖动：照 Operit FloatingWindowManager.onMove(dx,dy)，只累加 params.x/y 后一次
     * updateViewLayout；不动窗口宽高、不动画布平移、不改绘制矩形。内容随窗口整体移动，
     * 坐标系唯一，不存在"窗口移动 + 画布反向平移"两套补偿，跟手且不飘。
     */
    /**
     * 当前应用窗口的真实可用区域。getMaximumWindowMetrics / app metrics 给的是整块
     * display（含状态栏/导航栏/裁切区），横屏全屏游戏、分屏、多用户下会比窗口实际
     * 能占的区域大；按它钳制出来的 nw/nh 会让窗口右边/下边被系统裁掉一整条。
     * getCurrentWindowMetrics 反映当前窗口可用 bounds，每次钳制实时取，不吃缓存。
     */
    private static int[] availBounds() {
        try {
            if (wm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                android.graphics.Rect b = wm.getCurrentWindowMetrics().getBounds();
                if (b.width() > 0 && b.height() > 0) return new int[]{b.width(), b.height()};
            }
        } catch (Throwable ignored) {}
        return new int[]{Math.max(1, screenW), Math.max(1, screenH)};
    }

    /**
     * 小窗窗口边界统一钳制：宽高不得超出当前屏幕，位置保证完整可见。
     * 以前只钳 x/y 不钳 width/height：旋转或特定宽高比下 drawRect 用旧画布尺寸算出
     * nw>screenW / nh>screenH，窗口右边一整条与下边一整条被系统裁掉，就是
     * "右上到右下、左下到右下被裁"。宽高收进屏幕后窗口边界永远在屏内。
     */
    private static int[] clampMiniBounds(int nx, int ny, int nw, int nh) {
        int[] a = availBounds();
        int aw = a[0], ah = a[1];
        nw = Math.max(1, Math.min(nw, aw));
        nh = Math.max(1, Math.min(nh, ah));
        nx = Math.max(0, Math.min(nx, Math.max(0, aw - nw)));
        ny = Math.max(0, Math.min(ny, Math.max(0, ah - nh)));
        return new int[]{nx, ny, nw, nh};
    }

    public static synchronized void movePanel(float dx, float dy) {
        if (!panelAdded || lp == null || wm == null || panelRoot == null) return;
        if (!ClickGuiView.isMiniMode() || drawRect.isEmpty()) return;
        dragOffsetX += dx;
        dragOffsetY += dy;
        int w = lp.width > 0 ? lp.width : Math.max(1, Math.round(drawRect.width()));
        int h = lp.height > 0 ? lp.height : Math.max(1, Math.round(drawRect.height()));
        int nx = Math.round(drawRect.left + dragOffsetX);
        int ny = Math.round(drawRect.top + dragOffsetY);
        int[] b = clampMiniBounds(nx, ny, w, h);
        nx = b[0]; ny = b[1]; w = b[2]; h = b[3];
        // 窗口宽度被可用区收窄时，画布平移 (-drawRect.left/top) 仍按 drawRect 走；
        // 两者宽度不一致就会在右边/下边露出被裁的错觉，这里把 drawRect 宽高校正到窗口宽高。
        if (Math.abs(drawRect.width() - w) > 1f || Math.abs(drawRect.height() - h) > 1f) {
            drawRect.set(drawRect.left, drawRect.top, drawRect.left + w, drawRect.top + h);
        }
        // 钳制结果回写 offset，避免下次 applyBoundsNow 把窗口拉回未钳制的位置
        dragOffsetX = nx - drawRect.left;
        dragOffsetY = ny - drawRect.top;
        if (lp.x != nx || lp.y != ny || lp.width != w || lp.height != h) {
            lp.x = nx; lp.y = ny; lp.width = w; lp.height = h;
            try { wm.updateViewLayout(panelRoot, lp); } catch (Throwable ignored) {}
        }
    }

    /**
     * 小窗缩放：与 movePanel 同一个同步口径。手势期间每帧把稳定矩形直接写入 drawRect、
     * 窗口 params 与画布平移，三者同帧生效；不动 dragOffsetX/Y、flags、alpha。
     * 不再经「绘制帧 onMiniRectChanged -> post(APPLY_BOUNDS) -> 下一帧 applyBoundsNow」，
     * 消除窗口尺寸滞后一帧与 lp.x / canvasHost 平移生效时序差造成的局部坐标基准抖动
     * （拖动修好后缩放乱飘的根因）。
     */
    private static synchronized void resizePanel(RectF r) {
        if (!panelAdded || lp == null || wm == null || panelRoot == null || canvasHost == null) return;
        if (!ClickGuiView.isMiniMode() || r == null || r.isEmpty()) return;
        drawRect.set(r);
        int nw = Math.max(1, Math.round(r.width()));
        int nh = Math.max(1, Math.round(r.height()));
        int nx = Math.round(r.left + dragOffsetX);
        int ny = Math.round(r.top + dragOffsetY);
        // 与 movePanel 同口径：宽高也收进屏幕，杜绝右边/下边被系统裁掉
        int[] b = clampMiniBounds(nx, ny, nw, nh);
        nx = b[0]; ny = b[1]; nw = b[2]; nh = b[3];
        // 钳制后的宽高才是窗口真实尺寸：drawRect 必须与它一致，否则画布平移按旧矩形、
        // 窗口按新尺寸，特定比例下右/下整条内容被裁。左上角 left/top 不动，锚定不受影响。
        drawRect.set(r.left, r.top, r.left + nw, r.top + nh);
        dragOffsetX = nx - r.left;
        dragOffsetY = ny - r.top;
        float ntx = -r.left, nty = -r.top;
        // 取消挂起的覆盖式 post，避免旧矩形在下一帧把窗口拉回去
        MAIN.removeCallbacks(APPLY_BOUNDS);
        boolean changed = lp.x != nx || lp.y != ny || lp.width != nw || lp.height != nh;
        lp.x = nx; lp.y = ny; lp.width = nw; lp.height = nh;
        if (canvasHost.getTranslationX() != ntx) canvasHost.setTranslationX(ntx);
        if (canvasHost.getTranslationY() != nty) canvasHost.setTranslationY(nty);
        if (changed) {
            try { wm.updateViewLayout(panelRoot, lp); } catch (Throwable ignored) {}
        }
    }

    /**
     * 小窗输入法：照 Operit setFocusable(true/false)。
     * 带 FLAG_NOT_FOCUSABLE 的 overlay 窗口里 EditText 拿不到窗口焦点，键盘不会弹；
     * 需要输入时临时清掉该 flag（保留 NOT_TOUCH_MODAL 让窗口外仍可点），并加
     * WATCH_OUTSIDE_TOUCH 以便点窗口外收起；输入结束立刻恢复，不改变小窗尺寸。
     */
    public static synchronized void setFocusable(boolean needsFocus) {
        if (lp == null || wm == null || panelRoot == null || !panelAdded) return;
        if (imeFocus == needsFocus) return;   // 幂等：焦点回调与显式调用会重复触发
        if (imeRunnable != null) { MAIN.removeCallbacks(imeRunnable); imeRunnable = null; }
        // 大窗本来就不带 NOT_FOCUSABLE，键盘一直可用；只复位状态，不做 flag 切换
        if (!ClickGuiView.isMiniMode()) { imeFocus = false; return; }
        imeFocus = needsFocus;
        lp.flags = panelFlags(ClickGuiView.isMiniMode());
        lp.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE;
        try { wm.updateViewLayout(panelRoot, lp); } catch (Throwable ignored) {}
        Context app = OverlayBall.appContext();
        android.view.inputmethod.InputMethodManager imm = app == null ? null
                : (android.view.inputmethod.InputMethodManager)
                        app.getSystemService(Context.INPUT_METHOD_SERVICE);
        if (needsFocus) {
            scheduleImeShow(0);
        } else {
            try {
                View f = panelRoot.findFocus();
                if (f != null) f.clearFocus();
                panelRoot.clearFocus();
            } catch (Throwable ignored) {}
            if (imm != null) {
                try { imm.hideSoftInputFromWindow(panelRoot.getWindowToken(), 0); }
                catch (Throwable ignored) {}
            }
        }
    }

    /** 等 Compose/EditText 真正建立输入焦点后再弹键盘，带重试（Operit scheduleImeShow 口径）。 */
    private static void scheduleImeShow(final int retry) {
        imeRunnable = () -> {
            if (!imeFocus || !panelAdded || panelRoot == null) return;
            Context app = OverlayBall.appContext();
            if (app == null) return;
            View host = panelRoot.findFocus();
            if (host == null || !host.isAttachedToWindow() || host.getWindowToken() == null) {
                if (retry < 4) scheduleImeShow(retry + 1);
                return;
            }
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager)
                            app.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) {
                try { imm.showSoftInput(host, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT); }
                catch (Throwable ignored) {}
            }
        };
        MAIN.postDelayed(imeRunnable, retry == 0 ? 200L : 50L);
    }

    /** 把 drawRect 同时写入窗口 lp 与画布平移；只用局部/全屏两种正常窗口形态。 */
    private static synchronized void applyBoundsNow() {
        if (panelRoot == null || canvasHost == null || lp == null || wm == null) return;
        boolean mini = ClickGuiView.isMiniMode() && !drawRect.isEmpty();
        int nx, ny, nw, nh;
        float ntx, nty;
        if (mini) {
            nx = Math.round(drawRect.left + dragOffsetX);
            ny = Math.round(drawRect.top + dragOffsetY);
            nw = Math.max(1, Math.round(drawRect.width()));
            nh = Math.max(1, Math.round(drawRect.height()));
            ntx = -drawRect.left;
            nty = -drawRect.top;
        } else {
            nx = 0;
            ny = 0;
            nw = WindowManager.LayoutParams.MATCH_PARENT;
            nh = WindowManager.LayoutParams.MATCH_PARENT;
            ntx = 0f;
            nty = 0f;
        }
        int flags = panelFlags(mini);
        float alpha = captureAlpha();
        if (mini) {
            // 画布尺寸必须与当前屏幕一致，否则 drawRect 用旧画布尺寸算出超屏宽高
            syncCanvasSize();
            int[] b = clampMiniBounds(nx, ny, nw, nh);
            nx = b[0]; ny = b[1]; nw = b[2]; nh = b[3];
            if (Math.abs(drawRect.width() - nw) > 1f || Math.abs(drawRect.height() - nh) > 1f) {
                drawRect.set(drawRect.left, drawRect.top, drawRect.left + nw, drawRect.top + nh);
                ntx = -drawRect.left; nty = -drawRect.top;
            }
        }
        // 只有窗口参数真的变化才 updateViewLayout：拖动时逐帧全量 relayout 会打断触摸
        // 序列、造成小窗乱飘。画布平移是 View 属性，同帧一起改，保持坐标系一致。
        boolean changed = lp.x != nx || lp.y != ny || lp.width != nw || lp.height != nh
                || lp.flags != flags || lp.alpha != alpha;
        lp.x = nx; lp.y = ny; lp.width = nw; lp.height = nh;
        lp.flags = flags; lp.alpha = alpha;
        if (canvasHost.getTranslationX() != ntx) canvasHost.setTranslationX(ntx);
        if (canvasHost.getTranslationY() != nty) canvasHost.setTranslationY(nty);
        if (changed && panelAdded) {
            try { wm.updateViewLayout(panelRoot, lp); } catch (Throwable ignored) {}
        }
    }

    private static void resetInteractionState() {
        imeFocus = false;
        gesturePassthrough = false;
        dragOffsetX = 0f; dragOffsetY = 0f;
        if (imeRunnable != null) { MAIN.removeCallbacks(imeRunnable); imeRunnable = null; }
        // 面板窗口已摘除，拖动回到画布内 miniOffX/Y 口径，避免回调指向已卸载的窗口无反应；
        // 下次点 E 球 showPanel -> install 会重新注册 onMiniDrag
        ClickGuiView.onMiniDrag = null;
        ClickGuiView.onMiniResize = null;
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
        resetInteractionState();
        lp.x = 0; lp.y = 0;
        lp.width = WindowManager.LayoutParams.MATCH_PARENT;
        lp.height = WindowManager.LayoutParams.MATCH_PARENT;
        lp.alpha = captureAlpha();
        lp.flags = panelFlags(false);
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
            int flags = panelFlags(ClickGuiView.isMiniMode());
            if (!panelAdded) {
                try {
                    lp.flags = flags;
                    lp.alpha = captureAlpha();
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
            lp.flags = panelFlags(ClickGuiView.isMiniMode());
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
                lp.flags = panelFlags(ClickGuiView.isMiniMode());
                lp.alpha = captureAlpha();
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
