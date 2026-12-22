package com.pixelsight.gui.theme;

/**
 * Port of reference {@code color/Roles.kt} ({@code Roles}, {@code saver}, {@code Graphite}, {@code codeAdded}
 * / {@code codeRemoved} / {@code codeAddedSurface} / {@code codeRemovedSurface}), plus the extension ports
 * {@code Roles.withAccent} and {@code Roles.withPartner} from {@code color/RoleDerivation.kt}.
 * The 24 colour roles (plan 06 §4.1; Dart {@code ThemeRoles}, {@code lib/ui/theme_roles.dart}) are the truth for
 * every colour the kit draws. There is no danger or error role: nothing in the interface is red (owner rule R2).
 */
public final class Roles {
    public final boolean dark;
    public final int ground, surface1, surface2, surface3;
    /** Translucent; never re-alpha'd. */
    public final int hairline;
    public final int text1, text2, text3;
    public final int accent, onAccent, partner, onPartner;
    public final int attention, attentionFill, onAttentionFill, attentionSurface, attentionLine;
    public final int success, scrim;
    public final int codeKeyword, codeString, codeType;
    /** Black 30 % in both brightnesses. */
    public final int elevationShadow;

    public Roles(boolean dark, int ground, int surface1, int surface2, int surface3, int hairline,
                 int text1, int text2, int text3, int accent, int onAccent, int partner, int onPartner,
                 int attention, int attentionFill, int onAttentionFill, int attentionSurface, int attentionLine,
                 int success, int scrim, int codeKeyword, int codeString, int codeType, int elevationShadow) {
        this.dark = dark;
        this.ground = ground; this.surface1 = surface1; this.surface2 = surface2; this.surface3 = surface3;
        this.hairline = hairline;
        this.text1 = text1; this.text2 = text2; this.text3 = text3;
        this.accent = accent; this.onAccent = onAccent; this.partner = partner; this.onPartner = onPartner;
        this.attention = attention; this.attentionFill = attentionFill; this.onAttentionFill = onAttentionFill;
        this.attentionSurface = attentionSurface; this.attentionLine = attentionLine;
        this.success = success; this.scrim = scrim;
        this.codeKeyword = codeKeyword; this.codeString = codeString; this.codeType = codeType;
        this.elevationShadow = elevationShadow;
    }

    public int codeAdded() { return success; }
    public int codeRemoved() { return text2; }
    public int codeAddedSurface() { return new Argb(success).withAlpha(0.10f); }
    public int codeRemovedSurface() { return new Argb(text2).withAlpha(0.10f); }

    /**
     * Saver (true black): a dark theme on #000000 with its surfaces moved a third of the way to black; every other
     * role kept. A light theme is returned as is (Saver is always dark). Dart {@code ThemeRoles.saver}.
     */
    public Roles saver() {
        if (!dark) return this;
        int black = Argb.argb(0xFF000000L);
        return new Roles(dark, black,
                Argb.lerp(surface1, black, 0.3f), Argb.lerp(surface2, black, 0.3f),
                Argb.lerp(surface3, black, 0.3f), hairline, text1, text2, text3,
                accent, onAccent, partner, onPartner, attention, attentionFill, onAttentionFill,
                attentionSurface, attentionLine, success, scrim, codeKeyword, codeString, codeType,
                elevationShadow);
    }

    /** {@code Roles.withAccent} (Dart {@code withAccent}): moved only as far as it takes to read on the ground. */
    public Roles withAccent(int accent) {
        DColor a = RoleDerivation.guardAccentD(DColor.from(accent),
                new DColor[]{DColor.from(ground), DColor.from(surface1)}, dark);
        return new Roles(dark, ground, surface1, surface2, surface3, hairline, text1, text2, text3,
                a.toArgb(), RoleDerivation.onColorD(a).toArgb(), partner, onPartner,
                attention, attentionFill, onAttentionFill, attentionSurface, attentionLine,
                success, scrim, codeKeyword, codeString, codeType, elevationShadow);
    }

    /** {@code Roles.withPartner} (Dart {@code withPartner}): the Accent swatch the person picked. */
    public Roles withPartner(int partner) {
        DColor p = RoleDerivation.guardAccentD(DColor.from(partner),
                new DColor[]{DColor.from(ground), DColor.from(surface1)}, dark);
        return new Roles(dark, ground, surface1, surface2, surface3, hairline, text1, text2, text3,
                accent, onAccent, p.toArgb(), RoleDerivation.onColorD(p).toArgb(),
                attention, attentionFill, onAttentionFill, attentionSurface, attentionLine,
                success, scrim, codeKeyword, codeString, codeType, elevationShadow);
    }
}
