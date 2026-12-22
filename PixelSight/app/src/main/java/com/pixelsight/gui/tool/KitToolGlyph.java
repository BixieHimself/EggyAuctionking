package com.pixelsight.gui.tool;

import android.graphics.Canvas;
import android.graphics.Paint;

/**
 * Port of reference {@code tool/KitToolGlyph.kt}: {@code KitToolKind.icon()} (Dart {@code _glyphFor},
 * kit_tool_row.dart:304-315), {@code KitToolGlyph} and {@code KitFoldChevron} (M-016: the kit's one disclosure
 * chevron, down when folded and turning half a turn to up when open; reduced motion is instant).
 * Glyphs are the real Phosphor paths of {@code KitIcons.kt}, drawn through {@link KitIcons}.
 */
public final class KitToolGlyph {

    /** Dart {@code _glyphFor}: every edit is the note-with-pencil glyph. */
    public static String icon(KitToolView.KitToolKind kind) {
        switch (kind) {
            case Shell: return "terminal";
            case Read: return "fileText";
            case List: return "folderOpen";
            case Edit: case Write: case Patch: return "editNote";
            case Search: return "search";
            case WebFetch: return "globe";
            case SubAgent: return "agent";
            case Todo: return "checklist";
            case Question: return "question";
            case Card: return "article";
            case Other: default: return "tools";
        }
    }

    /** {@code KitToolGlyph}: the kind's Phosphor glyph, tinted {@code color}, at {@code size}. */
    public static void draw(Canvas c, Paint paint, KitToolView.KitToolKind kind, float cx, float cy,
                            float size, int color) {
        draw(c, paint, icon(kind), cx, cy, size, color);
    }

    /** {@code KitToolGlyph}: the glyph tinted {@code color}, at {@code size}; every Paint field is restored. */
    public static void draw(Canvas c, Paint paint, String iconName, float cx, float cy, float size, int color) {
        int a = paint.getAlpha();
        int oldColor = paint.getColor();
        Paint.Style oldStyle = paint.getStyle();
        float oldWidth = paint.getStrokeWidth();
        Paint.Cap oldCap = paint.getStrokeCap();
        // setColor() would overwrite the Paint's alpha; carry the caller's alpha into the colour
        // so a fading menu (or any dimmed surface) keeps its opacity through the ported glyph.
        int effective = (color & 0xFFFFFF)
                | ((Math.round((color >>> 24) * (a / 255f))) << 24);
        paint.setAlpha(255);
        paint.setColor(effective);
        paint.setStyle(Paint.Style.FILL);
        KitIcons.draw(c, paint, iconName, cx, cy, size);
        paint.setStyle(oldStyle); paint.setStrokeWidth(oldWidth); paint.setStrokeCap(oldCap);
        paint.setColor(oldColor); paint.setAlpha(a);
    }

    /**
     * {@code KitFoldChevron} / {@code KitSpin.chevron}: 20 dp text2, half a turn on STANDARD. Here the rotation is
     * the value the caller's chevron animator supplies ({@code turn} 0 = folded, 1 = open); at rest it is instant.
     */
    public static void drawFoldChevron(Canvas c, Paint paint, boolean opened, float turn, float cx, float cy,
                                       float size, int color) {
        float degrees = (opened ? 180f : 0f) * (turn >= 0f ? Math.max(0f, Math.min(1f, turn)) : 1f);
        if (degrees == 0f && opened) degrees = 180f;
        c.save();
        c.rotate(opened ? 180f - degrees : degrees, cx, cy);
        draw(c, paint, "chevronDown", cx, cy, size, color);
        c.restore();
    }

    private KitToolGlyph() {}
}
