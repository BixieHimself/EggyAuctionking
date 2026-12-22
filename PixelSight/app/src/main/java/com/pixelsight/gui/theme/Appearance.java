package com.pixelsight.gui.theme;

/**
 * Port of the reference's appearance state and scale/motion/space tokens:
 * {@code effects/Appearance.kt} ({@code AppearanceMode}, {@code KitAppearance}),
 * {@code text/TextScalePolicy.kt} ({@code AppTextSize}, {@code TextScalePolicy}),
 * {@code motion/MotionTokens.kt} ({@code MotionLevel} and the motion numbers),
 * {@code tokens/Tokens.kt} + {@code tokens/Shape.kt} + {@code tokens/Space.kt} ({@code Density}, {@code Corners},
 * {@code Tokens}, {@code Space}, {@code Alphas}) and {@code style/GlassLooks.kt} ({@code GlassLookId}, {@code GlassLooks}).
 * Java 8, no Kotlin/Compose.
 */
public final class Appearance {

    /** {@code oc.appearance}. The default is Dark (plan 06 §4.2). Saver: true black, motion off, Style Solid. */
    public enum AppearanceMode { System, Light, Dark, Saver }
    /** Stored style identities ({@code style/Style.kt}, port-kit name {@code KitSurfaceStyle}). */
    public enum Style { Solid, Glass, Soft, Brutal, Paper, Signal }
    /** The in-app Text size ({@code oc.textSize}); it multiplies on top of the system scale. */
    public enum AppTextSize {
        Smallest(0.85f, "smallest"), Small(0.92f, "small"), Normal(1.0f, "normal"), Large(1.15f, "large");
        public final float factor; public final String storageName;
        AppTextSize(float f, String s) { factor = f; storageName = s; }
    }
    /** Motion level ({@code motion/MotionPolicy.kt}). */
    public enum MotionLevel { Full, Calm, Off }
    /** Fine-tune spacing knob ({@code tokens/Tokens.kt}). */
    public enum Density { Comfortable, Compact }
    /** {@code tokens/Shape.kt}: the corners knob. */
    public enum Corners { Round, Soft, Sharp }
    public enum Depth { Flat, Raised }
    public enum Edges { None, Hairline, Full }
    public enum FineTuneChoice { None, Custom }

    /** Port of {@code style/GlassLook.kt} / {@code style/GlassLooks.kt}: stored by {@code storageName} in {@code oc.glassLook}. */
    public enum GlassLookId {
        Glossy("glossy"), Clear("clear"), Frosted("frosted"), Smoked("smoked");
        public final String storageName;
        GlassLookId(String s) { storageName = s; }
        /** A stored Smoked reads as Glossy: Smoked is no longer offered (owner 2026-11-09). */
        public static GlassLookId fromStorage(String name) {
            for (GlassLookId v : values()) if (v.storageName.equals(name) && v != Smoked) return v;
            return Glossy;
        }
    }

    /** Glass looks (D4/D3/D6/D7): the offered list, Clear's specular share, the two shipped looks. */
    public static final class GlassLooks {
        public static final float CLEAR_SPECULAR = .8f;
        public static final boolean CLEAR_EARNS_ITS_PLACE = false;
        public static final float CLEAR_TINT_GAP = .08f, CLEAR_GLOSS_GAP = .25f;
        /** Smoked was dropped (owner 2026-11-09): two looks, clear Glossy and milky Frosted. */
        public static final GlassLookId[] OFFERED = CLEAR_EARNS_ITS_PLACE
                ? new GlassLookId[]{GlassLookId.Clear, GlassLookId.Glossy, GlassLookId.Frosted}
                : new GlassLookId[]{GlassLookId.Glossy, GlassLookId.Frosted};
        /** The preset's lens/tint behaviour, used by the Glass pane painter. */
        public static boolean lens(GlassLookId id) { return id != GlassLookId.Frosted; }
        public static float tintFactor(GlassLookId id) {
            if (id == GlassLookId.Clear) return .7f;
            if (id == GlassLookId.Frosted) return 1.3f;
            return 1f;
        }
        public static float specularShare(GlassLookId id) { return id == GlassLookId.Clear ? CLEAR_SPECULAR : 1f; }
        private GlassLooks() {}
    }

