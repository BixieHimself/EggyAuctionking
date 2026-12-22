package com.pixelsight.gui.tool;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PointF;

import com.pixelsight.gui.theme.Argb;
import com.pixelsight.gui.theme.Roles;

import java.util.List;

/**
 * Port of reference {@code tool/KitStepTile.kt} ({@code KitStepNodeLook}, {@code stepTileRadius}, {@code KitStepTile},
 * {@code StillOutline}, {@code GLYPH_SHARE}, {@code GLYPH_SHARE_FRAMED}, {@code GLYPH_INK}) and the drawing half of
 * {@code tool/KitStepLight.kt} ({@code KitStepLight}, {@code drawOutline}, {@code drawHeads}, the rail part).
 * A node's glyph is a real Phosphor path; the outline/light are the reference's polyline geometry drawn on Canvas.
 */
public final class KitStepTile {
    public enum KitStepNodeLook { Plain, Queued, Running, Background, Waiting }

    public static final float GLYPH_SHARE = 22f / 24f;
    public static final float GLYPH_SHARE_FRAMED = 18f / 24f;
    public static final float GLYPH_INK = .82f;

    /** The node's tile radius: the one number the tile and every outline share (Dart {@code _tileRadius}). */
    public static float stepTileRadius(float size) { return size * .3f; }

    /** {@code railNodeLook}: how a status's node stands on the rail. */
    public static KitStepNodeLook lookOf(KitToolView.KitToolStatus status, boolean background) {
        switch (status) {
            case Running: return background ? KitStepNodeLook.Background : KitStepNodeLook.Running;
            case Pending: return KitStepNodeLook.Queued;
            case WaitingForYou: return KitStepNodeLook.Waiting;
            default: return KitStepNodeLook.Plain;
        }
    }

    /** Draw one step node centred on ({@code cx}, {@code cy}). */
    public static void draw(Canvas c, Paint p, String iconName, KitStepNodeLook look, float size,
                            float cx, float cy, Roles roles, boolean animate, float phase,
                            float above, float below, boolean last) {
        draw(c, p, iconName, look, size, cx, cy, roles, animate, phase, above, below, last, 1f, 0, false);
    }

    /** {@code KitStepTile(icon, look, size, glyphColor, glyphScale, animate)} — the reference's one call site. */
    public static void draw(Canvas c, Paint p, String iconName, KitStepNodeLook look, float size,
                            float cx, float cy, Roles roles, boolean animate, float phase,
                            float above, float below, boolean last, float glyphScale, int glyphColor,
                            boolean glyphFramedByTile) {
        boolean live = look == KitStepNodeLook.Running || look == KitStepNodeLook.Background;
        int glyph = glyphColor != 0 ? glyphColor
                : live ? roles.accent
                : look == KitStepNodeLook.Queued ? roles.text3
                : new Argb(roles.text1).withAlpha(Argb.alpha(roles.text1) / 255f * GLYPH_INK);
        // A lone running glyph keeps its resting size (KitToolNode.kt: scale = GLYPH_SHARE / GLYPH_SHARE_FRAMED).
        boolean framed = look != KitStepNodeLook.Plain;
        float glyphSize = size * (framed ? GLYPH_SHARE_FRAMED : GLYPH_SHARE)
                * (glyphFramedByTile ? GLYPH_SHARE / GLYPH_SHARE_FRAMED : 1f) * glyphScale;
        // Compose has no shared Paint; the Canvas port must not let the light's strokes leak
        // colour / width / cap / shader into the next glyph drawn with the same Paint.
        Paint.Style oldStyle = p.getStyle();
        float oldWidth = p.getStrokeWidth();
        int oldColor = p.getColor(), oldAlpha = p.getAlpha();
        Paint.Cap oldCap = p.getStrokeCap();
        Paint.Join oldJoin = p.getStrokeJoin();
        android.graphics.Shader oldShader = p.getShader();
        KitToolGlyph.draw(c, p, iconName, cx, cy, glyphSize, glyph);

        float stroke = KitStepLightLap.FILL_STROKE * ToolScale.U;
        float inset = stroke / 2f;
        float r = Math.max(0f, stepTileRadius(size) - inset);
        switch (look) {
            case Running: case Background: {
                int color = look == KitStepNodeLook.Background
                        ? new Argb(roles.accent).withAlpha(.6f) : roles.accent;
                drawLight(c, p, size, cx, cy, color, roles.text3, animate, phase, above, below, last);
                break;
            }
            case Queued:
                stillOutline(c, p, size, cx, cy, new Argb(roles.text3).withAlpha(.45f));
                break;
            case Waiting:
                stillOutline(c, p, size, cx, cy, roles.attention);
                break;
            default: break;
        }
        p.setShader(oldShader);
        p.setStyle(oldStyle); p.setStrokeWidth(oldWidth); p.setStrokeCap(oldCap);
        p.setStrokeJoin(oldJoin); p.setColor(oldColor); p.setAlpha(oldAlpha);
    }

