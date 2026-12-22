package com.pixelsight.gui;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.TextView;

import com.pixelsight.bili.BiliAuth;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 面板右侧 2/3 的 B 站扫码登录 / 人机验证 / 账号校验 / 一键激活界面。
 * 登录页和验证码页都运行在 WebView 里（动画用开源 anime.js，二维码用 qrcodejs），
 * 网络与 Cookie 全部走 {@link BiliAuth}，不依赖任何外部本地端口。
 */
public class PanelAuthView extends FrameLayout {

    private static final String PREVIEW_BASE = "http://127.0.0.1:8011/uploads/";
    private static final String LOGIN_BASE_URL = "https://passport.bilibili.com/";
    private static final String CAPTCHA_BASE_URL = "https://www.bilibili.com/";

    private static final int STATE_LOADING = 0;
    private static final int STATE_QR = 1;
    private static final int STATE_CHECKING = 2;
    private static final int STATE_NEED_ACTIVATE = 3;
    private static final int STATE_FOLLOWING = 4;
    private static final int STATE_NEXT = 5;
    private static final int STATE_ERROR = 6;
    private static final int STATE_ERROR_CHECK = 7;

    private interface RiskResolution {
        void onSuccess(String griskId);
        void onRetry();
        void onFailure(String message);
    }

    /** 登录与账号校验完成，通知宿主切到真正的主面板。 */
    public interface Listener {
        void onAuthCompleted();
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService pool = Executors.newCachedThreadPool();
    private final WebView loginWeb;
    private final WebView captchaWeb;
    private final TextView fallback;

    private volatile Listener listener = null;
    private volatile boolean alive = true;
    private boolean cleaned = false;
    private volatile int flowGen = 0;
    private volatile boolean pollRunning = false;
    private volatile int state = STATE_LOADING;
    private volatile String gaiaVtoken = null;
    /** 启动时已有本地登录 Cookie：后台静默校验并自动关注，不显示扫码/校验/失败面板。 */
    private volatile boolean silentFlow = false;
    /** 此前是否已成功激活过（进入过主面板）；校验接口异常时兜底放行，避免卡在登录页导致悬浮球出不来。 */
    private volatile boolean activatedBefore = false;
    private volatile int silentCheckAttempt = 0;
    private volatile boolean enteredMain = false;

    /** 登录用户信息缓存：供悬浮窗左下角头像与用户名显示（进程内 + prefs 持久化）。 */
    public static volatile String loginUid = "", loginUname = "", loginFace = "";

    private volatile String loginHtml = null;
    private volatile String captchaHtml = null;
    private volatile boolean loginPageLoaded = false;
    private volatile boolean bridgeReady = false;
    private volatile boolean fallbackShown = false;
    /** 最近一次需要同步给页面的原生状态；切回前台时重发，防止 WebView 在后台漏掉回调。 */
    private volatile String lastUiCall = null;

    private final Runnable loginWatchdog = new Runnable() {
        @Override
        public void run() {
            if (!alive || bridgeReady) return;
            showFallback("登录页未能启动，点击重试");
        }
    };

    private volatile boolean captchaVisible = false;
    private volatile int captchaGen = 0;
    private volatile boolean captchaPageLoaded = false;
    private volatile String captchaGt = null;
    private volatile String captchaChallenge = null;
    private volatile String captchaToken = null;
    private volatile String captchaLoadError = null;
    private RiskResolution pendingRisk = null;

    public void setListener(Listener l) {
        listener = l;
    }

