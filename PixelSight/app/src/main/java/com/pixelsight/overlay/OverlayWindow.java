package com.pixelsight.overlay;

import android.content.Context;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Region;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.WindowManager;
import android.widget.FrameLayout;

import com.pixelsight.gui.ClickGuiView;
import com.pixelsight.gui.SolsticeGuiView;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

/**
 * 复用 OverlayBall 的 TYPE_APPLICATION_OVERLAY / WindowManager 机制，装一整个全屏容器窗口，
 * 让面板、灵动岛、通知与输入桥在应用退到后台后依然显示（点球不再拉起 Activity）。
 *
 * 状态机：GUI 打开 → 去掉 NOT_FOCUSABLE / NOT_TOUCH_MODAL，全屏可点、软键盘可用；
 * GUI 关闭（含 closeGui 的 250ms 动画窗口期）→ 两 flag 复位，touchableRegion
 * 只留 DynamicIslandView 的 pillRect；容器内全空 → removeView 释放窗口。
 */
public final class OverlayWindow {

    /** 与 ClickGuiView.closeGui / SolsticeGuiView.closeGui 的动画时长一致。 */
    private static final int CLOSE_ANIM_MS = 250;

    private static WindowManager wm;
    private static WindowManager.LayoutParams lp;
    private static RootView container;
    /** 关闭态的可点区域：只有灵动岛 pillRect（四舍五入后比较，相同不更新）。 */
    private static final Region touchableRegion = new Region();
    private static final Rect lastRegion = new Rect();
    private static boolean hasRegion = false;
    private static boolean guiOpen = false;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Runnable SYNC = () -> syncState();

    private OverlayWindow() {}

    /** 有权限且窗口挂载成功返回 true；已装过时幂等返回 true。 */
    public static synchronized boolean install(Context ctx) {
        try {
            if (ctx == null) return false;
            if (container != null) return true;
            if (!Settings.canDrawOverlays(ctx)) return false;
            Context app = OverlayBall.appContext();
            if (app == null) app = ctx.getApplicationContext();
            wm = OverlayBall.windowManager();
            if (wm == null) wm = (WindowManager) app.getSystemService(Context.WINDOW_SERVICE);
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
            container = new RootView(app);
            wm.addView(container, lp);
            syncState();
            // 装配没跟上时别留一个空的透明窗口
            MAIN.postDelayed(() -> {
                if (container != null && container.getChildCount() == 0) release();
            }, 3000);
            return true;
        } catch (Throwable t) {
            container = null; wm = null; lp = null;
            return false;
        }
    }

    public static synchronized boolean isInstalled() { return container != null; }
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

    /** 由 PreviewEntry 的各联动钩子与 OverlayBall 打开 GUI 后调用。 */
    public static synchronized void syncState() {
        if (container == null || lp == null || wm == null) return;
        boolean open = guiVisible();
        boolean changed = open != guiOpen;
        guiOpen = open;
        int flags = open
                ? (lp.flags & ~(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL))
                : (lp.flags | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL);
        if (flags != lp.flags) {
            lp.flags = flags;
            try { wm.updateViewLayout(container, lp); } catch (Throwable ignored) {}
        }
        container.setTouchFilter(open ? null : touchableRegion);
        container.invalidate();   // 让窗口级 touchableRegion 跟着重算
        MAIN.removeCallbacks(SYNC);
        // 关闭瞬间就切到仅岛可点，动画窗口期结束后再复查一次，防止中间又被打开。
        if (changed && !open) MAIN.postDelayed(SYNC, CLOSE_ANIM_MS + 20);
    }

    /** pillRect 变化时回调更新 region；首帧前没有 rect（空或零）直接忽略。 */
    public static synchronized void updateTouchableRegion(RectF r) {
        if (r == null || r.isEmpty()) return;
        int l = Math.round(r.left), t = Math.round(r.top);
        int rr = Math.round(r.right), b = Math.round(r.bottom);
        if (hasRegion && lastRegion.left == l && lastRegion.top == t
                && lastRegion.right == rr && lastRegion.bottom == b) return;
        hasRegion = true;
        lastRegion.set(l, t, rr, b);
        touchableRegion.set(l, t, rr, b);
        // lp 未变，region 只作用于本地触摸过滤，无需再 updateViewLayout 打扰 WMS。
        if (container != null) container.invalidate();
    }

    /** 容器内全空时释放窗口（RootView 的层级监听调用）。 */
    private static synchronized void release() {
        try { if (wm != null && container != null) wm.removeView(container); } catch (Throwable ignored) {}
        container = null; wm = null; lp = null;
        hasRegion = false; guiOpen = false;
        touchableRegion.setEmpty(); lastRegion.setEmpty();
        MAIN.removeCallbacks(SYNC);
    }

    /** 全屏容器：关闭态按 touchableRegion 过滤触摸，其余交给下层游戏窗口。 */
    private static final class RootView extends FrameLayout {
        private Region filter;

        RootView(Context c) {
            super(c);
            setOnHierarchyChangeListener(new ViewGroup.OnHierarchyChangeListener() {
                @Override public void onChildViewAdded(View parent, View child) {}
                @Override public void onChildViewRemoved(View parent, View child) {
                    if (getChildCount() == 0) release();
                }
            });
            // 系统计算窗口 touchableRegion 时只留灵动岛，capsule 外的触摸直接落到游戏。
            // addOnComputeInternalInsetsListener / InternalInsetsInfo 是 @hide API（公有
            // android.jar 里没有，云上 javac 编不过），改走反射 + 动态代理；任一步失败
            // 就退化为整窗可点，不影响主功能。
            try {
                final Class<?> listenerCls = Class.forName("android.view.ViewTreeObserver$OnComputeInternalInsetsListener");
                final Class<?> infoCls = Class.forName("android.view.ViewTreeObserver$InternalInsetsInfo");
                final int insetsContent = infoCls.getField("TOUCHABLE_INSETS_CONTENT").getInt(null);
                final int insetsRegion = infoCls.getField("TOUCHABLE_INSETS_REGION").getInt(null);
                final Method setTouchableInsets = infoCls.getMethod("setTouchableInsets", int.class);
                final Field touchRegionField = infoCls.getField("touchableRegion");
                final Object listener = Proxy.newProxyInstance(listenerCls.getClassLoader(),
                        new Class<?>[]{listenerCls}, (proxy, method, args) -> {
                            try {
                                if (args != null && args.length > 0 && args[0] != null) {
                                    if (filter == null) {
                                        setTouchableInsets.invoke(args[0], insetsContent);
                                    } else {
                                        setTouchableInsets.invoke(args[0], insetsRegion);
                                        ((Region) touchRegionField.get(args[0])).set(filter);
                                    }
                                }
                            } catch (Throwable ignored) {}
                            return null;
                        });
                ViewTreeObserver.class
                        .getMethod("addOnComputeInternalInsetsListener", listenerCls)
                        .invoke(getViewTreeObserver(), listener);
            } catch (Throwable ignored) {}
        }

        void setTouchFilter(Region r) { filter = r; }

        @Override public boolean dispatchTouchEvent(MotionEvent ev) {
            if (filter != null && !filter.contains(Math.round(ev.getX()), Math.round(ev.getY()))) {
                return false;
            }
            return super.dispatchTouchEvent(ev);
        }
    }
}
