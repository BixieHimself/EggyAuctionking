package com.pixelsight.gui.tool;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import com.pixelsight.gui.theme.Appearance;
import com.pixelsight.gui.theme.Argb;
import com.pixelsight.gui.theme.Roles;
import java.util.ArrayList;
import java.util.List;

/**
 * Port of {@code native/ui/kit/src/commonMain/kotlin/.../status/KitStepTree.kt} and
 * {@code kit-chat/.../KitStepList.kt}: the step tree's纯 rules. The owner's "the rail has a bend"
 * is {@link StepTreeRules#sequence}: into a deeper column the rail runs down and S-bends
 * ({@code bend} tall, vertical tangents) into the column, and back out it S-bends first.
 */
public final class StepTree {

    /** The tree's measures (LAMP-CRAFT §4b), in dp. */
    public static final class Dims {
        public static final float LINE = 1.5f;          // Solid, Glass, Soft
        public static final float LINE_BRUTAL = 2f;     // Brutal's ink line
        public static final float LINE_PAPER = 1f;      // Paper's rule
        public static final float GUIDE_ALPHA = .22f;   // ink at 22 %
        public static final float BRANCH_R = Appearance.Space.S2;  // Space.S2 = 8
        public static final float BEND = Appearance.Space.S4;      // Space.S4 = 16: S-bend between columns
        public static final float ROW = Appearance.Space.S3 * 2 + Appearance.Space.S6;  // 48
        public static final float ROOT_MARK = Appearance.Space.S6;  // 24
        public static final float GUTTER = Appearance.Space.S4;     // 16
        public static final float GAP = Appearance.Space.S3;        // 12
        public static final float CHILD_INDENT = GUTTER + ROOT_MARK + GAP;  // 52
        public static final int MAX_DEPTH = 2, MAX_SHOWN = 5;
        /** How far a run's own steps stand in from the rail (KitStepTimeline.STEP_RUN_INSET). */
        public static final float RUN_INSET = Appearance.Space.S4;  // 16
        private Dims() {}
    }

    /** A node closer to the rail than this share of the bend is on it (KitStepList.kt). */
    public static final float ON_RAIL_SHARE = .25f;
    /** A row less in view than this is off the rail while its fold moves. */
    public static final float MIN_SHARE = .02f;
    private static final float HALF_PX = .5f;

    /** A line's tone: the quiet guide, the accent (working / progress), the attention. */
    public enum Tone { Guide, Accent, Attention }

    /** One mark as the tree's lines see it: its centre and drawn radius in the tree's own pixels. */
    public static final class Mark {
        public final float cx, cy, radius;
        public final int depth;
        /** KitStepTree: the node's key and its parent's key (null = root). */
        public final int key;
        public final Integer parent;
        /** KitTreeStepState (simplified): 0 Done, 1 Working, 2 NeedsYou, 3 Failed. */
        public final int state;
        public Mark(float cx, float cy, float radius, int depth) { this(cx, cy, radius, depth, 0, null, 0); }
        public Mark(float cx, float cy, float radius, int depth, int key, Integer parent, int state) {
            this.cx = cx; this.cy = cy; this.radius = radius; this.depth = depth;
            this.key = key; this.parent = parent; this.state = state;
        }
        public float top() { return cy - radius; }
        public float bottom() { return cy + radius; }
    }

    /** One piece of a stroke, ending at (tx, ty). kind: 0 Line, 1 Quad, 2 Cubic. */
    public static final class Seg {
        public final int kind;
        public final float c1x, c1y, c2x, c2y, tx, ty;
        private Seg(int kind, float c1x, float c1y, float c2x, float c2y, float tx, float ty) {
            this.kind = kind; this.c1x = c1x; this.c1y = c1y;
            this.c2x = c2x; this.c2y = c2y; this.tx = tx; this.ty = ty;
        }
        public static Seg line(float tx, float ty) { return new Seg(0, 0,0,0,0, tx, ty); }
        public static Seg quad(float cx, float cy, float tx, float ty) {
            return new Seg(1, cx, cy, 0,0, tx, ty);
        }
        public static Seg cubic(float c1x, float c1y, float c2x, float c2y, float tx, float ty) {
            return new Seg(2, c1x, c1y, c2x, c2y, tx, ty);
        }
    }

