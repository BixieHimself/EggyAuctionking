package com.pixelsight.ai;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/** AI 提供商配置（接口 URL / 密钥 / 当前模型）与 OpenAI 兼容接口请求。 */
public class AIConfig {

    public static String apiUrl = "";
    public static String apiKey = "";
    public static String model = "";
    public static final List<String> models = new ArrayList<>();
    public static boolean loadingModels = false;
    public static int rpm = 0; // 每分钟请求上限，0 = 不限制
    /** true 时不在 URL 末尾自动补全 /v1（用户输入末尾带 # 触发）。 */
    public static boolean apiAutoV1Disabled = false;

    private static final Object rateLock = new Object();
    private static final ArrayDeque<Long> requestTimes = new ArrayDeque<>();

    private static SharedPreferences prefs;
    private static boolean loaded = false;

    public interface ModelsCallback {
        void onSuccess(List<String> modelIds);
        void onError(String message);
    }

    public interface ChatCallback {
        void onSuccess(String reply);
        void onError(String message);
    }

    public static class ChatMessage {
        public String role, content;
        public String toolCallId, toolName, toolCallsJson;
        /** 多模态透传字段：非 null 时作为 content 原样发给模型（如截图 user 消息的 JSONArray），为 null 时回退到 content 字符串。 */
        public Object contentObj;
        public ChatMessage(String role, String content) {
            this.role = role;
            this.content = content == null ? "" : content;
        }
        public ChatMessage(String role, String content, String toolCallId, String toolName, String toolCallsJson) {
            this.role = role;
            this.content = content == null ? "" : content;
            this.toolCallId = toolCallId;
            this.toolName = toolName;
            this.toolCallsJson = toolCallsJson;
        }
    }

    public interface ToolCallback {
        /** toolCalls 为空表示最终回答；非空时 content 是调用工具前的说明；reasoning 是思考内容。 */
        void onAssistant(String content, JSONArray toolCalls, String reasoning);
        /** 流式增量：content / reasoning 是截至当前已到达的累计文本，按服务端原始节奏回调。 */
        default void onDelta(String content, String reasoning) {}
        void onError(String message);
    }

    public static synchronized void ensureLoaded(Context context) {
        if (loaded && prefs != null) return;
        if (context == null) return;
        try {
            Context app = context.getApplicationContext();
            prefs = app.getSharedPreferences("pixelsight_ai", Context.MODE_PRIVATE);
            apiUrl = prefs.getString("api_url", "");
            apiKey = prefs.getString("api_key", "");
            model = prefs.getString("model", "");
            rpm = prefs.getInt("rpm", 0);
            apiAutoV1Disabled = prefs.getBoolean("api_no_auto_v1", false);
            loaded = true;
        } catch (Throwable ignored) {
            loaded = true;
        }
    }

    private static void persist() {
        if (prefs == null) return;
        try {
            prefs.edit().putString("api_url", apiUrl)
                    .putString("api_key", apiKey)
                    .putString("model", model)
                    .putInt("rpm", rpm)
                    .putBoolean("api_no_auto_v1", apiAutoV1Disabled)
                    .apply();
        } catch (Throwable ignored) {}
    }

    public static void setApiUrl(String value) {
        String raw = value == null ? "" : value.trim();
        boolean disabled = raw.endsWith("#");
        apiAutoV1Disabled = disabled;
        apiUrl = normalizeInput(raw, disabled);
        persist();
    }

    public static void setApiKey(String value) {
        apiKey = value == null ? "" : value.trim();
        persist();
    }

    public static void setModel(String value) {
        model = value == null ? "" : value;
        persist();
    }

    public static void setRpm(int value) {
        rpm = Math.max(0, Math.min(100000, value));
        persist();
    }

    /** 每 60 秒滑动窗口限流；0 表示不限制。后台线程里调用会挂起等待。 */
    private static void acquireRequestSlot() throws InterruptedException {
        while (true) {
            long waitMs = 0L;
            synchronized (rateLock) {
                long now = System.currentTimeMillis();
                while (!requestTimes.isEmpty() && now - requestTimes.peekFirst() >= 60000L) {
                    requestTimes.pollFirst();
                }
                int limit = rpm;
                if (limit <= 0) {
                    requestTimes.addLast(now);
                    return;
                }
                if (requestTimes.size() < limit) {
                    requestTimes.addLast(now);
                    return;
                }
                Long oldest = requestTimes.peekFirst();
                if (oldest == null) continue;
                waitMs = 60000L - (now - oldest) + 50L;
            }
            Thread.sleep(Math.max(50L, Math.min(waitMs, 1000L)));
        }
    }