    /** {@code StillOutline}: colour inside the tile's own edge (Dart {@code _Look.still}). */
    public static void stillOutline(Canvas c, Paint p, float size, float cx, float cy, int color) {
        float stroke = KitStepLightLap.FILL_STROKE * ToolScale.U;
        float inset = stroke / 2f;
        float r = Math.max(0f, stepTileRadius(size) - inset);
        Paint.Style oldStyle = p.getStyle();
        float oldWidth = p.getStrokeWidth();
        int oldColor = p.getColor();
        android.graphics.Shader oldShader = p.getShader();
        p.setShader(null);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(stroke);
        p.setColor(color);
        c.drawRoundRect(new android.graphics.RectF(cx - size / 2f + inset, cy - size / 2f + inset,
                cx + size / 2f - inset, cy + size / 2f - inset), r, r, p);
        p.setShader(oldShader);
        p.setStyle(oldStyle); p.setStrokeWidth(oldWidth); p.setColor(oldColor);
    }

    /** The step node's light (Dart {@code _StepLight} + {@code _LightPainter}). */
    private static void drawLight(Canvas c, Paint p, float size, float cx, float cy, int color,
                                  int railColor, boolean animate, float phase, float above,
                                  float below, boolean last) {
        float stroke = KitStepLightLap.FILL_STROKE * ToolScale.U;
        if (!animate || phase < 0f) {
            drawOutline(c, p, size, cx, cy, color, 1f, stroke);
            return;
        }
        KitStepLightLap.Frame frame = KitStepLightLap.frameAt(phase, above);
        float lightW = KitStepLightLap.LIGHT_WIDTH;
        // The last step has no rail of its own below its node: the light's tail draws one.
        if (last && below > 0f) {
            p.setColor(new Argb(railColor).withAlpha(.5f));
            p.setStrokeWidth(2f);
            c.drawLine(cx, cy + size / 2f, cx, cy + size / 2f + below, p);
        }
        // 1) From above, down the rail to the node's top edge, fading in from the step before
        // (KitStepLight.kt: Brush.verticalGradient(0 -> transparent, .4 -> color, 1 -> color)).
        if (frame.hasRail()) {
            float railTop = cy - size / 2f - above;
            float y1 = railTop + frame.railFrom;
            float y2 = railTop + frame.railTo;
            int transparent = new Argb(color).withAlpha(0f);
            android.graphics.Shader old = p.getShader();
            int oldColor = p.getColor();
            float oldWidth = p.getStrokeWidth();
            Paint.Cap oldCap = p.getStrokeCap();
            p.setShader(new android.graphics.LinearGradient(0f, railTop, 0f, cy - size / 2f,
                    new int[]{transparent, color, color}, new float[]{0f, .4f, 1f},
                    android.graphics.Shader.TileMode.CLAMP));
            p.setStrokeWidth(lightW);
            p.setStrokeCap(Paint.Cap.ROUND);
            c.drawLine(cx, y1, cx, y2, p);
            p.setShader(old);
            p.setStrokeCap(oldCap); p.setStrokeWidth(oldWidth); p.setColor(oldColor);
        }
        // 2) Split at the top centre, fill both sides, meet at the bottom centre; each half carries a bright head.
        if (frame.fill > 0f) {
            drawOutline(c, p, size, cx, cy,
                    new Argb(color).withAlpha(Argb.alpha(color) / 255f * frame.outlineAlpha),
                    frame.fill, stroke);
            if (frame.heads) drawHeads(c, p, size, cx, cy, color, frame.fill);
        }
    }

    /** Both halves of the outline from the top centre to {@code fraction} of their length. */
    private static void drawOutline(Canvas c, Paint p, float size, float cx, float cy, int color,
                                   float fraction, float stroke) {
        p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(stroke);
        p.setStrokeCap(Paint.Cap.BUTT); p.setStrokeJoin(Paint.Join.ROUND); p.setColor(color);
        for (boolean left : new boolean[]{true, false}) {
            List<PointF> half = KitStepLightLap.outlineHalf(size, stroke, left);
            float end = KitStepLightLap.length(half) * Math.max(0f, Math.min(1f, fraction));
            if (end <= 0f) continue;
            strokePolyline(c, p, KitStepLightLap.segment(half, 0f, end), cx - size / 2f, cy - size / 2f);
        }
        p.setStyle(Paint.Style.FILL);
    }

    /** The two bright heads at the filling ends: 8 dp long, 2.6 dp wide, round. */
    private static void drawHeads(Canvas c, Paint p, float size, float cx, float cy, int color, float fraction) {
        float stroke = KitStepLightLap.HEAD_STROKE;
        p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(stroke);
        p.setStrokeCap(Paint.Cap.ROUND); p.setStrokeJoin(Paint.Join.ROUND); p.setColor(color);
        for (boolean left : new boolean[]{true, false}) {
            List<PointF> half = KitStepLightLap.outlineHalf(size, stroke, left);
            float end = KitStepLightLap.length(half) * Math.max(0f, Math.min(1f, fraction));
            float start = Math.max(0f, end - KitStepLightLap.HEAD_LENGTH);
            if (end <= start) continue;
            strokePolyline(c, p, KitStepLightLap.segment(half, start, end), cx - size / 2f, cy - size / 2f);
        }
        p.setStyle(Paint.Style.FILL); p.setStrokeCap(Paint.Cap.BUTT);
    }

    private static void strokePolyline(Canvas c, Paint p, List<PointF> pts, float dx, float dy) {
        if (pts.size() < 2) return;
        Path path = new Path();
        path.moveTo(pts.get(0).x + dx, pts.get(0).y + dy);
        for (int i = 1; i < pts.size(); i++) path.lineTo(pts.get(i).x + dx, pts.get(i).y + dy);
        c.drawPath(path, p);
    }

    private KitStepTile() {}
}
