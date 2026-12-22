package com.pixelsight.gui.tool;

import java.util.HashMap;
import java.util.Map;

/**
 * Port of {@code KitStepTimeline.kt} {@code StepRail} (centres/spans/headerStart/lastLit/lit,
 * {@code light}, {@code startOf}, {@code prevBottom}, {@code nextTop}, {@code belowOf}) and
 * {@code KitStepLight.kt} {@code StepLightRail} / {@code LitFrame}. The rail's registry decides
 * where each running node's light comes down from and how far it goes before the next node.
 */
public final class StepLightRail {
    /** One node's centre and box on the rail, px from the timeline's top. */
    public static final class Span {
        public final float start, end;
        public Span(float start, float end) { this.start = start; this.end = end; }
    }

    /** {@code StepRail.LitFrame}: where a node's travelling light starts from, and its phase. */
    public static final class LitFrame {
        public final float fromY, phase;
        public LitFrame(float fromY, float phase) { this.fromY = fromY; this.phase = phase; }
    }

    /** {@code StepLightRail}: the light's own rail, read at draw time. */
    public static final class Light {
        public final float above, below, fromY;
        public final boolean last;
        public Light(float above, float below, boolean last, float fromY) {
            this.above = above; this.below = below; this.last = last; this.fromY = fromY;
        }
    }

    private static final float EDGE_SLOP = .5f;

    private final Map<Integer, Float> centres = new HashMap<>();
    private final Map<Integer, Span> spans = new HashMap<>();
    private final Map<Integer, LitFrame> lit = new HashMap<>();
    private float headerStart = 0f;
    private Integer lastLit = null;

    public void put(int key, float centre, float start, float end) {
        centres.put(key, centre);
        spans.put(key, new Span(start, end));
    }
    public void headerStart(float y) { this.headerStart = y; }
    public float headerStart() { return headerStart; }
    public float centre(int key) { Float v = centres.get(key); return v == null ? 0f : v; }
    public Float maxCentre() {
        float m = -1f;
        for (float v : centres.values()) if (v > m) m = v;
        return m < 0f ? null : m;
    }

    /** {@code StepRail.light(key, tail)} — the light's rail for one node. */
    public Light light(int key, float tail) {
        Span span = spans.get(key);
        float startY = startOf(key, span == null ? 0f : span.start);
        float above = span == null ? 0f : Math.max(0f, span.start - startY);
        return new Light(above, belowOf(key, tail), last(key), startY);
    }

    /** Each moving frame reports the node's phase ({@code rail.drawn(p)}). */
    public void drawn(int key, float phase) {
        Span span = spans.get(key);
        lit.put(key, new LitFrame(span == null ? headerStart : startOf(key, span.start), phase));
    }
    /** {@code rail.ended()}: the node's light leaves composition. */
    public void ended(int key) { lastLit = key; lit.remove(key); }
    public LitFrame litFrame(int key) { return lit.get(key); }

    private boolean last(int key) {
        Span mine = spans.get(key);
        if (mine == null) return true;
        return nextTop(key, mine.end) == null;
    }

    /** Where this node's rail light starts: the last lit node's bottom, else the previous node's bottom, else header. */
    private float startOf(int key, float top) {
        if (lastLit != null && lastLit != key) {
            Span s = spans.get(lastLit);
            if (s != null && s.end <= top + EDGE_SLOP) return s.end;
        }
        Float prev = prevBottom(key, top);
        return prev == null ? headerStart : prev;
    }

    private Float prevBottom(int key, float top) {
        Float best = null;
        for (Map.Entry<Integer, Span> e : spans.entrySet()) {
            if (e.getKey() == key) continue;
            Span s = e.getValue();
            if (s.end <= top + EDGE_SLOP && (best == null || s.end > best)) best = s.end;
        }
        return best;
    }

    private Float nextTop(int key, float bottom) {
        Span mine = spans.get(key);
        Float best = null;
        for (Map.Entry<Integer, Span> e : spans.entrySet()) {
            if (e.getKey() == key) continue;
            Span s = e.getValue();
            if (s.start >= bottom - EDGE_SLOP && (best == null || s.start < best)) best = s.start;
        }
        return best;
    }

    private float belowOf(int key, float tail) {
        Span mine = spans.get(key);
        if (mine == null) return 0f;
        Float next = nextTop(key, mine.end);
        return next == null ? tail : Math.max(0f, next - mine.end);
    }
}
