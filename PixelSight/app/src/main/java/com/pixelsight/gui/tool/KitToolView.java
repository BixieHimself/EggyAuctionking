package com.pixelsight.gui.tool;

import com.pixelsight.ai.AIChatStore;
import com.pixelsight.ai.AiPrompt;
import com.pixelsight.ai.AiTools;

/**
 * Port of reference {@code kit-chat/.../tool/KitToolView.kt}: {@code KitToolKind}, {@code KitToolStatus} and
 * {@code KitToolView} (plan 09 §0.4 C5, the kit-local UI model). {@link #fromMsg} is the screen's mapping from
 * {@code AIChatStore.Msg} ({@code thinking/tool/.../toolStatus/toolResult/toolArgs/toolName/toolCallId}) onto the
 * kit model's {@code kind/title/subject/detail/status/durationLabel/added/removed/statusLabel}; words are Chinese
 * equivalents of the reference's English ones.
 */
public final class KitToolView {

    public enum KitToolKind { Shell, Read, List, Edit, Write, Patch, Search, WebFetch, SubAgent, Todo, Question, Card, Other }
    public enum KitToolStatus { Pending, Running, Done, Failed, Stopped, WaitingForYou }

    public final String id;
    public final KitToolKind kind;
    public final String title;
    public final String subject;
    public final String detail;
    public final KitToolStatus status;
    public final String durationLabel;
    public final Integer added, removed;
    public final String statusLabel;
    /** {@code KitToolView.icon}: a glyph the caller knows more than {@code kind} (KitIcons name). */
    public final String iconName;
    public final boolean still;

    public KitToolView(String id, KitToolKind kind, String title, String subject, String detail,
                       KitToolStatus status, String durationLabel, Integer added, Integer removed,
                       String statusLabel, boolean still) {
        this(id, kind, title, subject, detail, status, durationLabel, added, removed,
                statusLabel, null, still);
    }

    public KitToolView(String id, KitToolKind kind, String title, String subject, String detail,
                       KitToolStatus status, String durationLabel, Integer added, Integer removed,
                       String statusLabel, String iconName, boolean still) {
        this.id = id; this.kind = kind; this.title = title; this.subject = subject; this.detail = detail;
        this.status = status; this.durationLabel = durationLabel; this.added = added;
        this.removed = removed; this.statusLabel = statusLabel; this.iconName = iconName; this.still = still;
    }

    /** Chinese words for the reference's status labels (Running/Done/Failed/Stopped/WaitingForYou). */
    public static String statusWords(KitToolStatus s, boolean english) {
        switch (s) {
            case Pending: return english ? "Queued" : "等待执行";
            case Running: return english ? "Running" : "运行中";
            case Done: return english ? "Done" : "已完成";
            case Failed: return english ? "Failed" : "执行失败";
            case Stopped: return english ? "Stopped" : "已停止";
            case WaitingForYou: default: return english ? "Waiting for you" : "等待悬浮窗关闭";
        }
    }

    public static String foldWords(boolean opened, boolean english) {
        return opened ? (english ? "Collapse details" : "收起详情")
                : (english ? "Expand details" : "展开详情");
    }

    /** The engine's tool name → the kit's kind (Dart {@code _glyphFor} / {@code :feature:chat} mapping). */
    public static KitToolKind kindOf(String name) {
        String n = name == null ? "" : name;
        if (n.equals("web_search") || n.equals("webfetch") || n.equals("fetch")) return KitToolKind.WebFetch;
        if (n.equals("snapshot") || n.equals("click") || n.equals("open_bid_history") || n.equals("bid_price")
                || n.equals("confirm_bid") || n.equals("give_up_bid") || n.equals("start_monitor")
                || n.equals("check_monitor") || n.equals("touch")) return KitToolKind.Shell;
        if (n.equals("read") || n.equals("screenshot") || n.equals("screen_nodes") || n.equals("read_map")) return KitToolKind.Read;
        if (n.equals("info_cards") || n.equals("info_decide")) return KitToolKind.Card;
        if (n.equals("inspect_cell") || n.equals("grid_cells") || n.equals("read_grid_count")
                || n.equals("view_intel_history")) return KitToolKind.List;
        if (n.equals("search") || n.equals("check_intel_now")) return KitToolKind.Search;
        if (n.equals("input_text") || n.equals("bid_price")) return KitToolKind.Edit;
        if (n.equals("todo") || n.equals("question")) return KitToolKind.Todo;
        return KitToolKind.Other;
    }

