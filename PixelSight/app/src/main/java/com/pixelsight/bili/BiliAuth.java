package com.pixelsight.bili;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Bilibili 网页版登录（扫码）、风控人机验证（v_voucher → 极验）与关注关系接口。
 * 只做 HTTP + Cookie 管理，不依赖任何第三方 SDK。
 */
public final class BiliAuth {
    private BiliAuth() {}

    /** 需要验证/关注的账号 UID。 */
    public static final long OWNER_UID = 3546651914406849L;

    private static final String UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";
    private static final String PREFS = "pixelsight_bili";

    private static final Map<String, String> cookies = new LinkedHashMap<>();
    private static boolean loaded = false;
    private static Context appCtx;
    private static volatile String lastHeaderVoucher = null;

    public static class HttpResult {
        public int status;
        public String body = "";
        public Map<String, String> headers = new HashMap<>();
    }

    public static synchronized void init(Context ctx) {
        if (loaded) return;
        if (ctx != null) appCtx = ctx.getApplicationContext();
        loaded = true;
        try {
            if (appCtx != null) {
                SharedPreferences sp = appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
                String raw = sp.getString("cookies", "");
                if (raw != null && !raw.isEmpty()) {
                    JSONObject jo = new JSONObject(raw);
                    java.util.Iterator<String> it = jo.keys();
                    while (it.hasNext()) {
                        String k = it.next();
                        cookies.put(k, jo.optString(k, ""));
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    public static synchronized void saveCookies() {
        try {
            if (appCtx == null) return;
            JSONObject jo = new JSONObject();
            for (Map.Entry<String, String> e : cookies.entrySet()) jo.put(e.getKey(), e.getValue());
            appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putString("cookies", jo.toString()).apply();
        } catch (Throwable ignored) {}
    }

    public static synchronized void clearCookies() {
        cookies.clear();
        lastHeaderVoucher = null;
        saveCookies();
    }

    /** 保存当前待扫码的二维码，预览壳/应用被后台回收后可以继续轮询同一张码。 */
    public static synchronized void savePendingQr(String url, String key) {
        try {
            if (appCtx == null) return;
            appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putString("pending_qr_url", url == null ? "" : url)
                    .putString("pending_qr_key", key == null ? "" : key)
                    .putLong("pending_qr_at", System.currentTimeMillis())
                    .apply();
        } catch (Throwable ignored) {}
    }

    /** 返回 {url, key}；不存在或超过有效期返回 null。 */
    public static synchronized String[] getPendingQr(long maxAgeMs) {
        try {
            if (appCtx == null) return null;
            SharedPreferences sp = appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            String url = sp.getString("pending_qr_url", "");
            String key = sp.getString("pending_qr_key", "");
            long at = sp.getLong("pending_qr_at", 0L);
            if (url == null || url.isEmpty() || key == null || key.isEmpty()) return null;
            if (at <= 0L || System.currentTimeMillis() - at > maxAgeMs) return null;
            return new String[]{url, key};
        } catch (Throwable t) {
            return null;
        }
    }

    public static synchronized void clearPendingQr() {
        try {
            if (appCtx == null) return;
            appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .remove("pending_qr_url").remove("pending_qr_key").remove("pending_qr_at").apply();
        } catch (Throwable ignored) {}
    }

    /** 是否已有完整的登录 Cookie（扫码成功后会写入）。 */
    public static synchronized boolean hasLoginCookies() {
        String sess = cookies.get("SESSDATA");
        String uid = cookies.get("DedeUserID");
        return sess != null && !sess.isEmpty() && uid != null && !uid.isEmpty();
    }

    /** 标记一次登录校验会话正在进行，进程被回收后重新打开可以直接继续校验。 */
    public static synchronized void markSessionActive() {
        try {
            if (appCtx == null) return;
            appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putBoolean("session_active", true).apply();
        } catch (Throwable ignored) {}
    }

    public static synchronized boolean isSessionActive() {
        try {
            if (appCtx == null) return false;
            return appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getBoolean("session_active", false);
        } catch (Throwable t) {
            return false;
        }
    }

    public static synchronized void clearSessionActive() {
        try {
            if (appCtx == null) return;
            appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().remove("session_active").apply();
        } catch (Throwable ignored) {}
    }

    /** 一次性强制重新登录：同一 token 只生效一次，之后恢复正常会话持久化。 */
    public static synchronized boolean consumeForceReloginOnce(String token) {
        try {
            if (appCtx == null) return false;
            SharedPreferences sp = appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            if (token != null && token.equals(sp.getString("force_relogin_token", ""))) return false;
            sp.edit().putString("force_relogin_token", token == null ? "" : token).apply();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 只清掉上一轮登录态，保留 buvid3/buvid4 等设备指纹，降低重新扫码时的风控概率。 */
    public static synchronized void resetLoginSession() {
        String[] keys = {
                "DedeUserID", "DedeUserID__ckMd5", "SESSDATA", "bili_jct", "sid",
                "refresh_token", "x-bili-gaia-vtoken"
        };
        for (String k : keys) cookies.remove(k);
        lastHeaderVoucher = null;
        saveCookies();
        clearSessionActive();
    }

    /** 风控/验证码相关错误码。 */
    public static boolean isRiskCode(int code) {
        return code == -352 || code == -412;
    }

    public static synchronized String cookieHeader() {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : cookies.entrySet()) {
            if (e.getValue() == null || e.getValue().isEmpty()) continue;
            if (sb.length() > 0) sb.append("; ");
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.toString();
    }

    public static synchronized String cookie(String name) {
        return cookies.get(name);
    }

    private static synchronized void absorbCookies(HttpResult r) {
        if (r == null || r.headers == null) return;
        for (Map.Entry<String, String> e : r.headers.entrySet()) {
            String k = e.getKey();
            if (k == null || !k.equalsIgnoreCase("set-cookie")) continue;
            String v = e.getValue();
            if (v == null) continue;
            // 一条 Set-Cookie 可能被合并成逗号分隔（少见），逐段按 name=value 解析
            String[] parts = v.split(";");
            if (parts.length == 0) continue;
            String nv = parts[0].trim();
            int eq = nv.indexOf('=');
            if (eq <= 0) continue;
            String name = nv.substring(0, eq).trim();
            String value = nv.substring(eq + 1).trim();
            boolean expired = false;
            for (int i = 1; i < parts.length; i++) {
                String p = parts[i].trim().toLowerCase();
                if (p.startsWith("max-age=0")) expired = true;
            }
            if (expired || value.isEmpty() || "deleted".equalsIgnoreCase(value)) {
                cookies.remove(name);
            } else {
                cookies.put(name, value);
            }
        }
        saveCookies();
    }

    private static synchronized HttpResult request(String method, String url, String formBody, boolean withCookies) throws Exception {
        lastHeaderVoucher = null;
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(12000);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", UA);
        conn.setRequestProperty("Accept", "application/json, text/plain, */*");
        conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9");
        conn.setRequestProperty("Referer", "https://www.bilibili.com/");
        conn.setRequestProperty("Origin", "https://www.bilibili.com");
        if (withCookies) {
            String ck = cookieHeader();
            if (!ck.isEmpty()) conn.setRequestProperty("Cookie", ck);
        }
        if (formBody != null) {
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
            byte[] bytes = formBody.getBytes(StandardCharsets.UTF_8);
            conn.setFixedLengthStreamingMode(bytes.length);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(bytes);
            }
        }
        HttpResult r = new HttpResult();
        try {
            r.status = conn.getResponseCode();
        } catch (Throwable t) {
            r.status = 0;
        }
        Map<String, List<String>> hf = conn.getHeaderFields();
        if (hf != null) {
            for (Map.Entry<String, List<String>> e : hf.entrySet()) {
                if (e.getKey() == null || e.getValue() == null) continue;
                String key = e.getKey();
                StringBuilder joined = new StringBuilder();
                for (String s : e.getValue()) {
                    if (joined.length() > 0) joined.append(", ");
                    joined.append(s);
                }
                if (key.equalsIgnoreCase("set-cookie")) {
                    // 保留多条 Set-Cookie：用换行分隔，解析时拆开
                    StringBuilder multi = new StringBuilder();
                    for (String s : e.getValue()) {
                        if (multi.length() > 0) multi.append("\n");
                        multi.append(s);
                    }
                    r.headers.put("set-cookie", multi.toString());
                    continue;
                }
                r.headers.put(key.toLowerCase(), joined.toString());
                if (key.equalsIgnoreCase("x-bili-gaia-vvoucher")) {
                    lastHeaderVoucher = joined.toString().trim();
                }
            }
        }
        InputStream in = null;
        try {
            in = r.status >= 200 && r.status < 400 ? conn.getInputStream() : conn.getErrorStream();
            if (in != null) {
                StringBuilder sb = new StringBuilder();
                try (BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) sb.append(line);
                }
                r.body = sb.toString();
            }
        } catch (Throwable ignored) {
        } finally {
            try { if (in != null) in.close(); } catch (Throwable ignored) {}
            conn.disconnect();
        }
        // 多行 Set-Cookie 逐条吸收
        String sc = r.headers.get("set-cookie");
        if (sc != null && sc.contains("\n")) {
            for (String one : sc.split("\n")) {
                HttpResult single = new HttpResult();
                single.headers.put("set-cookie", one);
                absorbCookies(single);
            }
        } else {
            absorbCookies(r);
        }
        return r;
    }

    private static String enc(String s) throws Exception {
        return URLEncoder.encode(s == null ? "" : s, "UTF-8");
    }

    /** 预取基础 Cookie（buvid3/buvid4），降低风控概率。 */
    public static synchronized void prime() {
        try {
            HttpResult r = request("GET", "https://api.bilibili.com/x/frontend/finger/spi", null, true);
            JSONObject jo = new JSONObject(r.body);
            JSONObject d = jo.optJSONObject("data");
            if (d != null) {
                String b3 = d.optString("b_3", "");
                String b4 = d.optString("b_4", "");
                if (!b3.isEmpty()) cookies.put("buvid3", b3);
                if (!b4.isEmpty()) cookies.put("buvid4", b4);
                saveCookies();
            }
        } catch (Throwable ignored) {}
    }

    /** 申请二维码：返回根对象，data.url 用于生成二维码，data.qrcode_key 用于轮询。 */
    public static JSONObject generateQr() throws Exception {
        if (cookie("buvid3") == null) prime();
        HttpResult r = request("GET",
                "https://passport.bilibili.com/x/passport-login/web/qrcode/generate?source=main-fe-header",
                null, true);
        return new JSONObject(r.body);
    }

    /** 轮询扫码状态；成功时 data.code == 0，data.url 带登录 Cookie 参数。 */
    public static JSONObject pollQr(String key, String gaiaVtoken) throws Exception {
        String url = "https://passport.bilibili.com/x/passport-login/web/qrcode/poll?qrcode_key=" + enc(key)
                + "&source=main-fe-header";
        if (gaiaVtoken != null && !gaiaVtoken.isEmpty()) url += "&gaia_vtoken=" + enc(gaiaVtoken);
        HttpResult r = request("GET", url, null, true);
        return new JSONObject(r.body);
    }

    /** 扫码成功：把 data.url 里的查询参数写入 Cookie（DedeUserID/SESSDATA/bili_jct 等）。 */
    public static synchronized void absorbQrSuccess(JSONObject data) {
        if (data == null) return;
        try {
            String u = data.optString("url", "");
            if (u != null && u.contains("?")) {
                String q = u.substring(u.indexOf('?') + 1);
                int hash = q.indexOf('#');
                if (hash >= 0) q = q.substring(0, hash);
                for (String pair : q.split("&")) {
                    int eq = pair.indexOf('=');
                    if (eq <= 0) continue;
                    String k = URLDecoder.decode(pair.substring(0, eq), "UTF-8");
                    // 保留 URL 里的原始编码值（尤其是 SESSDATA 里的 %2C）；
                    // 如果 Set-Cookie 已经写入了同名 Cookie，以 Set-Cookie 为准。
                    String v = pair.substring(eq + 1);
                    if (k.equals("DedeUserID") || k.equals("DedeUserID__ckMd5") || k.equals("SESSDATA")
                            || k.equals("bili_jct") || k.equals("sid")) {
                        if (!cookies.containsKey(k)) cookies.put(k, v);
                    }
                }
            }
            String rt = data.optString("refresh_token", "");
            if (rt != null && !rt.isEmpty()) cookies.put("refresh_token", rt);
            saveCookies();
        } catch (Throwable ignored) {}
    }

    /** 从响应里提取风控 v_voucher（响应头或 data.v_voucher）；没有返回 null。 */
    public static String extractVoucher(JSONObject body) {
        if (body == null) return null;
        JSONObject d = body.optJSONObject("data");
        if (d != null) {
            String v = d.optString("v_voucher", "");
            if (v != null && !v.isEmpty()) return v;
        }
        if (lastHeaderVoucher != null && !lastHeaderVoucher.isEmpty()) return lastHeaderVoucher;
        return null;
    }

    /** 从 v_voucher 申请极验参数：data.token / data.geetest.gt / data.geetest.challenge。 */
    public static JSONObject registerCaptcha(String voucher) throws Exception {
        StringBuilder body = new StringBuilder();
        body.append("v_voucher=").append(enc(voucher));
        String csrf = cookie("bili_jct");
        if (csrf != null && !csrf.isEmpty()) body.append("&csrf=").append(enc(csrf));
        HttpResult r = request("POST", "https://api.bilibili.com/x/gaia-vgate/v1/register", body.toString(), true);
        return new JSONObject(r.body);
    }

    /** 提交极验结果换取 grisk_id（同时写入 x-bili-gaia-vtoken Cookie）。 */
    public static JSONObject validateCaptcha(String token, String challenge, String validate, String seccode) throws Exception {
        StringBuilder body = new StringBuilder();
        body.append("token=").append(enc(token))
                .append("&challenge=").append(enc(challenge))
                .append("&validate=").append(enc(validate))
                .append("&seccode=").append(enc(seccode));
        String csrf = cookie("bili_jct");
        if (csrf != null && !csrf.isEmpty()) body.append("&csrf=").append(enc(csrf));
        HttpResult r = request("POST", "https://api.bilibili.com/x/gaia-vgate/v1/validate", body.toString(), true);
        JSONObject jo = new JSONObject(r.body);
        if (jo.optInt("code", -1) == 0) {
            JSONObject d = jo.optJSONObject("data");
            String gid = d != null ? d.optString("grisk_id", "") : "";
            if (gid != null && !gid.isEmpty()) {
                cookies.put("x-bili-gaia-vtoken", gid);
                saveCookies();
            }
        }
        return jo;
    }

    /** 账号信息（校验登录态 + 昵称）。 */
    public static JSONObject nav() throws Exception {
        HttpResult r = request("GET", "https://api.bilibili.com/x/web-interface/nav", null, true);
        return new JSONObject(r.body);
    }

    public static long currentUid() {
        try {
            String v = cookie("DedeUserID");
            if (v != null && !v.isEmpty()) return Long.parseLong(v.trim());
        } catch (Throwable ignored) {}
        return -1L;
    }

    /**
     * 查询与目标账号的关系属性：0 未关注，2 已关注，6 互粉，-1 查询失败。
     * 若触发风控，extractVoucher 可从返回 null 时保留的 lastHeaderVoucher 获取（这里返回 -2 表示风控）。
     */
    public static int relationAttribute(long fid, String gaiaVtoken) throws Exception {
        String url = "https://api.bilibili.com/x/relation?fid=" + fid;
        if (gaiaVtoken != null && !gaiaVtoken.isEmpty()) url += "&gaia_vtoken=" + enc(gaiaVtoken);
        HttpResult r = request("GET", url, null, true);
        JSONObject jo = new JSONObject(r.body);
        int code = jo.optInt("code", -1);
        if (code != 0) {
            if (code == -352 || code == -412) return -2;
            return -1;
        }
        JSONObject d = jo.optJSONObject("data");
        return d != null ? d.optInt("attribute", 0) : 0;
    }

    public static boolean isFollowing(long fid, String gaiaVtoken) throws Exception {
        int attr = relationAttribute(fid, gaiaVtoken);
        return attr == 2 || attr == 6;
    }

    /** 关注目标账号：act=1, re_src=11, csrf=bili_jct。 */
    public static JSONObject follow(long fid, String gaiaVtoken) throws Exception {
        String csrf = cookie("bili_jct");
        StringBuilder body = new StringBuilder();
        body.append("fid=").append(fid).append("&act=1&re_src=11");
        if (csrf != null && !csrf.isEmpty()) body.append("&csrf=").append(enc(csrf));
        String url = "https://api.bilibili.com/x/relation/modify";
        if (gaiaVtoken != null && !gaiaVtoken.isEmpty()) url += "?gaia_vtoken=" + enc(gaiaVtoken);
        HttpResult r = request("POST", url, body.toString(), true);
        return new JSONObject(r.body);
    }
}