    /** {@code TextScalePolicy}: caps and the frame/reading scales (plan 06 §9). */
    public static final class TextScalePolicy {
        public static final float ROOT_CAP = 2.5f, FRAME_CAP = 1.3f;
        public static final float ICON_CAP = 1.5f, TERMINAL_CAP = 2.0f, TERMINAL_KEY_CAP = 1.3f;
        public static final float MONOGRAM_CAP = 1.3f, BADGE_CAP = 1.3f;
        public static final float LARGE_TEXT_AT = 1.29f;
        public static boolean isLargeText(float effectiveScale) { return effectiveScale >= LARGE_TEXT_AT; }
        public static float frameDp(float specSp, float platformDp) { return Math.min(platformDp, specSp * FRAME_CAP); }
        public static float frameScale(float systemScale, AppTextSize size) {
            return Math.min(systemScale * size.factor, FRAME_CAP);
        }
        public static float readingScale(float systemScale, AppTextSize size) {
            return Math.min(systemScale * size.factor, ROOT_CAP);
        }
        private TextScalePolicy() {}
    }

    /** Port of {@code motion/MotionTokens.kt}: milliseconds unless the name says otherwise. */
    public static final class MotionTokens {
        public static final int QUICK = FlutterKit.M_QUICK_MS, STANDARD = FlutterKit.M_STANDARD_MS;
        public static final int ROW_OPEN = 450, ROW_RETURN = FlutterKit.M_ROW_RETURN_MS;
        public static final int GLOW_FADE = FlutterKit.M_EDGE_LIGHT_HUE_FADE_MS, FROST_FADE = 180;
        public static final int STYLE_FADE = 200, STATE_FADE = 120, PRESS_HOLD = FlutterKit.M_PRESS_HOLD_MS;
        public static final int STOP_IGNORE_AFTER_SEND = 800, PREDICTIVE_SPAN = 300;
        public static final int ESCALATE_AFTER = FlutterKit.M_ESCALATE_AFTER_MS, UNDO_WINDOW = FlutterKit.M_UNDO_WINDOW_MS;
        public static final int COPIED_HOLD = FlutterKit.M_COPIED_HOLD_MS, TYPING_SETTLE = FlutterKit.M_TYPING_SETTLE_MS;
        public static final int HELD_ANSWER = 3000, ARRIVAL_HOLD = 2400, TIP_HOLD = 4000, TIP_FADE = 200;
        public static final int LIGHT_PULSE = 250, LIGHT_MARK_DELAY = 60, CHECK_DRAW = 200;
        public static final int GLOW_CLASSIC_LAP = 3600, GLOW_MIN_LAP = 1800, GLOW_SOFT_LAP = 8000;
        public static final int GLOW_SOFT_MIN_LAP = 6000, STOP_RING_LAP = 2000;
        public static final int LIVE_SWEEP_LAP = FlutterKit.M_STEP_SWEEP_MS, STEP_LAP = FlutterKit.M_STEP_LAP_MS;
        public static final int STEP_LAP_CALM = FlutterKit.M_STEP_LAP_CALM_MS;
        public static final int STEP_BREATHE = FlutterKit.M_STEP_BREATHE_MS, STEP_FLASH = FlutterKit.M_STEP_FLASH_MS;
        public static final int STEP_TICK = FlutterKit.M_STEP_TICK_MS, STEP_SPRING = FlutterKit.M_STEP_SPRING_MS;
        public static final int STEP_FADE = FlutterKit.M_STEP_FADE_MS, CARET_BREATH = 1100, SPINNER_LAP = 1333;
        public static final int REFRESH_BREATH = FlutterKit.M_BREATH_MS;
        public static final int PAGE_TRAVEL_DP = 30, ENTRANCE_RISE_DP = 6, MENU_DROP_DP = 8, TIP_RISE_DP = 4;
        public static final int LIGHT_HALO_DP = 10, PREVIEW_CORNER_DP = 28, ROW_CORNER_DP = 20;
        public static final int DESCENDER_ALLOWANCE_DP = 4, AWAY_FROM_LATEST_DP = 480, FOLLOW_SLACK_DP = 48;
        public static final float PAGE_FADE_OUT_SHARE = .3f, COUNT_ROLL_SHARE = .6f;
        public static final float MARK_FROM = FlutterKit.M_MARK_FROM, LIFT_START_SCALE = .92f;
        public static final float PREDICTIVE_MIN_SCALE = .9f, PREDICTIVE_FADE_AT = .35f, DIM_MOST = .32f;
        public static final float REVEAL_BASE_CPS = 45f;
        public static final int REVEAL_MAX_LAG_MS = 250;
        public static final float SPATIAL_ZETA = .9f, SPATIAL_FAST_K = 1400f, SPATIAL_K = 700f, SPATIAL_SLOW_K = 300f;
        public static final float LARGE_TRAVEL_K = 550f, REPLY_GROW_K = FlutterKit.M_REPLY_GROW_STIFFNESS;
        public static final float EFFECTS_FAST_K = 3800f, EFFECTS_K = 1600f, EFFECTS_SLOW_K = 800f;
        public static final float RELEASE_ZETA = .82f, RELEASE_K = 700f, PLACEMENT_K = 900f;
        private MotionTokens() {}
    }

