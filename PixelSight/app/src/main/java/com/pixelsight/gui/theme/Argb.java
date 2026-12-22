package com.pixelsight.gui.theme;


/**
 * Port of reference {@code native/ui/design/.../color/Argb.kt} ({@code Argb}, {@code argb}, {@code lerp},
 * {@code Argb.over}, {@code withAlpha}). One colour is 0xAARRGGBB; all channels are 8-bit as in the reference's
 * {@code value class Argb}. We keep the literal {@code int} representation so every ported function can be
 * compared line by line with the Kotlin source.
 */
public final class Argb {
    public final int v;

    public Argb(int v) { this.v = v; }

    public int alpha() { return (v >>> 24) & 0xFF; }
    public int red() { return (v >> 16) & 0xFF; }
    public int green() { return (v >> 8) & 0xFF; }
    public int blue() { return v & 0xFF; }

    /** Flutter {@code withValues(alpha:)}; rounding as Flutter's 8-bit storage. */
    public int withAlpha(float alpha) {
        float a = clamp01(alpha);
        return (Math.round(a * 255f) << 24) | (v & 0xFFFFFF);
    }

    /** {@code argb(0xFF0B0C0E)}: a literal as Flutter writes it. */
    public static int argb(long hex) { return (int) hex; }

    /** Flutter {@code Color.lerp} per channel (the Dart {@code _mix}). */
    public static int lerp(int a, int b, float t) {
        int aa = ch(alpha(a), alpha(b), t);
        int rr = ch(red(a), red(b), t);
        int gg = ch(green(a), green(b), t);
        int bb = ch(blue(a), blue(b), t);
        return (aa << 24) | (rr << 16) | (gg << 8) | bb;
    }

    private static int ch(int x, int y, float t) {
        return clamp255(Math.round(x + (y - x) * t));
    }

    /** Flutter {@code Color.alphaBlend(foreground, background)}: {@code fg} painted over {@code bg}. */
    public static int over(int fg, int bg) {
        float fa = alpha(fg) / 255f;
        if (fa == 0f) return bg;
        float ba = alpha(bg) / 255f;
        float outA = fa + ba * (1 - fa);
        if (outA == 0f) return 0;
        int a = Math.round(outA * 255f);
        return (a << 24)
                | (chBlend(red(fg), red(bg), fa, ba, outA) << 16)
                | (chBlend(green(fg), green(bg), fa, ba, outA) << 8)
                | chBlend(blue(fg), blue(bg), fa, ba, outA);
    }

    private static int chBlend(int f, int b, float fa, float ba, float outA) {
        return clamp255(Math.round((f * fa + b * ba * (1 - fa)) / outA));
    }

    public static int alpha(int c) { return (c >>> 24) & 0xFF; }
    public static int red(int c) { return (c >> 16) & 0xFF; }
    public static int green(int c) { return (c >> 8) & 0xFF; }
    public static int blue(int c) { return c & 0xFF; }

    static float clamp01(float x) { return x < 0f ? 0f : (x > 1f ? 1f : x); }
    static int clamp255(int x) { return x < 0 ? 0 : (x > 255 ? 255 : x); }

    @Override public String toString() {
        return "#" + String.format("%08X", v);
    }
}
