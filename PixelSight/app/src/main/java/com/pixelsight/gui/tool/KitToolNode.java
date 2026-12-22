package com.pixelsight.gui.tool;

import android.graphics.Canvas;
import android.graphics.Paint;

import com.pixelsight.gui.theme.Appearance;
import com.pixelsight.gui.theme.Argb;
import com.pixelsight.gui.theme.Roles;

/**
 * Port of reference {@code tool/KitToolNode.kt}: {@code KitToolNode}, {@code NodeMemory},
 * {@code stepTransitionMs}, {@code railNodeLook} and {@code RailStepNode}. A step that finishes flashes once
 * (a tick that springs back to the glyph, a neutral outline that fades before the failed mark, the accent outline
 * fading on a stop). Running never replaces the tool's identity. Motion=Off or {@code still} draws no moving light.
 */
public final class KitToolNode {

    /** {@code stepTransitionMs} from {@code MotionTokens}. */
    public static int stepTransitionMs(KitToolView.KitToolStatus status) {
        switch (status) {
            case Done: return Appearance.MotionTokens.STEP_TICK + Appearance.MotionTokens.STEP_SPRING;
            case Stopped: return Appearance.MotionTokens.STEP_FADE;
            default: return Appearance.MotionTokens.STEP_FLASH;
        }
    }

    /** Reference constants, shared with the thinking step's settle (same icon → tick → glyph spring). */
    public static final float SPRING_START_SCALE = .4f, SPRING_SPAN_SCALE = .6f;

    /** Draw the node of a step on the rail. {@code elapsedSinceFinish} < 0 means no finishing transition. */
    public static void draw(Canvas c, Paint p, KitToolView view, float size, float cx, float cy,
                            Roles roles, boolean animate, float phase, float above, float below,
                            boolean last, long elapsedSinceFinish, boolean signalStyle) {
        String icon = view.iconName != null ? view.iconName : KitToolGlyph.icon(view.kind);
        float tickShare = Appearance.MotionTokens.STEP_TICK
                / (float) (Appearance.MotionTokens.STEP_TICK + Appearance.MotionTokens.STEP_SPRING);
        boolean settling = elapsedSinceFinish >= 0L && elapsedSinceFinish < stepTransitionMs(view.status);
        float progress = settling
                ? Math.min(1f, elapsedSinceFinish / (float) stepTransitionMs(view.status)) : 1f;

        if (signalStyle) {
            // KitToolNode's Signal branch: a lamp bar and a lit circle (SignalPalette).
            int[] pal = roles.dark ? SIGNAL_DARK : SIGNAL_LIGHT;
            if (view.status == KitToolView.KitToolStatus.Failed) {
                KitToolGlyph.draw(c, p, icon, cx, cy, size * KitStepTile.GLYPH_SHARE, roles.text2);
                return;
            }
            if (view.status == KitToolView.KitToolStatus.Running
                    || view.status == KitToolView.KitToolStatus.Pending
                    || view.status == KitToolView.KitToolStatus.WaitingForYou) {
                float width = size * .55f;
                p.setColor(pal[6]); p.setStyle(Paint.Style.FILL);
                c.drawRoundRect(new android.graphics.RectF(cx - width / 2f, cy - size / 2f,
                        cx + width / 2f, cy + size / 2f), width / 2f, width / 2f, p);
                int lit = view.status == KitToolView.KitToolStatus.Running ? LAMP_GREEN
                        : view.status == KitToolView.KitToolStatus.WaitingForYou ? LAMP_RED : pal[5];
                float alpha = (view.status == KitToolView.KitToolStatus.Running && animate)
                        ? .65f + .35f * Math.abs(phase * 2f - 1f) : 1f;
                p.setColor(new Argb(lit).withAlpha(alpha));
                c.drawCircle(cx, cy, width * .3f, p);
            } else {
                p.setColor(roles.text2); p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1.5f * ToolScale.U);
                c.drawCircle(cx, cy, Math.min(6f, size / 3f), p); p.setStyle(Paint.Style.FILL);
            }
            return;
        }

        switch (view.status) {
            case Failed: {
                if (settling) {
                    KitStepTile.draw(c, p, icon, KitStepTile.KitStepNodeLook.Plain, size, cx, cy,
                            roles, false, -1f, above, below, last);
                    KitStepTile.stillOutline(c, p, size, cx, cy, new Argb(roles.text2).withAlpha(1f - progress));
                } else {
                    KitToolGlyph.draw(c, p, "error", cx, cy, size * KitStepTile.GLYPH_SHARE, roles.text1);
                }
                return;
            }
            case Stopped: {
                KitStepTile.draw(c, p, icon, KitStepTile.KitStepNodeLook.Plain, size, cx, cy,
                        roles, false, -1f, above, below, last);
                if (settling) KitStepTile.stillOutline(c, p, size, cx, cy,
                        new Argb(roles.accent).withAlpha(1f - progress));
                return;
            }
            default: {
                boolean doneSettling = view.status == KitToolView.KitToolStatus.Done && settling;
                boolean showTick = doneSettling && progress < tickShare;
                float scale = 1f;
                if (doneSettling && !showTick) {
                    scale = SPRING_START_SCALE + SPRING_SPAN_SCALE * ((progress - tickShare) / (1f - tickShare));
                }
                String glyph = showTick ? "check" : icon;
                KitStepTile.KitStepNodeLook look = KitStepTile.lookOf(view.status, false);
                int glyphColor = showTick ? roles.success : 0;
                // Owner 2026-12-20: the tile square is no longer painted (transparent node, outline
                // only while running/queued/waiting), and a bare GLYPH_SHARE glyph read smaller than
                // the tile unit it replaced — a Plain glyph fills the node box again; the framed
                // looks keep the reference 18/24 so their outline stays clear of the ink.
                float glyphScale = scale;
                if (look == KitStepTile.KitStepNodeLook.Plain) glyphScale *= 1f / KitStepTile.GLYPH_SHARE;
                // ONE KitStepTile call site across Running -> Done (KitToolNode.kt RailStepNode):
                // drawing the tile twice painted the glyph two or three times and lost glyphScale.
                KitStepTile.draw(c, p, glyph, look, size, cx, cy, roles,
                        animate && !view.still, phase, above, below, last, glyphScale, glyphColor, false);
                return;
            }
        }
    }

    private static final int LAMP_RED = Argb.argb(0xFFFF3B2FL), LAMP_GREEN = Argb.argb(0xFF3BE070L);
    private static final int[] SIGNAL_LIGHT = {0, 0, 0, 0, 0, Argb.argb(0xFF6F6858L), Argb.argb(0xFF15140FL), 0};
    private static final int[] SIGNAL_DARK = {0, 0, 0, 0, 0, Argb.argb(0xFF6A6353L), Argb.argb(0xFF000000L), 0};

    private KitToolNode() {}
}