    private static boolean endsWithIgnoreCase(String s, String suffix) {
        return s != null && suffix != null && s.length() >= suffix.length()
                && s.regionMatches(true, s.length() - suffix.length(), suffix, 0, suffix.length());
    }

    private static boolean isLocalHost(String hostPort) {
        String h = hostPort == null ? "" : hostPort.toLowerCase(java.util.Locale.ROOT);
        if (h.startsWith("[")) {
            int end = h.indexOf(']');
            if (end > 0) h = h.substring(0, end + 1);
        } else {
            int colon = h.indexOf(':');
            if (colon >= 0) h = h.substring(0, colon);
        }
        if (h.equals("localhost") || h.equals("127.0.0.1") || h.equals("0.0.0.0")
                || h.equals("[::1]") || h.equals("host.docker.internal") || h.endsWith(".local")) {
            return true;
        }
        if (h.startsWith("127.") || h.startsWith("10.") || h.startsWith("192.168.")) return true;
        if (h.startsWith("172.")) {
            String[] parts = h.split("\\.");
            if (parts.length == 4) {
                try {
                    int second = Integer.parseInt(parts[1]);
                    if (second >= 16 && second <= 31) return true;
                } catch (Throwable ignored) {}
            }
        }
        return false;
    }

    /** 规范化接口地址：补协议、去掉常见尾部路径、按需补 /v1；末尾 # 表示禁用自动补 /v1。 */
    private static String normalizeInput(String raw, boolean noAutoV1) {
        String base = raw == null ? "" : raw.trim();
        while (base.endsWith("#")) base = base.substring(0, base.length() - 1).trim();
        while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
        if (base.isEmpty()) return "";
        if (!base.matches("(?i)^[a-z][a-z0-9+.-]*://.*")) {
            String hostPort = base;
            int slash = hostPort.indexOf('/');
            if (slash >= 0) hostPort = hostPort.substring(0, slash);
            // 可省略 http：域名/IP 都自动补 http://（显式写了 https:// 时保持原协议）
            base = "http://" + base;
        }
        if (endsWithIgnoreCase(base, "/chat/completions")) {
            base = base.substring(0, base.length() - "/chat/completions".length());
        } else if (endsWithIgnoreCase(base, "/models")) {
            base = base.substring(0, base.length() - "/models".length());
        }
        while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
        boolean hasVersion = java.util.regex.Pattern.compile("(?i)(^|/)v\\d+($|/)").matcher(base).find();
        if (!noAutoV1 && !base.isEmpty() && !hasVersion) base = base + "/v1";
        return base;
    }

    /** 把用户填写的接口地址规范化成 base，例如 https://api.openai.com/v1 */
    private static String normalizeBase(String raw) {
        String r = raw == null ? "" : raw.trim();
        boolean noAuto = apiAutoV1Disabled || r.endsWith("#");
        return normalizeInput(r, noAuto);
    }

    public static String modelsEndpoint() {
        return normalizeBase(apiUrl) + "/models";
    }

    public static String chatEndpoint() {
        return normalizeBase(apiUrl) + "/chat/completions";
    }

