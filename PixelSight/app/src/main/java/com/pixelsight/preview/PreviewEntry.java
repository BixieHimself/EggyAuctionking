package com.pixelsight.preview;

import android.app.Activity;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.graphics.Color;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;

import com.pixelsight.ai.AIConfig;
import com.pixelsight.gui.ClickGuiView;
import com.pixelsight.gui.FloatingButtonView;
import com.pixelsight.gui.SolsticeGuiView;
import com.pixelsight.hud.ArrayListView;
import com.pixelsight.hud.DynamicIslandView;
import com.pixelsight.hud.NotificationView;

/**
 * 全部界面装配逻辑。原来写在 MainActivity.onCreate 里，现在搬到这里，
 * 这样预览壳可以直接从 ui.dex 加载它，不用重装 APK。
 *
 * 正式包里 MainActivity 也走这里，保证预览和正式包是同一份代码。
 */
public class PreviewEntry implements UiPlugin {

    private ClickGuiView clickGuiView;
    private SolsticeGuiView solsticeGuiView;

    /** 授权页返回后的重检退避：部分 ROM 的权限状态同步有数百毫秒延迟。 */
    private static final long[] PERMISSION_RETRY = {0L, 150L, 400L, 1000L};

    /**
     * 调试期开关：true = 跳过 B 站扫码登录 / 人机验证 / 账号校验，直接装配主面板与悬浮球。
     * 认证代码一行未删（PanelAuthView、BiliAuth、assets 里登录页与极验脚本全部保留），
     * 改回 false 即恢复完整链路。仅用于频繁装小版本调 bug，不进任何业务逻辑。
     */
    private static final boolean DEBUG_BYPASS_AUTH = true;
    private static final android.os.Handler MAIN =
            new android.os.Handler(android.os.Looper.getMainLooper());
    private static android.app.Application.ActivityLifecycleCallbacks PERMISSION_CALLBACKS;

    private Activity hostActivity;
    private FrameLayout hostRootLayout;
    private boolean mainUiAttached;
    private boolean overlayBall;
    private FloatingButtonView floatingButton;
    private Runnable syncOverlayBall;
    /** 纯显示 HUD：权限状态变化时在系统 HUD 窗口与 Activity 内容视图之间迁移。 */
    private final java.util.List<View> hudViews = new java.util.ArrayList<>();
    /** 面板层：权限状态变化时在系统面板窗口与 Activity 内容视图之间迁移。 */
    private final java.util.List<View> panelViews = new java.util.ArrayList<>();

    @Override
    public boolean onActivityResult(Activity host, int requestCode, int resultCode, android.content.Intent data) {
        // 9001 录屏授权：授了就开始原生帧率推流（识图引擎的帧源），没授只记状态。
        if (requestCode == 9001) {
            boolean granted = resultCode == Activity.RESULT_OK && data != null;
            com.pixelsight.ai.AiPermissions.markScreenCaptureGranted(host, granted);
            if (granted) com.pixelsight.shell.AiCaptureService.start(host, resultCode, data);
            else com.pixelsight.shell.AiCaptureService.stop(host);
            try { com.pixelsight.ai.AiTools.ensureRuntime(host); } catch (Throwable ignored) {}
            if (clickGuiView != null) clickGuiView.invalidate();
            return true;
        }
        return false;
    }

    @Override
    public void attach(Activity host) {
        // 全局字体先于任何 View 构造装载（Canvas 自绘与 EditText 都从 AppFont 取）。
        try { com.pixelsight.gui.theme.AppFont.init(host); } catch (Throwable ignored) {}
        // 全局兜底：未捕获异常回传诊断通道（正式包自动跳过回传），避免“黑屏卡死无任何报错”。
        try { com.pixelsight.gui.CrashGuard.install(); } catch (Throwable ignored) {}
        host.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);

