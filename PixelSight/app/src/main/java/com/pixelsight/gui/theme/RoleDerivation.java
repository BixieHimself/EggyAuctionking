package com.pixelsight.gui.theme;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Port of reference {@code color/RoleDerivation.kt}, itself ported line by line from
 * {@code lib/ui/theme_roles.dart} ({@code deriveRoles}, {@code readableOn}, {@code _guardAccent}, {@code withAccent},
 * {@code withPartner}, {@code onColor}, {@code accentKeepsMeaning}). The work runs on float colours as Flutter does
 * and rounds once (see {@link DColor}).
 */
public final class RoleDerivation {
    /** LOOK-39: the least hue distance, in degrees, an accent keeps from attention. */
    public static final double ACCENT_MIN_HUE_DISTANCE = 30.0;
    /** LOOK-39: the least CIEDE2000 difference an accent keeps from attention. */
    public static final double ACCENT_MIN_DELTA_E = 20.0;

    private static final DColor INK = new DColor(1.0, 0x11 / 255.0, 0x12 / 255.0, 0x14 / 255.0);

    /** A light theme's page: this share of its accent in the pack's background. */
    private static final double LIGHT_GROUND_TINT = .055;
    /** A light theme's controls and chips (surface3): this share of the ink under the page, and of the accent. */
    private static final double LIGHT_CONTROL_STEP = .085;
    private static final double LIGHT_CONTROL_TINT = .04;
    /** A light theme's hairline: its own ink at this alpha. */
    private static final float LIGHT_HAIRLINE_ALPHA = .14f;

    private RoleDerivation() {}

    /** Text that reads on {@code fill}: near-black ink or white, whichever measures better (Dart {@code onColor}). */
    public static int onColor(int fill) { return onColorD(DColor.from(fill)).toArgb(); }

    static DColor onColorD(DColor fill) {
        return DColor.contrast(INK, fill) >= DColor.contrast(DColor.WHITE, fill) ? INK : DColor.WHITE;
    }

    /** {@code color} moved toward {@code toward} only as far as it takes to reach {@code min} against every ground. */
    public static int readableOn(int color, int[] grounds, double min, int toward) {
        DColor[] gs = new DColor[grounds.length];
        for (int i = 0; i < grounds.length; i++) gs[i] = DColor.from(grounds[i]);
        return readableOnD(DColor.from(color), gs, min, DColor.from(toward)).toArgb();
    }

    static DColor readableOnD(DColor color, DColor[] grounds, double min, DColor toward) {
        DColor result = color;
        for (int i = 0; i <= 50; i++) {
            result = DColor.mix(color, toward, i / 50.0);
            if (allContrast(result, grounds, min)) break;
        }
        return result;
    }

    private static boolean allContrast(DColor c, DColor[] grounds, double min) {
        for (DColor g : grounds) if (DColor.contrast(c, g) < min) return false;
        return true;
    }

    /** The accent reads as text on {@code grounds} (4.5:1) and carries its own on-colour at 4.5:1 ({@code _guardAccent}). */
    static DColor guardAccentD(DColor accent, DColor[] grounds, boolean dark) {
        DColor far = dark ? DColor.WHITE : DColor.BLACK;
        DColor result = readableOnD(accent, grounds, 4.5, far);
        for (int i = 0; i < 40; i++) {
            if (DColor.contrast(onColorD(result), result) >= 4.5) break;
            result = DColor.mix(result, far, .04);
        }
        return result;
    }

    /** Whether {@code accent} keeps its meaning against {@code roles}' attention (LOOK-39; {@code accentKeepsMeaning}). */
    public static boolean accentKeepsMeaning(int accent, Roles roles) {
        DColor a = DColor.from(accent), att = DColor.from(roles.attention);
        return DColor.hueDistance(a, att) >= ACCENT_MIN_HUE_DISTANCE
                && DColor.deltaE2000(a, att) >= ACCENT_MIN_DELTA_E;
    }

    /** {@code Graphite.of(dark)} — the default pack's editorial roles from {@code FlutterKitRoles}. */
    public static Roles graphite(boolean dark) {
        return dark ? FlutterKit.GRAPHITEDARK : FlutterKit.GRAPHITELIGHT;
    }

