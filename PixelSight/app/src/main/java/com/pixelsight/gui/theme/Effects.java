package com.pixelsight.gui.theme;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Port of the reference {@code native/ui/design/.../effects/*.kt}: {@code RimLight}, {@code FrostPolicy}
 * (+ {@code FrostStrength}/{@code FrostConditions}/{@code FrostSpec}/{@code FrostHold}/{@code EdgeHold}),
 * {@code LiveReach} (+ {@code Row}), {@code LiveSpots}, {@code AuroraImage} (+ {@code Light}),
 * {@code JoinOutline} and {@code LiquidJoin}. Pure maths and constants, verbatim numbers from the Kotlin
 * sources, so the Canvas surface / live background read the same decisions as the reference.
 */
public final class Effects {

    /** {@code effects/RimLight.kt}: the directional rim light round every liquid glass pane. */
    public static final class RimLight {
        public static final float FALLOFF = 1.6f, FLOOR = .35f;
        /** {@code lit}: |cosine|^falloff, with the floor faded in as the light falls off. */
        public static float lit(float cosine) { return lit(cosine, FALLOFF, FLOOR); }
        public static float lit(float cosine, float falloff, float floor) {
            float l = (float) Math.pow(Math.min(Math.abs(cosine), 1f), falloff);
            return l + floor * (1f - l) * (1f - l);
        }
        private RimLight() {}
    }

    /** {@code effects/FrostPolicy.kt}: the frost strength ({@code oc.glass}). */
    public enum FrostStrength {
        Off("off", 0f, 1f, 1f, 1f),
        Weak("weak", 6f, 1.2f, 0.62f, 0.72f),
        Balanced("balanced", 10f, 1.4f, 0.70f, 0.80f),
        Strong("strong", 16f, 1.6f, 0.76f, 0.85f);
        public final String storageName;
        public final float sigmaDp, saturation, tint, headerTint;
        FrostStrength(String n, float s, float sat, float t, float h) {
            storageName = n; sigmaDp = s; saturation = sat; tint = t; headerTint = h;
        }
        public static FrostStrength fromStorage(String name) {
            for (FrostStrength v : values()) if (v.storageName.equals(name)) return v;
            return Balanced;
        }
    }

    /** {@code FrostConditions}: what frost depends on. */
    public static final class FrostConditions {
        public boolean saver, reducedMotion, highContrast, lensSupported;
        public boolean styleAllows = true;
        public FrostConditions(boolean saver, boolean reducedMotion, boolean highContrast,
                               boolean styleAllows, boolean lensSupported) {
            this.saver = saver; this.reducedMotion = reducedMotion; this.highContrast = highContrast;
            this.styleAllows = styleAllows; this.lensSupported = lensSupported;
        }
    }
    public enum FrostHold { Saver, Motion, Contrast, Style }
    public enum EdgeHold { Saver, Motion, Contrast, Style, Off, Frosted, Platform }
    public enum FrostRole { Composer, ChatHeader }
    /** {@code FrostSpec}: a blur to draw (sigma dp, saturation multiplier, tint alpha). */
    public static final class FrostSpec {
        public final float sigmaDp, saturation, tintAlpha;
        public FrostSpec(float s, float sat, float t) { sigmaDp = s; saturation = sat; tintAlpha = t; }
    }

    /** {@code effects/FrostPolicy.kt} {@code FrostPolicy}: the holds, the spec and the blur radius. */
    public static final class FrostPolicy {
        public static final float HIGHLIGHT_ALPHA = 0.20f;
        public static final float EDGE_ALPHA = 0.10f;
        public static final float HEADER_EDGE_ALPHA = 0.12f;
        public static final float NOISE_OPACITY = 0.03f;
        public static final float DARK_TINT_RELIEF = 0.10f;
        private static final float BLUR_SIGMA_SCALE = 0.57735f;

        public static FrostHold heldBy(FrostConditions c) {
            if (c.saver) return FrostHold.Saver;
            if (c.highContrast) return FrostHold.Contrast;
            if (!c.styleAllows) return FrostHold.Style;
            return null;
        }
        /** {@code edgesHeldBy}: {@code GlassLooks.of(look).lens} decides the Frosted hold. */
        public static EdgeHold edgesHeldBy(FrostConditions c, FrostStrength strength,
                                          Appearance.GlassLookId look, boolean lens) {
            FrostHold h = heldBy(c);
            if (h == FrostHold.Saver) return EdgeHold.Saver;
            if (h == FrostHold.Motion) return EdgeHold.Motion;
            if (h == FrostHold.Contrast) return EdgeHold.Contrast;
            if (h == FrostHold.Style) return EdgeHold.Style;
            if (strength == FrostStrength.Off) return EdgeHold.Off;
            if (!lens) return EdgeHold.Frosted;
            if (!c.lensSupported) return EdgeHold.Platform;
            return null;
        }
        public static boolean liquidEdges(FrostConditions c, FrostStrength strength,
                                         Appearance.GlassLookId look, boolean lens) {
            return edgesHeldBy(c, strength, look, lens) == null;
        }
        public static boolean clearPanes(FrostConditions c, FrostStrength strength,
                                        Appearance.GlassLookId look, boolean lens) {
            EdgeHold e = edgesHeldBy(c, strength, look, lens);
            return e == null || e == EdgeHold.Platform || e == EdgeHold.Frosted;
        }
        public static FrostSpec spec(FrostRole role, FrostStrength strength, boolean dark, FrostConditions c) {
            if (heldBy(c) != null || strength == FrostStrength.Off) return null;
            float relief = dark ? DARK_TINT_RELIEF : 0f;
            float tint = role == FrostRole.ChatHeader ? strength.headerTint : strength.tint;
            return new FrostSpec(strength.sigmaDp, strength.saturation, tint - relief);
        }
        /** sigma = 0.57735 × radius + 0.5, inverted for an Android blur that takes a radius. */
        public static float blurRadiusPx(float sigmaDp, float density) {
            return Math.max(0f, (sigmaDp * density - 0.5f) / BLUR_SIGMA_SCALE);
        }
        private FrostPolicy() {}
    }

    /** {@code effects/LiveReach.kt}: how far each shader look really moves the page's ground. */
    public static final class LiveReach {
        public static final float FROST_SIGMA_DP = 6f, LENS_BLUR_DP = 2f, MARGIN = 1.15f;
        public static final class Row {
            public final float frostDark, frostLight, lensDark, lensLight;
            Row(float fd, float fl, float ld, float ll) {
                frostDark = fd; frostLight = fl; lensDark = ld; lensLight = ll;
            }
            float at(boolean dark, boolean lens) {
                if (lens && dark) return lensDark;
                if (lens) return lensLight;
                return dark ? frostDark : frostLight;
            }
        }
        private static final Map<String, Row> ROWS = new LinkedHashMap<>();
        static {
            ROWS.put("aurora", new Row(1.0f, 1.0f, 1.0f, 1.0f));
            ROWS.put("mesh", new Row(1.0f, 1.0f, 1.0f, 1.0f));
            ROWS.put("dotRipple", new Row(1.0f, 1.45f, 1.0f, 1.45f));
            ROWS.put("topo", new Row(0.85f, 1.0f, 0.85f, 1.0f));
            ROWS.put("flowThreads", new Row(0.9f, 1.3f, 0.9f, 1.3f));
            ROWS.put("glowSpill", new Row(1.0f, 1.0f, 1.0f, 1.0f));
            ROWS.put("lightRays", new Row(0.9f, 1.25f, 0.9f, 1.25f));
            ROWS.put("constellation", new Row(1.0f, 1.7f, 1.0f, 1.7f));
            ROWS.put("halftone", new Row(0.7f, 1.0f, 0.7f, 1.0f));
            ROWS.put("liquidBlobs", new Row(1.0f, 1.0f, 1.0f, 1.0f));
            ROWS.put("matrixRain", new Row(0.55f, 0.75f, 0.55f, 0.75f));
            ROWS.put("blueprint", new Row(1.0f, 1.35f, 1.0f, 1.35f));
            ROWS.put("circuit", new Row(0.8f, 1.0f, 0.8f, 1.0f));
            ROWS.put("oscilloscope", new Row(1.0f, 1.55f, 1.0f, 1.55f));
            ROWS.put("radar", new Row(1.0f, 1.6f, 1.0f, 1.6f));
            ROWS.put("honeycomb", new Row(0.95f, 1.35f, 0.95f, 1.35f));
            ROWS.put("brushedMetal", new Row(1.0f, 1.4f, 1.0f, 1.4f));
            ROWS.put("silk", new Row(1.0f, 1.0f, 1.0f, 1.0f));
            ROWS.put("caustics", new Row(1.0f, 1.0f, 1.0f, 1.0f));
            ROWS.put("bokeh", new Row(0.9f, 1.25f, 0.9f, 1.25f));
        }
        public static Map<String, Row> rows() { return ROWS; }
        public static float of(String id, boolean dark, boolean lens) {
            Row r = ROWS.get(id);
            return r == null ? most(dark, lens) : r.at(dark, lens);
        }
        public static float most(boolean dark, boolean lens) {
            float m = 0f;
            for (Row r : ROWS.values()) m = Math.max(m, r.at(dark, lens));
            return m;
        }
        private LiveReach() {}
    }

    /** {@code effects/LiveSpots.kt}: the ground and the farthest a shader look can move it. */
    public static final class LiveSpots {
        public static final float CAP_LIGHT = .20f, CAP_DARK = .30f, MAX_REACH = 2f;
        private static final float GLOW_TOWARD_TEXT = .3f, VIVID = 1.4f;

        public static List<Integer> forLook(Roles roles, String id, boolean lens) {
            return of(roles, LiveReach.of(id, roles.dark, lens));
        }
        public static List<Integer> of(Roles roles, float reach) {
            boolean dark = roles.dark;
            float cap = (dark ? CAP_DARK : CAP_LIGHT) * Math.max(0f, Math.min(MAX_REACH, reach));
            float[] g = rgb(roles.ground);
            int[] tints = {roles.accent, roles.partner, Argb.lerp(roles.accent, roles.text1, GLOW_TOWARD_TEXT), roles.text1};
            List<float[]> moves = new ArrayList<>();
            for (int t : tints) {
                float[] c = rgb(t), v = vivid(c);
                if (dark) {
                    moves.add(new float[]{c[0]*(1f-g[0]), c[1]*(1f-g[1]), c[2]*(1f-g[2])});
                    moves.add(new float[]{v[0]*(1f-g[0]), v[1]*(1f-g[1]), v[2]*(1f-g[2])});
                } else {
                    float top = Math.max(Math.max(Math.max(v[0], v[1]), v[2]), .02f);
                    moves.add(new float[]{c[0]-g[0], c[1]-g[1], c[2]-g[2]});
                    moves.add(new float[]{g[0]*(v[0]/top-1f), g[1]*(v[1]/top-1f), g[2]*(v[2]/top-1f)});
                }
            }
            List<float[]> directions = new ArrayList<>(moves);
            for (int i = 0; i < moves.size(); i++)
                for (int j = i + 1; j < moves.size(); j++) {
                    float[] a = moves.get(i), b = moves.get(j);
                    directions.add(new float[]{(a[0]+b[0])/2f, (a[1]+b[1])/2f, (a[2]+b[2])/2f});
                }
            List<Integer> out = new ArrayList<>();
            out.add(argb(g));
            for (float[] d : directions) {
                float n = (float) Math.sqrt(d[0]*d[0]+d[1]*d[1]+d[2]*d[2]);
                if (n < 1e-4f) continue;
                float k = Math.min(cap, n) / n;
                int c = argb(new float[]{clamp1(g[0]+d[0]*k), clamp1(g[1]+d[1]*k), clamp1(g[2]+d[2]*k)});
                if (!out.contains(c)) out.add(c);
            }
            return out;
        }
        private static float[] vivid(float[] c) {
            float l = .2126f*c[0] + .7152f*c[1] + .0722f*c[2];
            return new float[]{clamp1(l+(c[0]-l)*VIVID), clamp1(l+(c[1]-l)*VIVID), clamp1(l+(c[2]-l)*VIVID)};
        }
        private static float[] rgb(int c) {
            return new float[]{Argb.red(c)/255f, Argb.green(c)/255f, Argb.blue(c)/255f};
        }
        private static int argb(float[] c) {
            return 0xFF000000 | (ch(c[0]) << 16) | (ch(c[1]) << 8) | ch(c[2]);
        }
        private static int ch(float v) { return Math.max(0, Math.min(255, Math.round(v * 255f))); }
        private static float clamp1(float v) { return Math.max(0f, Math.min(1f, v)); }
        private LiveSpots() {}
    }

    /** {@code effects/AuroraImage.kt}: the aurora plate's chroma, frame rate and lights. */
    public static final class AuroraImage {
        public static final String ID = "auroraImage";
        public static final double PLATE_HUE = 165.0, KEEP_WITHIN = 25.0;
        public static final int FRAMES_PER_SECOND = 6;
        public static final float CHROMA_LIGHT = .12f, CHROMA_DARK = .14f, CHROMA_DARK_QUIET = .14f;
        public static final float NOTE_LIGHT_PEAK_LUMA = .10f, LIGHT_PEAK_LUMA = 0f, LIGHT_CORE = .45f;
        public static final class Light {
            public final float x, y, radius;
            Light(float x, float y, float r) { this.x = x; this.y = y; radius = r; }
        }
        public static final List<Light> LIGHTS_DARK = new ArrayList<>();
        static { LIGHTS_DARK.add(new Light(.15f, .25f, .45f)); LIGHTS_DARK.add(new Light(.70f, .55f, .40f)); }
        public static float chromaFor(boolean dark) { return dark ? CHROMA_DARK : CHROMA_LIGHT; }
        public static float thumbnailChromaFor(boolean dark) { return dark ? CHROMA_DARK_QUIET : CHROMA_LIGHT; }
        public static float spotsChromaFor(boolean dark) {
            return Math.min(chromaFor(dark), dark ? CHROMA_DARK_QUIET : CHROMA_LIGHT);
        }
        public static List<Light> lightsFor(boolean dark) {
            return dark && LIGHT_PEAK_LUMA > 0f ? LIGHTS_DARK : new ArrayList<Light>();
        }
        public static float lightShare(float distance) {
            float u = (distance - LIGHT_CORE) / (1f - LIGHT_CORE);
            return 1f - Math.max(0f, Math.min(1f, u));
        }
        public static float lightAt(float px, float py, float width, float height, List<Light> lights) {
            float best = 0f;
            for (Light l : lights) {
                float dx = px - l.x * width, dy = py - l.y * height;
                float d = (float) Math.sqrt(dx*dx + dy*dy) / Math.max(1f, l.radius * Math.min(width, height));
                best = Math.max(best, lightShare(d));
            }
            return best;
        }
        private AuroraImage() {}
    }

    /** {@code effects/JoinOutline.kt} + {@code effects/LiquidJoin.kt}: the joined glass's plain maths. */
    /** {@code effects/LiquidJoin.kt}: the joined glass's signed-distance field as plain maths. */
    public static final class LiquidJoin {
        public static final float REACH_MENU_DP = 134f, REACH_PILL_DP = 56f, BAND_DP = 24f;
        public static final float MENU_OVERLAP_DP = 4f, PILL_SINK_DP = 8f;
        public static final float SOFTEN = 1.5f, MIN_DIRECTION = 0.05f;
        /** Motion springs (the note's "Drop, rebound, fill"). */
        public static final float DROP_ZETA = .62f, DROP_K = 500f, FILL_ZETA = .92f, FILL_K = 500f;
        public static final int FILL_AFTER_TURN_MS = 27;
        public static final float EMPTY_K = 1300f, DRAW_UP_K = 1100f;

        public static final class JoinBox {
            public final float cx, cy, hx, hy, r;
            public JoinBox(float cx, float cy, float hx, float hy, float r) {
                this.cx = cx; this.cy = cy; this.hx = hx; this.hy = hy; this.r = r;
            }
            public float left() { return cx - hx; }
            public float top() { return cy - hy; }
            public float right() { return cx + hx; }
            public float bottom() { return cy + hy; }
            public static JoinBox of(float left, float top, float right, float bottom, float r) {
                return new JoinBox((left+right)/2f, (top+bottom)/2f, (right-left)/2f, (bottom-top)/2f, r);
            }
        }

        /** One pixel of a joined body, as {@code sample} finds it. */
        public static final class JoinSample {
            public float d, gx, gy, bx, by, w, da, db, t;
            public boolean mine = true;
            /** the distance divided by the length of the direction */
            public float dist() {
                return d / Math.max((float) Math.sqrt(gx*gx + gy*gy), MIN_DIRECTION);
            }
            /** how much of this pixel the body covers */
            public float cover() { return Math.max(0f, Math.min(1f, .5f - dist())); }
        }

        public static float smoothstep(float e0, float e1, float x) {
            float t = Math.max(0f, Math.min(1f, (x - e0) / (e1 - e0)));
            return t * t * (3f - 2f * t);
        }
        public static float ramp(float da, float db, float bandPx) {
            return smoothstep(-bandPx, bandPx, da - db);
        }
        /** A rounded box's signed distance at (px, py). */
        public static float sdBox(float px, float py, JoinBox b) {
            float r = Math.max(Math.min(b.r, Math.min(b.hx, b.hy)), 0f);
            float qx = Math.abs(px - b.cx) - b.hx + r;
            float qy = Math.abs(py - b.cy) - b.hy + r;
            float ox = Math.max(qx, 0f), oy = Math.max(qy, 0f);
            return (float) Math.sqrt(ox*ox + oy*oy) + Math.min(Math.max(qx, qy), 0f) - r;
        }
        /** A rounded box's outward direction, with its corner rounded by radius × soften. */
        public static void direction(float px, float py, JoinBox b, float soften, float[] out) {
            float gr = Math.min(Math.max(Math.min(b.r, Math.min(b.hx, b.hy)), 0f) * soften, Math.min(b.hx, b.hy));
            float rx = px - b.cx, ry = py - b.cy;
            float qx = Math.abs(rx) - (b.hx - gr), qy = Math.abs(ry) - (b.hy - gr);
            float sx = Math.signum(rx), sy = Math.signum(ry);
            if (qx >= 0f || qy >= 0f) {
                float mx = Math.max(qx, 0f), my = Math.max(qy, 0f);
                float l = Math.max((float) Math.sqrt(mx*mx + my*my), 1e-6f);
                out[0] = sx * mx / l; out[1] = sy * my / l;
            } else {
                float g = qx >= qy ? 1f : 0f;
                out[0] = sx * g; out[1] = sy * (1f - g);
            }
        }
        /** How deep the inside fade reaches into a box. */
        public static float depthOf(JoinBox b) {
            return Math.max(Math.min(b.r, Math.min(b.hx, b.hy)), .001f);
        }
        /** The joined body of pane a and its partner b, seen from a. */
        public static JoinSample sample(float px, float py, JoinBox a, JoinBox b,
                                       float reachPx, float bandPx, JoinBox aSide, JoinBox bSide) {
            float[] ga = new float[2], gb = new float[2];
            float da = sdBox(px, py, a), db = sdBox(px, py, b);
            direction(px, py, a, 1f, ga); direction(px, py, b, 1f, gb);
            float facing = Math.max(0f, Math.min(1f, .5f - .5f * (ga[0]*gb[0] + ga[1]*gb[1])));
            float inside = (1f - smoothstep(.5f * depthOf(a), depthOf(a), -da))
                    * (1f - smoothstep(.5f * depthOf(b), depthOf(b), -db));
            float k = Math.max(reachPx * facing * inside, .001f);
            float h = Math.max(k - Math.abs(da - db), 0f) / k;
            float m = h * h * .5f;
            float w = da <= db ? m : 1f - m;
            JoinSample out = new JoinSample();
            out.d = Math.min(da, db) - h*h*h*k/6f;
            out.gx = ga[0] + (gb[0]-ga[0])*w; out.gy = ga[1] + (gb[1]-ga[1])*w;
            direction(px, py, a, SOFTEN, ga); direction(px, py, b, SOFTEN, gb);
            out.bx = ga[0] + (gb[0]-ga[0])*w; out.by = ga[1] + (gb[1]-ga[1])*w;
            out.w = w; out.da = da; out.db = db;
            float sa = aSide == a ? da : sdBox(px, py, aSide);
            float sb = bSide == b ? db : sdBox(px, py, bSide);
            out.t = ramp(sa, sb, bandPx);
            out.mine = sa <= sb;
            return out;
        }
        /** The drop as the field sees it next to its body (reaches to the body's centre line). */
        public static JoinBox fieldBox(JoinBox drop, JoinBox body) {
            if (drop.cy >= body.cy)
                return JoinBox.of(drop.left(), Math.min(drop.top(), body.cy), drop.right(), drop.bottom(), drop.r);
            return JoinBox.of(drop.left(), drop.top(), drop.right(), Math.max(drop.bottom(), body.cy), drop.r);
        }
        /** The library's lens profile: how far a pixel depth px inside a rim is bent. */
        public static float bendPx(float depth, float rim, float refraction) {
            if (rim <= 0f || depth >= rim) return 0f;
            float x = 1f - Math.max(depth, 0f) / rim;
            return (1f - (float) Math.sqrt(Math.max(1f - x*x, 0f))) * refraction;
        }
        private LiquidJoin() {}
    }

    /** {@code effects/JoinOutline.kt}: the outline of a joined body as points, for the running glow. */
    public static final class JoinOutline {
        public static final float STEP_PX = 3f;
        public static final int MIN_POINTS = 64, MAX_POINTS = 1024;
        private static final float MARGIN_PX = 4f;
        private static final int MAX_STEPS = 96, BISECT = 6;
        private static final float STEP_SHARE = .9f, MIN_STEP_PX = .5f;

        public static int pointsFor(LiquidJoin.JoinBox a, LiquidJoin.JoinBox b, float marginPx) {
            float w = Math.max(a.right(), b.right()) - Math.min(a.left(), b.left()) + 2f * marginPx;
            float h = Math.max(a.bottom(), b.bottom()) - Math.min(a.top(), b.top()) + 2f * marginPx;
            return Math.max(MIN_POINTS, Math.min(MAX_POINTS, (int) Math.ceil(2f * (w + h) / STEP_PX)));
        }

        /** The joined body's closed line, offset inside its outline, as x,y pairs (the reference's trace). */
        public static float[] trace(LiquidJoin.JoinBox a, LiquidJoin.JoinBox b,
                                   float reachPx, float offsetPx, int count) {
            float margin = Math.abs(offsetPx) + reachPx / 6f + MARGIN_PX;
            float left = Math.min(a.left(), b.left()) - margin;
            float top = Math.min(a.top(), b.top()) - margin;
            float right = Math.max(a.right(), b.right()) + margin;
            float bottom = Math.max(a.bottom(), b.bottom()) + margin;
            float cx = Math.max(a.left() + 1f, Math.min(a.right() - 1f, b.cx));
            float cy = (a.cy + Math.max(a.top(), Math.min(a.bottom(), b.cy))) / 2f;
            float w = right - left, h = bottom - top;
            float perimeter = 2f * (w + h);
            Field field = new Field(a, b, reachPx);
            float[] outF = new float[count * 2];
            for (int i = 0; i < count; i++) {
                float s = perimeter * i / count;
                float px, py;
                if (s < w) { px = left + s; py = top; }
                else if (s < w + h) { s -= w; px = right; py = top + s; }
                else if (s < 2f * w + h) { s -= w + h; px = right - s; py = bottom; }
                else { s -= 2f * w + h; px = left; py = bottom - s; }
                float dx = cx - px, dy = cy - py;
                float length = (float) Math.sqrt(dx*dx + dy*dy);
                float ux = dx / Math.max(length, 1e-6f), uy = dy / Math.max(length, 1e-6f);
                float t = 0f, outside = 0f, hit = length;
                int steps = 0;
                while (t < length && steps < MAX_STEPS) {
                    float f = field.dist(px + ux*t, py + uy*t) + offsetPx;
                    if (f <= 0f) {
                        float lo = outside, hi = t;
                        for (int k = 0; k < BISECT; k++) {
                            float mid = (lo + hi) / 2f;
                            if (field.dist(px + ux*mid, py + uy*mid) + offsetPx <= 0f) hi = mid; else lo = mid;
                        }
                        hit = hi;
                        break;
                    }
                    outside = t;
                    t += Math.max((Math.min(field.lastD, f - offsetPx) + offsetPx) * STEP_SHARE, MIN_STEP_PX);
                    steps++;
                }
                outF[2*i] = px + ux*hit;
                outF[2*i+1] = py + uy*hit;
            }
            return outF;
        }
        public static float[] trace(LiquidJoin.JoinBox a, LiquidJoin.JoinBox b, float reachPx, float offsetPx) {
            return trace(a, b, reachPx, offsetPx,
                    pointsFor(a, b, Math.abs(offsetPx) + reachPx / 6f + MARGIN_PX));
        }

        /** The joined field's distance as the cover measures it (the reference's Field). */
        private static final class Field {
            private final LiquidJoin.JoinBox a, b;
            private final float reach;
            private final float[] ga = new float[2], gb = new float[2];
            float lastD = 0f;
            Field(LiquidJoin.JoinBox a, LiquidJoin.JoinBox b, float reach) {
                this.a = a; this.b = b; this.reach = reach;
            }
            float dist(float px, float py) {
                float da = LiquidJoin.sdBox(px, py, a), db = LiquidJoin.sdBox(px, py, b);
                LiquidJoin.direction(px, py, a, 1f, ga);
                LiquidJoin.direction(px, py, b, 1f, gb);
                float facing = Math.max(0f, Math.min(1f, .5f - .5f * (ga[0]*gb[0] + ga[1]*gb[1])));
                float inside = (1f - LiquidJoin.smoothstep(.5f * LiquidJoin.depthOf(a), LiquidJoin.depthOf(a), -da))
                        * (1f - LiquidJoin.smoothstep(.5f * LiquidJoin.depthOf(b), LiquidJoin.depthOf(b), -db));
                float k = Math.max(reach * facing * inside, .001f);
                float hh = Math.max(k - Math.abs(da - db), 0f) / k;
                float m = hh*hh*.5f;
                float w = da <= db ? m : 1f - m;
                float d = Math.min(da, db) - hh*hh*hh*k/6f;
                lastD = d;
                float gx = ga[0] + (gb[0]-ga[0])*w, gy = ga[1] + (gb[1]-ga[1])*w;
                return d / Math.max((float) Math.sqrt(gx*gx + gy*gy), LiquidJoin.MIN_DIRECTION);
            }
        }
        private JoinOutline() {}
    }

    private Effects() {}
}