    /** One stroke of the tree: from (fx, fy) through segs, in one tone. */
    public static final class Stroke {
        public final float fx, fy;
        public final List<Seg> segs;
        public final Tone tone;
        public Stroke(float fx, float fy, List<Seg> segs, Tone tone) {
            this.fx = fx; this.fy = fy; this.segs = segs; this.tone = tone;
        }
        /** The stroke as a Path (StepStroke.toPath). */
        public Path toPath() {
            Path p = new Path();
            p.moveTo(fx, fy);
            for (Seg s : segs) {
                if (s.kind == 0) p.lineTo(s.tx, s.ty);
                else if (s.kind == 1) p.quadTo(s.c1x, s.c1y, s.tx, s.ty);
                else p.cubicTo(s.c1x, s.c1y, s.c2x, s.c2y, s.tx, s.ty);
            }
            return p;
        }
    }

    /** The tree's pure rules. */
    public static final class Rules {
        private Rules() {}

        /** KitStepTreeRules.parallel: a quiet trunk off each parent, then a rounded branch
         *  ([branchR] corner) to every child's near edge, in the child's tone. */
        public static List<Stroke> parallel(List<Mark> marks, float branchR) {
            List<Stroke> out = new ArrayList<>();
            for (Mark p : marks) {
                List<Mark> kids = new ArrayList<>();
                for (Mark k : marks) if (k.parent != null && k.parent == p.key) kids.add(k);
                if (kids.isEmpty()) continue;
                float x = p.cx;
                Mark last = kids.get(kids.size() - 1);
                List<Seg> trunk = new ArrayList<>();
                trunk.add(Seg.line(x, last.cy - branchR));
                out.add(new Stroke(x, p.bottom(), trunk, Tone.Guide));
                for (Mark k : kids) {
                    float dir = k.cx >= x ? 1f : -1f;
                    float edge = k.cx - dir * k.radius;
                    List<Seg> segs = new ArrayList<>();
                    segs.add(Seg.quad(x, k.cy, x + dir * branchR, k.cy));
                    segs.add(Seg.line(edge, k.cy));
                    out.add(new Stroke(x, k.cy - branchR, segs, branchTone(k.state)));
                }
            }
            return out;
        }

        /** A branch is accent while its child works, amber while it waits, else quiet. */
        public static Tone branchTone(int state) {
            if (state == 1) return Tone.Accent;
            if (state == 2) return Tone.Attention;
            return Tone.Guide;
        }

        /**
         * The sequence: one trunk through every mark in the order shown, from each mark's bottom
         * to the next one's top; into a deeper column it runs down and S-bends ([bend] tall,
         * vertical tangents) into the column, back out it S-bends first. A last piece bends back
         * toward the first mark's column under the last mark.
         */
        public static List<Stroke> sequence(List<Mark> marks, float bend) {
            List<Stroke> out = new ArrayList<>();
            if (marks.size() < 2) return out;
            int n = accentSegments(marks);
            for (int i = 1; i < marks.size(); i++) {
                Mark p = marks.get(i - 1), m = marks.get(i);
                Tone tone = (i - 1 < n) ? Tone.Accent : Tone.Guide;
                List<Seg> segs = new ArrayList<>();
                if (Math.abs(p.cx - m.cx) < HALF_PX) {
                    segs.add(Seg.line(m.cx, m.top()));
                } else if (m.depth > p.depth) {
                    float ya = Math.max(p.bottom(), m.top() - bend);
                    float mid = (ya + m.top()) / 2f;
                    segs.add(Seg.line(p.cx, ya));
                    segs.add(Seg.cubic(p.cx, mid, m.cx, mid, m.cx, m.top()));
                } else {
                    float yb = Math.min(m.top(), p.bottom() + bend);
                    float mid = (p.bottom() + yb) / 2f;
                    segs.add(Seg.cubic(p.cx, mid, m.cx, mid, m.cx, yb));
                    segs.add(Seg.line(m.cx, m.top()));
                }
                out.add(new Stroke(p.cx, p.bottom(), segs, tone));
            }
            Mark last = marks.get(marks.size() - 1), first = marks.get(0);
            if (Math.abs(last.cx - first.cx) >= HALF_PX) {
                float mid = last.bottom() + bend / 2f;
                List<Seg> segs = new ArrayList<>();
                segs.add(Seg.cubic(last.cx, mid, first.cx, mid, first.cx, last.bottom() + bend));
                out.add(new Stroke(last.cx, last.bottom(), segs, Tone.Guide));
            }
            return out;
        }