    /** {@code AIChatStore.Msg.toolStatus} → {@code KitToolStatus}. */
    public static KitToolStatus statusOf(String status) {
        String s = status == null ? "queued" : status;
        if ("done".equals(s)) return KitToolStatus.Done;
        if ("error".equals(s)) return KitToolStatus.Failed;
        if ("running".equals(s)) return KitToolStatus.Running;
        if ("waiting".equals(s)) return KitToolStatus.WaitingForYou;
        if ("stopped".equals(s)) return KitToolStatus.Stopped;
        return KitToolStatus.Pending;
    }

    /** {@code KitToolView.icon}: the caller's more precise glyph (KitIcons name), null draws the kind's own. */
    public static String iconOf(String name) {
        String n = name == null ? "" : name;
        if (n.equals("web_search") || n.equals("webfetch") || n.equals("fetch")) return "globe";
        if (n.equals("read") || n.equals("snapshot") || n.equals("screen_nodes") || n.equals("read_map")) return "fileText";
        if (n.equals("input_text") || n.equals("bid_price")) return "editNote";
        if (n.equals("click") || n.equals("touch")) return "touch";
        if (n.equals("screenshot")) return "camera";
        if (n.equals("confirm_bid")) return "checkCircle";
        if (n.equals("give_up_bid")) return "close";
        if (n.equals("info_cards") || n.equals("info_decide")) return "article";
        if (n.equals("open_bid_history") || n.equals("view_intel_history")) return "history";
        if (n.equals("inspect_cell") || n.equals("grid_cells") || n.equals("read_grid_count")) return "folderOpen";
        if (n.equals("check_intel_now")) return "searchList";
        if (n.equals("start_monitor") || n.equals("check_monitor")) return "heartbeat";
        if (n.equals("search")) return "search";
        if (n.equals("question")) return "question";
        if (n.equals("todo")) return "checklist";
        return null;
    }

    /** Map one stored message onto the kit's step view. */
    public static KitToolView fromMsg(AIChatStore.Msg m, boolean english) {
        KitToolStatus st = statusOf(m.toolStatus);
        String title = AiPrompt.toolTitle(m.toolName);
        if (title == null || title.isEmpty()) title = english ? "Tool" : "工具";
        String args = m.toolArgs == null ? "" : m.toolArgs.trim();
        String subject = (args.isEmpty() || "{}".equals(args) || "null".equals(args)) ? null
                : (args.length() > 160 ? args.substring(0, 160) + "..." : args);
        String detail = null;
        if (st == KitToolStatus.Done || st == KitToolStatus.Failed) {
            String sum = AiTools.summarize(m.toolResult, 90);
            if (sum != null && !sum.isEmpty()) detail = sum;
        }
        long now = System.currentTimeMillis();
        String duration = null;
        if (st == KitToolStatus.Done && m.toolStartedAt > 0L) {
            // 完成后展示冻结的总耗时，不随下一次重绘或下一轮回答继续增长。
            long ms = Math.max(0L, m.toolDurationMs);
            duration = formatToolDuration(ms, english);
        } else if (st == KitToolStatus.Running) {
            long started = m.toolStartedAt > 0L ? m.toolStartedAt : m.toolUpdatedAt;
            if (started > 0L) duration = formatToolDuration(Math.max(0L, now - started), english);
        }
        return new KitToolView(
                m.toolCallId != null ? m.toolCallId : String.valueOf(System.identityHashCode(m)),
                kindOf(m.toolName), title, subject, detail, st, duration, null, null,
                statusWords(st, english), iconOf(m.toolName),
                st == KitToolStatus.Running && m.toolUpdatedAt > 0L
                        && System.currentTimeMillis() - m.toolUpdatedAt > 120000L);
    }

    private static String formatToolDuration(long ms, boolean english) {
        return (ms < 1000L ? "0.4" : String.valueOf(Math.round(ms / 1000f))) + (english ? " s" : " 秒");
    }

    private KitToolView() {
        id = null; kind = null; title = null; subject = null; detail = null; status = null;
        durationLabel = null; added = null; removed = null; statusLabel = null; iconName = null; still = false;
    }
}
