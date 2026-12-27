package com.pixelsight.hud;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.View;
import com.pixelsight.gui.ClickGuiView;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import com.pixelsight.gui.theme.AppFont;

public class NotificationView extends View {
    private static List<Notif> queue = new ArrayList<>();
    private Paint paint, textPaint, barPaint;
    private static NotificationView instance;
    /** 全局并存数来自 渲染→模块提示 的“并存数”设置（默认 4）；普通提示与工具提示共用同一池子。 */

    public NotificationView(Context context) {
        super(context); instance = this;
        paint = new Paint(Paint.ANTI_ALIAS_FLAG); textPaint = new Paint(Paint.ANTI_ALIAS_FLAG); barPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    }

    /** 日常模块开关等普通提示：仍允许最多 4 条并行显示。 */
    public static void show(String title, String desc, boolean enabled) {
        queue.add(new Notif(title, desc, enabled, false));
        if (instance != null) instance.postInvalidateOnAnimation();
    }

    /** 工具调用触发的通知统一只显示一个并行；enabled=true 不影响返回、排队或真实执行。 */
    public static void showTool(String title, String desc) { showTool(title, desc, true); }

    public static void showTool(String title, String desc, boolean enabled) {
        queue.add(new Notif(title, desc, enabled, true));
        if (instance != null) instance.postInvalidateOnAnimation();
    }
    public static boolean isEmpty() { return queue.isEmpty(); }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        ClickGuiView.Module notifMod = ClickGuiView.getModule("Notifications");
        if (notifMod == null || !notifMod.enabled) return;

        int style = ((ClickGuiView.Mode) notifMod.settings.get(0)).current; // 0=Classic, 1=Vape, 2=Outline
        float scale = ((ClickGuiView.Slider) notifMod.settings.get(1)).val / 100f;
        int maxShown = 4;
        try { maxShown = Math.max(1, ((ClickGuiView.Slider) notifMod.settings.get(2)).val); } catch (Throwable ignored) {}

        boolean isLight = ClickGuiView.isLightTheme; long time = System.currentTimeMillis(); boolean needsUpdate = false;

        canvas.save(); canvas.scale(scale, scale, getWidth(), getHeight());
        float currentY = getHeight() - 40f;

        // 全局并存数：普通提示与工具提示共用同一池子，先到先得；工具提示不再单独限 1 条，
        // 只是提示排队，不影响返回、排队或真实工具执行。
        int slots = maxShown;
        for (Notif n : queue) {
            if (slots > 0) {
                n.selected = true;
                if (n.startTime <= 0L) n.startTime = time;
                slots--;
            } else n.selected = false;
        }

        Iterator<Notif> it = queue.iterator();
        while (it.hasNext()) {
            Notif n = it.next();
            if (!n.selected) { needsUpdate = true; continue; }
            float aliveTime = time - n.startTime;

            if (aliveTime < 350) {
                float t = aliveTime / 350f; n.animX = 1f - (float)(Math.sin(t * Math.PI / 2) * (1f + 0.2f * (1f - t))); n.alpha = t; needsUpdate = true;
            } else if (aliveTime > 2000) {
                float fadeOut = (aliveTime - 2000f) / 300f; n.animX = fadeOut; n.alpha = 1f - fadeOut; needsUpdate = true;
                if (aliveTime > 2300) { it.remove(); continue; }
            } else { n.animX = 0f; n.alpha = 1f; needsUpdate = true; }

            float width = 320f; float height = 80f;
            float x = getWidth() - width - 30f + (n.animX * 400f); 
            currentY -= (height + 15f);

            RectF rect = new RectF(x, currentY, x + width, currentY + height);
            int mainColor = n.enabled ? Color.parseColor("#10B981") : Color.parseColor("#EF4444");
            int card = ClickGuiView.themeCardBg();
            int cardBg = Color.argb(0xE8, Color.red(card), Color.green(card), Color.blue(card));
            int cardBgStrong = Color.argb(0xF4, Color.red(card), Color.green(card), Color.blue(card));

            if (style == 0) { paint.setColor(cardBg); canvas.drawRoundRect(rect, 15f, 15f, paint); } 
            else if (style == 1) { paint.setColor(cardBgStrong); canvas.drawRect(rect, paint); } 
            else if (style == 2) { paint.setColor(Color.argb(0xCC, Color.red(card), Color.green(card), Color.blue(card))); canvas.drawRoundRect(rect, 10f, 10f, paint); paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(3f); paint.setColor(mainColor); canvas.drawRoundRect(rect, 10f, 10f, paint); paint.setStyle(Paint.Style.FILL); } 

            if (style != 2) {
                barPaint.setColor(mainColor);
                if (style == 1) canvas.drawRect(x, currentY, x + 4f, currentY + height, barPaint); 
                else canvas.drawRoundRect(new RectF(x, currentY, x + 8f, currentY + height), 15f, 15f, barPaint);
            }

            textPaint.setColor(ClickGuiView.themeTextMain()); textPaint.setTypeface(AppFont.bold()); textPaint.setAlpha((int)(255 * n.alpha));
            textPaint.setTextSize(ClickGuiView.scaledTextSize(28f)); canvas.drawText(n.title, x + 30f, currentY + 35f, textPaint);
            textPaint.setColor(ClickGuiView.themeTextSub()); textPaint.setTextSize(ClickGuiView.scaledTextSize(20f)); textPaint.setTypeface(AppFont.get()); textPaint.setAlpha((int)(255 * n.alpha));
            canvas.drawText(n.desc, x + 30f, currentY + 65f, textPaint);
            
            if (style != 1 && style != 2) { 
                float progress = Math.max(0f, 1f - (aliveTime / 2300f)); barPaint.setAlpha((int)(255 * n.alpha));
                canvas.drawRoundRect(new RectF(x + 10f, currentY + height - 4f, x + 10f + (width - 20f) * progress, currentY + height), 2f, 2f, barPaint);
            }
        }
        canvas.restore();
        if (needsUpdate || !queue.isEmpty()) postInvalidateOnAnimation();
    }
    private static class Notif { String title, desc; boolean enabled, tool, selected; long startTime; float animX = 1f, alpha = 0f; Notif(String t, String d, boolean e, boolean tool) { title=t; desc=d; enabled=e; this.tool=tool; } }
}
