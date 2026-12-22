package com.pixelsight.gui.theme;

/** Port of reference {@code color/EditorialPalette.kt}: the owner-approved editorial primitives, ten families,
 * each with ten exact stops (50 through 900). {@code stop400} is the dark-theme accent step, {@code stop600} the
 * light-theme accent step. Values extracted mechanically from the reference source. */
public final class EditorialPalette {
    public static final int[] PAPER = {
        Argb.argb(0xFFF3F1ECL), Argb.argb(0xFFEDEBE6L), Argb.argb(0xFFD9D7D2L), Argb.argb(0xFFBFBDB9L), Argb.argb(0xFFA3A19DL),
        Argb.argb(0xFF888681L), Argb.argb(0xFF6D6C67L), Argb.argb(0xFF54524EL), Argb.argb(0xFF3C3A36L)
    };
    public static final int[] STONE = {
        Argb.argb(0xFFFBF6EDL), Argb.argb(0xFFEFEBE2L), Argb.argb(0xFFDAD6CDL), Argb.argb(0xFFC1BDB5L), Argb.argb(0xFFA5A199L),
        Argb.argb(0xFF89867EL), Argb.argb(0xFF6F6B63L), Argb.argb(0xFF56524BL), Argb.argb(0xFF3D3A33L)
    };
    public static final int[] SLATE = {
        Argb.argb(0xFFF3F7FEL), Argb.argb(0xFFE7EBF3L), Argb.argb(0xFFD3D8E0L), Argb.argb(0xFFB9BEC6L), Argb.argb(0xFF9DA2A9L),
        Argb.argb(0xFF82868EL), Argb.argb(0xFF6B6F76L), Argb.argb(0xFF4F5359L), Argb.argb(0xFF373B41L)
    };
    public static final int[] GRAPHITE = {
        Argb.argb(0xFFF8F7F4L), Argb.argb(0xFFECEBE8L), Argb.argb(0xFFD9D7D4L), Argb.argb(0xFFBFBDBBL), Argb.argb(0xFFA3A19FL),
        Argb.argb(0xFF878683L), Argb.argb(0xFF6D6C69L), Argb.argb(0xFF535250L), Argb.argb(0xFF3B3A38L)
    };
    public static final int[] INDIGO = {
        Argb.argb(0xFFF4F7FFL), Argb.argb(0xFFE4EBFEL), Argb.argb(0xFFC9D6FEL), Argb.argb(0xFFA5BBFFL), Argb.argb(0xFF7E9AFFL),
        Argb.argb(0xFF5B78FAL), Argb.argb(0xFF3A4FD1L), Argb.argb(0xFF3245ACL), Argb.argb(0xFF202E84L)
    };
    public static final int[] SKY = {
        Argb.argb(0xFFF0F8FEL), Argb.argb(0xFFDBEEFEL), Argb.argb(0xFFB5DDFFL), Argb.argb(0xFF8EC4F1L), Argb.argb(0xFF6BA8D9L),
        Argb.argb(0xFF4C93C9L), Argb.argb(0xFF3071A1L), Argb.argb(0xFF1E5780L), Argb.argb(0xFF0A3E60L)
    };
    public static final int[] CORAL = {
        Argb.argb(0xFFFFF4F1L), Argb.argb(0xFFFFE4DEL), Argb.argb(0xFFFEC9BDL), Argb.argb(0xFFFFA28CL), Argb.argb(0xFFEC7E65L),
        Argb.argb(0xFFE2664BL), Argb.argb(0xFFB1432CL), Argb.argb(0xFF8D2E1AL), Argb.argb(0xFF6A1A08L)
    };
    public static final int[] AMBER = {
        Argb.argb(0xFFFFF5E8L), Argb.argb(0xFFFFE7C7L), Argb.argb(0xFFFCD090L), Argb.argb(0xFFE5B46CL), Argb.argb(0xFFE0A23AL),
        Argb.argb(0xFFB27901L), Argb.argb(0xFF906102L), Argb.argb(0xFF6F4A03L), Argb.argb(0xFF503400L)
    };
    public static final int[] SAGE = {
        Argb.argb(0xFFEBFDE8L), Argb.argb(0xFFDEF2DBL), Argb.argb(0xFFCADFC6L), Argb.argb(0xFFAEC5ABL), Argb.argb(0xFF90AA8DL),
        Argb.argb(0xFF6E8A6AL), Argb.argb(0xFF5B7457L), Argb.argb(0xFF445941L), Argb.argb(0xFF2E402CL)
    };
    public static final int[] CRIMSON = {
        Argb.argb(0xFFFEF4F3L), Argb.argb(0xFFFFE4E1L), Argb.argb(0xFFFFC8C3L), Argb.argb(0xFFFFA099L), Argb.argb(0xFFF17771L),
        Argb.argb(0xFFD95450L), Argb.argb(0xFFC23B3BL), Argb.argb(0xFF912727L), Argb.argb(0xFF6D1216L)
    };
    public static int[] scale(String name) {
        switch (name) {
            case "paper": return PAPER;
            case "stone": return STONE;
            case "slate": return SLATE;
            case "graphite": return GRAPHITE;
            case "indigo": return INDIGO;
            case "sky": return SKY;
            case "coral": return CORAL;
            case "amber": return AMBER;
            case "sage": return SAGE;
            case "crimson": return CRIMSON;
            default: return PAPER;
        }
    }
    /** Stop 400: the dark-theme accent step. */
    public static int stop400(String family) { return scale(family)[4]; }
    /** Stop 600: the light-theme accent step. */
    public static int stop600(String family) { return scale(family)[6]; }
    private EditorialPalette() {}
}
