package com.pixelsight.gui.theme;

/**
 * Port of reference {@code color/ColorMath.kt} ({@code DColor}, {@code toD}, {@code mix}, {@code alphaBlend},
 * {@code luminance}, {@code contrast}, {@code hue}, {@code hueDistance}, {@code lab}, {@code deltaE2000Lab},
 * {@code deltaE2000}) and {@code color/Contrast.kt} ({@code relativeLuminance}, {@code wcagContrast},
 * {@code isRedHue}). A colour with float channels in 0..1, the way Flutter 3.27+ holds {@code Color}; the role
 * derivation runs on these and rounds once at the end (Flutter {@code toARGB32}).
 */
public final class DColor {
    public final double a, r, g, b;

    public DColor(double a, double r, double g, double b) {
        this.a = a; this.r = r; this.g = g; this.b = b;
    }

    public static final DColor WHITE = new DColor(1.0, 1.0, 1.0, 1.0);
    public static final DColor BLACK = new DColor(1.0, 0.0, 0.0, 0.0);

    public int toArgb() {
        return (q(a) << 24) | (q(r) << 16) | (q(g) << 8) | q(b);
    }

    private static int q(double x) {
        long v = Math.round(x * 255.0);
        return (int) Math.max(0, Math.min(255, v));
    }

    /** Flutter {@code withValues(alpha:)}. */
    public DColor withAlpha(double alpha) { return new DColor(alpha, r, g, b); }

    public static DColor from(int argb) {
        return new DColor(Argb.alpha(argb) / 255.0, Argb.red(argb) / 255.0,
                Argb.green(argb) / 255.0, Argb.blue(argb) / 255.0);
    }

    private static double lerpD(double a, double b, double t) { return a * (1.0 - t) + b * t; }
    private static double clamp1(double x) { return Math.max(0.0, Math.min(1.0, x)); }

    /** Flutter {@code Color.lerp} (float channels, clamped). The Dart {@code _mix}. */
    public static DColor mix(DColor x, DColor y, double t) {
        return new DColor(clamp1(lerpD(x.a, y.a, t)), clamp1(lerpD(x.r, y.r, t)),
                clamp1(lerpD(x.g, y.g, t)), clamp1(lerpD(x.b, y.b, t)));
    }

    /** Flutter {@code Color.alphaBlend(foreground, background)} (float channels). */
    public static DColor alphaBlend(DColor fg, DColor bg) {
        double alpha = fg.a;
        if (alpha == 0.0) return bg;
        double inv = 1.0 - alpha;
        double backAlpha = bg.a;
        if (backAlpha == 1.0) {
            return new DColor(1.0, fg.r * alpha + bg.r * inv,
                    fg.g * alpha + bg.g * inv, fg.b * alpha + bg.b * inv);
        }
        double ba = backAlpha * inv;
        double out = alpha + ba;
        return new DColor(out, (fg.r * alpha + bg.r * ba) / out,
                (fg.g * alpha + bg.g * ba) / out, (fg.b * alpha + bg.b * ba) / out);
    }

    /** Flutter {@code Color.computeLuminance}. */
    public static double luminance(DColor c) {
        return 0.2126 * lin(c.r) + 0.7152 * lin(c.g) + 0.0722 * lin(c.b);
    }

