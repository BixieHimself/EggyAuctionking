package com.pixelsight.gui.theme;

import com.pixelsight.gui.theme.Appearance.Corners;
import com.pixelsight.gui.theme.Appearance.Depth;
import com.pixelsight.gui.theme.Appearance.Edges;
import com.pixelsight.gui.theme.Appearance.FineTuneChoice;
import com.pixelsight.gui.theme.Appearance.Style;

/**
 * Port of reference {@code style/StyleResolver.kt} ({@code spec}, {@code effectiveStyle}, {@code knobsFor},
 * {@code corner}, {@code paneCorner}, {@code adjust}, {@code offWhenChosen}) and the {@code adjustRoles} hooks of
 * the six {@code style/*Spec.kt} schools plus {@code color/PacksSignal.kt} ({@code SignalPalette.adjust}).
 * The knobs and the role adjustments are the part the Canvas app reads; {@code resolve(SurfaceRequest)}'s decoration
 * values are consumed by the drawing port in {@link SurfaceRoles}.
 */
public final class StyleResolver {

    /** The fine-tune knobs in force (Dart {@code Knobs}). */
    public static final class Knobs {
        public Corners corners = Corners.Round;
        public Depth depth = Depth.Flat;
        public Edges edges = Edges.None;
        public Knobs() {}
        public Knobs(Corners c, Depth d, Edges e) { corners = c; depth = d; edges = e; }
        public Knobs copy() { return new Knobs(corners, depth, edges); }
    }

    /** A school's tokens (the fields the native port reads), from the six {@code *Spec.kt} files. */
    public static final class StyleTokens {
        public final Knobs defaults;
        public final boolean keepsUnderHighContrast, dependsOnDepth, flattensNested, blursBehind, flatLists;
        public final float sharpRadius, paneCornerBoostDp, paneInsetDp, maxLiveStrength;
        public final boolean liveOffWhenChosen;
        public StyleTokens(Knobs defaults, boolean keepsUnderHighContrast, boolean dependsOnDepth,
                           boolean flattensNested, boolean blursBehind, boolean flatLists,
                           float sharpRadius, float paneCornerBoostDp, float paneInsetDp,
                           float maxLiveStrength, boolean liveOffWhenChosen) {
            this.defaults = defaults; this.keepsUnderHighContrast = keepsUnderHighContrast;
            this.dependsOnDepth = dependsOnDepth; this.flattensNested = flattensNested;
            this.blursBehind = blursBehind; this.flatLists = flatLists;
            this.sharpRadius = sharpRadius; this.paneCornerBoostDp = paneCornerBoostDp;
            this.paneInsetDp = paneInsetDp; this.maxLiveStrength = maxLiveStrength;
            this.liveOffWhenChosen = liveOffWhenChosen;
        }
    }

    public static StyleTokens spec(Style style) {
        switch (style) {
            case Solid: return new StyleTokens(new Knobs(), false, false, false, false, true,
                    FlutterKit.STYLE_SOLID_SHARP_RADIUS, 0f, 0f, 1.6f, false);
            case Glass: return new StyleTokens(new Knobs(), false, false, false, true, false,
                    2f, 6f, 6f, 1.6f, false);
            case Soft: return new StyleTokens(new Knobs(Corners.Round, Depth.Raised, Edges.None), false, true,
                    false, false, false, FlutterKit.STYLE_SOFT_SHARP_RADIUS, 0f, 0f, .7f, false);
            case Brutal: return new StyleTokens(new Knobs(Corners.Soft, Depth.Raised, Edges.None), true, false,
                    true, false, false, FlutterKit.STYLE_BRUTAL_SHARP_RADIUS, 0f, 0f, .7f, false);
            case Paper: return new StyleTokens(new Knobs(Corners.Sharp, Depth.Flat, Edges.None), true, false,
                    false, false, false, FlutterKit.STYLE_PAPER_SHARP_RADIUS, 0f, 0f, 1.6f, true);
            case Signal: default: return new StyleTokens(new Knobs(Corners.Sharp, Depth.Flat, Edges.None), true,
                    false, false, false, true, FlutterKit.STYLE_SIGNAL_SHARP_RADIUS, 0f, 0f, 1.6f, true);
        }
    }

    /** The style in force: Solid under Saver, and Solid under platform high contrast unless the style keeps itself. */
    public static Style effectiveStyle(Style style, boolean highContrast, boolean saver) {
        if (saver) return Style.Solid;
        if (highContrast && !spec(style).keepsUnderHighContrast) return Style.Solid;
        return style;
    }

