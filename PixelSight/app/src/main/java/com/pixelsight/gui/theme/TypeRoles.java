package com.pixelsight.gui.theme;

/**
 * Verbatim port of the reference type scale:
 * {@code native/ui/design/.../type/TypeRole.kt} (ten roles, TextTone, TypeFamily),
 * {@code .../type/TypeScale.kt} (TypeSpec, TypeScale.of, forLocale) and
 * {@code .../generated/FlutterKit.kt} {@code object FlutterKitType} (the ten specs).
 * Sizes are in sp, integers only (LOOK-13). The host Canvas is a 1:1 px coordinate
 * system, so {@link #size} is used directly as the paint's text size; the existing
 * ScaledPaint multiplies it by appTextScale (= TextScalePolicy.frameScale).
 */
public final class TypeRoles {

    /** The ten type roles (Dart KitTextRole). */
    public enum Role { LargeTitle, Title, Headline, Body, RowTitle, Secondary, Label, Caption, Button, Mono }

    /** Text tones (LOOK-14: always opaque; disabled text uses Tertiary). */
    public enum Tone { Primary, Secondary, Tertiary, Accent, OnAccent, Attention, Success }

    /** Font family of a role: Geist (sans) or Geist Mono. */
    public enum Family { Sans, Mono }

    /** One role's spec. Sizes in sp, integers only (LOOK-13). */
    public static final class Spec {
        public final int sizeSp, lineHeightSp, weight;
        public final float trackingSp;
        public final Family family;
        public Spec(int sizeSp, int lineHeightSp, int weight, float trackingSp) {
            this(sizeSp, lineHeightSp, weight, trackingSp, Family.Sans);
        }
        public Spec(int sizeSp, int lineHeightSp, int weight, float trackingSp, Family family) {
            this.sizeSp = sizeSp; this.lineHeightSp = lineHeightSp;
            this.weight = weight; this.trackingSp = trackingSp; this.family = family;
        }
        /** TypeScale.forLocale(role, arabic): tracking 0 on every role so cursive letters stay joined. */
        public Spec forLocale(boolean arabic) {
            return arabic ? new Spec(sizeSp, lineHeightSp, weight, 0f, family) : this;
        }
    }

    /** FlutterKitType.kt: the Solid type scale (Dart KitText.styleFor). */
    public static final Spec LargeTitle = new Spec(28, 34, 500, -0.28f);
    public static final Spec Title      = new Spec(22, 28, 500, 0f);
    public static final Spec Headline   = new Spec(16, 22, 500, -0.17f);
    public static final Spec Body       = new Spec(16, 24, 400, 0f);
    public static final Spec RowTitle   = new Spec(16, 22, 500, 0f);
    public static final Spec Secondary  = new Spec(13, 18, 400, 0f);
    public static final Spec Label      = new Spec(13, 18, 500, 0f);
    public static final Spec Caption    = new Spec(13, 18, 500, 0f);
    public static final Spec Button     = new Spec(16, 20, 500, 0f);
    public static final Spec Mono       = new Spec(13, 19, 400, 0f, Family.Mono);

    /** TypeScale.of(role). */
    public static Spec of(Role role) {
        switch (role) {
            case LargeTitle: return LargeTitle;
            case Title:      return Title;
            case Headline:   return Headline;
            case Body:       return Body;
            case RowTitle:   return RowTitle;
            case Secondary:  return Secondary;
            case Label:      return Label;
            case Caption:    return Caption;
            case Button:     return Button;
            case Mono:       return Mono;
            default: throw new IllegalArgumentException("unknown TypeRole " + role);
        }
    }

    public static float size(Role role)       { return of(role).sizeSp; }
    public static int lineHeight(Role role)   { return of(role).lineHeightSp; }

    /**
     * The host's Canvas is a fixed-px system, not Compose's density-backed dp/sp system:
     * writing specSp (13/16) straight into setTextSize() renders about 1.3x too small.
     * The reference's own frame cap (TextScalePolicy.FRAME_CAP = 1.3) is the sp -> host px
     * factor: frame text renders at most at 1.3 x its spec size (frameDp clamps platformDp
     * to specSp * FRAME_CAP). 16sp Body -> 20.8 host px (the host's own 21 px body),
     * 13sp Secondary -> 16.9 (its 17 px row text), 16sp Button -> 20.8 (its 22 px button).
     */
    public static final float HOST_K = Appearance.TextScalePolicy.FRAME_CAP;
    public static float hostSize(Role role)       { return of(role).sizeSp * HOST_K; }
    public static float hostLineHeight(Role role) { return of(role).lineHeightSp * HOST_K; }
    public static int weight(Role role)       { return of(role).weight; }
    public static float tracking(Role role)   { return of(role).trackingSp; }

    /** KitTypography.build: Mono uses the mono family, everything else the sans family. */
    public static boolean isMono(Role role)   { return of(role).family == Family.Mono; }

    private TypeRoles() {}
}
