package com.pixelsight.gui.live;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 逐函数移植 {@code native/ui/kit/src/commonMain/kotlin/.../ui/kit/live/LiveLooks.kt} 与
 * {@code live/looks/*.kt} 的七个 look（Aurora / GlowSpill / Mesh / Silk / Topo / LightRays / DotRipple）。
 *
 * 参考每个 look 是一段 AGSL 逐像素 shader；这里把 shader 的 main() 逐行搬成 CPU 版的
 * {@link #shade}，共用 {@link LiveShaderLib} 的 PRELUDE/TINT 数学，着色完写进 Bitmap 再按
 * LiveResolution 放大绘制。常量、坐标归一化、uDensity/uRes/uTime/uIntensity 全部照参考，
 * 没有"看起来像"的自写几何。
 */
public final class LiveLooks {
    private LiveLooks() {}

    /** 工程 LOOK_PICKS / LiveLooks.offered 的七个实时背景，顺序与 ClickGuiView.LIVE_LOOKS 一致。 */
    public static final String[] IDS =
            {"aurora", "glowSpill", "mesh", "silk", "topo", "lightRays", "dotRipple"};
    /** KitLiveBackground.STILL_SECONDS：定格帧显示的那个"每个 look 都构图从容"的时刻。 */
    public static final float STILL_SECONDS = 40f;
    /** KitLiveBackground.LIVE_LOOK_FPS / GLASS_PICTURE_FPS：页面背景最多每秒 15 步。 */
    public static final int LIVE_LOOK_FPS = 15;

    public static boolean draws(String id) {
        if (id == null) return false;
        for (String s : IDS) if (s.equals(id)) return true;
        return false;
    }

    /** LiveLook.resolution：细线/点 look 用 FULL，平滑色场用 FIELD（对应各 kt 的 override）。 */
    public static float resolution(String id) {
        if ("topo".equals(id) || "lightRays".equals(id) || "dotRipple".equals(id)) return LiveShaderLib.FULL;
        return LiveShaderLib.FIELD;
    }

    // --- MeshLook.kt 的 LiveOrbit / LiveWave / QUARTER_TURN ---
    private static final float QUARTER_TURN = 1.5707964f;
    private static final float MESH_SPEED = .12f;
    private static final float[][] MESH_ORBITS = {
        // x: mid, swing, speed, phase ; y: mid, swing, speed, phase
        {.20f, .15f, .7f, 0f,       .10f, .06f, .5f, QUARTER_TURN},
        {.85f, .10f, .6f, QUARTER_TURN, .32f, .08f, .4f, 0f},
        {.30f, .20f, .3f, 0f,       .62f, .06f, .8f, QUARTER_TURN},
        {.70f, .15f, .5f, 1f,       .95f, .05f, .9f, QUARTER_TURN},
    };
    private static float waveAt(float mid, float swing, float speed, float phase, float t) {
        return mid + swing * (float) Math.sin(speed * t + phase);
    }
    /** MeshLook.uniforms：每帧一次，把四个点与呼吸写进 Frame（不逐像素算）。 */
    public static void uniforms(LiveShaderLib.Frame f) {
        if (f == null) return;
        float t = f.time * MESH_SPEED;
        float[][] dst = {f.p0, f.p1, f.p2, f.p3};
        for (int i = 0; i < 4; i++) {
            float[] o = MESH_ORBITS[i];
            dst[i][0] = waveAt(o[0], o[1], o[2], o[3], t);
            dst[i][1] = waveAt(o[4], o[5], o[6], o[7], t);
        }
        f.breath = (float) Math.sin(t);
    }

    /** AuroraLook.curtain：两层光幕的下沿、向上衰减与竖射线。 */
    private static float curtain(float px, float py, float t, float k) {
        float wave = .05f * (float) Math.sin(px * 2.6f + t * 1.3f + k * 2.1f)
                + .11f * (LiveShaderLib.liveFbm(px * 1.1f + t * .45f + k * 4f, k + t * .2f) - .45f);
        float y0 = .26f + .14f * k + wave;
        float d = y0 - py;
        float above = (float) Math.exp(-Math.max(d, 0f) * LiveShaderLib.mix(5f, 8f, k));
        float below = (float) Math.exp(-Math.max(-d, 0f) * 22f);
        float rays = .72f + .28f * LiveShaderLib.liveNoise(px * 14f + k * 9f + t * .6f, t * .35f);
        return above * below * rays;
    }

    /** MeshLook.pool：aspect-true 空间里半径 s（页高份额）的一池光。 */
    private static float pool(float qx, float qy, float cx, float cy, float aspect, float s) {
        float dx = qx - cx * aspect, dy = qy - cy;
        return (float) Math.exp(-(dx * dx + dy * dy) / (2f * s * s));
    }

    /** TopoLook.height：缓慢漂移的地形。 */
    private static float topoHeight(float qx, float qy, float t) {
        float dx = t * .011f, dy = -t * .007f;
        return LiveShaderLib.fbm2(qx + dx, qy + dy)
                + .35f * LiveShaderLib.vnoise(qx * .5f - dx * 1.7f, qy * .5f - dy * 1.7f);
    }

    /** DotRippleLook.ring：40dp/s 外扩、260dp 间距、随距离衰减的环。 */
    private static float ring(float px, float py, float cx, float cy, float t) {
        float d = (float) Math.hypot(px - cx, py - cy);
        float w = .5f + .5f * (float) Math.sin(d * .0242f - t * .97f);
        return w * w * w * (float) Math.exp(-d * .0014f);
    }

    /**
     * 一个像素的着色，等价于各 look 的 {@code half4 main(float2 fragCoord)}。
     * 返回 0..1 的 sRGB（已过 liveEmit / liveOut）。
     */
    public static float[] shade(String id, LiveShaderLib.Frame f, float fcx, float fcy) {
        float[] col = LiveShaderLib.tmp3(f.ground[0], f.ground[1], f.ground[2]);
        float[] a = f.accent, b = f.partner, g = f.glow;

        if ("aurora".equals(id)) {
            // AuroraLook.main
            float px = fcx / f.resY, py = fcy / f.resY;
            float t = f.time * .05f;
            float haze = LiveShaderLib.liveFbm(px * 1.5f + t * .6f, py * 1.5f - t * .4f);
            float side = LiveShaderLib.smoothstep(.25f, .75f,
                    LiveShaderLib.liveNoise(px * .8f + t * .2f, py * .8f + 3f));
            float hz = LiveShaderLib.smoothstep(.3f, .85f, haze) * .11f * f.intensity;
            LiveShaderLib.liveGlow(col, a, hz * (1f - side), f);
            LiveShaderLib.liveGlow(col, b, hz * side, f);
            float aspect = f.resX / f.resY;
            float qx = px / Math.max(aspect, .001f) * 1.2f, qy = py;
            float c0 = curtain(qx, qy, t, 0f);
            float c1 = curtain(qx + .37f, qy, t * .8f, 1f);
            float fade = LiveShaderLib.smoothstep(.95f, .15f, py);
            float[] tint0 = LiveShaderLib.tmp3(
                    LiveShaderLib.mix(a[0], g[0], .5f + .5f * (float) Math.sin(qx * 2f + t)),
                    LiveShaderLib.mix(a[1], g[1], .5f + .5f * (float) Math.sin(qx * 2f + t)),
                    LiveShaderLib.mix(a[2], g[2], .5f + .5f * (float) Math.sin(qx * 2f + t)));
            LiveShaderLib.liveGlow(col, tint0, c0 * fade * .42f * f.intensity, f);
            LiveShaderLib.liveGlow(col, b, c1 * fade * .30f * f.intensity, f);
            LiveShaderLib.liveOut(col, fcx, fcy, f);
            return col;
        }

        if ("glowSpill".equals(id)) {
            // GlowSpillLook.main
            float px = fcx / f.resY, py = fcy / f.resY;
            float aspect = f.resX / f.resY, t = f.time;
            float breathe = .6f * (float) Math.sin(t * .21f) + .4f * (float) Math.sin(t * .13f + 1.7f);
            float sway = .035f * (float) Math.sin(t * .07f) + .02f * (float) Math.sin(t * .043f + 2.3f);
            float cx = aspect * (.5f + sway), cy = 1.06f;
            float dx = px - cx, dy = py - cy;
            float lean = 1f + .06f * (float) Math.sin(dx * 3.1f + t * .05f);
            float r = (float) Math.hypot(dx * .82f, dy * lean) / (.66f + .025f * breathe);
            float body = 1f / (1f + 3.2f * r * r);
            float tail = (float) Math.exp(-r * r * 1.1f);
            float glow = body * tail;
            float core = (float) Math.exp(-r * r * 7f);
            float k = LiveShaderLib.smoothstep(.15f, .75f, glow);
            float[] hue = LiveShaderLib.tmp3(
                    LiveShaderLib.mix(b[0], a[0], k), LiveShaderLib.mix(b[1], a[1], k),
                    LiveShaderLib.mix(b[2], a[2], k));
            float share = LiveShaderLib.mix(.65f, 1f, f.dark) * f.intensity;
            LiveShaderLib.liveGlow(col, hue, glow * .30f * share, f);
            LiveShaderLib.liveGlow(col, g, core * .10f * share, f);
            LiveShaderLib.liveOut(col, fcx, fcy, f);
            return col;
        }

        if ("mesh".equals(id)) {
            // MeshLook.main
            float aspect = f.resX / f.resY;
            float qx = fcx / f.resY, qy = fcy / f.resY, t = f.time;
            // float2(liveNoise(q*2.2+t*.017), liveNoise(q*2.2+9-t*.013)) 两个分量同时基于原始 q
            float wx = LiveShaderLib.liveNoise(qx * 2.2f + t * .017f, qy * 2.2f + t * .017f);
            float wy = LiveShaderLib.liveNoise(qx * 2.2f + 9f - t * .013f, qy * 2.2f + 9f - t * .013f);
            qx += .06f * (wx - .5f); qy += .06f * (wy - .5f);
            float k = (.21f + .015f * f.breath) * f.intensity;
            LiveShaderLib.liveGlow(col, a, pool(qx, qy, f.p0[0], f.p0[1], aspect, .20f) * k, f);
            LiveShaderLib.liveGlow(col, b, pool(qx, qy, f.p1[0], f.p1[1], aspect, .22f) * k, f);
            LiveShaderLib.liveGlow(col, g, pool(qx, qy, f.p2[0], f.p2[1], aspect, .17f) * k * .8f, f);
            LiveShaderLib.liveGlow(col, b, pool(qx, qy, f.p3[0], f.p3[1], aspect, .19f) * k * .9f, f);
            LiveShaderLib.liveOut(col, fcx, fcy, f);
            return col;
        }

        if ("silk".equals(id)) {
            // SilkLook.main
            float px = fcx / f.resY, py = fcy / f.resY, t = f.time * .05f;
            float bend = LiveShaderLib.liveFbm(px * .8f + t * .5f, py * .8f - t * .3f);
            float v = px * 1.1f + py * .8f + bend * 1.5f;
            float phase = v * 3f + t * 1.4f;
            float slope = (float) Math.cos(phase);
            float lit = .5f + .5f * slope;
            float body = lit * lit * (.75f + .25f * (float) Math.sin(phase * .37f - t * .6f));
            float sheen = (float) Math.exp(-(1f - slope) * LiveShaderLib.mix(16f, 9f, bend));
            float hueAt = LiveShaderLib.smoothstep(.3f, .7f,
                    LiveShaderLib.liveNoise(px * .9f - t * .4f, py * .9f + t * .25f));
            float settle = 1f - .45f * LiveShaderLib.smoothstep(.55f, 1f, py);
            float k = (.03f + .19f * body) * settle * f.intensity;
            LiveShaderLib.liveGlow(col, a, k * (1f - hueAt), f);
            LiveShaderLib.liveGlow(col, b, k * hueAt, f);
            LiveShaderLib.liveGlow(col, g, sheen * .13f * settle * f.intensity, f);
            LiveShaderLib.liveOut(col, fcx, fcy, f);
            return col;
        }

        // --- TINT looks：以下都按 dp 空间（fragCoord/uDensity）计算 ---
        float ppx = fcx / f.density, ppy = fcy / f.density;
        float sx = f.resX / f.density, sy = f.resY / f.density, t = f.time;
        float[] tint = new float[3];

        if ("topo".equals(id)) {
            // TopoLook.main
            final float scale = .0065f, bands = 14f, e = scale;
            float qx = ppx * scale, qy = ppy * scale;
            float h = topoHeight(qx, qy, t);
            float hx = topoHeight(qx + e, qy, t), hy = topoHeight(qx, qy + e, t);
            float slope = (float) Math.hypot(hx - h, hy - h) * bands + 1e-4f;
            float ff = h * bands;
            float fr = LiveShaderLib.fract(ff + .5f);
            float dist = Math.abs(fr - .5f) / slope;
            float major = LiveShaderLib.step(Math.abs(LiveShaderLib.fract((float) Math.floor(ff + .5f) / 5f)), .01f);
            float w = LiveShaderLib.mix(.5f, .9f, major);
            float line = 1f - LiveShaderLib.smoothstep(w, w + LiveShaderLib.px(f) * 1.2f, dist);
            float[] gt = new float[3]; LiveShaderLib.glowTint(f, gt);
            float km = .6f + .3f * major;
            for (int i = 0; i < 3; i++) tint[i] = LiveShaderLib.mix(f.ink[i], gt[i], km);
            return LiveShaderLib.liveOutTint(fcx, fcy, tint,
                    line * LiveShaderLib.mix(.42f, .75f, major), f);
        }

        if ("lightRays".equals(id)) {
            // LightRaysLook.main
            float srcX = sx * (.18f + .04f * (float) Math.sin(t * .03f)), srcY = -sy * .12f;
            float vx = ppx - srcX, vy = ppy - srcY;
            float ang = (float) Math.atan2(vx, vy);
            float dist = (float) Math.hypot(vx, vy);
            float sway = t * .04f;
            float rays = .5f + .5f * (float) Math.sin(ang * 23f + sway * 3f);
            rays *= .55f + .45f * (float) Math.sin(ang * 37f - sway * 2f + 1.3f);
            rays = rays * .7f + .3f * LiveShaderLib.vnoise(ang * 18f, t * .05f);
            rays = LiveShaderLib.smoothstep(.15f, .95f, rays);
            float fall = (float) Math.exp(-dist / (sy * .55f));
            float cone = LiveShaderLib.smoothstep(1.45f, .2f, Math.abs(ang - .35f));
            float glow = (float) Math.exp(-dist / (sy * .22f)) * .35f;
            LiveShaderLib.glowTint(f, tint);
            return LiveShaderLib.liveOutTint(fcx, fcy, tint,
                    (rays * .85f * cone + glow) * fall, f);
        }

        if ("dotRipple".equals(id)) {
            // DotRippleLook.main
            float c1x = sx * (.30f + .12f * (float) Math.sin(t * .05f));
            float c1y = sy * (.28f + .08f * (float) Math.cos(t * .04f));
            float c2x = sx * (.74f + .10f * (float) Math.cos(t * .035f));
            float c2y = sy * (.72f + .10f * (float) Math.sin(t * .045f));
            final float cell = 22f;
            float gx = ((float) Math.floor(ppx / cell) + .5f) * cell;
            float gy = ((float) Math.floor(ppy / cell) + .5f) * cell;
            float wave = Math.max(ring(gx, gy, c1x, c1y, t), ring(gx, gy, c2x, c2y, t + 2.1f));
            float r = 1f + 1.8f * wave;
            float d = (float) Math.hypot(ppx - gx, ppy - gy);
            float p = LiveShaderLib.px(f);
            float disc = 1f - LiveShaderLib.smoothstep(r - p, r + p, d);
            float[] gt = new float[3]; LiveShaderLib.glowTint(f, gt);
            float kw = .4f + .6f * wave;
            for (int i = 0; i < 3; i++) tint[i] = LiveShaderLib.mix(f.ink[i], gt[i], kw);
            return LiveShaderLib.liveOutTint(fcx, fcy, tint, disc * (.45f + 1f * wave), f);
        }
        return col;
    }

    // --- KitLiveBackground / LiveShaderLayer 的帧调度（ShaderFrame key + 缓存） ---
    private static final int CACHE_MAX = 8;
    /** 帧在后台线程生成、主线程只读：缓存必须线程安全（ShaderFrame key 命中就完全不重算）。 */
    private static final Map<String, Bitmap> CACHE = Collections.synchronizedMap(
            new LinkedHashMap<String, Bitmap>() {
                @Override protected boolean removeEldestEntry(Map.Entry<String, Bitmap> e) { return size() > CACHE_MAX; }
            });
    /** 同一背景参数下最近算好的一帧：新帧还没算完时先用它，避免闪回纯底色。 */
    private static final int LAST_MAX = 4;
    private static final Map<String, Bitmap> LAST = Collections.synchronizedMap(
            new LinkedHashMap<String, Bitmap>() {
                @Override protected boolean removeEldestEntry(Map.Entry<String, Bitmap> e) { return size() > LAST_MAX; }
            });
    public static int cacheSize() { synchronized (CACHE) { return CACHE.size(); } }
    public static void clearCache() {
        synchronized (CACHE) { CACHE.clear(); }
        synchronized (LAST) { LAST.clear(); }
    }

    /** 去掉 key 里的时间字段，得到同 look/尺寸/配色/强度的回退键。 */
    private static String baseKey(String key) {
        if (key == null) return "";
        String[] p = key.split("\\|", -1);
        if (p.length != 12) return key;
        return p[0] + "|" + p[1] + "|" + p[2] + "|" + p[4] + "|" + p[5] + "|" + p[6]
                + "|" + p[7] + "|" + p[8] + "|" + p[9] + "|" + p[10] + "|" + p[11];
    }

    /** LiveUniforms.setSize + setFrame：把设备参数写进 Frame，Mesh 的 look-specific uniform 在这里设。 */
    public static LiveShaderLib.Frame frame(String id, int sw, int sh, float density, float time,
                                           float intensity, boolean dark, int ground, int accent,
                                           int partner, int glow, int ink) {
        LiveShaderLib.Frame f = new LiveShaderLib.Frame();
        f.resX = sw; f.resY = sh; f.time = time; f.intensity = intensity;
        f.density = density; f.dark = dark ? 1f : 0f;
        rgb(f.ground, ground); rgb(f.accent, accent); rgb(f.partner, partner);
        rgb(f.glow, glow); rgb(f.ink, ink);
        if ("mesh".equals(id)) uniforms(f);
        return f;
    }
    private static void rgb(float[] out, int c) {
        out[0] = ((c >> 16) & 255) / 255f;
        out[1] = ((c >> 8) & 255) / 255f;
        out[2] = (c & 255) / 255f;
    }

    /**
     * 画一帧到 [left,top,right,bottom]：按 LiveResolution.of 得降采样尺寸，逐像素跑 shade，
     * 再按参考的 reducedResolution 放大绘制。uDensity = density * scale（LiveShaderLayer.setSize）。
     */
    /** ShaderFrame(look,t,strength,palette,sw,sh,density,encoded)：一帧像素的全部输入。
     *  相同 key 命中缓存就不再算；参考里「clock step 只重录这一层，页面内容不重绘」靠它。 */
    public static String frameKey(String id, RectF dst, float density, float time, float intensity,
                                  boolean dark, int ground, int accent, int partner, int glow, int ink) {
        float scale = LiveShaderLib.resolutionOf(resolution(id), 1f);
        int sw = Math.max(1, Math.round(dst.width() * scale));
        int sh = Math.max(1, Math.round(dst.height() * scale));
        float renderDensity = Math.max(.5f, density * scale);
        boolean encode = scale < 1f;
        return id + "|" + sw + "x" + sh + "|" + renderDensity + "|" + time + "|"
                + intensity + "|" + dark + "|" + ground + "|" + accent + "|" + partner + "|" + glow + "|" + ink + "|" + encode;
    }

    public static boolean cached(String key) { return CACHE.containsKey(key); }

    /** 后台线程：按 LiveResolution 的降采样尺寸逐像素跑 shade，写进 Bitmap。
     *  主线程绝不调用这里——LiveShaderLayer 在独立 graphicsLayer 里由 GPU 跑，Java 投影把同样的
     *  CPU 成本挪到后台，主线程只做一次 drawBitmap。 */
    public static Bitmap compute(String key, String id, RectF dst, float density, float time,
                                 float intensity, boolean dark, int ground, int accent,
                                 int partner, int glow, int ink) {
        float scale = LiveShaderLib.resolutionOf(resolution(id), 1f);
        int sw = Math.max(1, Math.round(dst.width() * scale));
        int sh = Math.max(1, Math.round(dst.height() * scale));
        float renderDensity = Math.max(.5f, density * scale);
        boolean encode = scale < 1f;   // reduced pass 由 FINISH 在全分辨率解码 + 抖动
        LiveShaderLib.Frame f = frame(id, sw, sh, renderDensity, time, intensity, dark,
                ground, accent, partner, glow, ink);
        f.encode = encode;
        int[] px = new int[sw * sh];
        float[] tint = new float[3];
        for (int y = 0; y < sh; y++) {
            for (int x = 0; x < sw; x++) {
                float[] c = shade(id, f, x + .5f, y + .5f);
                for (int i = 0; i < 3; i++) {
                    float v = encode ? f.ground[i] + (c[i] - .5f) * 2f * LiveShaderLib.ENCODE_RANGE : c[i];
                    if (encode) v += LiveShaderLib.liveDither(x + .5f, y + .5f);
                    tint[i] = LiveShaderLib.clamp(v, 0f, 1f);
                }
                px[y * sw + x] = (255 << 24) | (Math.round(tint[0] * 255f) << 16)
                        | (Math.round(tint[1] * 255f) << 8) | Math.round(tint[2] * 255f);
            }
        }
        Bitmap bm = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888);
        bm.setPixels(px, 0, sw, 0, 0, sw, sh);
        synchronized (CACHE) { CACHE.put(key, bm); }
        synchronized (LAST) { LAST.put(baseKey(key), bm); }
        return bm;
    }

    /** 主线程只做一次 bitmap blit；新帧还没算完时回退到同一背景参数最近一帧，绝不闪回纯底色。 */
    public static boolean draw(Canvas canvas, RectF dst, Paint paint, String key, int ground) {
        if (dst == null || dst.width() <= 0 || dst.height() <= 0) return false;
        Bitmap bm = CACHE.get(key);
        if (bm == null) bm = LAST.get(baseKey(key));
        if (bm == null) return false;
        canvas.drawBitmap(bm, new Rect(0, 0, bm.getWidth(), bm.getHeight()), dst, paint);
        return true;
    }
}
