package com.pixelsight.gui.live;

/**
 * 逐函数移植 {@code native/ui/kit/src/commonMain/kotlin/.../ui/kit/live/LiveShaderLib.kt} 的
 * PRELUDE / TINT 数学，与 {@code LiveLook.kt} 的 LiveResolution / LiveUniforms 帧参数。
 *
 * 参考是 AGSL/SkSL 的逐像素 shader；本工程是纯 Java Canvas，把同一套数学在 CPU 上
 * 逐像素算成 Bitmap 再画（见 {@link LiveLooks}）。坐标约定完全照参考：
 * {@code fragCoord} 是渲染像素，{@code uRes} 是同一空间的绘制尺寸，{@code uDensity}
 * 是每 dp 的渲染像素——所以横屏/竖屏/不同 density 都走同一套归一化，不写死任何屏幕尺寸。
 */
public final class LiveShaderLib {
    private LiveShaderLib() {}

    // --- LiveShaderLib.PRELUDE 常量 ---
    public static final float ENCODE_RANGE = .32f;
    public static final float DITHER_STEPS = 1f;
    public static final float TINT_MAX_MIX = .2f;
    public static final float LAYER_MAX_LUMA = .15f;
    public static final String RES = "uRes", TIME = "uTime", INTENSITY = "uIntensity",
            DENSITY = "uDensity", DARK = "uDark", GROUND = "uGround", ACCENT = "uAccent",
            PARTNER = "uPartner", GLOW = "uGlow", INK = "uInk", ENCODE = "uEncode";

    // --- LiveLook.kt / LiveResolution ---
    public static final float FULL = 1f;
    public static final float FIELD = .5f;
    public static final boolean FORCE_FULL = false;
    public static float resolutionOf(float lookResolution, float cap) {
        if (FORCE_FULL) return FULL;
        float s = Math.min(lookResolution, cap);
        return Math.max(.25f, Math.min(FULL, s));
    }

    /** 一帧的全部输入（对应 PRELUDE 的 uniform + LiveUniforms 的字段，且供 ShaderFrame 作 key）。 */
    public static final class Frame {
        public float resX, resY, time, intensity, density, dark;
        public float[] ground = new float[3], accent = new float[3], partner = new float[3],
                glow = new float[3], ink = new float[3];
        public boolean encode;
        // MeshLook 的 look-specific uniforms
        public float[] p0 = new float[2], p1 = new float[2], p2 = new float[2], p3 = new float[2];
        public float breath;
        public Frame copy() {
            Frame f = new Frame();
            f.resX = resX; f.resY = resY; f.time = time; f.intensity = intensity;
            f.density = density; f.dark = dark; f.encode = encode; f.breath = breath;
            System.arraycopy(ground,0,f.ground,0,3); System.arraycopy(accent,0,f.accent,0,3);
            System.arraycopy(partner,0,f.partner,0,3); System.arraycopy(glow,0,f.glow,0,3);
            System.arraycopy(ink,0,f.ink,0,3);
            System.arraycopy(p0,0,f.p0,0,2); System.arraycopy(p1,0,f.p1,0,2);
            System.arraycopy(p2,0,f.p2,0,2); System.arraycopy(p3,0,f.p3,0,2);
            return f;
        }
    }

    // --- 标量工具 ---
    static float fract(float x) { return x - (float) Math.floor(x); }
    static float mix(float a, float b, float t) { return a + (b - a) * t; }
    static float clamp(float x, float a, float b) { return x < a ? a : x > b ? b : x; }
    static float smoothstep(float a, float b, float x) {
        float t = clamp((x - a) / (b - a), 0f, 1f);
        return t * t * (3f - 2f * t);
    }
    static float step(float edge, float x) { return x < edge ? 0f : 1f; }

    /** PRELUDE liveHash(float2)：无 sine 的 hash，移动端 GPU 坐标稳定。 */
    static float liveHash(float x, float y) {
        float qx = fract(x * .1031f), qy = fract(y * .1031f), qz = fract(x * .1031f);
        float d = qx * (qy + 33.33f) + qy * (qz + 33.33f) + qz * (qx + 33.33f);
        qx += d; qy += d; qz += d;
        return fract((qx + qy) * qz);
    }

    /** PRELUDE liveNoise(float2)：平滑值噪声 0..1。 */
    static float liveNoise(float x, float y) {
        float ix = (float) Math.floor(x), iy = (float) Math.floor(y);
        float fx = x - ix, fy = y - iy;
        float ux = fx * fx * (3f - 2f * fx), uy = fy * fy * (3f - 2f * fy);
        float a = liveHash(ix, iy), b = liveHash(ix + 1f, iy);
        float c = liveHash(ix, iy + 1f), d = liveHash(ix + 1f, iy + 1f);
        return mix(mix(a, b, ux), mix(c, d, ux), uy);
    }

    /** PRELUDE liveFbm(float2)：四个八度，每级旋转避免网格。0..~.94。 */
    static float liveFbm(float x, float y) {
        float v = 0f, a = .5f;
        for (int i = 0; i < 4; i++) {
            v += a * liveNoise(x, y);
            float nx = 1.6f * x + 1.2f * y, ny = -1.2f * x + 1.6f * y;
            x = nx + 7.31f; y = ny + 7.31f;
            a *= .5f;
        }
        return v;
    }

    /** PRELUDE liveIgn / liveDither：交错梯度噪声的三角抖动，一个 8-bit 台阶。 */
    static float liveIgn(float x, float y) {
        return fract(52.9829189f * fract(x * .06711056f + y * .00583715f));
    }
    static float liveDither(float x, float y) {
        return (liveIgn(x, y) + liveHash(x + 71.3f, y + 71.3f) - 1f) * (DITHER_STEPS / 255f);
    }