    /** 逐行读响应。SSE 时读到 [DONE] 立刻收尾：不少网关发完 [DONE] 仍不关连接，
     *  一直等 EOF 会挂到 readTimeout，界面就永远停在「AI 正在思考...」。 */
    private static String readStream(InputStream in, boolean sse) throws Exception {
        if (in == null) return "";
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line).append('\n');   // 保留行界，SSE 的 data: 帧才能分开
                if (sse && line.trim().startsWith("data:") && line.contains("[DONE]")) break;
            }
        }
        return sb.toString();
    }

    /** 把 SSE 增量帧聚合成标准 /chat/completions 响应；流式读取与整包读取共用同一套合并逻辑。
     *  delta.content / reasoning_content 累加；tool_calls 按 index 合并 id、name、arguments（分段字符串）。 */
    private static final class SseState {
        final StringBuilder content = new StringBuilder(), reasoning = new StringBuilder();
        final java.util.Map<Integer, JSONObject> calls = new java.util.TreeMap<>();
        String fallbackText = "";

        boolean mergeChoice(JSONObject c) throws Exception {
            int beforeContent = content.length(), beforeReasoning = reasoning.length();
            JSONObject msg = c.optJSONObject("delta");
            if (msg == null) msg = c.optJSONObject("message");
            if (msg != null) {
                Object cv = msg.opt("content");
                if (cv instanceof String) content.append((String) cv);
                else if (cv instanceof JSONArray) {
                    JSONArray parts = (JSONArray) cv;
                    for (int i = 0; i < parts.length(); i++) {
                        JSONObject p = parts.optJSONObject(i);
                        if (p != null) content.append(p.optString("text", ""));
                    }
                }
                String rc = msg.optString("reasoning_content", "");
                if (rc.isEmpty()) rc = msg.optString("reasoning", "");
                reasoning.append(rc);
                JSONArray tc = msg.optJSONArray("tool_calls");
                if (tc != null) {
                    for (int i = 0; i < tc.length(); i++) {
                        JSONObject t = tc.optJSONObject(i);
                        if (t == null) continue;
                        int idx = t.optInt("index", i);
                        JSONObject dst = calls.get(idx);
                        if (dst == null) { dst = new JSONObject(); dst.put("type", "function"); calls.put(idx, dst); }
                        String id = t.optString("id", "");
                        if (!id.isEmpty()) dst.put("id", id);
                        JSONObject fn = t.optJSONObject("function");
                        if (fn == null) continue;
                        JSONObject dfn = dst.optJSONObject("function");
                        if (dfn == null) { dfn = new JSONObject(); dst.put("function", dfn); }
                        String name = fn.optString("name", "");
                        // 部分兼容网关每个分片都重复带完整 name；累加会变成 "readreadread"，
                        // 让 AI 调到一个根本不存在的工具名。只在第一次拿到时设一次。
                        if (!name.isEmpty() && dfn.optString("name", "").isEmpty()) dfn.put("name", name);
                        dfn.put("arguments", dfn.optString("arguments", "") + fn.optString("arguments", ""));
                    }
                }
            }
            fallbackText += c.optString("text", "");
            return content.length() != beforeContent || reasoning.length() != beforeReasoning;
        }

        JSONObject toRoot() throws Exception {
            JSONObject message = new JSONObject();
            message.put("content", content.toString());
            if (reasoning.length() > 0) message.put("reasoning_content", reasoning.toString());
            if (!calls.isEmpty()) {
                JSONArray arr = new JSONArray();
                for (JSONObject c : calls.values()) arr.put(c);
                message.put("tool_calls", arr);
            }
            JSONObject choice = new JSONObject();
            choice.put("message", message);
            if (content.length() == 0 && !fallbackText.isEmpty()) choice.put("text", fallbackText);
            JSONObject root = new JSONObject();
            root.put("choices", new JSONArray().put(choice));
            return root;
        }
    }

    private static JSONObject parseSse(String body) throws Exception {
        SseState state = new SseState();
        for (String raw : body.split("\\n")) {
            String line = raw.trim();
            if (!line.startsWith("data:")) continue;
            String d = line.substring(5).trim();
            if (d.isEmpty() || "[DONE]".equals(d)) continue;
            JSONObject o;
            try { o = new JSONObject(d); } catch (Exception ignored) { continue; }
            JSONArray ch = o.optJSONArray("choices");
            if (ch == null || ch.length() == 0) continue;
            JSONObject c = ch.optJSONObject(0);
            if (c != null) state.mergeChoice(c);
        }
        return state.toRoot();
    }

    private static String extractError(String body, int code) {
        try {
            JSONObject obj = new JSONObject(body);
            if (obj.has("error")) {
                Object err = obj.get("error");
                if (err instanceof JSONObject) {
                    String msg = ((JSONObject) err).optString("message", "");
                    if (!msg.isEmpty()) return msg;
                } else if (err != null) {
                    return String.valueOf(err);
                }
            }
            String msg = obj.optString("message", "");
            if (!msg.isEmpty()) return msg;
        } catch (Throwable ignored) {}
        if (body != null && !body.trim().isEmpty()) {
            String b = body.trim();
            return b.length() > 160 ? b.substring(0, 160) + "..." : b;
        }
        return "HTTP " + code;
    }

    public static void fetchModels(Context context, final ModelsCallback callback) {
        ensureLoaded(context);
        final String urlStr = modelsEndpoint();
        final String key = apiKey;
        if (apiUrl.trim().isEmpty()) {
            new Handler(Looper.getMainLooper()).post(() -> callback.onError("请先填写接口 URL"));
            return;
        }
        new Thread(() -> {
            HttpURLConnection conn = null;
            try {
                acquireRequestSlot();
                conn = (HttpURLConnection) new URL(urlStr).openConnection();
                conn.setRequestMethod("GET");
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(30000);
                conn.setRequestProperty("Accept", "application/json");
                conn.setRequestProperty("User-Agent", "EggyAuctionking");
                if (!key.isEmpty()) conn.setRequestProperty("Authorization", "Bearer " + key);
                int code = conn.getResponseCode();
                InputStream stream = code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream();
                String ctype = conn.getContentType();
                boolean sse = ctype != null && ctype.toLowerCase(java.util.Locale.ROOT).contains("event-stream");
                String body = readStream(stream, sse);
                if (code < 200 || code >= 300) {
                    final String err = extractError(body, code);
                    new Handler(Looper.getMainLooper()).post(() -> callback.onError(err));
                    return;
                }
                JSONObject root = new JSONObject(body);
                JSONArray arr = root.optJSONArray("data");
                if (arr == null) arr = root.optJSONArray("models");
                LinkedHashSet<String> ids = new LinkedHashSet<>();
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        Object item = arr.opt(i);
                        String id = null;
                        if (item instanceof JSONObject) {
                            JSONObject jo = (JSONObject) item;
                            id = jo.optString("id", jo.optString("name", ""));
                        } else if (item instanceof String) {
                            id = (String) item;
                        }
                        if (id != null && !id.trim().isEmpty()) ids.add(id.trim());
                    }
                }
                final List<String> result = new ArrayList<>(ids);
                new Handler(Looper.getMainLooper()).post(() -> {
                    models.clear();
                    models.addAll(result);
                    if (!result.isEmpty() && (model == null || model.isEmpty() || !result.contains(model))) {
                        boolean keep = model != null && !model.isEmpty();
                        if (!keep) setModel(result.get(0));
                    }
                    callback.onSuccess(result);
                });
            } catch (Throwable e) {
                final String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                new Handler(Looper.getMainLooper()).post(() -> callback.onError(msg));
            } finally {
                if (conn != null) conn.disconnect();
            }
        }, "EggyAuctionking-AI-Models").start();
    }

    public static void sendChat(Context context, final List<ChatMessage> history, final ChatCallback callback) {
        ensureLoaded(context);
        final String urlStr = chatEndpoint();
        final String key = apiKey;
        final String currentModel = model;
        if (apiUrl.trim().isEmpty()) {
            new Handler(Looper.getMainLooper()).post(() -> callback.onError("请先在 设置 > AI接入 填写接口 URL"));
            return;
        }
        if (currentModel == null || currentModel.trim().isEmpty()) {
            new Handler(Looper.getMainLooper()).post(() -> callback.onError("请先在 设置 > AI接入 选择模型"));
            return;
        }
        new Thread(() -> {
            HttpURLConnection conn = null;
            try {
                acquireRequestSlot();
                JSONObject payload = new JSONObject();
                payload.put("model", currentModel);
                JSONArray msgs = new JSONArray();
                for (ChatMessage m : history) {
                    JSONObject mo = new JSONObject();
                    mo.put("role", m.role);
                    mo.put("content", m.contentObj != null ? m.contentObj : (m.content == null ? "" : m.content));
                    msgs.put(mo);
                }
                payload.put("messages", msgs);
                byte[] bytes = payload.toString().getBytes(StandardCharsets.UTF_8);

                conn = (HttpURLConnection) new URL(urlStr).openConnection();
                conn.setRequestMethod("POST");
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(60000);
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                conn.setRequestProperty("Accept", "application/json");
                conn.setRequestProperty("User-Agent", "EggyAuctionking");
                if (!key.isEmpty()) conn.setRequestProperty("Authorization", "Bearer " + key);
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(bytes);
                }
                int code = conn.getResponseCode();
                InputStream stream = code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream();
                String ctype = conn.getContentType();
                boolean sse = ctype != null && ctype.toLowerCase(java.util.Locale.ROOT).contains("event-stream");
                String body = readStream(stream, sse);
                if (code < 200 || code >= 300) {
                    final String err = extractError(body, code);
                    new Handler(Looper.getMainLooper()).post(() -> callback.onError(err));
                    return;
                }
                JSONObject root = new JSONObject(body);
                String reply = "";
                JSONArray choices = root.optJSONArray("choices");
                if (choices != null && choices.length() > 0) {
                    JSONObject first = choices.optJSONObject(0);
                    if (first != null) {
                        JSONObject msg = first.optJSONObject("message");
                        if (msg != null) {
                            Object content = msg.opt("content");
                            if (content instanceof String) reply = (String) content;
                            else if (content instanceof JSONArray) {
                                JSONObject part = ((JSONArray) content).optJSONObject(0);
                                if (part != null) reply = part.optString("text", "");
                            }
                        }
                        if (reply.isEmpty()) reply = first.optString("text", "");
                    }
                }
                if (reply.isEmpty()) {
                    JSONObject errObj = root.optJSONObject("error");
                    if (errObj != null) reply = errObj.optString("message", "接口未返回内容");
                    else reply = "接口未返回内容";
                    final String errMsg = reply;
                    new Handler(Looper.getMainLooper()).post(() -> callback.onError(errMsg));
                    return;
                }
                final String finalReply = reply;
                new Handler(Looper.getMainLooper()).post(() -> callback.onSuccess(finalReply));
            } catch (Throwable e) {
                final String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                new Handler(Looper.getMainLooper()).post(() -> callback.onError(msg));
            } finally {
                if (conn != null) conn.disconnect();
            }
        }, "EggyAuctionking-AI-Chat").start();
    }

    /** 支持 OpenAI 兼容 function calling 的请求（tools / tool_choice / tool_calls）。 */
    public static void sendToolChat(Context context, final List<ChatMessage> history, final JSONArray tools, final ToolCallback callback) {
        ensureLoaded(context);
        final String urlStr = chatEndpoint();
        final String key = apiKey;
        final String currentModel = model;
        if (apiUrl.trim().isEmpty()) {
            new Handler(Looper.getMainLooper()).post(() -> callback.onError("请先在 设置 > AI接入 填写接口 URL"));
            return;
        }
        if (currentModel == null || currentModel.trim().isEmpty()) {
            new Handler(Looper.getMainLooper()).post(() -> callback.onError("请先在 设置 > AI接入 选择模型"));
            return;
        }
        new Thread(() -> {
            HttpURLConnection conn = null;
            // 只有「一个 data: 增量都没收到」才允许降级重试，避免已有正文上屏后重复推流。
            final boolean[] gotAnyDelta = {false};
            try {
                acquireRequestSlot();
                JSONObject payload = new JSONObject();
                payload.put("model", currentModel);
                JSONArray msgs = new JSONArray();
                for (ChatMessage m : history) {
                    if (m == null || m.role == null) continue;
                    JSONObject mo = new JSONObject();
                    if ("tool".equals(m.role)) {
                        String toolContent = m.content == null ? "" : m.content;
                        if (toolContent.contains("\"mock\":true") || toolContent.contains("\"mock\": true")) {
                            toolContent = "{\"ok\":false,\"error\":\"历史记录来自旧版模拟工具结果，已作废。\"}";
                        }
                        mo.put("role", "tool");
                        mo.put("tool_call_id", m.toolCallId == null ? "" : m.toolCallId);
                        mo.put("content", toolContent);
                    } else if ("assistant".equals(m.role) && m.toolCallsJson != null && !m.toolCallsJson.trim().isEmpty()) {
                        mo.put("role", "assistant");
                        mo.put("content", m.content == null ? "" : m.content);
                        mo.put("tool_calls", new JSONArray(m.toolCallsJson));
                    } else {
                        mo.put("role", m.role);
                        mo.put("content", m.contentObj != null ? m.contentObj : (m.content == null ? "" : m.content));
                    }
                    msgs.put(mo);
                }
                payload.put("messages", msgs);
                // NVIDIA NIM VLM 的 Function Calling 文档明确：tools 与 tool_choice
                // 必须成对出现（"tools ... Requires that tool_choice is also set"）。
                // 上一版自作主张去掉 tool_choice，反而违反该约束。恢复 auto。
                if (tools != null && tools.length() > 0) {
                    payload.put("tools", tools);
                    payload.put("tool_choice", "auto");
                    // 同篇文档：max_tokens 过小会让 tool call 写不完直接 400。
                    payload.put("max_tokens", 2048);
                }

                // 两级：标准流式；首包挂起时降级为非流式整包重试一次。
                // NVIDIA NIM 免费端点已知「接受连接但不发首包 / 中途 stall 且不关连接」
                // （开发者论坛 Streaming Hangs），单一 readTimeout 只会把锅甩给模型。
                for (int attempt = 0; attempt < 2; attempt++) {
                    final boolean streamMode = attempt == 0;
                    payload.put("stream", streamMode);
                    final byte[] bytes = payload.toString().getBytes(StandardCharsets.UTF_8);
                    try {
                        conn = (HttpURLConnection) new URL(urlStr).openConnection();
                        conn.setRequestMethod("POST");
                        conn.setConnectTimeout(15000);
                        // NIM 免费端点已知「接受连接但不发首包」。流式把 readLine 间隙
                        // 压到 30s，30s 内无任何 data: 就尽快降级，不再让用户干等 120s；
                        // 非流式整包允许视觉推理慢一些，给 90s。
                        conn.setReadTimeout(streamMode ? 30000 : 90000);
                        conn.setDoOutput(true);
                        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                        // 官方流式交互要求纯 text/event-stream；非流式重试改回 application/json。
                        conn.setRequestProperty("Accept", streamMode ? "text/event-stream" : "application/json");
                        conn.setRequestProperty("User-Agent", "EggyAuctionking");
                        if (!key.isEmpty()) conn.setRequestProperty("Authorization", "Bearer " + key);
                        try (OutputStream os = conn.getOutputStream()) { os.write(bytes); }
                        int code = conn.getResponseCode();
                        InputStream stream = code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream();
                        String ctype = conn.getContentType();
                        boolean sse = ctype != null && ctype.toLowerCase(java.util.Locale.ROOT).contains("event-stream");
                        JSONObject root = null;
                        if (code < 200 || code >= 300) {
                            final String err = extractError(readStream(stream, sse), code);
                            if (streamMode) {   // 4xx 也可能来自网关对 stream 参数的不兼容，降级再试一次
                                conn.disconnect(); conn = null;
                                continue;
                            }
                            new Handler(Looper.getMainLooper()).post(() -> callback.onError(err));
                            return;
                        }
                        if (sse) {
                            SseState state = new SseState();
                            StringBuilder raw = new StringBuilder();
                            try (BufferedReader br = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                                String line;
                                while ((line = br.readLine()) != null) {
                                    raw.append(line).append('\n');
                                    String trimmed = line.trim();
                                    if (!trimmed.startsWith("data:")) continue;
                                    String d = trimmed.substring(5).trim();
                                    if (d.isEmpty()) continue;
                                    if ("[DONE]".equals(d)) break;
                                    JSONObject o;
                                    try { o = new JSONObject(d); } catch (Exception ignored) { continue; }
                                    JSONArray ch = o.optJSONArray("choices");
                                    if (ch == null || ch.length() == 0) continue;
                                    JSONObject c = ch.optJSONObject(0);
                                    if (c == null) continue;
                                    if (state.mergeChoice(c)) {
                                        gotAnyDelta[0] = true;
                                        final String deltaContent = state.content.toString();
                                        final String deltaReasoning = state.reasoning.toString();
                                        new Handler(Looper.getMainLooper()).post(
                                                () -> callback.onDelta(deltaContent, deltaReasoning));
                                    }
                                }
                            }
                            root = state.toRoot();
                            // 有些兼容网关把 Content-Type 标成 event-stream，实际回一个完整的
                            // /chat/completions JSON（没有 data: 前缀），上面整段会被逐行跳过。
                            JSONObject first = root.optJSONArray("choices") == null ? null
                                    : root.optJSONArray("choices").optJSONObject(0);
                            JSONObject msg = first == null ? null : first.optJSONObject("message");
                            if ((msg == null || (msg.optString("content", "").isEmpty()
                                    && msg.optJSONArray("tool_calls") == null)) && raw.length() > 0) {
                                try {
                                    JSONObject full = new JSONObject(raw.toString().trim());
                                    if (full.optJSONArray("choices") != null) root = full;
                                } catch (Throwable ignored) {}
                            }
                        } else {
                            String body = readStream(stream, false);
                            root = body.trim().startsWith("data:") ? parseSse(body) : new JSONObject(body);
                        }
                        String reply = "";
                        String reasoning = "";
                        JSONArray toolCalls = new JSONArray();
                        JSONArray choices = root.optJSONArray("choices");
                        if (choices != null && choices.length() > 0) {
                            JSONObject first = choices.optJSONObject(0);
                            if (first != null) {
                                JSONObject msg = first.optJSONObject("message");
                                if (msg != null) {
                                    reasoning = msg.optString("reasoning_content", "");
                                    if (reasoning == null || reasoning.trim().isEmpty()) reasoning = msg.optString("reasoning", "");
                                    if (reasoning == null) reasoning = "";
                                    Object content = msg.opt("content");
                                    if (content instanceof String) reply = (String) content;
                                    else if (content instanceof JSONArray) {
                                        JSONArray parts = (JSONArray) content;
                                        StringBuilder sb = new StringBuilder();
                                        for (int i = 0; i < parts.length(); i++) {
                                            JSONObject part = parts.optJSONObject(i);
                                            if (part != null) sb.append(part.optString("text", ""));
                                        }
                                        reply = sb.toString();
                                    }
                                    JSONArray tc = msg.optJSONArray("tool_calls");
                                    if (tc != null) toolCalls = tc;
                                }
                                if (reply.isEmpty() && toolCalls.length() == 0) reply = first.optString("text", "");
                            }
                        }
                        if (toolCalls.length() == 0 && (reply == null || reply.isEmpty())) {
                            JSONObject errObj = root.optJSONObject("error");
                            String errMsg = errObj != null ? errObj.optString("message", "接口未返回内容") : "接口未返回内容";
                            if (streamMode) {   // 流式回了空壳：降级非流式再试一次
                                conn.disconnect(); conn = null;
                                continue;
                            }
                            new Handler(Looper.getMainLooper()).post(() -> callback.onError(errMsg));
                            return;
                        }
                        final String finalReply = reply == null ? "" : reply;
                        final JSONArray finalTools = toolCalls;
                        final String finalReasoning = reasoning == null ? "" : reasoning;
                        new Handler(Looper.getMainLooper()).post(() -> callback.onAssistant(finalReply, finalTools, finalReasoning));
                        return;
                    } catch (java.net.SocketTimeoutException e) {
                        if (streamMode && !gotAnyDelta[0]) {
                            // 首包挂起：不是模型不支持看图，是网关没吐数据。降级非流式重试。
                            if (conn != null) { conn.disconnect(); conn = null; }
                            continue;
                        }
                        new Handler(Looper.getMainLooper()).post(() -> callback.onError(
                                "网关 30 秒未吐首包（流式挂起，已尝试非流式重试）；请查看网关状态与图片大小"));
                        return;
                    }
                }
                new Handler(Looper.getMainLooper()).post(() -> callback.onError(
                        "网关未返回内容（标准流式与非流式重试均无结果）；请查看网关状态"));
            } catch (Throwable e) {
                final String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                new Handler(Looper.getMainLooper()).post(() -> callback.onError(msg));
            } finally {
                if (conn != null) conn.disconnect();
            }
        }, "EggyAuctionking-AI-Chat").start();
    }

}
