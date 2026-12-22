package com.pixelsight.gui.theme;

import com.pixelsight.gui.theme.Packs.Pack;
import com.pixelsight.gui.theme.Packs.PackId;
import com.pixelsight.gui.theme.Packs.PackPalette;

/** Port of reference {@code color/CuratedPacks.kt}: the three hand-spelled packs besides Graphite
 * (Dart {@code _catppuccin}, {@code _gruvbox}, {@code _solarized} in {@code lib/ui/theme_packs.dart}),
 * the scheme slots the role derivation reads, copied value for value including navigation and success. */
public final class CuratedPacks {
    public static Pack of(PackId id) {
        switch (id) {
            case Catppuccin: return catppuccin();
            case Gruvbox: return gruvbox();
            case Solarized: return solarized();
            default: return Packs.of(PackId.Opencode);
        }
    }
    private static Pack catppuccin() {
        return new Pack(PackId.Catppuccin, "Catppuccin",
            PackPalette.of(true, Argb.argb(0xFFCBA6F7L), Argb.argb(0xFFB4BEFEL), Argb.argb(0xFFF2B7C0L), Argb.argb(0xFFCDD6F4L), Argb.argb(0xFF181825L), Argb.argb(0xFF1B1B2BL), Argb.argb(0xFFA6E3A1L)), PackPalette.of(false, Argb.argb(0xFF8839EFL), Argb.argb(0xFF565FA8L), Argb.argb(0xFF7F525BL), Argb.argb(0xFF4C4F69L), Argb.argb(0xFFEFF1F5L), Argb.argb(0xFFE6E9EFL), Argb.argb(0xFF40A02BL)));
    }
    private static Pack gruvbox() {
        return new Pack(PackId.Gruvbox, "Gruvbox",
            PackPalette.of(true, Argb.argb(0xFFFE8019L), Argb.argb(0xFFFABD2FL), Argb.argb(0xFFCBC992L), Argb.argb(0xFFEBDBB2L), Argb.argb(0xFF1D2021L), Argb.argb(0xFF232120L), Argb.argb(0xFFB8BB26L)), PackPalette.of(false, Argb.argb(0xFFAF3A03L), Argb.argb(0xFFB57614L), Argb.argb(0xFF695E2FL), Argb.argb(0xFF3C3836L), Argb.argb(0xFFFBF1C7L), Argb.argb(0xFFF2E5BCL), Argb.argb(0xFF79740EL)));
    }
    private static Pack solarized() {
        return new Pack(PackId.Solarized, "Solarized",
            PackPalette.of(true, Argb.argb(0xFF268BD2L), Argb.argb(0xFF2AA198L), Argb.argb(0xFFD3BFE6L), Argb.argb(0xFF93A1A1L), Argb.argb(0xFF00212AL), Argb.argb(0xFF01313EL), Argb.argb(0xFF859900L)), PackPalette.of(false, Argb.argb(0xFF1E6FA8L), Argb.argb(0xFF1F7A72L), Argb.argb(0xFF68587AL), Argb.argb(0xFF586E75L), Argb.argb(0xFFFDF6E3L), Argb.argb(0xFFEEE8D5L), Argb.argb(0xFF6C7E00L)));
    }
    private CuratedPacks() {}
}