    /** {@code tokens/Space.kt}: the spacing steps in dp (Dart {@code KitTokens.space1..space6}). */
    public static final class Space {
        public static final int S1 = FlutterKit.T_SPACE1, S2 = FlutterKit.T_SPACE2, S3 = FlutterKit.T_SPACE3;
        public static final int S4 = FlutterKit.T_SPACE4, S5 = FlutterKit.T_SPACE5, S6 = FlutterKit.T_SPACE6;
        private Space() {}
    }

    /** {@code tokens/Tokens.kt}: sizes in dp from Dart {@code KitTokens.fallback} (port of {@code Tokens}). */
    public static final class Tokens {
        public final int gutter = FlutterKit.T_GUTTER, sectionGap = FlutterKit.T_SECTION_GAP;
        public final int labelGap = FlutterKit.T_LABEL_GAP, panelPadding = FlutterKit.T_PANEL_PADDING;
        public final int rowHeightOne = FlutterKit.T_ROW_HEIGHT, rowHeightTwo = FlutterKit.T_ROW_HEIGHT_TWO_LINE;
        public final int choiceRowMin = FlutterKit.T_CHOICE_ROW_MIN_HEIGHT, buttonHeight = FlutterKit.T_BUTTON_HEIGHT;
        public final int minTarget = FlutterKit.T_MIN_TARGET, chipHeight = FlutterKit.T_CHIP_HEIGHT;
        public final int iconTile = FlutterKit.T_ICON_TILE_SIZE, smallIcon = FlutterKit.T_SMALL_ICON_SIZE;
        public final int navHeight = FlutterKit.T_NAV_HEIGHT, navRadius = FlutterKit.T_NAV_RADIUS;
        public final int leadColumn = 40, statusLineMin = FlutterKit.T_STATUS_LINE_MIN_HEIGHT;
        public final int composerRadius = FlutterKit.T_COMPOSER_RADIUS;
        public final float maxIconScale = FlutterKit.T_MAX_ICON_SCALE;
        public int sectionGap() { return sectionGap; }
        public int labelGap() { return labelGap; }
        public int rowHeightOne() { return rowHeightOne; }
        /** Compact: 52 → 48, 56 → 48, 64 → 56, 24 → 16, 8 → 4 (Dart {@code _styled}). */
        public static Tokens of(Density d) {
            Tokens t = new Tokens();
            if (d == Density.Compact) {
                // Java has no data copy: the adjusted values are exposed through the getters below.
                t.compact = true;
            }
            return t;
        }
        private boolean compact = false;
        public int buttonHeightV() { return compact ? Math.max(minTarget, buttonHeight - Space.S1) : buttonHeight; }
        public int rowHeightOneV() { return compact ? Math.max(minTarget, rowHeightOne - Space.S2) : rowHeightOne; }
        public int rowHeightTwoV() { return compact ? Math.max(minTarget, rowHeightTwo - Space.S2) : rowHeightTwo; }
        public int sectionGapV() { return compact ? sectionGap - Space.S2 : sectionGap; }
        public int labelGapV() { return compact ? labelGap - Space.S1 : labelGap; }
    }