    /** PRELUDE liveEmit：写最终色（或降采样时把与 ground 的距离编码进 8-bit 层）。 */
    static void liveEmit(float[] col, float x, float y, Frame f) {
        if (f.encode) {
            for (int i = 0; i < 3; i++)
                col[i] = clamp(.5f + .5f * (col[i] - f.ground[i]) / ENCODE_RANGE, 0f, 1f);
        } else {
            float n = liveDither(x, y);
            for (int i = 0; i < 3; i++) col[i] = clamp(col[i] + n, 0f, 1f);
        }
    }

    /** PRELUDE liveVivid：把颜色从自身灰度再拉开 40%，让 look 加的是颜色而非灰雾。就地。 */
    static void liveVivid(float[] c) {
        float l = c[0] * .2126f + c[1] * .7152f + c[2] * .0722f;
        for (int i = 0; i < 3; i++) c[i] = clamp(l + (c[i] - l) * 1.4f, 0f, 1f);
    }

    /** PRELUDE liveGlow(base, tint, a)：光加到 ground 上。深色用 screen，浅色用染色。就地改 base。 */
    static void liveGlow(float[] base, float[] tint, float a, Frame f) {
        a = clamp(a, 0f, 1f);
        float[] t = tmp(tint);
        liveVivid(t);
        float[] dye = tmp(base);
        float mx = Math.max(Math.max(t[0], t[1]), Math.max(t[2], .02f));
        for (int i = 0; i < 3; i++) {
            float lit = 1f - (1f - base[i]) * (1f - t[i] * a);
            float hue = t[i] / mx;
            dye[i] = base[i] * mix(1f, hue, a);
            base[i] = mix(dye[i], lit, f.dark);
        }
    }

    /** PRELUDE liveOut(col, fragCoord)：与 ground 的距离软膝压到 cap，再抖动。 */
    static void liveOut(float[] col, float x, float y, Frame f) {
        float[] d = new float[]{col[0]-f.ground[0], col[1]-f.ground[1], col[2]-f.ground[2]};
        float m = (float) Math.sqrt(d[0]*d[0]+d[1]*d[1]+d[2]*d[2]);
        float cap = mix(.20f, .30f, f.dark), knee = cap * .6f;
        if (m > knee) {
            float room = cap - knee;
            float s = (knee + room * (1f - (float) Math.exp(-(m - knee) / room))) / m;
            for (int i = 0; i < 3; i++) d[i] *= s;
        }
        for (int i = 0; i < 3; i++) col[i] = f.ground[i] + d[i];
        liveEmit(col, x, y, f);
    }

    // --- TINT 工具 ---
    static float hash21(float x, float y) {
        float px = fract(x * 123.34f), py = fract(y * 456.21f);
        float d = px * (px + 45.32f) + py * (py + 45.32f);
        px += d; py += d;
        return fract(px * py);
    }
    static float vnoise(float x, float y) {
        float ix = (float) Math.floor(x), iy = (float) Math.floor(y);
        float fx = x - ix, fy = y - iy;
        float ux = fx * fx * (3f - 2f * fx), uy = fy * fy * (3f - 2f * fy);
        float a = hash21(ix, iy), b = hash21(ix + 1f, iy);
        float c = hash21(ix, iy + 1f), d = hash21(ix + 1f, iy + 1f);
        return mix(mix(a, b, ux), mix(c, d, ux), uy);
    }
    static float fbm2(float x, float y) {
        return .65f * vnoise(x, y) + .35f * vnoise(x * 2.03f + 11.7f, y * 2.03f + 11.7f);
    }
    static float isDark(Frame f) {
        float l = f.ground[0]*.2126f + f.ground[1]*.7152f + f.ground[2]*.0722f;
        return step(l, .5f);
    }
    /** TINT glowTint()：accent 在深底上朝文字色抬 20%。 */
    static void glowTint(Frame f, float[] out) {
        float k = .2f * isDark(f);
        for (int i = 0; i < 3; i++) out[i] = mix(f.accent[i], f.ink[i], k);
    }
    static float px(Frame f) { return 1f / Math.max(f.density, .5f); }
    static float lightBoost(float k, Frame f) {
        return mix(k, 1f, Math.max(isDark(f), clamp((f.intensity - 1f) / .6f, 0f, 1f)));
    }
    /** TINT liveOut(fragCoord, tint, a)：最多把 ground 朝 tint 推 TINT_MAX_MIX，再抖动。 */
    static float[] liveOutTint(float x, float y, float[] tint, float a, Frame f) {
        float m = clamp(a * f.intensity * .125f * lightBoost(1.6f, f), 0f, .2f);
        float[] col = new float[3];
        for (int i = 0; i < 3; i++) col[i] = mix(f.ground[i], tint[i], m);
        liveEmit(col, x, y, f);
        return col;
    }

    // --- 零分配 scratch（逐像素调用，单线程） ---
    private static final float[][] POOL = new float[16][3];
    private static int poolIdx = 0;
    static float[] tmp(float[] src) {
        float[] t = POOL[poolIdx++ & 15];
        t[0] = src[0]; t[1] = src[1]; t[2] = src[2];
        return t;
    }
    static float[] tmp3(float a, float b, float c) {
        float[] t = POOL[poolIdx++ & 15];
        t[0] = a; t[1] = b; t[2] = c;
        return t;
    }
}
