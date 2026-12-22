package com.pixelsight.gui.tool;

import android.graphics.PointF;

import java.util.ArrayList;
import java.util.List;

/**
 * Port of reference {@code tool/KitStepLight.kt} ({@code KitStepLightLap}, {@code KitStepLightState}): the step
 * light's lap (B-KIT-036). One lap of LAP_MS (background CALM_LAP_MS): a light comes down the rail from above to the
 * node (0-28 %), the node's outline splits at the top centre and both halves fill at once, each with a bright head,
 * meeting at the bottom centre (26-66 %), then the outline dims with no light below the node. Pure numbers here so
 * the Canvas port draws the same frames.
 */
public final class KitStepLightLap {
    public static final int LAP_MS = 2000, CALM_LAP_MS = 4000;
    public static final float FILL_STROKE = 1.8f, HEAD_STROKE = 2.6f;
    public static final float HEAD_LENGTH = 8f, LIGHT_WIDTH = 2f;
    private static final float LIGHT_LEN = 14f;

    public enum KitStepLightState { Idle, Working, Background }

    /** The lap length for {@code state}; -1 when idle (no light at all). */
    public static int lapMs(KitStepLightState state) {
        switch (state) {
            case Working: return LAP_MS;
            case Background: return CALM_LAP_MS;
            default: return -1;
        }
    }

    /** One frame of the lap at {@code p}. */
    public static final class Frame {
        public final float railFrom, railTo; // rail span above the node, or (-1,-1) when none
        public final float fill, outlineAlpha;
        public final boolean heads;
        Frame(float a, float b, float fill, float alpha, boolean heads) {
            railFrom = a; railTo = b; this.fill = fill; outlineAlpha = alpha; this.heads = heads;
        }
        public boolean hasRail() { return railTo > railFrom; }
        public int lines() { return hasRail() ? 1 : 0; }
        public int paths() { return (fill > 0f ? 2 : 0) + (heads ? 2 : 0); }
    }

    public static Frame frameAt(float p, float above) {
        float from = -1f, to = -1f;
        if (above > 0f && p < .3f) {
            float head = easeInOut(seg(p, 0f, .28f)) * (above + LIGHT_LEN);
            float a = clamp(head - LIGHT_LEN, 0f, above);
            float b = clamp(head, 0f, above);
            if (b > a) { from = a; to = b; }
        }
        float fill = easeInOut(seg(p, .26f, .66f));
        float dim = .75f * (1f - seg(p, .7f, 1f));
        boolean heads = fill > 0f && p > .26f && p < .68f;
        return new Frame(from, to, fill, dim, heads);
    }

    /** The phase (0..1) of a lap of {@code lapMs} at {@code elapsedMs}; the lap repeats. */
    public static float phase(long elapsedMs, int lapMs) { return (elapsedMs % lapMs) / (float) lapMs; }

    /**
     * One half of a node {@code size} wide with corner radius {@code 0.3 × size}, from the top centre round to the
     * bottom centre, the {@code stroke} inside the tile's own edge, as a polyline (Dart {@code outlineHalf}).
     */
    public static List<PointF> outlineHalf(float size, float stroke, boolean left) {
        float inset = stroke / 2f;
        float r = Math.max(0f, size * .3f - inset);
        float c = size / 2f, t = inset, b = size - inset;
        float side = left ? inset : size - inset;
        float cornerX = left ? side + r : side - r;
        double sweep = left ? -Math.PI / 2 : Math.PI / 2;
        List<PointF> pts = new ArrayList<>();
        pts.add(new PointF(c, t));
        pts.add(new PointF(cornerX, t));
        arc(pts, cornerX, t + r, r, -Math.PI / 2, sweep);
        pts.add(new PointF(side, b - r));
        arc(pts, cornerX, b - r, r, left ? Math.PI : 0.0, sweep);
        pts.add(new PointF(c, b));
        return pts;
    }

    private static void arc(List<PointF> out, float cx, float cy, float r, double from, double sweep) {
        int steps = 16;
        for (int i = 1; i <= steps; i++) {
            double angle = from + sweep * i / steps;
            out.add(new PointF((float) (cx + r * Math.cos(angle)), (float) (cy + r * Math.sin(angle))));
        }
    }

    public static float length(List<PointF> points) {
        float acc = 0f;
        for (int i = 1; i < points.size(); i++) {
            PointF a = points.get(i - 1), b = points.get(i);
            acc += (float) Math.hypot(b.x - a.x, b.y - a.y);
        }
        return acc;
    }

    /** The prefix of a polyline up to {@code length} (Dart {@code PathMeasure.getSegment}). */
    public static List<PointF> segment(List<PointF> points, float from, float to) {
        List<PointF> out = new ArrayList<>();
        float walked = 0f;
        PointF last = null;
        for (int i = 1; i < points.size(); i++) {
            PointF a = points.get(i - 1), b = points.get(i);
            float d = (float) Math.hypot(b.x - a.x, b.y - a.y);
            if (d <= 0f) continue;
            float s = walked, e = walked + d;
            float lo = Math.max(s, from), hi = Math.min(e, to);
            if (hi > lo) {
                if (last == null) out.add(pointAt(a, b, (lo - s) / d));
                out.add(pointAt(a, b, (hi - s) / d));
            }
            walked = e;
            if (walked >= to) break;
        }
        return out;
    }

    private static PointF pointAt(PointF a, PointF b, float t) {
        return new PointF(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t);
    }

    private static float seg(float p, float a, float b) { return clamp((p - a) / (b - a), 0f, 1f); }
    private static float easeInOut(float t) { return t < .5f ? 2 * t * t : 1 - (-2 * t + 2) * (-2 * t + 2) / 2; }
    private static float clamp(float v, float lo, float hi) { return Math.max(lo, Math.min(hi, v)); }

    private KitStepLightLap() {}
}