    /** Alphas that are not colour roles (Dart constants). */
    public static final class Alphas {
        public static final float DISABLED = FlutterKit.T_DISABLED_ALPHA, STALE = FlutterKit.T_STALE_ALPHA;
        public static final float PRESSED = .12f, HOVERED = .08f, FOCUSED = .10f;
        private Alphas() {}
    }

    /**
     * Everything {@code KitTheme} needs (plan 06 §5.2), from acknowledged preferences. Port of {@code KitAppearance}
     * with the reference's defaults: Dark, Graphite, Match accent, Normal text, Full motion, haptics on,
     * Comfortable density, Balanced frost, Solid style, no fine-tune, Glossy glass look, live background off,
     * live strength 1f, wait marks in Ink.
     */
    public static final class KitAppearance {
        public AppearanceMode mode = AppearanceMode.Dark;
        public Packs.PackId pack = Packs.PackId.Opencode;
        public String accent = null;
        public AppTextSize textSize = AppTextSize.Normal;
        public MotionLevel motion = MotionLevel.Full;
        public boolean haptics = true;
        public Density density = Density.Comfortable;
        public Style style = Style.Solid;
        public FineTuneChoice fineTune = FineTuneChoice.None;
        public GlassLookId glassLook = GlassLookId.Glossy;
        public boolean activityGlow = true, softGlow = false, celebrations = true;
        public boolean liveBackground = false, liveHeldByStyle = false;
        public String liveStyle = "aurora";
        public float liveStrength = 1f;
        public boolean colourWaitMarks = false;

        public boolean saver() { return mode == AppearanceMode.Saver; }
        /** Flutter {@code KitEffects.withSurfaceStyle} resets the person's Fine-tune choices. */
        public KitAppearance withSurfaceStyle(Style s) { style = s; fineTune = FineTuneChoice.None; return this; }
        /** Render-only Saver override; the stored appearance is immutable. */
        public KitAppearance underSaver() {
            KitAppearance c = copy();
            c.mode = AppearanceMode.Saver; c.motion = MotionLevel.Off; c.celebrations = false;
            c.liveBackground = false; c.style = Style.Solid; c.fineTune = FineTuneChoice.None;
            return c;
        }
        public KitAppearance copy() {
            KitAppearance c = new KitAppearance();
            c.mode = mode; c.pack = pack; c.accent = accent; c.textSize = textSize; c.motion = motion;
            c.haptics = haptics; c.density = density; c.style = style; c.fineTune = fineTune;
            c.glassLook = glassLook; c.activityGlow = activityGlow; c.softGlow = softGlow;
            c.celebrations = celebrations; c.liveBackground = liveBackground;
            c.liveHeldByStyle = liveHeldByStyle; c.liveStyle = liveStyle; c.liveStrength = liveStrength;
            c.colourWaitMarks = colourWaitMarks;
            return c;
        }
        public static KitAppearance defaultAppearance() { return new KitAppearance(); }
    }

    private Appearance() {}
}
