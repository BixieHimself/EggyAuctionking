package com.pixelsight.ai;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** AI 会话与消息记录的本地存储。 */
public class AIChatStore {

    /**
     * 消息类型：
     * user / assistant / error 为普通对话；
     * assistant 带 toolCallsJson 表示触发工具调用的前置说明；
     * tool 表示一次工具调用（负责展示“正在运行什么”）；
     * monitor 表示后台任务完成通知，不显示“已添加上下文”。
     */
    public static class Msg {
        public String role;
        public String content;
        public String toolCallId;
        public String toolName;
        public String toolArgs;
        public String toolCallsJson;
        public String toolStatus; // queued / running / waiting / done / error
        public String toolResult;
        public String reasoning;
        public long toolUpdatedAt;
        /** 工具真正开始执行的时刻，以及完成时冻结的总耗时（毫秒）；完成后的计时不再增长。 */
        public long toolStartedAt;
        public long toolDurationMs;
        /** 当前正在按服务端流式增量写入的回复草稿（只存在于内存）。 */
        public transient boolean streaming;
        /**
         * 框架/系统自动注入的上下文（截图图片消息、被动事件、后台任务通知等），
         * 不是用户发言。发给模型时仍按 user 角色注入历史（多数 OpenAI 兼容接口不接受
         * 中间 system 消息），但 UI 渲染、会话列表预览、导出一律跳过，
         * 不能画成靠右的用户气泡或标成「我」。
         */
        public boolean injected;
        /**
         * 截图等图片上下文（不落盘）：screenshot 工具结果写回时赋值为
         * org.json.JSONArray，形态 [{"type":"text","text":"..."},
         * {"type":"image_url","image_url":{"url":"data:image/jpeg;base64,..."}}]，
         * buildAiHistory 会把它透传给 AIConfig.ChatMessage.contentObj。
         * 命名带 transient 仅为语义提示；真正保证不进 SharedPreferences 的是 save()
         * 里对该字段的显式跳过（Java 的 transient 对 JSONObject 手写序列化无效）。
         * load() 不读它，历史回放时天然退化为纯文本消息。
         */
        public transient Object transientMedia;

        public Msg(String role, String content) { this.role = role; this.content = content == null ? "" : content; }

        public boolean isTool() { return "tool".equals(role); }
        public boolean isHidden() {
            if (injected) return true;
            if ("monitor".equals(role)) return true;
            if ("assistant".equals(role) && (content == null || content.trim().isEmpty()) && toolCallsJson != null) return true;
            return "assistant_tool".equals(role);
        }
    }

    public static class Session {
        public String id;
        public String title;
        public long updatedAt;
        public final List<Msg> messages = new ArrayList<>();
        public transient boolean busy = false;

        public Session(String id, String title, long updatedAt) {
            this.id = id;
            this.title = title == null ? "" : title;
            this.updatedAt = updatedAt;
        }
    }

    public static final List<Session> sessions = new ArrayList<>();
    private static volatile SharedPreferences prefs;
    private static boolean loaded = false;