    private static double lin(double s) {
        return s <= 0.03928 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4);
    }

    /** Dart {@code contrastRatio} over float colours. */
    public static double contrast(DColor a, DColor b) {
        double la = luminance(a), lb = luminance(b);
        double hi = Math.max(la, lb), lo = Math.min(la, lb);
        return (hi + 0.05) / (lo + 0.05);
    }

    /** Flutter {@code HSVColor.fromColor(c).hue} (Dart {@code %} is Euclidean, so a negative remainder wraps). */
    public static double hue(DColor c) {
        double max = Math.max(c.r, Math.max(c.g, c.b));
        double min = Math.min(c.r, Math.min(c.g, c.b));
        double delta = max - min;
        double h;
        if (max == 0.0 || delta == 0.0) h = 0.0;
        else if (max == c.r) h = 60.0 * mod(((c.g - c.b) / delta), 6.0);
        else if (max == c.g) h = 60.0 * (((c.b - c.r) / delta) + 2);
        else h = 60.0 * (((c.r - c.g) / delta) + 4);
        return Double.isNaN(h) ? 0.0 : h;
    }

    private static double mod(double x, double y) {
        double v = x % y;
        return v < 0 ? v + y : v;
    }

    /** The distance between two colours' hues on the colour wheel, 0–180° (Dart {@code hueDistance}). */
    public static double hueDistance(DColor a, DColor b) {
        double d = Math.abs(hue(a) - hue(b));
        return d > 180 ? 360 - d : d;
    }

    /** CIE L*a*b* (D65) of an opaque sRGB colour (Dart {@code _lab}). */
    public static double[] lab(DColor c) {
        double r = linLab(c.r), g = linLab(c.g), b = linLab(c.b);
        double x = (r * .4124564 + g * .3575761 + b * .1804375) / .95047;
        double y = r * .2126729 + g * .7151522 + b * .0721750;
        double z = (r * .0193339 + g * .1191920 + b * .9503041) / 1.08883;
        double fx = f(x), fy = f(y), fz = f(z);
        return new double[]{116 * fy - 16, 500 * (fx - fy), 200 * (fy - fz)};
    }

    private static double linLab(double v) {
        return v <= 0.04045 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4);
    }

    private static double f(double t) {
        return t > 0.008856 ? Math.pow(t, 1.0 / 3) : 7.787 * t + 16.0 / 116;
    }

    /** CIEDE2000 of two L*a*b* colours (Sharma, Wu and Dalal 2005), line for line from Dart {@code deltaE2000Lab}. */
    public static double deltaE2000Lab(double[] lab1, double[] lab2) {
        double l1 = lab1[0], a1 = lab1[1], b1 = lab1[2];
        double l2 = lab2[0], a2 = lab2[1], b2 = lab2[2];
        double cBar = (Math.sqrt(a1 * a1 + b1 * b1) + Math.sqrt(a2 * a2 + b2 * b2)) / 2;
        double cBar7 = Math.pow(cBar, 7.0);
        double g = .5 * (1 - Math.sqrt(cBar7 / (cBar7 + Math.pow(25.0, 7.0))));
        double a1p = (1 + g) * a1, a2p = (1 + g) * a2;
        double c1p = Math.sqrt(a1p * a1p + b1 * b1);
        double c2p = Math.sqrt(a2p * a2p + b2 * b2);
        double h1p = mod(Math.toDegrees(Math.atan2(b1, a1p)) + 360, 360.0);
        double h2p = mod(Math.toDegrees(Math.atan2(b2, a2p)) + 360, 360.0);
        double dLp = l2 - l1, dCp = c2p - c1p;
        double dh = h2p - h1p;
        if (c1p * c2p == 0.0) dh = 0.0;
        else if (dh > 180) dh -= 360;
        else if (dh < -180) dh += 360;
        double dHp = 2 * Math.sqrt(c1p * c2p) * Math.sin(Math.toRadians(dh / 2));
        double lBarp = (l1 + l2) / 2;
        double cBarp = (c1p + c2p) / 2;
        double hBarp;
        if (c1p * c2p == 0.0) hBarp = h1p + h2p;
        else if (Math.abs(h1p - h2p) <= 180) hBarp = (h1p + h2p) / 2;
        else if (h1p + h2p < 360) hBarp = (h1p + h2p + 360) / 2;
        else hBarp = (h1p + h2p - 360) / 2;
        double t = 1 - .17 * Math.cos(Math.toRadians(hBarp - 30)) + .24 * Math.cos(Math.toRadians(2 * hBarp))
                + .32 * Math.cos(Math.toRadians(3 * hBarp + 6)) - .20 * Math.cos(Math.toRadians(4 * hBarp - 63));
        double dTheta = 30 * Math.exp(-Math.pow((hBarp - 275) / 25, 2.0));
        double cBarp7 = Math.pow(cBarp, 7.0);
        double rc = 2 * Math.sqrt(cBarp7 / (cBarp7 + Math.pow(25.0, 7.0)));
        double sl = 1 + .015 * Math.pow(lBarp - 50, 2.0) / Math.sqrt(20 + Math.pow(lBarp - 50, 2.0));
        double sc = 1 + .045 * cBarp;
        double sh = 1 + .015 * cBarp * t;
        double rt = -Math.sin(Math.toRadians(2 * dTheta)) * rc;
        return Math.sqrt(Math.pow(dLp / sl, 2.0) + Math.pow(dCp / sc, 2.0)
                + Math.pow(dHp / sh, 2.0) + rt * (dCp / sc) * (dHp / sh));
    }

    public static double deltaE2000(DColor a, DColor b) { return deltaE2000Lab(lab(a), lab(b)); }

    // ---- Contrast.kt (public API over 8-bit Argb) ----

    /** Flutter {@code Color.computeLuminance} (sRGB → linear, Rec. 709 weights). Alpha is ignored, as in Dart. */
    public static double relativeLuminance(int c) {
        double r = linChannel(Argb.red(c)), g = linChannel(Argb.green(c)), b = linChannel(Argb.blue(c));
        return 0.2126 * r + 0.7152 * g + 0.0722 * b;
    }

    private static double linChannel(int channel) {
        double s = channel / 255.0;
        return s <= 0.03928 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4);
    }

    public static double hueDistance(int a, int b) { return hueDistance(from(a), from(b)); }
    public static double deltaE2000(int a, int b) { return deltaE2000(from(a), from(b)); }

    /** WCAG contrast ratio (Dart {@code contrastRatio}, {@code lib/ui/theme_roles.dart}). */
    public static double wcagContrast(int a, int b) {
        double la = relativeLuminance(a), lb = relativeLuminance(b);
        double hi = Math.max(la, lb), lo = Math.min(la, lb);
        return (hi + 0.05) / (lo + 0.05);
    }

    /** The one "is this red" test (Dart {@code test/support/no_red.dart}); B-KIT-056. */
    public static boolean isRedHue(int c) {
        DColor d = from(c);
        double max = Math.max(d.r, Math.max(d.g, d.b));
        double min = Math.min(d.r, Math.min(d.g, d.b));
        double saturation = max == 0.0 ? 0.0 : (max - min) / max;
        double h = hue(d);
        return (h <= 12 || h >= 345) && saturation >= .45 && max >= .45;
    }
}
