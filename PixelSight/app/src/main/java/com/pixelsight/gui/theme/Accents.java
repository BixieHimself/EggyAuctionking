package com.pixelsight.gui.theme;

/** Port of reference {@code color/Accents.kt}: one Accent swatch ({@code AccentSwatch}), {@code Accents.swatches}
 * (7 swatches, Dart {@code appearanceAccents}) and {@code Accents.graphite} (Indigo/Sky/Sage from the editorial
 * palette, Dart {@code graphiteAccents}). Stored by id in {@code oc.appearanceAccent}; null = "Match theme". */
public final class Accents {
    public static final class AccentSwatch {
        public final String id; public final int dark, light;
        public AccentSwatch(String id, int dark, int light) { this.id=id; this.dark=dark; this.light=light; }
        public int of(boolean isDark) { return isDark ? dark : light; }
    }
    public static final AccentSwatch[] SWATCHES = {
        new AccentSwatch("mint", Argb.argb(0xFF3DDC8AL), Argb.argb(0xFF087F43L)),
        new AccentSwatch("teal", Argb.argb(0xFF3CCFCFL), Argb.argb(0xFF0D7377L)),
        new AccentSwatch("blue", Argb.argb(0xFF5AB0FFL), Argb.argb(0xFF1F6FEBL)),
        new AccentSwatch("violet", Argb.argb(0xFFC7A6FFL), Argb.argb(0xFF6D4AFFL)),
        new AccentSwatch("pink", Argb.argb(0xFFF2A7E6L), Argb.argb(0xFFAD2E99L)),
        new AccentSwatch("mono", Argb.argb(0xFFF1F2F4L), Argb.argb(0xFF262B36L)),
        new AccentSwatch("silver", Argb.argb(0xFFB9BDC6L), Argb.argb(0xFF5A606CL))
    };
    /** Graphite's own main-accent choices: Indigo (the default), Sky and Sage. */
    public static final AccentSwatch[] GRAPHITE = {
        new AccentSwatch("indigo", EditorialPalette.stop400("indigo"), EditorialPalette.stop600("indigo")),
        new AccentSwatch("sky", EditorialPalette.stop400("sky"), EditorialPalette.stop600("sky")),
        new AccentSwatch("sage", EditorialPalette.stop400("sage"), EditorialPalette.stop600("sage")),
    };
    /** The swatch stored as {@code id}; null for "Match theme" or an unknown id. */
    public static AccentSwatch byId(String id) {
        if (id == null) return null;
        for (AccentSwatch s : SWATCHES) if (s.id.equals(id)) return s;
        return null;
    }
    private Accents() {}
}