    /**
     * Every role from an accent, a ground and a brightness, with the contrast floors built in (Dart {@code deriveRoles}):
     * text1 7:1, text2 and text3 4.5:1 on the ground and every surface, the accent reads as a link and carries its
     * on-colour, attention reads as text. {@code partners} are the theme's own second colours, tried in order.
     */
    public static Roles deriveRoles(int accent, int ground, boolean dark, Integer text, Integer attention,
                                    Integer success, int[] partners, boolean themed) {
        DColor far = dark ? DColor.WHITE : DColor.BLACK;
        Roles defaults = graphite(dark);
        boolean lightTheme = themed && !dark;
        DColor g = lightTheme ? DColor.mix(DColor.from(ground), DColor.from(accent), LIGHT_GROUND_TINT)
                : DColor.from(ground);
        DColor base = DColor.from(text != null ? text : defaults.text1);
        DColor surface1, surface2, surface3;
        if (dark) {
            surface1 = DColor.mix(g, base, .035);
            surface2 = DColor.mix(g, base, .065);
            surface3 = DColor.mix(g, base, .11);
        } else {
            surface1 = DColor.mix(g, DColor.WHITE, .8);
            surface2 = surface1;
            surface3 = lightTheme
                    ? DColor.mix(DColor.mix(g, base, LIGHT_CONTROL_STEP), DColor.from(accent), LIGHT_CONTROL_TINT)
                    : DColor.mix(g, base, .05);
        }
        DColor[] surfaces = {g, surface1, surface2, surface3};
        DColor attentionCard = DColor.alphaBlend(DColor.from(defaults.attentionSurface), surface1);
        DColor[] surfacesPlus = {g, surface1, surface2, surface3, attentionCard};
        DColor text1 = readableOnD(base, surfacesPlus, 7.0, far);
        DColor text2 = readableOnD(DColor.mix(text1, g, dark ? .36 : (lightTheme ? .22 : .30)), surfaces, 4.5, far);
        DColor text3 = readableOnD(DColor.mix(text1, g, dark ? .46 : (lightTheme ? .32 : .40)), surfaces, 4.5, far);
        DColor[] accentGrounds = {g, surface1};
        DColor a = guardAccentD(DColor.from(accent), accentGrounds, dark);
        DColor[] attGrounds = {g, surface1, attentionCard};
        DColor att = readableOnD(DColor.from(attention != null ? attention : defaults.attention), attGrounds, 4.5, far);
        DColor ok = readableOnD(DColor.from(success != null ? success : defaults.success), accentGrounds, 4.5, far);
        DColor[] codeGrounds = {surface1, surface2};
        int codeKeyword = readableOnD(DColor.from(defaults.codeKeyword), codeGrounds, 4.5, far).toArgb();
        int codeString = readableOnD(DColor.from(defaults.codeString), codeGrounds, 4.5, far).toArgb();
        int codeType = readableOnD(DColor.from(defaults.codeType), codeGrounds, 4.5, far).toArgb();
        List<DColor> candidates = new ArrayList<>();
        if (partners != null) for (int p : partners) candidates.add(DColor.from(p));
        candidates.add(DColor.from(defaults.codeKeyword));
        candidates.add(DColor.from(defaults.codeType));
        DColor partnerHue = DColor.from(defaults.codeKeyword);
        for (DColor c : candidates) {
            if (DColor.hueDistance(c, att) >= ACCENT_MIN_HUE_DISTANCE
                    && DColor.deltaE2000(c, att) >= ACCENT_MIN_DELTA_E
                    && DColor.deltaE2000(c, a) >= ACCENT_MIN_DELTA_E) { partnerHue = c; break; }
        }
        DColor p = guardAccentD(partnerHue, accentGrounds, dark);
        return new Roles(
                dark,
                g.toArgb(), surface1.toArgb(), surface2.toArgb(), surface3.toArgb(),
                lightTheme ? new Argb(text1.toArgb()).withAlpha(LIGHT_HAIRLINE_ALPHA) : defaults.hairline,
                text1.toArgb(), text2.toArgb(), text3.toArgb(),
                a.toArgb(), onColorD(a).toArgb(), p.toArgb(), onColorD(p).toArgb(),
                att.toArgb(), defaults.attentionFill, defaults.onAttentionFill,
                defaults.attentionSurface, defaults.attentionLine, ok.toArgb(), defaults.scrim,
                codeKeyword, codeString, codeType, defaults.elevationShadow);
    }

    /** Convenience overload with the reference's defaults. */
    public static Roles deriveRoles(int accent, int ground, boolean dark) {
        return deriveRoles(accent, ground, dark, null, null, null, null, false);
    }
}
