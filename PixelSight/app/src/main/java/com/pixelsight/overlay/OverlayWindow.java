package com.pixelsight.overlay;

import android.content.Context;
import android.graphics.PixelFormat;
import android.graphics.RectF;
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
 * 与 OverlayBall 同一套 TYPE_APPLICATION_OVERLAY / WindowManager 机制的「面板窗口」。
 *
 * 参照 OpenClickGUI 原版（LiquidPE / Sapphire 的 Service + 按需窗口）做法：
 *   - 关闭态：不挂载任何全屏窗口，下层界面（桌面 / 游戏 / 其他 App）的触摸完全不受影响；
 *   - 打开态：才 addView 一个可见、可交互的面板窗口（去掉 NOT_FOCUSABLE，软键盘可用），
 *     用户主动点球打开，本来就该由它接管触摸；
 *   - 关闭动画结束后 removeView，窗口彻底消失。
 *
 * 因此这里不存在「全屏透明容器常驻 + 隐藏 API touchableRegion 放行触摸」的设计，
 * 也不需要反射、动态代理或 dispatchTouchEvent 返回 false 吞事件。
 * 权限结论不缓存，授权/撤销后由 PreviewEntry 的生命周期回调重新检查。
 */
public final class OverlayWindow {

    /** 与 ClickGuiView.closeGui / SolsticeGuiView.closeGui 的动画时长一致。 */
    private static final int CLOSE_ANIM_MS = 250;

    private static WindowManager wm;
    private static WindowManager.LayoutParams lp;
    private static FrameLayout container;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Runnable DETACH = () -> syncState();

    private OverlayWindow() {}

    /** 有权限且面板层准备完成返回 true；已装过时幂等返回 true。可重复调用。 */
    public static synchronized boolean install(Context ctx) {
        try {
            if (ctx == null) return false;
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
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 面板窗口当前是否挂载（即 GUI 是否处于打开态）。 */
    public static synchronized boolean isInstalled() {
        return container != null && container.isAttachedToWindow();
    }

    /** 供 PreviewEntry 装配整套 UI；窗口只在 GUI 打开时挂载。 */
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

    /**
     * 由 PreviewEntry 的联动钩子、球点击与权限重检调用：
     * 打开 → 挂载可交互面板窗口；关闭 → 动画结束后移除窗口，下层触摸恢复。
     */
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
                } catch (Throwable ignored) {}
            } else if (lp.flags != flags) {
                lp.flags = flags;
                try { wm.updateViewLayout(container, lp); } catch (Throwable ignored) {}
            }
            container.invalidate();
        } else if (isInstalled()) {
            // 关闭动画期间保持窗口可见，动画走完再移除，避免中途又被打开时闪烁。
            MAIN.postDelayed(DETACH, CLOSE_ANIM_MS + 20);
        } else {
            lp.flags |= WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL;
        }
    }

    /**
     * 点球直接打开面板：不拉起任何 Activity，不跳转。
     * 若界面代码尚未装配（首次冷启动未过认证页），返回 false，由调用方稍后重试。
     */
    public static synchronized boolean showPanel(Context ctx) {
        if (!install(ctx)) return false;
        ClickGuiView g = ClickGuiView.instance;
        if (g == null || container == null || g.getParent() != container) return false;
        try {
            if (!isInstalled()) {
                lp.flags &= ~(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL);
                wm.addView(container, lp);
            }
            if (!g.isVisible) g.openGui(0, 0);
            syncState();
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 兼容旧联动钩子：触摸放行改由「关闭态不挂窗口」实现，这里无需再做区域计算。 */
    public static void updateTouchableRegion(RectF r) { /* no-op by design */ }
}