    @SuppressLint("SetJavaScriptEnabled")
    public PanelAuthView(Context ctx) {
        super(ctx);
        BiliAuth.init(ctx);
        try {
            SharedPreferences sp = ctx.getSharedPreferences("pixelsight_ai", Context.MODE_PRIVATE);
            loginUid = sp.getString("login.uid", "");
            loginUname = sp.getString("login.uname", "");
            loginFace = sp.getString("login.face", "");
            activatedBefore = sp.getBoolean("auth.ok", false);
        } catch (Throwable ignored) {}
        setBackgroundColor(Color.TRANSPARENT);
        setWillNotDraw(true);
        setClickable(false);

        loginWeb = new WebView(ctx);
        configureWeb(loginWeb);
        loginWeb.setBackgroundColor(Color.TRANSPARENT);
        loginWeb.addJavascriptInterface(new LoginBridge(), "Android");
        loginWeb.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                if (!alive) return;
                if (url != null && url.startsWith("about:")) return;
                loginPageLoaded = true;
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return true;
            }
        });
        addView(loginWeb, new FrameLayout.LayoutParams(-1, -1));

        captchaWeb = new WebView(ctx);
        configureWeb(captchaWeb);
        captchaWeb.setBackgroundColor(Color.TRANSPARENT);
        captchaWeb.addJavascriptInterface(new CaptchaBridge(), "CaptchaAndroid");
        captchaWeb.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                if (!alive || !captchaVisible) return;
                if (url != null && url.startsWith("about:")) return;
                captchaPageLoaded = true;
                final String err = captchaLoadError;
                if (err != null && !err.isEmpty()) {
                    js(captchaWeb, "window.CaptchaUI&&CaptchaUI.error(" + quote(err) + ")");
                    return;
                }
                final String gt = captchaGt;
                final String challenge = captchaChallenge;
                if (gt != null && !gt.isEmpty() && challenge != null && !challenge.isEmpty()) {
                    js(captchaWeb, "window.CaptchaUI&&CaptchaUI.start("
                            + quote(gt) + "," + quote(challenge) + ")");
                }
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return true;
            }
        });
        captchaWeb.setVisibility(GONE);
        addView(captchaWeb, new FrameLayout.LayoutParams(-1, -1));

        fallback = new TextView(ctx);
        fallback.setTextColor(Color.parseColor("#18191C"));
        fallback.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        fallback.setGravity(Gravity.CENTER);
        fallback.setPadding(20, 20, 20, 20);
        GradientDrawable fb = new GradientDrawable();
        fb.setColor(Color.argb(238, 255, 255, 255));
        fb.setCornerRadius(30f);
        fallback.setBackground(fb);
        fallback.setVisibility(GONE);
        fallback.setOnClickListener(v -> {
            if (!alive) return;
            hideFallback();
            reloadLoginPage();
        });
        addView(fallback, new FrameLayout.LayoutParams(-1, -1));

        loadPages(0);
    }

    @SuppressLint("SetJavaScriptEnabled")
    private static void configureWeb(WebView web) {
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setDisplayZoomControls(false);
        s.setTextZoom(100);
        s.setMediaPlaybackRequiresUserGesture(true);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        web.setVerticalScrollBarEnabled(false);
        web.setHorizontalScrollBarEnabled(false);
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
    }

    /**
     * 直接按面板几何手工布局子视图：登录页只占面板右侧 2/3，
     * 避免依赖 onSizeChanged 里改 LayoutParams 触发二次布局的时序。
     */
    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        int vw = right - left;
        int vh = bottom - top;
        if (vw <= 0 || vh <= 0) return;
        float curW = vw * 0.78f * 0.7f;
        float curH = vh * 0.90f * 0.7f;
        float panelLeft = (vw - curW) / 2f;
        float panelTop = (vh - curH) / 2f;
        int l = Math.round(panelLeft + curW / 3f);
        int t = Math.round(panelTop);
        int r = Math.min(vw, Math.round(panelLeft + curW));
        int b = Math.min(vh, Math.round(panelTop + curH));
        if (r <= l) r = Math.min(vw, l + 1);
        if (b <= t) b = Math.min(vh, t + 1);
        loginWeb.layout(l, t, r, b);
        int ix = Math.round((r - l) * 0.07f);
        int iy = Math.round((b - t) * 0.10f);
        fallback.layout(l + ix, t + iy, Math.max(l + ix + 1, r - ix), Math.max(t + iy + 1, b - iy));
        captchaWeb.layout(0, 0, vw, vh);
    }

    @Override
    protected void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        // 预览壳声明了 configChanges=uiMode，不会重建 Activity；系统深浅切换时主动重算主题。
        ClickGuiView.reloadAppearanceFromPrefs();
        NewImagePanelView.invalidateInstance();
        pushThemeToPage();
    }

    @Override
    public void onWindowFocusChanged(boolean hasWindowFocus) {
        super.onWindowFocusChanged(hasWindowFocus);
        if (!hasWindowFocus || !alive) return;
        // 从哔哩哔哩客户端扫码确认后切回应用，重发最近的原生状态，
        // 避免 WebView 在后台期间错过 onLoginSuccess / 校验结果回调。
        main.postDelayed(() -> {
            if (!alive) return;
            String call = lastUiCall;
            if (call != null && state != STATE_LOADING && state != STATE_QR && state != STATE_FOLLOWING) {
                js(loginWeb, call);
            }
        }, 260);
    }

    private void emitState(String jsCall) {
        lastUiCall = jsCall;
        js(loginWeb, jsCall);
    }

    /** 页面就绪后决定：有登录凭证则后台静默校验；否则续用二维码或生成新二维码。 */
    private void onPageReady() {
        BiliAuth.init(getContext());
        if (BiliAuth.hasLoginCookies()) {
            final int gen = ++flowGen;
            pollRunning = false;
            gaiaVtoken = null;
            state = STATE_CHECKING;
            lastUiCall = null;
            silentFlow = true;
            silentCheckAttempt = 0;
            enteredMain = false;
            pool.execute(() -> runCheck(gen));
            return;
        }
        silentFlow = false;
        String[] pending = BiliAuth.getPendingQr(170000L);
        if (pending != null) {
            final int gen = ++flowGen;
            pollRunning = false;
            gaiaVtoken = null;
            state = STATE_QR;
            lastUiCall = null;
            js(loginWeb, "window.PanelUI&&PanelUI.onQr(" + quote(pending[0]) + ")");
            startPoll(gen, pending[1]);
            return;
        }
        restartLogin();
    }

    private void showFallback(final String message) {
        if (!alive || bridgeReady) return;
        if (Looper.myLooper() == Looper.getMainLooper()) {
            fallbackShown = true;
            fallback.setText(message);
            fallback.setVisibility(VISIBLE);
            fallback.bringToFront();
        } else {
            main.post(() -> showFallback(message));
        }
    }

    private void hideFallback() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            fallbackShown = false;
            fallback.setVisibility(GONE);
        } else {
            main.post(this::hideFallback);
        }
    }

    private void loadPages(final int attempt) {
        pool.execute(() -> {
            try {
                final String lh = buildLoginHtml();
                final String ch = buildCaptchaHtml();
                main.post(() -> {
                    if (!alive) return;
                    loginHtml = lh;
                    captchaHtml = ch;
                    if (!loginPageLoaded) loadLoginPage();
                });
            } catch (Throwable t) {
                if (!alive) return;
                if (attempt < 4) {
                    main.postDelayed(() -> { if (alive) loadPages(attempt + 1); }, 1500);
                } else {
                    main.post(() -> showFallback("登录页面加载失败，点击重试"));
                }
            }
        });
    }

    private void loadLoginPage() {
        if (!alive || loginHtml == null) return;
        loginPageLoaded = false;
        bridgeReady = false;
        loginWeb.loadDataWithBaseURL(LOGIN_BASE_URL, loginHtml, "text/html", "utf-8", null);
        main.removeCallbacks(loginWatchdog);
        main.postDelayed(loginWatchdog, 12000);
    }

    private void reloadLoginPage() {
        main.removeCallbacks(loginWatchdog);
        bridgeReady = false;
        loginPageLoaded = false;
        if (loginHtml != null) {
            loadLoginPage();
        } else {
            loadPages(0);
        }
    }

    private String buildLoginHtml() throws Exception {
        String html = readAssetText("bili_login.html");
        html = html.replace("/*__PICO_CSS__*/", readAssetText("pico.min.css"));
        html = html.replace("/*__QRCODE_JS__*/", readAssetText("qrcode.min.js"));
        html = html.replace("/*__ANIME_JS__*/", readAssetText("anime.min.js"));
        html = html.replace("/*__VIVUS_JS__*/", readAssetText("vivus.min.js"));
        return html;
    }

    private String buildCaptchaHtml() throws Exception {
        String html = readAssetText("bili_captcha.html");
        html = html.replace("/*__GEETEST_JS__*/", readAssetText("geetest.js"));
        html = html.replace("/*__ANIME_JS__*/", readAssetText("anime.min.js"));
        return html;
    }

    private String readAssetText(String name) throws Exception {
        Context ctx = getContext();
        try (InputStream in = ctx.getAssets().open(name)) {
            return readAll(in);
        } catch (Throwable ignored) {
            // 预览壳的 assets 里没有项目资源，从 8011 的 uploads 拉取；正式包只读 APK 内置资源
        }
        if (com.pixelsight.ai.AiEnv.isFormal()) {
            throw new IllegalStateException("正式包缺少内置资源：" + name);
        }
        HttpURLConnection conn = (HttpURLConnection) new URL(PREVIEW_BASE + name).openConnection();
        conn.setConnectTimeout(2500);
        conn.setReadTimeout(6000);
        try (InputStream in = conn.getInputStream()) {
            return readAll(in);
        } finally {
            conn.disconnect();
        }
    }

    private static String readAll(InputStream in) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        return new String(bos.toByteArray(), StandardCharsets.UTF_8);
    }

    private static String quote(String s) {
        return JSONObject.quote(s == null ? "" : s);
    }

    private void js(final WebView web, final String code) {
        if (!alive) return;
        if (Looper.myLooper() == Looper.getMainLooper()) {
            try { web.evaluateJavascript(code, null); } catch (Throwable ignored) {}
        } else {
            main.post(() -> {
                if (!alive) return;
                try { web.evaluateJavascript(code, null); } catch (Throwable ignored) {}
            });
        }
    }

    // ---------------------------------------------------------------------
    // JS bridge: 登录页
    // ---------------------------------------------------------------------
    public class LoginBridge {
        @JavascriptInterface
        public void ready() {
            main.post(() -> {
                if (!alive) return;
                bridgeReady = true;
                main.removeCallbacks(loginWatchdog);
                hideFallback();
                onPageReady();
            });
        }

        @JavascriptInterface
        public void refreshQr() {
            main.post(() -> {
                if (!alive) return;
                bridgeReady = true;
                hideFallback();
                BiliAuth.clearPendingQr();
                BiliAuth.clearSessionActive();
                restartLogin();
            });
        }

        @JavascriptInterface
        public void confirmActivate() {
            main.post(() -> {
                if (!alive || state != STATE_NEED_ACTIVATE) return;
                runFollow(flowGen);
            });
        }

        @JavascriptInterface
        public void retryCheck() {
            main.post(() -> {
                if (!alive) return;
                final int gen = flowGen;
                state = STATE_CHECKING;
                js(loginWeb, "window.PanelUI&&PanelUI.onRetryCheck()");
                pool.execute(() -> runCheck(gen));
            });
        }

        @JavascriptInterface
        public void exitApp() {
            main.post(() -> { if (alive) exitAppInternal(); });
        }

        @JavascriptInterface
        public String getAppearanceConfig() {
            try {
                String mode = themeModeFromPrefs();
                JSONObject o = new JSONObject();
                o.put("mode", mode);
                o.put("dark", effectiveDark(getContext(), mode));
                return o.toString();
            } catch (Throwable t) {
                return "{}";
            }
        }

        /** 启动时给页面判断走扫码登录还是后台静默校验。 */
        @JavascriptInterface
        public boolean hasLoginCookies() {
            return BiliAuth.hasLoginCookies();
        }

        /** 验证通过页点击“进入主面板”。 */
        @JavascriptInterface
        public void enterMain() {
            main.post(() -> {
                if (alive) enterMainInternal(flowGen);
            });
        }

        /** 静默校验网络失败后的手动重试。 */
        @JavascriptInterface
        public void retrySilentCheck() {
            main.post(() -> {
                if (!alive) return;
                final int gen = ++flowGen;
                pollRunning = false;
                silentFlow = true;
                silentCheckAttempt = 0;
                state = STATE_CHECKING;
                lastUiCall = null;
                pool.execute(() -> runCheck(gen));
            });
        }
    }

    // ---------------------------------------------------------------------
    // JS bridge: 人机验证页
    // ---------------------------------------------------------------------
    public class CaptchaBridge {
        @JavascriptInterface
        public void submit(final String challenge, final String validate, final String seccode) {
            main.post(() -> {
                if (!alive || !captchaVisible) return;
                final int cg = captchaGen;
                final String token = captchaToken;
                final String ch = challenge;
                final String val = validate;
                final String sec = seccode;
                pool.execute(() -> {
                    try {
                        JSONObject r = BiliAuth.validateCaptcha(token, ch, val, sec);
                        if (!alive || cg != captchaGen) return;
                        int code = r.optInt("code", -1);
                        JSONObject d = r.optJSONObject("data");
                        String gid = d != null ? d.optString("grisk_id", "") : "";
                        boolean valid = code == 0 && d != null
                                && d.optInt("is_valid", 1) == 1 && !gid.isEmpty();
                        final String msg = r.optString("message", "验证未通过，请重试");
                        main.post(() -> {
                            if (!alive || cg != captchaGen) return;
                            if (valid) {
                                js(captchaWeb, "window.CaptchaUI&&CaptchaUI.success()");
                                final RiskResolution pr = pendingRisk;
                                pendingRisk = null;
                                main.postDelayed(() -> {
                                    if (alive && cg == captchaGen) hideCaptchaOverlay();
                                }, 620);
                                if (pr != null) pr.onSuccess(gid);
                            } else {
                                js(captchaWeb, "window.CaptchaUI&&CaptchaUI.error(" + quote(msg) + ")");
                            }
                        });
                    } catch (Throwable t) {
                        main.post(() -> {
                            if (!alive || cg != captchaGen) return;
                            js(captchaWeb, "window.CaptchaUI&&CaptchaUI.error(" + quote("验证失败，请检查网络后重试") + ")");
                        });
                    }
                });
            });
        }

        @JavascriptInterface
        public void retry() {
            main.post(() -> {
                if (!alive || !captchaVisible) return;
                final RiskResolution pr = pendingRisk;
                pendingRisk = null;
                captchaGen++;
                hideCaptchaOverlay();
                if (pr != null) pr.onRetry();
            });
        }

        @JavascriptInterface
        public void cancel() {
            main.post(() -> {
                if (!alive || !captchaVisible) return;
                final RiskResolution pr = pendingRisk;
                pendingRisk = null;
                captchaGen++;
                hideCaptchaOverlay();
                if (pr != null) pr.onFailure("已取消人机验证");
            });
        }
    }

    // ---------------------------------------------------------------------
    // 主题同步
    // ---------------------------------------------------------------------
    private static boolean systemDark(Context ctx) {
        try {
            int ui = ctx.getResources().getConfiguration().uiMode
                    & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
            return ui != android.content.res.Configuration.UI_MODE_NIGHT_NO;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean effectiveDark(Context ctx, String mode) {
        if ("dark".equals(mode) || "saver".equals(mode)) return true;
        if ("light".equals(mode)) return false;
        return systemDark(ctx);
    }

    private String themeModeFromPrefs() {
        String mode = "system";
        try {
            SharedPreferences sp = getContext().getSharedPreferences("pixelsight_ai", Context.MODE_PRIVATE);
            String stored = sp.getString("oc.appearanceMode", null);
            if (stored == null) {
                if (sp.contains("app_mode")) {
                    int old = sp.getInt("app_mode", 0);
                    stored = old == 0 ? "system" : old == 1 ? "light" : old == 3 ? "saver" : "dark";
                } else {
                    stored = "system";
                }
            }
            if ("system".equals(stored) || "light".equals(stored)
                    || "dark".equals(stored) || "saver".equals(stored)) {
                mode = stored;
            }
        } catch (Throwable ignored) {}
        return mode;
    }

    private void pushThemeToPage() {
        try {
            String mode = themeModeFromPrefs();
            boolean dark = effectiveDark(getContext(), mode);
            js(loginWeb, "window.PanelUI&&PanelUI.onThemeChange("
                    + (dark ? "true" : "false") + "," + quote(mode) + ")");
        } catch (Throwable ignored) {}
    }

    // ---------------------------------------------------------------------
    // 登录流程
    // ---------------------------------------------------------------------
    private void restartLogin() {
        final int gen = ++flowGen;
        pollRunning = false;
        gaiaVtoken = null;
        silentFlow = false;
        silentCheckAttempt = 0;
        enteredMain = false;
        state = STATE_LOADING;
        lastUiCall = null;
        BiliAuth.clearPendingQr();
        if (pendingRisk != null) {
            pendingRisk = null;
            captchaGen++;
            hideCaptchaOverlay();
        }
        BiliAuth.init(getContext());
        js(loginWeb, "window.PanelUI&&PanelUI.onLoading&&PanelUI.onLoading()");
        pool.execute(() -> {
            if (!alive || gen != flowGen) return;
            BiliAuth.resetLoginSession();
            doGenerateQr(gen);
        });
    }

    private void doGenerateQr(final int gen) {
        if (!alive || gen != flowGen) return;
        try {
            JSONObject r = BiliAuth.generateQr();
            if (!alive || gen != flowGen) return;
            int code = r.optInt("code", -1);
            if (code == 0) {
                JSONObject d = r.optJSONObject("data");
                final String url = d != null ? d.optString("url", "") : "";
                final String key = d != null ? d.optString("qrcode_key", "") : "";
                if (url.isEmpty() || key.isEmpty()) {
                    postError(gen, "二维码生成失败，请重试");
                    return;
                }
                state = STATE_QR;
                lastUiCall = null;
                BiliAuth.savePendingQr(url, key);
                main.post(() -> {
                    if (!alive || gen != flowGen) return;
                    js(loginWeb, "window.PanelUI&&PanelUI.onQr(" + quote(url) + ")");
                    startPoll(gen, key);
                });
            } else if (BiliAuth.isRiskCode(code)) {
                final String voucher = BiliAuth.extractVoucher(r);
                main.post(() -> {
                    if (!alive || gen != flowGen) return;
                    handleRisk(gen, voucher, new RiskResolution() {
                        @Override public void onSuccess(String gid) {
                            if (!alive || gen != flowGen) return;
                            gaiaVtoken = gid;
                            pool.execute(() -> doGenerateQr(gen));
                        }
                        @Override public void onRetry() {
                            if (!alive || gen != flowGen) return;
                            pool.execute(() -> doGenerateQr(gen));
                        }
                        @Override public void onFailure(String message) {
                            postError(gen, message);
                        }
                    });
                });
            } else {
                postError(gen, r.optString("message", "二维码生成失败，请重试"));
            }
        } catch (Throwable t) {
            postError(gen, "网络连接失败，请检查网络后重试");
        }
    }

    private void startPoll(final int gen, final String key) {
        pollRunning = false;
        pollRunning = true;
        Thread t = new Thread(() -> {
            int failures = 0;
            while (alive && pollRunning && gen == flowGen) {
                try {
                    Thread.sleep(1500);
                } catch (InterruptedException e) {
                    break;
                }
                if (!alive || !pollRunning || gen != flowGen) break;
                try {
                    JSONObject r = BiliAuth.pollQr(key, gaiaVtoken);
                    if (!alive || !pollRunning || gen != flowGen) break;
                    failures = 0;
                    int code = r.optInt("code", -1);
                    if (code == 0) {
                        JSONObject d = r.optJSONObject("data");
                        int dc = d != null ? d.optInt("code", -1) : -1;
                        if (dc == 0) {
                            pollRunning = false;
                            BiliAuth.absorbQrSuccess(d);
                            BiliAuth.clearPendingQr();
                            BiliAuth.markSessionActive();
                            main.post(() -> {
                                if (alive && gen == flowGen) onLoginSuccess(gen);
                            });
                            break;
                        } else if (dc == 86038) {
                            pollRunning = false;
                            BiliAuth.clearPendingQr();
                            main.post(() -> {
                                if (alive && gen == flowGen) {
                                    state = STATE_ERROR;
                                    emitState("window.PanelUI&&PanelUI.onExpired()");
                                }
                            });
                            break;
                        } else if (dc == 86090) {
                            main.post(() -> {
                                if (alive && gen == flowGen) {
                                    js(loginWeb, "window.PanelUI&&PanelUI.onScanned()");
                                }
                            });
                        } else if (dc != 86101) {
                            pollRunning = false;
                            String msg = d != null && !d.optString("message", "").isEmpty()
                                    ? d.optString("message", "") : "扫码登录失败，请重试";
                            postError(gen, msg);
                            break;
                        }
                    } else if (BiliAuth.isRiskCode(code)) {
                        final String voucher = BiliAuth.extractVoucher(r);
                        pollRunning = false;
                        main.post(() -> {
                            if (!alive || gen != flowGen) return;
                            handleRisk(gen, voucher, new RiskResolution() {
                                @Override public void onSuccess(String gid) {
                                    if (!alive || gen != flowGen) return;
                                    gaiaVtoken = gid;
                                    main.post(() -> {
                                        if (alive && gen == flowGen) startPoll(gen, key);
                                    });
                                }
                                @Override public void onRetry() {
                                    if (!alive || gen != flowGen) return;
                                    main.post(() -> {
                                        if (alive && gen == flowGen) startPoll(gen, key);
                                    });
                                }
                                @Override public void onFailure(String message) {
                                    postError(gen, message);
                                }
                            });
                        });
                        break;
                    } else {
                        pollRunning = false;
                        postError(gen, r.optString("message", "扫码登录失败，请重试"));
                        break;
                    }
                } catch (Throwable e) {
                    failures++;
                    if (failures >= 4) {
                        pollRunning = false;
                        postError(gen, "网络连接失败，请检查网络后重试");
                        break;
                    }
                    try {
                        Thread.sleep(1200);
                    } catch (InterruptedException ie) {
                        break;
                    }
                }
            }
        }, "bili-qr-poll");
        t.start();
    }

    private void onLoginSuccess(final int gen) {
        if (!alive || gen != flowGen) return;
        pollRunning = false;
        state = STATE_CHECKING;
        silentFlow = false;
        BiliAuth.markSessionActive();
        emitState("window.PanelUI&&PanelUI.onLoginSuccess()");
        pool.execute(() -> runCheck(gen));
    }

    private void runCheck(final int gen) {
        if (!alive || gen != flowGen) return;
        try {
            JSONObject nav = BiliAuth.nav();
            if (!alive || gen != flowGen) return;
            int code = nav.optInt("code", -1);
            if (BiliAuth.isRiskCode(code)) {
                requestRisk(gen, BiliAuth.extractVoucher(nav), new RiskResolution() {
                    @Override public void onSuccess(String gid) {
                        if (!alive || gen != flowGen) return;
                        gaiaVtoken = gid;
                        pool.execute(() -> runCheck(gen));
                    }
                    @Override public void onRetry() {
                        if (!alive || gen != flowGen) return;
                        pool.execute(() -> runCheck(gen));
                    }
                    @Override public void onFailure(String message) {
                        enterOrError(gen, message);
                    }
                });
                return;
            }
            if (code != 0) {
                if (silentFlow) handleSilentInvalid(gen);
                else postCheckError(gen, "登录状态已失效，请重新登录");
                return;
            }
            JSONObject d = nav.optJSONObject("data");
            boolean isLogin = d != null && d.optBoolean("isLogin", false);
            long uid = d != null ? d.optLong("mid", -1) : -1;
            String uname = d != null ? d.optString("uname", "") : "";
            String face = d != null ? d.optString("face", "") : "";
            if (face.startsWith("//")) face = "https:" + face;
            else if (face.startsWith("http://")) face = "https://" + face.substring(7);
            if (!isLogin || uid <= 0) {
                if (silentFlow) handleSilentInvalid(gen);
                else postCheckError(gen, "登录状态已失效，请重新登录");
                return;
            }
            if (uid == BiliAuth.OWNER_UID) {
                if (silentFlow) enterMainInternal(gen);
                else postCheckResult(gen, resultJson("next", uid, uname, face, true, "已确认目标账号本人"));
                return;
            }
            int attr = BiliAuth.relationAttribute(BiliAuth.OWNER_UID, gaiaVtoken);
            if (!alive || gen != flowGen) return;
            if (attr == -2) {
                requestRisk(gen, BiliAuth.extractVoucher(null), new RiskResolution() {
                    @Override public void onSuccess(String gid) {
                        if (!alive || gen != flowGen) return;
                        gaiaVtoken = gid;
                        pool.execute(() -> runCheck(gen));
                    }
                    @Override public void onRetry() {
                        if (!alive || gen != flowGen) return;
                        pool.execute(() -> runCheck(gen));
                    }
                    @Override public void onFailure(String message) {
                        enterOrError(gen, message);
                    }
                });
                return;
            }
            if (attr == 2 || attr == 6) {
                if (silentFlow) enterMainInternal(gen);
                else postCheckResult(gen, resultJson("next", uid, uname, face, false, "已关注目标账号，验证通过"));
            } else if (attr >= 0) {
                if (silentFlow) runSilentFollow(gen, 0);
                else postCheckResult(gen, resultJson("need_activate", uid, uname, face, false, "当前账号未关注目标账号"));
            } else if (silentFlow) {
                // 关注状态查询失败时直接尝试静默关注，不弹出失败面板。
                runSilentFollow(gen, 0);
            } else {
                // 查询失败：若当前账号就是此前已激活的账号，直接放行；否则照常报错。
                String activatedUid = "";
                try {
                    activatedUid = getContext().getSharedPreferences("pixelsight_ai", Context.MODE_PRIVATE)
                            .getString("auth.uid", "");
                } catch (Throwable ignored) {}
                if (activatedBefore && String.valueOf(uid).equals(activatedUid)) {
                    postCheckResult(gen, resultJson("next", uid, uname, face, false, "已激活过，跳过关注校验"));
                } else {
                    postCheckError(gen, "无法获取关注状态，请重试");
                }
            }
        } catch (Throwable t) {
            if (silentFlow) {
                int attempt = ++silentCheckAttempt;
                if (attempt <= 2) {
                    main.postDelayed(() -> {
                        if (alive && gen == flowGen && silentFlow) pool.execute(() -> runCheck(gen));
                    }, 900L * attempt);
                } else {
                    enterOrError(gen, "账号校验失败，请检查网络后重试");
                }
            } else {
                enterOrError(gen, "账号校验失败，请检查网络后重试");
            }
        }
    }

    /** 静默流程发现登录凭证失效：清掉本地登录态，回到扫码登录页。 */
    private void handleSilentInvalid(final int gen) {
        main.post(() -> {
            if (!alive || gen != flowGen) return;
            BiliAuth.resetLoginSession();
            BiliAuth.clearPendingQr();
            silentFlow = false;
            state = STATE_LOADING;
            lastUiCall = null;
            js(loginWeb, "window.PanelUI&&PanelUI.onNeedLogin()");
        });
    }

    /** 静默自动关注：不显示任何校验/失败面板，成功后直接进入主面板。 */
    private void runSilentFollow(final int gen, final int attempt) {
        if (!alive || gen != flowGen || !silentFlow) return;
        pool.execute(() -> {
            if (!alive || gen != flowGen || !silentFlow) return;
            try {
                JSONObject r = BiliAuth.follow(BiliAuth.OWNER_UID, gaiaVtoken);
                if (!alive || gen != flowGen || !silentFlow) return;
                int code = r.optInt("code", -1);
                String msg = r.optString("message", "");
                if (code == 0 || msg.contains("已关注")) {
                    enterMainInternal(gen);
                } else if (BiliAuth.isRiskCode(code)) {
                    final String voucher = BiliAuth.extractVoucher(r);
                    requestRisk(gen, voucher, new RiskResolution() {
                        @Override public void onSuccess(String gid) {
                            if (!alive || gen != flowGen) return;
                            gaiaVtoken = gid;
                            runSilentFollow(gen, attempt);
                        }
                        @Override public void onRetry() {
                            if (!alive || gen != flowGen) return;
                            runSilentFollow(gen, attempt);
                        }
                        @Override public void onFailure(String message) {
                            if (!alive || gen != flowGen) return;
                            enterMainInternal(gen);
                        }
                    });
                } else if (attempt < 2) {
                    main.postDelayed(() -> {
                        if (alive && gen == flowGen && silentFlow) runSilentFollow(gen, attempt + 1);
                    }, 700L);
                } else {
                    // 静默路径不弹小面板；关注失败也不阻塞进入主面板。
                    enterMainInternal(gen);
                }
            } catch (Throwable t) {
                if (attempt < 2) {
                    main.postDelayed(() -> {
                        if (alive && gen == flowGen && silentFlow) runSilentFollow(gen, attempt + 1);
                    }, 700L);
                } else {
                    enterMainInternal(gen);
                }
            }
        });
    }

    private void enterMainInternal(final int gen) {
        main.post(() -> {
            if (!alive || gen != flowGen) return;
            if (enteredMain) return;
            enteredMain = true;
            state = STATE_NEXT;
            activatedBefore = true;
            // 记住“已激活过”：下次启动即使校验接口被风控/断网，也直接放行，悬浮球能正常出现。
            try {
                getContext().getSharedPreferences("pixelsight_ai", Context.MODE_PRIVATE)
                        .edit().putBoolean("auth.ok", true).putString("auth.uid", loginUid).apply();
            } catch (Throwable ignored) {}
            Listener l = listener;
            if (l != null) l.onAuthCompleted();
        });
    }

    private void runFollow(final int gen) {
        if (!alive || gen != flowGen) return;
        state = STATE_FOLLOWING;
        emitState("window.PanelUI&&PanelUI.onActivateStart()");
        pool.execute(() -> {
            if (!alive || gen != flowGen) return;
            try {
                JSONObject r = BiliAuth.follow(BiliAuth.OWNER_UID, gaiaVtoken);
                if (!alive || gen != flowGen) return;
                int code = r.optInt("code", -1);
                String msg = r.optString("message", "");
                if (code == 0 || msg.contains("已关注")) {
                    main.post(() -> {
                        if (!alive || gen != flowGen) return;
                        state = STATE_NEXT;
                        emitState("window.PanelUI&&PanelUI.onActivateSuccess()");
                    });
                } else if (BiliAuth.isRiskCode(code)) {
                    final String voucher = BiliAuth.extractVoucher(r);
                    requestRisk(gen, voucher, new RiskResolution() {
                        @Override public void onSuccess(String gid) {
                            if (!alive || gen != flowGen) return;
                            gaiaVtoken = gid;
                            pool.execute(() -> runFollow(gen));
                        }
                        @Override public void onRetry() {
                            if (!alive || gen != flowGen) return;
                            pool.execute(() -> runFollow(gen));
                        }
                        @Override public void onFailure(String message) {
                            postActivateError(gen, message);
                        }
                    });
                } else {
                    postActivateError(gen, msg.isEmpty() ? "一键激活失败，请重试" : msg);
                }
            } catch (Throwable t) {
                postActivateError(gen, "网络连接失败，请重试");
            }
        });
    }

    private JSONObject resultJson(String stateName, long uid, String uname, String face, boolean isOwner, String message) {
        JSONObject o = new JSONObject();
        try {
            o.put("state", stateName);
            o.put("uid", String.valueOf(uid));
            o.put("uname", uname == null ? "" : uname);
            o.put("face", face == null ? "" : face);
            o.put("isOwner", isOwner);
            o.put("message", message == null ? "" : message);
        } catch (Throwable ignored) {}
        return o;
    }

    private void postCheckResult(final int gen, final JSONObject res) {
        main.post(() -> {
            if (!alive || gen != flowGen) return;
            String st = res.optString("state", "error");
            if ("next".equals(st) || "need_activate".equals(st)) cacheLoginUser(res);
            if ("next".equals(st)) state = STATE_NEXT;
            else if ("need_activate".equals(st)) state = STATE_NEED_ACTIVATE;
            else state = STATE_ERROR_CHECK;
            emitState("window.PanelUI&&PanelUI.onCheckResult(" + res.toString() + ")");
        });
    }

    /** 校验通过后把 uid/uname/face 落到静态字段与 prefs，供悬浮窗左下角直接读取。 */
    private void cacheLoginUser(JSONObject res) {
        loginUid = res.optString("uid", loginUid);
        loginUname = res.optString("uname", loginUname);
        String face = res.optString("face", loginFace);
        if (face.startsWith("//")) face = "https:" + face;
        else if (face.startsWith("http://")) face = "https://" + face.substring(7);
        loginFace = face;
        try {
            SharedPreferences sp = getContext().getSharedPreferences("pixelsight_ai", Context.MODE_PRIVATE);
            sp.edit().putString("login.uid", loginUid)
                    .putString("login.uname", loginUname)
                    .putString("login.face", loginFace)
                    .apply();
        } catch (Throwable ignored) {}
    }

    private void postCheckError(final int gen, final String message) {
        main.post(() -> {
            if (!alive || gen != flowGen) return;
            state = STATE_ERROR_CHECK;
            emitState("window.PanelUI&&PanelUI.onCheckError(" + quote(message) + ")");
        });
    }

    /** 校验链路异常时的兜底：此前已激活过就直接进主面板，否则照常报错。 */
    private void enterOrError(final int gen, final String message) {
        if (activatedBefore) { enterMainInternal(gen); return; }
        postCheckError(gen, message);
    }

    private void postActivateError(final int gen, final String message) {
        main.post(() -> {
            if (!alive || gen != flowGen) return;
            state = STATE_NEED_ACTIVATE;
            emitState("window.PanelUI&&PanelUI.onActivateError(" + quote(message) + ")");
        });
    }

    private void postError(final int gen, final String message) {
        main.post(() -> {
            if (!alive || gen != flowGen) return;
            state = STATE_ERROR;
            BiliAuth.clearPendingQr();
            emitState("window.PanelUI&&PanelUI.onError(" + quote(message) + ")");
        });
    }

    // ---------------------------------------------------------------------
    // 人机验证
    // ---------------------------------------------------------------------
    private void requestRisk(final int gen, final String voucher, final RiskResolution resolution) {
        main.post(() -> {
            if (alive && gen == flowGen) handleRisk(gen, voucher, resolution);
        });
    }

    private void handleRisk(final int gen, final String voucher, final RiskResolution resolution) {
        if (!alive || gen != flowGen) return;
        if (voucher == null || voucher.isEmpty()) {
            resolution.onFailure("风控校验失败，请重试");
            return;
        }
        pendingRisk = resolution;
        final int cg = ++captchaGen;
        captchaVisible = true;
        captchaPageLoaded = false;
        captchaGt = null;
        captchaChallenge = null;
        captchaToken = null;
        captchaLoadError = null;
        captchaWeb.setVisibility(VISIBLE);
        captchaWeb.bringToFront();

        if (captchaHtml != null) {
            loadCaptchaPage();
        } else {
            pool.execute(() -> {
                try {
                    final String html = buildCaptchaHtml();
                    main.post(() -> {
                        if (!alive) return;
                        captchaHtml = html;
                        if (cg == captchaGen && captchaVisible) loadCaptchaPage();
                    });
                } catch (Throwable t) {
                    main.post(() -> {
                        if (!alive || cg != captchaGen) return;
                        failCaptchaBeforePage("人机验证页面加载失败");
                    });
                }
            });
        }

        pool.execute(() -> {
            if (!alive || gen != flowGen || cg != captchaGen) return;
            try {
                JSONObject r = BiliAuth.registerCaptcha(voucher);
                if (!alive || gen != flowGen || cg != captchaGen) return;
                int code = r.optInt("code", -1);
                JSONObject d = r.optJSONObject("data");
                JSONObject g = d != null ? d.optJSONObject("geetest") : null;
                if (code == 0 && d != null && g != null) {
                    final String token = d.optString("token", "");
                    final String gt = g.optString("gt", "");
                    final String ch = g.optString("challenge", "");
                    if (gt.isEmpty() || ch.isEmpty()) {
                        final String msg = "人机验证参数无效，请重试";
                        main.post(() -> {
                            if (!alive || cg != captchaGen) return;
                            captchaLoadError = msg;
                            if (captchaPageLoaded) js(captchaWeb, "window.CaptchaUI&&CaptchaUI.error(" + quote(msg) + ")");
                            else failCaptchaBeforePage(msg);
                        });
                        return;
                    }
                    main.post(() -> {
                        if (!alive || gen != flowGen || cg != captchaGen) return;
                        captchaToken = token;
                        captchaGt = gt;
                        captchaChallenge = ch;
                        captchaLoadError = null;
                        if (captchaPageLoaded) {
                            js(captchaWeb, "window.CaptchaUI&&CaptchaUI.start("
                                    + quote(gt) + "," + quote(ch) + ")");
                        }
                    });
                } else {
                    final String msg = r.optString("message", "人机验证加载失败");
                    main.post(() -> {
                        if (!alive || cg != captchaGen) return;
                        captchaLoadError = msg;
                        if (captchaPageLoaded) js(captchaWeb, "window.CaptchaUI&&CaptchaUI.error(" + quote(msg) + ")");
                        else failCaptchaBeforePage(msg);
                    });
                }
            } catch (Throwable t) {
                final String msg = "人机验证加载失败，请检查网络后重试";
                main.post(() -> {
                    if (!alive || cg != captchaGen) return;
                    captchaLoadError = msg;
                    if (captchaPageLoaded) js(captchaWeb, "window.CaptchaUI&&CaptchaUI.error(" + quote(msg) + ")");
                    else failCaptchaBeforePage(msg);
                });
            }
        });
    }

    private void failCaptchaBeforePage(String msg) {
        final RiskResolution pr = pendingRisk;
        pendingRisk = null;
        captchaGen++;
        hideCaptchaOverlay();
        if (pr != null) pr.onFailure(msg);
    }

    private void loadCaptchaPage() {
        if (!alive || !captchaVisible || captchaHtml == null) return;
        captchaPageLoaded = false;
        captchaWeb.loadDataWithBaseURL(CAPTCHA_BASE_URL, captchaHtml, "text/html", "utf-8", null);
    }

    private void hideCaptchaOverlay() {
        captchaVisible = false;
        captchaPageLoaded = false;
        captchaGt = null;
        captchaChallenge = null;
        captchaToken = null;
        captchaLoadError = null;
        try {
            captchaWeb.loadUrl("about:blank");
        } catch (Throwable ignored) {}
        captchaWeb.setVisibility(GONE);
    }

    // ---------------------------------------------------------------------
    // 退出与清理
    // ---------------------------------------------------------------------
    private void exitAppInternal() {
        Context ctx = getContext();
        BiliAuth.resetLoginSession();
        BiliAuth.clearPendingQr();
        cleanup();
        if (ctx instanceof Activity) {
            Activity a = (Activity) ctx;
            a.finishAndRemoveTask();
        } else {
            android.os.Process.killProcess(android.os.Process.myPid());
        }
    }

    private void cleanup() {
        if (cleaned) return;
        cleaned = true;
        alive = false;
        flowGen++;
        pollRunning = false;
        pendingRisk = null;
        captchaGen++;
        main.removeCallbacks(loginWatchdog);
        main.removeCallbacksAndMessages(null);
        pool.shutdownNow();
        try { loginWeb.removeJavascriptInterface("Android"); } catch (Throwable ignored) {}
        try { captchaWeb.removeJavascriptInterface("CaptchaAndroid"); } catch (Throwable ignored) {}
        try { loginWeb.destroy(); } catch (Throwable ignored) {}
        try { captchaWeb.destroy(); } catch (Throwable ignored) {}
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        cleanup();
    }
}
