package com.pixelsight.gui.tool;

import java.util.ArrayList;
import java.util.List;

/**
 * 自适应网格丝滑展开（主流 AI 客户端的做法）：
 * 展开的内容不靠代码预先算高度（不再有 lines.size()*lineH 这种写死的算式），
 * 而是把待展开的条目交给网格自己按可用宽度测量出每行放几个、每行多高；
 * 父容器高度由「当前已 reveal 的行」自适应得出，逐帧连续变化，展开/折叠都丝滑。
 *
 * 节奏取自参考 KitStepReveal.kt：stagger 24ms（最多错开 4 项）、fade 位移 24dp，
 * 缓动 cubic-bezier(.16,1,.3,1)（与 InkReveal 同一条曲线）。
 */
public final class AdaptiveGrid {
    public static final int STAGGER_MS = StepListRules.STEP_STAGGER_MS;        // 24
    public static final int STAGGER_MAX = StepListRules.STEP_STAGGER_MAX;     // 4
    public static final float FADE_DP = StepListRules.REVEAL_FADE_DP;         // 24
    /** 一项从开始 reveal 到完全展开的时间。 */
    public static final float ITEM_MS = 180f;

    private AdaptiveGrid() {}

    /** 测量结果：一行网格单元。高度来自字号（内容自适应），不是外部写死。 */
    public static final class Row {
        public final int start, end;
        public final float height;
        Row(int start, int end, float height) { this.start = start; this.end = end; this.height = height; }
    }

    /**
     * 自适应网格测量：按每项自己的宽度往行里放，放不下就换行；行高 = 该行最高项的高度。
     * 返回的行表既给布局算高度，也给绘制算位置，两处共用，杜绝"算一套画一套"的错位。
     */
    public static List<Row> measure(float[] widths, float[] heights, float availableW) {
        List<Row> rows = new ArrayList<>();
        if (widths == null || widths.length == 0) return rows;
        float gap = 8f;
        int start = 0;
        float used = 0f, rowH = 0f;
        for (int i = 0; i < widths.length; i++) {
            float w = widths[i], h = i < heights.length ? heights[i] : 0f;
            if (used > 0f && used + gap + w > availableW) {
                rows.add(new Row(start, i, rowH + gap));
                start = i; used = w; rowH = h;
            } else {
                used += (used > 0f ? gap : 0f) + w;
                rowH = Math.max(rowH, h);
            }
        }
        rows.add(new Row(start, widths.length, rowH + gap));
        return rows;
    }

    /** 一行的 reveal 进度（0 未出现，1 完全展开），按 stagger 错开、缓动收墨。 */
    public static float progress(long now, long start, int rowIndex, float speed) {
        float dt = now - start - Math.min(rowIndex, STAGGER_MAX) * STAGGER_MS * speed;
        if (dt <= 0f) return 0f;
        float p = dt / (ITEM_MS * speed);
        if (p >= 1f) return 1f;
        return ease(p);
    }
    public static boolean running(long now, long start, int rowCount, float speed) {
        float total = (ITEM_MS + Math.min(Math.max(0, rowCount - 1), STAGGER_MAX) * STAGGER_MS) * speed;
        return now - start < total + 16f;
    }

    /** 折叠：整条消息按 ease 退场，父容器高度连续收缩而非瞬间消失。 */
    public static float collapse(long now, long start, float speed) {
        float p = (now - start) / (ITEM_MS * speed);
        if (p <= 0f) return 1f;
        if (p >= 1f) return 0f;
        return 1f - ease(p);
    }

    /** 网格当前的自适应高度：每行高度 × 该行 reveal 进度，再乘整体折叠系数。 */
    public static float height(List<Row> rows, long now, long start, float speed, float collapse) {
        float h = 0f;
        for (int i = 0; i < rows.size(); i++) h += rows.get(i).height * progress(now, start, i, speed);
        return h * collapse;
    }

    /** cubic-bezier(.16,1,.3,1)：与逐字水墨晕染同一条曲线。 */
    public static float ease(float x) {
        if (x <= 0f) return 0f;
        if (x >= 1f) return 1f;
        final float X1 = .16f, Y1 = 1f, X2 = .3f, Y2 = 1f;
        float lo = 0f, hi = 1f, t = x;
        for (int k = 0; k < 24; k++) {
            float u = 1f - t;
            float bx = 3f * u * u * t * X1 + 3f * u * t * t * X2 + t * t * t;
            if (bx < x) lo = t; else hi = t;
            t = (lo + hi) / 2f;
        }
        float u = 1f - t;
        return 3f * u * u * t * Y1 + 3f * u * t * t * Y2 + t * t * t;
    }
}
