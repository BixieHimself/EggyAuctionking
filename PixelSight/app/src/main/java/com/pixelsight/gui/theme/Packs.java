package com.pixelsight.gui.theme;

import java.util.HashMap;
import java.util.Map;

/** Port of reference {@code color/Packs.kt} ({@code PackId}, {@code PackPalette}, {@code Pack}, {@code Packs}),
 * {@code color/PackRecipe.kt} ({@code PackSource}, {@code GeneratedSpec}, {@code PackRecipe}),
 * and {@code color/ThemeResolver.kt} ({@code ThemeResolver.roles}). */
public final class Packs {

    /** The 31 theme packs (plan 06 §4.2; Dart {@code ThemePackId}). Stored by {@code storageName}. */
    public enum PackId {
        Opencode("opencode"), Catppuccin("catppuccin"), Gruvbox("gruvbox"), Solarized("solarized"),
        Dracula("dracula"), Nord("nord"), TokyoNight("tokyoNight"), OneDark("oneDark"), Monokai("monokai"),
        RosePine("rosePine"), Everforest("everforest"), Kanagawa("kanagawa"), Ayu("ayu"), NightOwl("nightOwl"),
        Github("github"), Palenight("palenight"), Synthwave("synthwave"), Cobalt("cobalt"), Midnight("midnight"),
        Paper("paper"), Forest("forest"), Ocean("ocean"), Sunset("sunset"), Sakura("sakura"), Lavender("lavender"),
        Mint("mint"), Coffee("coffee"), Slate("slate"), Amber("amber"), HighContrast("highContrast"), Dynamic("dynamic");
        public final String storageName;
        PackId(String s) { storageName = s; }
        /** The stored name → pack; null, empty or unknown → Graphite (Dart reads unknown names as the default). */
        public static PackId fromStorage(String name) {
            for (PackId p : values()) if (p.storageName.equals(name)) return p;
            return Opencode;
        }
    }

    /** One brightness of a pack: the colours the role derivation reads (Dart {@code ThemePalette}). */
    public static final class PackPalette {
        public final DColor primaryD, secondaryD, tertiaryD, onSurfaceD, backgroundD, navigationD, successD;
        public final boolean dark;
        private final Roles ownRoles;
        private Roles derived;

        public PackPalette(DColor primaryD, DColor secondaryD, DColor tertiaryD, DColor onSurfaceD,
                           DColor backgroundD, DColor navigationD, DColor successD, boolean dark, Roles ownRoles) {
            this.primaryD = primaryD; this.secondaryD = secondaryD; this.tertiaryD = tertiaryD;
            this.onSurfaceD = onSurfaceD; this.backgroundD = backgroundD; this.navigationD = navigationD;
            this.successD = successD; this.dark = dark; this.ownRoles = ownRoles;
        }
        public int primary() { return primaryD.toArgb(); }
        public int secondary() { return secondaryD.toArgb(); }
        public int tertiary() { return tertiaryD.toArgb(); }
        public int onSurface() { return onSurfaceD.toArgb(); }
        public int background() { return backgroundD.toArgb(); }
        public int navigation() { return navigationD.toArgb(); }
        public int success() { return successD.toArgb(); }

        /** The whole role set: the pack's own, or derived with the contrast floors built in (Dart {@code themeRoles}). */
        public Roles roles() {
            if (ownRoles != null) return ownRoles;
            if (derived == null) {
                derived = RoleDerivation.deriveRoles(primary(), background(), dark, onSurface(), null, success(),
                        new int[]{secondary(), tertiary()}, true);
            }
            return derived;
        }

        public static PackPalette of(boolean dark, int primary, int secondary, int tertiary, int onSurface,
                                     int background, int navigation, int success) {
            return new PackPalette(DColor.from(primary), DColor.from(secondary), DColor.from(tertiary),
                    DColor.from(onSurface), DColor.from(background), DColor.from(navigation),
                    DColor.from(success), dark, null);
        }

        static PackPalette fromRoles(Roles r) {
            return new PackPalette(DColor.from(r.accent), DColor.from(r.partner), DColor.from(r.codeType),
                    DColor.from(r.text1), DColor.from(r.ground), DColor.from(r.surface2),
                    DColor.from(r.success), r.dark, r);
        }
    }

    /** A pack: its id, its brand name and both brightnesses (Dart {@code ThemePack}). */
    public static final class Pack {
        public final PackId id;
        public final String label;
        public final PackPalette dark, light;
        public Pack(PackId id, String label, PackPalette dark, PackPalette light) {
            this.id = id; this.label = label; this.dark = dark; this.light = light;
        }
        public PackPalette palette(boolean isDark) { return isDark ? dark : light; }
    }

    /** A generated pack's source colours for one brightness (Dart {@code _Tones}). */
    public static final class PackSource {
        public final int background, text, primary, secondary, seedTertiary;
        public final Integer success;
        public PackSource(int background, int text, int primary, int secondary, int seedTertiary, Integer success) {
            this.background = background; this.text = text; this.primary = primary;
            this.secondary = secondary; this.seedTertiary = seedTertiary; this.success = success;
        }
    }