    public static synchronized void ensureLoaded(Context context) {
        if (loaded) return;
        loaded = true;
        if (context == null) return;
        try {
            prefs = context.getApplicationContext().getSharedPreferences("pixelsight_ai", Context.MODE_PRIVATE);
            String raw = prefs.getString("sessions_json", "");
            if (raw == null || raw.trim().isEmpty()) return;
            JSONArray arr = new JSONArray(raw);
            String err = "{\"ok\":false,\"error\":\"历史模拟结果已作废：该工具当时并未真正执行，不能作为事实引用。\"}";
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                Session s = new Session(o.optString("id", String.valueOf(System.currentTimeMillis() + i)),
                        o.optString("title", ""), o.optLong("updatedAt", System.currentTimeMillis()));
                JSONArray msgs = o.optJSONArray("messages");
                if (msgs != null) {
                    for (int j = 0; j < msgs.length(); j++) {
                        JSONObject mo = msgs.optJSONObject(j);
                        if (mo == null) continue;
                        Msg m = new Msg(mo.optString("role", "assistant"), mo.optString("content", ""));
                        m.toolCallId = optNullable(mo, "toolCallId");
                        m.toolName = optNullable(mo, "toolName");
                        m.toolArgs = optNullable(mo, "toolArgs");
                        m.toolCallsJson = optNullable(mo, "toolCallsJson");
                        m.toolStatus = optNullable(mo, "toolStatus");
                        m.toolResult = optNullable(mo, "toolResult");
                        m.reasoning = optNullable(mo, "reasoning");
                        m.toolUpdatedAt = mo.optLong("toolUpdatedAt", 0L);
                        m.toolStartedAt = mo.optLong("toolStartedAt", 0L);
                        m.toolDurationMs = mo.optLong("toolDurationMs", 0L);
                        m.injected = mo.optBoolean("injected", false);
                        if (m.toolDurationMs <= 0L && m.toolStartedAt > 0L && m.toolUpdatedAt > m.toolStartedAt
                                && ("done".equals(m.toolStatus) || "error".equals(m.toolStatus))) {
                            m.toolDurationMs = m.toolUpdatedAt - m.toolStartedAt;
                        }
                        s.messages.add(m);
                    }
                }
                sessions.add(s);
            }
            // 清理旧版本 mock 工具结果：旧会话里带 "mock":true 的“成功结果”全部作废。
            boolean migrated = false;
            for (Session s : sessions) {
                for (Msg m : s.messages) {
                    boolean isMock = m.toolResult != null
                            && (m.toolResult.contains("\"mock\":true") || m.toolResult.contains("\"mock\": true"));
                    if (isMock) {
                        m.toolResult = err;
                        m.toolStatus = "error";
                        m.toolUpdatedAt = System.currentTimeMillis();
                        migrated = true;
                    }
                }
            }
            if (migrated) save(context);
        } catch (Throwable ignored) {}
    }

    private static String optNullable(JSONObject o, String key) {
        if (!o.has(key) || o.isNull(key)) return null;
        return o.optString(key, null);
    }

    public static Session createSession(Context context) {
        ensureLoaded(context);
        Session s = new Session("s" + System.currentTimeMillis() + "_" + (int) (Math.random() * 10000), "", System.currentTimeMillis());
        sessions.add(0, s);
        save(context);
        return s;
    }

    public static Session findById(String id) {
        if (id == null) return null;
        for (Session s : sessions) if (id.equals(s.id)) return s;
        return null;
    }

    public static void save(Context context) {
        if (prefs == null && context != null) {
            synchronized (AIChatStore.class) {
                if (prefs == null) {
                    try {
                        prefs = context.getApplicationContext().getSharedPreferences("pixelsight_ai", Context.MODE_PRIVATE);
                    } catch (Throwable ignored) {}
                }
            }
        }
        if (prefs == null) return;
        try {
            JSONArray arr = new JSONArray();
            for (Session s : sessions) {
                JSONObject o = new JSONObject();
                o.put("id", s.id);
                o.put("title", s.title == null ? "" : s.title);
                o.put("updatedAt", s.updatedAt);
                JSONArray msgs = new JSONArray();
                for (Msg m : s.messages) {
                    // 参考 KitTurn.kt / KitToolRowTimeline.kt：一次请求失败不是一条聊天消息，
                    // 主流客户端只把它当作当次的状态提示，不写进会话历史（否则每次
                    // 打开会话都看到一排历史 "Bad Request" 红色气泡）。
                    if ("error".equals(m.role)) continue;
                    // injected 消息仍落盘，靠标记在渲染层跳过、在历史构造层按需注入。
                    JSONObject mo = new JSONObject();
                    mo.put("role", m.role);
                    mo.put("content", m.content == null ? "" : m.content);
                    if (m.toolCallId != null) mo.put("toolCallId", m.toolCallId);
                    if (m.toolName != null) mo.put("toolName", m.toolName);
                    if (m.toolArgs != null) mo.put("toolArgs", m.toolArgs);
                    if (m.toolCallsJson != null) mo.put("toolCallsJson", m.toolCallsJson);
                    if (m.toolStatus != null) mo.put("toolStatus", m.toolStatus);
                    if (m.toolResult != null) mo.put("toolResult", m.toolResult);
                    if (m.reasoning != null) mo.put("reasoning", m.reasoning);
                    if (m.toolUpdatedAt > 0L) mo.put("toolUpdatedAt", m.toolUpdatedAt);
                    if (m.toolStartedAt > 0L) mo.put("toolStartedAt", m.toolStartedAt);
                    if (m.toolStartedAt > 0L) mo.put("toolDurationMs", m.toolDurationMs);
                    if (m.injected) mo.put("injected", true);
                    // transientMedia 不落盘：这里是 Msg → JSONObject 的唯一序列化点，
                    // 刻意不 put 该字段（下方也没有任何通用字段循环会带上它）。
                    // 若将来改成反射/通用字段遍历，必须在此显式跳过 "transientMedia"，
                    // 否则几百 KB~数 MB 的 base64 截图会被写进 SharedPreferences XML。
                    // load() 侧同样不读，重启回放时该消息天然退化为纯文本 content。
                    msgs.put(mo);
                }
                o.put("messages", msgs);
                arr.put(o);
            }
            prefs.edit().putString("sessions_json", arr.toString()).apply();
        } catch (Throwable ignored) {}
    }
}