    /** The Fine-tune knobs in force: the person's choices over the effective style's defaults. */
    public static Knobs knobsFor(Style style, FineTuneChoice fineTune, boolean highContrast, boolean saver) {
        Style effective = effectiveStyle(style, highContrast, saver);
        StyleTokens tokens = spec(effective);
        // StyleResolver.kt: (if (saver) None else fineTune).over(tokens.defaults).
        // FineTuneChoice.over() only overrides corners/density; this port keeps those as
        // ClickGuiView.appCorners/appDensity, so the Knobs the Canvas reads are defaults.
        // (Old code had a dead `? copy() : copy()` duplicate branch.)
        Knobs knobs = tokens.defaults.copy();
        if (highContrast) { knobs.depth = Depth.Flat; knobs.edges = Edges.Hairline; }
        if (tokens.dependsOnDepth && knobs.depth == Depth.Flat) knobs.edges = Edges.Hairline;
        return knobs;
    }

    /** {@code radiusDp} under Corners: Round keeps it, Soft ~60 %, Sharp takes {@code sharp}. Stadiums stay stadiums. */
    public static float corner(float radiusDp, Corners corners, float sharp) {
        if (radiusDp <= 0f) return radiusDp;
        switch (corners) {
            case Round: return radiusDp;
            case Soft: return radiusDp >= 999f ? radiusDp : Math.round(radiusDp * .6f);
            case Sharp: default: return radiusDp < sharp ? radiusDp : sharp;
        }
    }

    /** A pane's corner under {@code corners} and the style's tokens (concentric with the extra inner inset). */
    public static float paneCorner(float radiusDp, Corners corners, StyleTokens tokens) {
        float grown = (corners == Corners.Sharp || radiusDp <= 0f || radiusDp >= 999f)
                ? radiusDp : radiusDp + tokens.paneCornerBoostDp;
        return corner(grown, corners, tokens.sharpRadius);
    }

    /** Whether choosing {@code style} turns the live background off (Paper, Signal; Dart {@code KitStyles.choose}). */
    public static boolean offWhenChosen(Style style) { return spec(style).liveOffWhenChosen; }

    /** The theme's roles under {@code style} (hook H6); the accent moves only as far as it must to read on the new ground. */
    public static Roles adjust(Roles roles, Style style) {
        Roles adjusted = adjustRoles(roles, style);
        return same(adjusted, roles) ? roles : adjusted.withAccent(adjusted.accent);
    }

    private static boolean same(Roles a, Roles b) {
        return a.ground == b.ground && a.surface1 == b.surface1 && a.surface2 == b.surface2
                && a.surface3 == b.surface3 && a.hairline == b.hairline && a.scrim == b.scrim
                && a.elevationShadow == b.elevationShadow && a.accent == b.accent && a.text3 == b.text3
                && a.attention == b.attention;
    }

    /** The six {@code adjustRoles} hooks; only ground, surface1-3, hairline, scrim, elevationShadow may change. */
    public static Roles adjustRoles(Roles r, Style style) {
        switch (style) {
            case Solid: return r;
            case Glass: {
                // GlassSpec.adjustRoles: scrim = styleShade(roles) with .24 dark / .10 light
                int shade = new Argb(r.elevationShadow).withAlpha(1f);
                int scrim = new Argb(shade).withAlpha(r.dark ? .24f : .10f);
                return copy(r, r.ground, r.surface1, r.surface2, r.surface3, r.hairline, scrim,
                        r.elevationShadow, r.text3, r.attention);
            }
            case Brutal: {
                // BrutalSpec.adjustRoles: dark keeps its surfaces but shifts surface1 to surface2; light warms them
                if (r.dark) return copy(r, r.ground, r.surface2, r.surface2, r.surface3, r.hairline,
                        r.scrim, r.elevationShadow, r.text3, r.attention);
                float[] warmth = {.12f, .09f, .06f, .03f};
                int warm = new Argb(r.attentionFill).withAlpha(1f);
                for (float w : warmth) {
                    int paper = stir(warm, r.surface2, w * FlutterKit.STYLE_BRUTAL_PAPER_SHARE);
                    int ground = stir(warm, r.ground, w);
                    int s3 = stir(warm, r.surface3, w);
                    if (readable(ground, paper, s3, r)) {
                        return copy(r, ground, paper, paper, s3, r.hairline, r.scrim,
                                r.elevationShadow, r.text3, r.attention);
                    }
                }
                return r;
            }
            case Paper: {
                // PaperSpec.adjustRoles
                int ink = new Argb(r.text1).withAlpha(1f);
                int ground = r.dark ? Argb.lerp(r.ground, ink, .02f)
                        : Argb.over(new Argb(r.attentionFill).withAlpha(.04f), Argb.lerp(r.surface2, ink, .04f));
                int s3 = Argb.lerp(ground, ink, r.dark ? .08f : .05f);
                int hairline = new Argb(ink).withAlpha(FlutterKit.STYLE_PAPER_RULE_ALPHA);
                return copy(r, ground, ground, r.surface2, s3, hairline, r.scrim,
                        r.elevationShadow, r.text3, r.attention);
            }
            case Soft: {
                // SoftSpec.adjustRoles (loop over the tint shares, stopping where words still read)
                int ink = new Argb(r.text1).withAlpha(1f);
                float step = r.dark ? .035f : .03f;
                int[] words = {r.text2, r.text3};
                for (float t = r.dark ? .07f : .045f; t > 0f; t -= .01f) {
                    int ground = Argb.lerp(r.ground, ink, t);
                    int light = new Argb(r.dark ? r.text1 : r.surface2).withAlpha(1f);
                    int face1 = Argb.over(new Argb(light).withAlpha(r.dark ? FlutterKit.STYLE_SOFT_LIFT : 0f), ground);
                    int face2 = Argb.lerp(ground, ink, step);
                    if (allWordsRead(words, new int[]{ground, face1, face2, Argb.lerp(face2, ink, step)})) {
                        return copy(r, ground, face1, face2, Argb.lerp(face2, ink, step),
                                r.hairline, r.scrim, r.elevationShadow, r.text3, r.attention);
                    }
                }
                return r;
            }
            case Signal: default: return signalAdjust(r);
        }
    }