    public static final class GeneratedSpec {
        public final String label;
        public final PackSource dark, light;
        public GeneratedSpec(String label, PackSource dark, PackSource light) {
            this.label = label; this.dark = dark; this.light = light;
        }
    }

    /** The one recipe for the 26 generated packs (Dart {@code _build}, {@code lib/ui/theme_packs_generated.dart}). */
    public static final class PackRecipe {
        /** Dart {@code _readable}: the float loop {@code t += .04} is reproduced exactly, including where it stops. */
        private static DColor readable(DColor color, DColor[] grounds, double min, DColor toward) {
            DColor result = color;
            for (double t = 0.0; t <= 1.0; t += .04) {
                result = DColor.mix(color, toward, t);
                boolean ok = true;
                for (DColor g : grounds) if (DColor.contrast(result, g) < min) { ok = false; break; }
                if (ok) break;
            }
            return result;
        }

        public static Pack generate(PackId id, GeneratedSpec spec) {
            return new Pack(id, spec.label, palette(spec.dark, true), palette(spec.light, false));
        }

        static PackPalette palette(PackSource t, boolean dark) {
            DColor bg = DColor.from(t.background);
            DColor text = DColor.from(t.text);
            DColor far = dark ? DColor.WHITE : DColor.BLACK;
            DColor surface = dark ? DColor.mix(bg, text, .04) : DColor.mix(bg, DColor.WHITE, .6);
            DColor low = DColor.mix(bg, text, dark ? .06 : .04);
            DColor mid = DColor.mix(bg, text, dark ? .09 : .07);
            DColor high = DColor.mix(bg, text, dark ? .13 : .10);
            DColor[] grounds = {bg, surface, low, mid, high};
            DColor[] two = {bg, surface};
            DColor fg = readable(text, grounds, 7.0, far);
            DColor primary = readable(DColor.from(t.primary), two, 3.0, far);
            DColor secondary = readable(DColor.from(t.secondary), two, 3.0, far);
            DColor success = readable(DColor.from(t.success != null ? t.success
                    : (dark ? Argb.argb(0xFF86D8A5L) : Argb.argb(0xFF1E7A44L))), two, 3.0, far);
            return new PackPalette(primary, secondary, DColor.from(t.seedTertiary), fg, bg,
                    DColor.mix(bg, fg, dark ? .03 : .025), success, dark, null);
        }
    }

    /** The packs spelled out by hand; they carry goldens. */
    public static final PackId[] CURATED = {PackId.Opencode, PackId.Catppuccin, PackId.Gruvbox, PackId.Solarized};
    /** The picker's "most used" first row (plan 06 §4.2); the rest follow under "See all". */
    public static final PackId[] MOST_USED = {PackId.Opencode, PackId.Nord, PackId.Catppuccin, PackId.Dracula,
            PackId.TokyoNight, PackId.Gruvbox, PackId.RosePine, PackId.Solarized};

    private static final Map<PackId, Pack> BUILT = new HashMap<>();
    private static volatile Pack graphite;

    /** Every static pack (all but Material You, which needs the platform's tones). */
    public static PackId[] staticPacks() {
        PackId[] all = PackId.values();
        PackId[] out = new PackId[all.length - 1];
        int i = 0;
        for (PackId p : all) if (p != PackId.Dynamic) out[i++] = p;
        return out;
    }

    /** The pack for {@code id}; Material You falls back to Graphite without the platform's tones. */
    public static Pack of(PackId id) {
        if (id == PackId.Opencode) {
            if (graphite == null) {
                synchronized (Packs.class) {
                    if (graphite == null) {
                        graphite = new Pack(PackId.Opencode, "Graphite",
                                PackPalette.fromRoles(FlutterKit.GRAPHITEDARK),
                                PackPalette.fromRoles(FlutterKit.GRAPHITELIGHT));
                    }
                }
            }
            return graphite;
        }
        if (id == PackId.Dynamic) return of(PackId.Opencode);
        if (id == PackId.Catppuccin || id == PackId.Gruvbox || id == PackId.Solarized) return CuratedPacks.of(id);
        Pack p = BUILT.get(id);
        if (p == null) {
            p = PackRecipe.generate(id, PacksGenerated.specs().get(id));
            BUILT.put(id, p);
        }
        return p;
    }

    /** Port of {@code ThemeResolver.roles}: palette for the brightness, then Accent swatch as partner, then Saver. */
    public static Roles roles(PackId pack, String accentId, boolean dark, boolean saver) {
        boolean isDark = dark || saver;
        Roles roles = of(pack).palette(isDark).roles();
        Accents.AccentSwatch sw = Accents.byId(accentId);
        if (sw != null) roles = roles.withPartner(sw.of(isDark));
        return saver ? roles.saver() : roles;
    }

    private Packs() {}
}