        /** How many trunk pieces (after the first mark) are accent: through every done step,
         *  into the step working or waiting now, no further. KitStepList builds every mark as
         *  KitTreeStepState.Done, so this is states.size - 1 (stepListRail then forces Guide). */
        public static int accentSegments(List<Mark> marks) {
            return Math.max(0, marks.size() - 1);
        }
    }

    /**
     * The rail of a KitStepList: one quiet line from each node's bottom to the next node's top,
     * in the order shown, on the glyph column [x] from the start edge (from the end of [width]
     * in RTL). [spans] are the nodes' top and bottom; [columns] are the nodes' measured centres
     * across: a node that stands in from the rail (a run's own steps) is one level deeper, and
     * the rail bends in to it and back out after it.
     */
    public static List<Stroke> stepListRail(List<float[]> spans, List<Float> columns,
                                            float x, float width, boolean rtl, float bend) {
        List<Stroke> out = new ArrayList<>();
        if (spans.size() < 2) return out;
        float cx = rtl ? width - x : x;
        // KitStepList: spans already sorted by start; keep their order.
        List<Mark> marks = new ArrayList<>();
        for (int i = 0; i < spans.size(); i++) {
            float[] s = spans.get(i);
            Float col = columns == null ? null : (i < columns.size() ? columns.get(i) : null);
            boolean onRail = col == null || Math.abs(col - cx) < bend * ON_RAIL_SHARE;
            float c = onRail ? cx : col;
            // Same tolerance as the on-rail test: a '!=' float compare here marked a
            // column as deep even though the rail had snapped it back to the first column.
            int depth = onRail ? 1 : 2;
            marks.add(new Mark(c, (s[0] + s[1]) / 2f, (s[1] - s[0]) / 2f, depth));
        }
        // Node to node only: the tree's closing curve back to its first column is not drawn.
        List<Stroke> seq = Rules.sequence(marks, bend);
        for (int i = 0; i < Math.min(marks.size() - 1, seq.size()); i++) {
            out.add(new Stroke(seq.get(i).fx, seq.get(i).fy, seq.get(i).segs, Tone.Guide));
        }
        return out;
    }

    /** The [StepTreeInk] of the style and colours in use (rememberStepTreeInk). */
    public static final class Ink {
        public final float width;
        public final int guide, accent, attention;
        public Ink(float unit, Appearance.Style style, Roles roles) {
            float w = style == Appearance.Style.Brutal ? Dims.LINE_BRUTAL
                    : style == Appearance.Style.Paper ? Dims.LINE_PAPER : Dims.LINE;
            this.width = w * unit;
            boolean inked = style == Appearance.Style.Brutal || style == Appearance.Style.Paper;
            this.guide = inked ? roles.text1
                    : new Argb(roles.text1).withAlpha(Argb.alpha(roles.text1) / 255f * Dims.GUIDE_ALPHA);
            this.accent = style == Appearance.Style.Paper ? roles.text1 : roles.accent;
            this.attention = roles.attention;
        }
        public int of(Tone tone) {
            return tone == Tone.Guide ? guide : tone == Tone.Accent ? accent : attention;
        }
    }

    /** Draws [strokes] in [ink] (round caps); a stroke that starts below the box is skipped. */
    public static void drawStepStrokes(Canvas canvas, Paint paint, List<Stroke> strokes,
                                       Ink ink, float alpha, float bottom) {
        if (strokes.isEmpty() || alpha <= 0f) return;
        Paint.Style oldStyle = paint.getStyle();
        float oldWidth = paint.getStrokeWidth();
        Paint.Cap oldCap = paint.getStrokeCap();
        int oldColor = paint.getColor();
        int oldAlpha = paint.getAlpha();
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(ink.width);
        paint.setStrokeCap(Paint.Cap.ROUND);
        for (Stroke s : strokes) {
            if (s.fy > bottom) continue;
            int c = ink.of(s.tone);
            paint.setColor(c);
            paint.setAlpha(Math.round(Argb.alpha(c) * alpha));
            canvas.drawPath(s.toPath(), paint);
        }
        paint.setStyle(oldStyle); paint.setStrokeWidth(oldWidth);
        paint.setStrokeCap(oldCap); paint.setColor(oldColor); paint.setAlpha(oldAlpha);
    }

    private StepTree() {}
}