        Window window = host.getWindow();
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            WindowManager.LayoutParams lp = window.getAttributes();
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            window.setAttributes(lp);
        }
        applyImmersive(window);

        AIConfig.ensureLoaded(host);
        // AI 运行框架自举：不在用户点第一次工具时才启动，避免正式包永远停在"框架没运行"
        try { com.pixelsight.ai.AiTools.ensureRuntime(host); } catch (Throwable ignored) {}
        FrameLayout rootLayout = new FrameLayout(host);
        GradientDrawable gradientBackground = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[] { Color.parseColor("#FFB6C1"), Color.parseColor("#A8E6CF") }
        );
        rootLayout.setBackground(gradientBackground);
        // 视频背景：垫在第 0 层（游戏行业通用 center-crop 方案）；渐变保留为加载/失败兜底
        com.pixelsight.gui.VideoBackdrop.install(rootLayout, host);

        // 先创建主面板实例但不挂载到界面，让外观设置（圆角、主题等）按持久化配置加载。
        clickGuiView = new ClickGuiView(host);
        clickGuiView.setElevation(20f);
        host.setContentView(rootLayout);
        hostActivity = host;
        hostRootLayout = rootLayout;

        if (DEBUG_BYPASS_AUTH) {
            // 等价于一次恒真的 onAuthCompleted：不创建认证面板（WebView、二维码轮询、
            // 极验、账号校验、网络请求全不启动），也不挂开机品牌动画，直接装配。
            installOverlayPermissionMonitor(host);
            attachMainUi(host, rootLayout);
            return;
        }

        // 先只显示开机品牌动画与登录/校验面板；认证完成后移除它，装配真正的主面板与悬浮球。
        final com.pixelsight.gui.NewImagePanelView newPanel = new com.pixelsight.gui.NewImagePanelView(host);
        rootLayout.addView(newPanel, new FrameLayout.LayoutParams(-1, -1));
        final com.pixelsight.gui.PanelAuthView authPanel = new com.pixelsight.gui.PanelAuthView(host);
        authPanel.setListener(new com.pixelsight.gui.PanelAuthView.Listener() {
            @Override public void onAuthCompleted() {
                try { rootLayout.removeView(authPanel); } catch (Throwable ignored) {}
                try { rootLayout.removeView(newPanel); } catch (Throwable ignored) {}
                attachMainUi(host, rootLayout);
            }
        });
        rootLayout.addView(authPanel, new FrameLayout.LayoutParams(-1, -1));
        installOverlayPermissionMonitor(host);
    }

    /**
     * 悬浮窗权限没有系统广播，标准做法是在窗口重新获得焦点 / Activity resume 时实时重查，
     * 并对部分 ROM 的状态同步延迟做退避重试。授权回来立即补装球，无需重启 App。
     */
    private void installOverlayPermissionMonitor(Activity host) {
        try {
            if (PERMISSION_CALLBACKS != null) return;
            final android.app.Application app = host.getApplication();
            PERMISSION_CALLBACKS = new android.app.Application.ActivityLifecycleCallbacks() {
                @Override public void onActivityResumed(Activity a) {
                    if (a == hostActivity) checkOverlayPermissionWithBackoff(0);
                }
                @Override public void onActivityCreated(Activity a, android.os.Bundle b) {}
                @Override public void onActivityStarted(Activity a) {}
                @Override public void onActivityPaused(Activity a) {}
                @Override public void onActivityStopped(Activity a) {}
                @Override public void onActivitySaveInstanceState(Activity a, android.os.Bundle b) {}
                @Override public void onActivityDestroyed(Activity a) {}
            };
            app.registerActivityLifecycleCallbacks(PERMISSION_CALLBACKS);
        } catch (Throwable ignored) {}
    }

    private void checkOverlayPermissionWithBackoff(final int attempt) {
        if (attempt >= PERMISSION_RETRY.length) return;
        MAIN.postDelayed(() -> {
            try {
                Activity host = hostActivity;
                if (host == null || !mainUiAttached) return;
                boolean has = com.pixelsight.ai.AiPermissions.hasOverlay(host);
                if (has) com.pixelsight.overlay.OverlayBall.install(host);
                else com.pixelsight.overlay.OverlayBall.setHidden(true);
                // 从系统设置页返回：无广播可用，resume 重检顺带把框架各线程与映射采集拉起来
                try { com.pixelsight.ai.AiTools.ensureRuntime(host); } catch (Throwable ignored) {}
                try { com.pixelsight.shell.AiCaptureService.resume(host); } catch (Throwable ignored) {}
                applyOverlayBallUi();   // 幂等：补挂/释放 HUD 窗口、迁移 HUD、同步球显隐
                // 只在最后一次退避报一次，避免每轮重检刷同样一条通知
                if (attempt == PERMISSION_RETRY.length - 1) reportAiRuntimeStatus(host);
                checkOverlayPermissionWithBackoff(attempt + 1);
            } catch (Throwable ignored) {}
        }, PERMISSION_RETRY[attempt]);
    }

    /** 系统悬浮球可用 → 应用内球下岗；不可用（含权限撤销/挂窗失败）→ 应用内球顶上。 */
    private void applyOverlayBallUi() {
        boolean has = hostActivity != null && com.pixelsight.ai.AiPermissions.hasOverlay(hostActivity);
        if (has) com.pixelsight.overlay.OverlayWindow.install(hostActivity);
        else com.pixelsight.overlay.OverlayWindow.releaseHud();
        // 点球时也能触发一次迁移，避免首次装配落在 Activity 里后永远回不来
        com.pixelsight.overlay.OverlayWindow.preparePanelUi = this::migratePanelViews;
        migrateHudViews();
        migratePanelViews();
        // 关键：用"系统球机制是否真的可用"判断，而不是裸看权限。
        // 权限有但球窗口挂不上时，必须保留应用内球，不能出现两个球都没有的情况。
        // 只有系统球可用且面板 UI 确实落在 overlay 容器里，才让应用内球下岗；
        // 否则保留应用内球兜底，避免出现"两个球都没有 / 点了没反应"。
        boolean panelOnOverlay = com.pixelsight.overlay.OverlayWindow.container() != null
                && ClickGuiView.instance != null
                && ClickGuiView.instance.getParent() == com.pixelsight.overlay.OverlayWindow.container();
        boolean sysBall = com.pixelsight.overlay.OverlayBall.isAvailable() && panelOnOverlay;
        if (floatingButton == null) return;
        if (sysBall) {
            floatingButton.setVisibility(View.GONE);
            ClickGuiView.floatingBall = null;   // 防 setBallVisible 把旧球拉回来
        } else {
            floatingButton.setVisibility(View.VISIBLE);
            ClickGuiView.registerFloatingBall(floatingButton);
        }
        overlayBall = sysBall;
        if (syncOverlayBall != null) syncOverlayBall.run();
        // 权限重检里 OverlayBall.install 可能把"面板打开期间本应隐藏"的球挂回来，
        // 按面板窗口状态再压一次，保证小窗/面板开着时 E 球不冒出来。
        com.pixelsight.overlay.OverlayWindow.syncBallVisibility();
    }

    /** 授权后把 HUD 搬到常驻系统窗口；撤销后搬回 Activity 内，不让 HUD 消失。 */
    private void migrateHudViews() {
        if (hostRootLayout == null || hudViews.isEmpty()) return;
        FrameLayout target = com.pixelsight.overlay.OverlayWindow.hudAttached()
                ? com.pixelsight.overlay.OverlayWindow.hudContainer() : hostRootLayout;
        if (target == null) return;
        for (View v : hudViews) {
            try {
                if (v.getParent() == target) continue;
                if (v.getParent() instanceof android.view.ViewGroup)
                    ((android.view.ViewGroup) v.getParent()).removeView(v);
                target.addView(v, new FrameLayout.LayoutParams(-1, -1));
            } catch (Throwable ignored) {}
        }
    }

    /** 授权后把面板 UI 与输入框搬到系统面板窗口；撤销后搬回 Activity 内。 */
    private void migratePanelViews() {
        if (hostRootLayout == null || panelViews.isEmpty()) return;
        boolean has = hostActivity != null && com.pixelsight.ai.AiPermissions.hasOverlay(hostActivity);
        FrameLayout target = has ? com.pixelsight.overlay.OverlayWindow.container() : hostRootLayout;
        if (target == null) return;
        for (View v : panelViews) {
            try {
                if (v.getParent() == target) continue;
                android.view.ViewGroup.LayoutParams old = v.getLayoutParams();
                if (v.getParent() instanceof android.view.ViewGroup)
                    ((android.view.ViewGroup) v.getParent()).removeView(v);
                target.addView(v, old != null ? old : new FrameLayout.LayoutParams(-1, -1));
            } catch (Throwable ignored) {}
        }
    }

    /** 登录校验完成后装配真正的主面板与悬浮球。 */
    private void attachMainUi(Activity host, FrameLayout rootLayout) {
        // 原项目（Dinosaur）式系统悬浮球：有“显示在其他应用上层”权限时，球挂独立 overlay
        // 窗口（TYPE_APPLICATION_OVERLAY），游戏内可见、退出软件后仍在；无权限回退应用内球
        //（预览壳没声明悬浮窗权限，永远走回退，不影响预览链路）。
        overlayBall = com.pixelsight.overlay.OverlayBall.install(host);
        // 有权限时：HUD 挂常驻系统窗口（FLAG_NOT_TOUCHABLE + 窗口级 alpha，退出软件仍在），
        // 面板只在 GUI 打开时挂载到另一个可交互窗口；关闭态不吞任何点击（无需隐藏 API / 反射）。
        final boolean overlayUi = overlayBall && com.pixelsight.overlay.OverlayWindow.install(host);
        final FrameLayout ui = overlayUi ? com.pixelsight.overlay.OverlayWindow.container() : rootLayout;
        final FrameLayout hud = overlayUi ? com.pixelsight.overlay.OverlayWindow.hudContainer() : rootLayout;
        mainUiAttached = true;
        hudViews.clear();
        panelViews.clear();

        ArrayListView arrayListView = new ArrayListView(host);
        hudViews.add(arrayListView);
        hud.addView(arrayListView, new FrameLayout.LayoutParams(-1, -1));

        EditText hiddenInput = new EditText(host);
        hiddenInput.setTypeface(com.pixelsight.gui.theme.AppFont.get());
        hiddenInput.setAlpha(0f); hiddenInput.setSingleLine(true);
        tintInputCursor(hiddenInput, ClickGuiView.accentColor());
        ui.addView(hiddenInput, new FrameLayout.LayoutParams(1, 1));
        panelViews.add(hiddenInput);

        ui.addView(clickGuiView, new FrameLayout.LayoutParams(-1, -1));
        panelViews.add(clickGuiView);

        solsticeGuiView = new SolsticeGuiView(host);
        solsticeGuiView.setElevation(20f);
        ui.addView(solsticeGuiView, new FrameLayout.LayoutParams(-1, -1));
        panelViews.add(solsticeGuiView);

        DynamicIslandView islandView = new DynamicIslandView(host);
        islandView.setElevation(15f);
        hudViews.add(islandView);
        hud.addView(islandView, new FrameLayout.LayoutParams(-1, -1));

        NotificationView notifView = new NotificationView(host);
        notifView.setElevation(25f);
        hudViews.add(notifView);
        hud.addView(notifView, new FrameLayout.LayoutParams(-1, -1));

        floatingButton = new FloatingButtonView(host);
        FrameLayout.LayoutParams btnParams = new FrameLayout.LayoutParams(160, 160);
        btnParams.gravity = Gravity.TOP | Gravity.START;
        btnParams.leftMargin = 80; btnParams.topMargin = 80;
        floatingButton.setElevation(30f);
        ui.addView(floatingButton, btnParams);
        // 应用内球也要随权限状态迁移：以前它留在 overlay 画布里，权限撤销后
        // 面板窗口被摘除，应用内球随之不可见，出现"两个球都没有"。
        panelViews.add(floatingButton);

        applyOverlayBallUi();

        ClickGuiView.onModuleToggled = () -> {
            arrayListView.invalidate(); notifView.invalidate(); islandView.invalidate();
        };

        // 球显隐统一由 OverlayWindow.syncBallVisibility 按面板窗口状态决定：
        // 面板/小窗开着就隐藏 E 球，窗口真正关闭后才恢复。
        syncOverlayBall = () -> {
            try {
                com.pixelsight.overlay.OverlayWindow.syncState();
            } catch (Throwable ignored) {}
        };
        ClickGuiView.onGuiVisibilityChanged = syncOverlayBall;
        ClickGuiView.onBallVisibleChanged = syncOverlayBall;
        syncOverlayBall.run();   // 初始对齐面板窗口与球显隐状态

        EditText aiInput = new EditText(host);
        aiInput.setTypeface(com.pixelsight.gui.theme.AppFont.get());
        // 跟随当前主题的半透明输入框背景（浅色/深色与强调色都联动）
        applyAiInputTheme(aiInput);
        aiInput.setSingleLine(true);
        aiInput.setGravity(Gravity.CENTER_VERTICAL);
        aiInput.setPadding(26, 0, 26, 0);
        aiInput.setInputType(android.text.InputType.TYPE_CLASS_TEXT);
        aiInput.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEND);
        aiInput.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        aiInput.setElevation(22f);
        aiInput.setCursorVisible(true);
        aiInput.setOnFocusChangeListener((v, hasFocus) -> {
            com.pixelsight.overlay.OverlayWindow.setFocusable(hasFocus);
            updateAiInputBackground(aiInput);
            if (clickGuiView != null) clickGuiView.invalidate();
        });
        tintInputCursor(aiInput, ClickGuiView.accentColor());
        aiInput.setVisibility(View.GONE);
        ui.addView(aiInput, new FrameLayout.LayoutParams(1, 1));
        panelViews.add(aiInput);
        aiInput.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(android.text.Editable s) {
                if (clickGuiView != null) clickGuiView.invalidate();
                updateAiInputBackground(aiInput);
            }
        });
        aiInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEND) {
                clickGuiView.submitComposerText();
                return true;
            }
            return false;
        });

        EditText modalInput = new EditText(host);
        modalInput.setTypeface(com.pixelsight.gui.theme.AppFont.get());
        modalInput.setAlpha(0f);
        modalInput.setSingleLine(true);
        modalInput.setTextSize(TypedValue.COMPLEX_UNIT_PX, 1f);
        modalInput.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        modalInput.setSaveEnabled(false);
        modalInput.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        ui.addView(modalInput, new FrameLayout.LayoutParams(1, 1));
        panelViews.add(modalInput);
        modalInput.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(android.text.Editable s) { if (clickGuiView != null) clickGuiView.setModalText(s.toString()); }
        });
        modalInput.setOnFocusChangeListener((v, hasFocus) ->
                com.pixelsight.overlay.OverlayWindow.setFocusable(hasFocus));
        modalInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE
                    || actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEND) {
                clickGuiView.confirmModalText();
                return true;
            }
            return false;
        });
        tintInputCursor(modalInput, ClickGuiView.accentColor());
        ClickGuiView.onAccentChanged = () -> {
            int c = ClickGuiView.accentColor();
            tintInputCursor(hiddenInput, c);
            tintInputCursor(aiInput, c);
            tintInputCursor(modalInput, c);
            applyAiInputTheme(aiInput);
        };
        ClickGuiView.onThemeChanged = () -> {
            applyAiInputTheme(aiInput);
            tintInputCursor(hiddenInput, ClickGuiView.accentColor());
            tintInputCursor(aiInput, ClickGuiView.accentColor());
            tintInputCursor(modalInput, ClickGuiView.accentColor());
            if (aiInput.isFocused()) updateAiInputBackground(aiInput);
        };
        clickGuiView.setModalInputBridge(new ClickGuiView.ModalInputBridge() {
            @Override public void beginModalText(String initial, boolean numeric) {
                com.pixelsight.overlay.OverlayWindow.setFocusable(true);
                modalInput.setInputType(numeric
                        ? android.text.InputType.TYPE_CLASS_NUMBER
                        : android.text.InputType.TYPE_CLASS_TEXT);
                modalInput.setText(initial == null ? "" : initial);
                modalInput.setSelection(modalInput.getText().length());
                modalInput.requestFocus();
                InputMethodManager imm = (InputMethodManager) host.getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) imm.showSoftInput(modalInput, InputMethodManager.SHOW_IMPLICIT);
            }
            @Override public void endModalText() {
                com.pixelsight.overlay.OverlayWindow.setFocusable(false);
                if (modalInput.getText().length() > 0) modalInput.setText("");
                modalInput.clearFocus();
                hideKeyboard(host, modalInput);
            }
        });
        clickGuiView.setAiInputBridge(new ClickGuiView.AiInputBridge() {
            private final RectF lastRect = new RectF();
            private boolean lastVisible = false;
            private String lastHint = "";
            @Override public void showAiInput(RectF rect, String hint, boolean visible) {
                if (!visible) {
                    com.pixelsight.overlay.OverlayWindow.setFocusable(false);
                    if (aiInput.getVisibility() != View.GONE) {
                        aiInput.clearFocus();
                        hideKeyboard(host, aiInput);
                        aiInput.setVisibility(View.GONE);
                    }
                    lastVisible = false;
                    return;
                }
                if (aiInput.getVisibility() != View.VISIBLE) aiInput.setVisibility(View.VISIBLE);
                if (hint != null && !hint.equals(lastHint)) { aiInput.setHint(hint); lastHint = hint; }
                lastVisible = true;
                if (rect != null && !rect.equals(lastRect)) {
                    lastRect.set(rect);
                    FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) aiInput.getLayoutParams();
                    lp.leftMargin = Math.round(rect.left);
                    lp.topMargin = Math.round(rect.top);
                    lp.width = Math.max(1, Math.round(rect.width()));
                    lp.height = Math.max(1, Math.round(rect.height()));
                    aiInput.setLayoutParams(lp);
                }
            }
            @Override public String getAiInputText() { return aiInput.getText().toString(); }
            @Override public void clearAiInputText() { aiInput.setText(""); }
            @Override public void setAiInputText(String text) {
                aiInput.setText(text == null ? "" : text);
                aiInput.setSelection(aiInput.getText().length());
            }
        });

        ClickGuiView.onTriggerChanged = () -> {
            if (ClickGuiView.triggerMode != 0) {
                floatingButton.animate().scaleX(0f).scaleY(0f).alpha(0f).setDuration(300).withEndAction(() -> floatingButton.setVisibility(View.GONE)).start();
            } else if (!overlayBall) {
                // 系统球可用时应用内球必须继续下岗，否则面板窗口里会冒出第二个球
                floatingButton.setVisibility(View.VISIBLE);
                floatingButton.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(300).start();
            }
            if (syncOverlayBall != null) syncOverlayBall.run();   // 同步面板窗口状态
        };

        ClickGuiView.onGuiModeSwitched = () -> {
            if (ClickGuiView.guiMode == 0) {
                if (solsticeGuiView.isVisible) solsticeGuiView.closeGui();
                clickGuiView.openGui(0, 0);
            } else {
                if (clickGuiView.isVisible) clickGuiView.closeGui();
                solsticeGuiView.openGui(0, 0);
            }
            com.pixelsight.overlay.OverlayWindow.syncState();
        };

        DynamicIslandView.onLongPressListener = () -> {
            if (ClickGuiView.triggerMode == 2) {
                if (ClickGuiView.guiMode == 0) clickGuiView.toggle(islandView.getIslandCenterX(), islandView.getIslandCenterY());
                else solsticeGuiView.toggle(islandView.getIslandCenterX(), islandView.getIslandCenterY());
                com.pixelsight.overlay.OverlayWindow.syncState();
                hideKeyboard(host, hiddenInput);
            }
        };

        hiddenInput.setOnFocusChangeListener((v, hasFocus) -> {
            com.pixelsight.overlay.OverlayWindow.setFocusable(hasFocus);
            clickGuiView.setSearchFocused(hasFocus);
        });
        hiddenInput.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(android.text.Editable s) { clickGuiView.setSearchText(s.toString()); }
        });

        clickGuiView.setOnSearchRequestListener(() -> {
            com.pixelsight.overlay.OverlayWindow.setFocusable(true);
            hiddenInput.requestFocus();
            InputMethodManager imm = (InputMethodManager) host.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.showSoftInput(hiddenInput, InputMethodManager.SHOW_IMPLICIT);
        });

        // 核心修复：还原经典的简单点击与缩放动画
        floatingButton.setOnClickAction(() -> {
            floatingButton.animate().scaleX(0.85f).scaleY(0.85f).setDuration(100).withEndAction(() -> {
                floatingButton.animate().scaleX(1f).scaleY(1f).setDuration(150).start();
                float cx = floatingButton.getX() + floatingButton.getWidth() / 2f;
                float cy = floatingButton.getY() + floatingButton.getHeight() / 2f;
                if (ClickGuiView.guiMode == 0) clickGuiView.toggle(cx, cy); else solsticeGuiView.toggle(cx, cy);
                com.pixelsight.overlay.OverlayWindow.syncState();
                hideKeyboard(host, hiddenInput);
            }).start();
        });

        // 后面才创建的输入框等一并搬到正确落点
        migratePanelViews();
        reportAiRuntimeStatus(host);
    }

    /** 明确告知用户框架还缺哪一类权限，不再"申请了却没人点、框架静默不运行"。 */
    private void reportAiRuntimeStatus(android.content.Context ctx) {
        try {
            boolean ov = com.pixelsight.ai.AiPermissions.hasOverlay(ctx);
            boolean acc = com.pixelsight.ai.AiPermissions.hasAccessibility(ctx);
            boolean cap = com.pixelsight.ai.AiPermissions.hasScreenCapture(ctx);
            boolean captureRunning = com.pixelsight.shell.AiCaptureService.isActive();
            boolean tokenLost = cap && !captureRunning
                    && !com.pixelsight.shell.AiCaptureService.hasCachedGrant();
            if (ov && acc && cap && captureRunning) {
                com.pixelsight.hud.NotificationView.showTool("AI 框架已就绪",
                        "映射采帧 / 无障碍 / 悬浮窗均已就绪，逐帧模板匹配运行中");
                return;
            }
            StringBuilder miss = new StringBuilder();
            if (!ov) miss.append("悬浮窗 ");
            if (!acc) miss.append("无障碍服务(控件树与点击) ");
            if (!cap) miss.append("屏幕录制/映射(逐帧匹配帧源) ");
            if (tokenLost) miss.append("映射授权已失效，请在 AI 权限页重新点一次屏幕录制 ");
            else if (cap && !captureRunning) miss.append("映射采集拉起中 ");
            com.pixelsight.hud.NotificationView.showTool("AI 框架未就绪",
                    "缺少：" + miss.toString().trim() + "；返回应用后自动重检");
        } catch (Throwable ignored) {}
    }

    @Override
    public boolean onKeyDown(Activity host, int keyCode, KeyEvent event) {
        if (ClickGuiView.triggerMode == 1 && (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)) {
            if (ClickGuiView.guiMode == 0 && clickGuiView != null) clickGuiView.toggle(0, 0);
            else if (ClickGuiView.guiMode == 1 && solsticeGuiView != null) solsticeGuiView.toggle(0, 0);
            com.pixelsight.overlay.OverlayWindow.syncState();
            return true;
        }
        return false;
    }

    /** 等价于原来的 WindowCompat + WindowInsetsControllerCompat，但只用 android.* API。 */
    private static void applyImmersive(Window window) {
        View decor = window.getDecorView();
        decor.setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        window.setFlags(WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS, WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS);
    }

    /** 让聊天输入框背景、文字、提示与描边跟随当前主题，不固定深色或纯黑。 */
    private static void applyAiInputTheme(EditText et) {
        if (et == null) return;
        try {
            int main = ClickGuiView.themeTextMain();
            int sub = ClickGuiView.themeTextSub();
            et.setTextColor(main);
            et.setHintTextColor(Color.argb(180, Color.red(sub), Color.green(sub), Color.blue(sub)));
            et.setTextSize(TypedValue.COMPLEX_UNIT_PX, ClickGuiView.scaledTextSize(22f));
            updateAiInputBackground(et);
        } catch (Throwable ignored) {}
    }

    private static void updateAiInputBackground(EditText et) {
        if (et == null) return;
        try {
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(ClickGuiView.inputBgColorValue());
            bg.setCornerRadius(ClickGuiView.scaledTextSize(16f));
            int stroke = ClickGuiView.themeStroke();
            if (et.isFocused() || et.getText().length() > 0) {
                int acc = ClickGuiView.accentColor();
                stroke = Color.argb(150, Color.red(acc), Color.green(acc), Color.blue(acc));
            }
            bg.setStroke(2, stroke);
            et.setBackground(bg);
            et.setPadding(26, 0, 26, 0);
        } catch (Throwable ignored) {}
    }

    /** 统一所有输入框的光标/选择手柄为主题强调色，并确保光标显示闪烁。 */
    private static void tintInputCursor(EditText et, int accent) {
        if (et == null) return;
        try {
            et.setCursorVisible(true);
            et.setHighlightColor(Color.argb(70, Color.red(accent), Color.green(accent), Color.blue(accent)));
            if (Build.VERSION.SDK_INT >= 29) {
                Drawable cur = et.getTextCursorDrawable();
                if (cur == null) {
                    GradientDrawable g = new GradientDrawable();
                    g.setColor(accent);
                    g.setSize(3, Math.max(28, et.getLineHeight()));
                    cur = g;
                } else {
                    cur = cur.mutate();
                    cur.setTint(accent);
                }
                et.setTextCursorDrawable(cur);
                Drawable h = et.getTextSelectHandle();
                if (h != null) { h = h.mutate(); h.setTint(accent); et.setTextSelectHandle(h); }
                Drawable hl = et.getTextSelectHandleLeft();
                if (hl != null) { hl = hl.mutate(); hl.setTint(accent); et.setTextSelectHandleLeft(hl); }
                Drawable hr = et.getTextSelectHandleRight();
                if (hr != null) { hr = hr.mutate(); hr.setTint(accent); et.setTextSelectHandleRight(hr); }
            }
        } catch (Throwable ignored) {}
    }

    private static void hideKeyboard(Activity host, EditText hiddenInput) {
        InputMethodManager imm = (InputMethodManager) host.getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(hiddenInput.getWindowToken(), 0);
    }
}