    private static int stir(int warmOpaque, int c, float share) {
        return Argb.over(new Argb(warmOpaque).withAlpha(share), c);
    }

    private static boolean readable(int ground, int s1, int s2, Roles r) {
        int[] fills = {ground, s1, s2};
        return allWordsRead(new int[]{r.text1, r.text2, r.text3, r.attention}, fills);
    }

    private static boolean allWordsRead(int[] words, int[] fills) {
        for (int w : words) for (int f : fills) if (DColor.wcagContrast(w, f) < 4.5) return false;
        return true;
    }

    /** Port of {@code SignalPalette.adjust} (color/PacksSignal.kt): retain the theme's ink and accent. */
    private static Roles signalAdjust(Roles roles) {
        int[] p = roles.dark ? SIGNAL_DARK : SIGNAL_LIGHT;
        int ink = new Argb(roles.text1).withAlpha(1f);
        for (float share : new float[]{1f, .7f, .4f}) {
            int ground = Argb.lerp(roles.ground, p[0], share);
            int slip = Argb.lerp(roles.surface2, p[1], share);
            int pressed = Argb.lerp(ground, ink, roles.dark ? .09f : .07f);
            int[] steps = {ground, slip, pressed};
            int hairline = Argb.lerp(roles.hairline, p[3], share);
            int text3 = readableOnInk(roles.text3, steps, ink);
            int attention = readableOnInk(roles.attention, steps, ink);
            if (allWordsRead(new int[]{roles.text1, roles.text2, text3, attention}, steps)) {
                return copy(roles, ground, ground, slip, pressed, hairline, roles.scrim,
                        roles.elevationShadow, text3, attention);
            }
        }
        return roles;
    }

    private static int readableOnInk(int color, int[] steps, int ink) {
        for (int s : steps) if (DColor.wcagContrast(color, s) < 4.5) {
            float lo = 0f, hi = 1f;
            for (int i = 0; i < 16; i++) {
                float mid = (lo + hi) / 2;
                int c = Argb.lerp(color, ink, mid);
                boolean ok = true;
                for (int st : steps) if (DColor.wcagContrast(c, st) < 4.5) { ok = false; break; }
                if (ok) hi = mid; else lo = mid;
            }
            return Argb.lerp(color, ink, hi);
        }
        return color;
    }

    // SignalPalette.Light / .Dark, in the order ground, slip, slipEdge, rule, track, siding, head, alertInk.
    private static final int[] SIGNAL_LIGHT = {
            Argb.argb(0xFFEFE9DAL), Argb.argb(0xFFFBF9F2L), Argb.argb(0xFFCDC3A9L),
            Argb.argb(0xFFC9BFA6L), Argb.argb(0xFF191815L), Argb.argb(0xFF6F6858L),
            Argb.argb(0xFF15140FL), Argb.argb(0xFFA8231CL)};
    private static final int[] SIGNAL_DARK = {
            Argb.argb(0xFF12110EL), Argb.argb(0xFF221F19L), Argb.argb(0xFF3F3A30L),
            Argb.argb(0xFF2E2B24L), Argb.argb(0xFF8E8673L), Argb.argb(0xFF6A6353L),
            Argb.argb(0xFF000000L), Argb.argb(0xFFFF8A7FL)};

    /** SignalPalette.Light / .Dark, in the order ground, slip, slipEdge, rule, track, siding, head, alertInk. */
    public static int[] signalPalette(boolean dark) { return dark ? SIGNAL_DARK : SIGNAL_LIGHT; }

    private static Roles copy(Roles r, int ground, int s1, int s2, int s3, int hairline,
                              int scrim, int shadow, int text3, int attention) {
        return new Roles(r.dark, ground, s1, s2, s3, hairline, r.text1, r.text2, text3,
                r.accent, r.onAccent, r.partner, r.onPartner, attention, r.attentionFill,
                r.onAttentionFill, r.attentionSurface, r.attentionLine, r.success, scrim,
                r.codeKeyword, r.codeString, r.codeType, shadow);
    }

    private StyleResolver() {}
}
