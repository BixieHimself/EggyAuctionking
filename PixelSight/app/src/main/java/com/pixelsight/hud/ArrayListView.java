package com.pixelsight.hud;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.view.View;

import com.pixelsight.gui.ClickGuiView;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class ArrayListView extends View {
    private Paint textPaint, tagPaint, bgPaint, linePaint;
    private Map<String, Float> animMap = new HashMap<>();

    public ArrayListView(Context context) {
        super(context);
        textPaint = new Paint(Paint.ANTI_ALIAS_FLAG); tagPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG); linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        linePaint.setStrokeWidth(5f);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);

        ClickGuiView.Module arrayListMod = ClickGuiView.getModule("ArrayList");
        if (arrayListMod == null || !arrayListMod.enabled) return;

        // 设置顺序：0=语言(中文/英文) 1=风格 2=颜色 3=色相 4=X轴 5=Y轴 6=缩放 7=辉光 8=字体 9=后缀
        int langOpt = ((ClickGuiView.Mode) arrayListMod.settings.get(0)).current; // 0=中文 1=英文
        boolean zh = (langOpt == 0);
        int style = ((ClickGuiView.Mode) arrayListMod.settings.get(1)).current; 
        int colorMode = ((ClickGuiView.Mode) arrayListMod.settings.get(2)).current; 
        int hueVal = (int) ((ClickGuiView.ColorPicker) arrayListMod.settings.get(3)).hue; 
        float posX = ((ClickGuiView.Slider) arrayListMod.settings.get(4)).val; 
        float posY = ((ClickGuiView.Slider) arrayListMod.settings.get(5)).val; 
        float scale = ((ClickGuiView.Slider) arrayListMod.settings.get(6)).val / 100f; 
        int glowInt = ((ClickGuiView.Slider) arrayListMod.settings.get(7)).val; 
        int font = ((ClickGuiView.Mode) arrayListMod.settings.get(8)).current; 
        int showTags = ((ClickGuiView.Mode) arrayListMod.settings.get(9)).current; 
        
        Typeface tf = Typeface.DEFAULT_BOLD;
        textPaint.setAntiAlias(true); tagPaint.setAntiAlias(true);
        if (font == 1) tf = Typeface.SERIF; 
        else if (font == 2) tf = Typeface.MONOSPACE;
        else if (font == 3) {
            tf = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD);
            textPaint.setAntiAlias(false); tagPaint.setAntiAlias(false); 
        }
        textPaint.setTypeface(tf); textPaint.setTextSize(ClickGuiView.scaledTextSize(36f));
        tagPaint.setTypeface(tf); tagPaint.setTextSize(ClickGuiView.scaledTextSize(36f));

        boolean isRight = posX > 50f; boolean isBottom = posY > 50f;
        long time = System.currentTimeMillis(); boolean needsUpdate = true; 

        List<DisplayItem> items = new ArrayList<>();
        for (ClickGuiView.Module m : ClickGuiView.allModules) {
            // 列表里显示所有已开启的模块（含 HUD 类），只跳过功能列表自己
            if (m.nameEn.equals("ArrayList")) continue;
            
            String name = zh ? m.nameZh : m.nameEn;
            String tag = "";
            if (showTags == 1 && !m.settings.isEmpty()) {
                ClickGuiView.Setting s = m.settings.get(0);
                if (s instanceof ClickGuiView.Mode) tag = " " + (zh ? ((ClickGuiView.Mode)s).modesZh[((ClickGuiView.Mode)s).current] : ((ClickGuiView.Mode)s).modesEn[((ClickGuiView.Mode)s).current]);
                else if (s instanceof ClickGuiView.Slider) tag = " " + ((ClickGuiView.Slider)s).val;
            }
            items.add(new DisplayItem(m, name, tag, textPaint.measureText(name), tagPaint.measureText(tag)));
        }

        items.sort((i1, i2) -> Float.compare(i2.totalWidth, i1.totalWidth));

        canvas.save();
        float pivotX = getWidth() * (posX / 100f); float pivotY = getHeight() * (posY / 100f);
        // 顶部列表（posY<=50）从 pivotY 向下排，第一行基线就在 pivotY；太小会整个画到屏幕外看不见
        if (!isBottom && pivotY < 45f) pivotY = 45f;
        canvas.scale(scale, scale, pivotX, pivotY);

        float currentY = pivotY; int renderIndex = 0;

        for (DisplayItem item : items) {
            ClickGuiView.Module m = item.mod;
            float target = m.enabled ? 1f : 0f;
            float current = animMap.containsKey(m.nameEn) ? animMap.get(m.nameEn) : 0f;

            if (current != target) {
                current += (target > current) ? 0.08f : -0.08f;
                if (Math.abs(current - target) < 0.08f) current = target;
                animMap.put(m.nameEn, current);
            }

            if (current > 0f) {
                float offsetX = (1f - current) * 150f * (isRight ? -1 : 1);
                float bgLeft = isRight ? (pivotX - item.totalWidth - 25f + offsetX) : (pivotX + offsetX);
                float bgRight = isRight ? (pivotX + offsetX) : (pivotX + item.totalWidth + 25f + offsetX);

                int color;
                if (colorMode == 1) color = ClickGuiView.accentColor(); 
                else if (colorMode == 2) color = Color.HSVToColor(new float[]{hueVal, 1f, 1f}); 
                else color = Color.HSVToColor(new float[] { ((time - renderIndex * 250L) % 3500) / 3500f * 360f, 0.6f, 1f });

                if (style == 2) { 
                    textPaint.setShadowLayer(glowInt / 3f, 0, 0, color); tagPaint.setShadowLayer(glowInt / 3f, 0, 0, Color.parseColor("#AAAAAA"));
                } else if (style == 1 && glowInt > 0) { 
                    textPaint.setShadowLayer(glowInt / 3f, 0, 0, color); tagPaint.setShadowLayer(glowInt / 4f, 0, 0, Color.parseColor("#AAAAAA"));
                } else { 
                    textPaint.setShadowLayer(4f, 2f, 2f, Color.parseColor("#B3000000")); tagPaint.setShadowLayer(4f, 2f, 2f, Color.parseColor("#B3000000"));
                }

                if (style != 2) { 
                    if (style == 1) { 
                        int alphaColor = Color.argb((int)(80 * current), Color.red(color), Color.green(color), Color.blue(color));
                        bgPaint.setShader(new LinearGradient(isRight ? bgLeft : bgRight, 0, isRight ? bgRight : bgLeft, 0, Color.TRANSPARENT, alphaColor, Shader.TileMode.CLAMP));
                        canvas.drawRect(bgLeft, currentY - 35f, bgRight, currentY + 15f, bgPaint);
                    } else if (style == 3) { 
                        int themeCard = ClickGuiView.themeCardBg();
                        bgPaint.setShader(null); bgPaint.setColor(Color.argb((int)(140 * current), Color.red(themeCard), Color.green(themeCard), Color.blue(themeCard)));
                        canvas.drawRect(bgLeft, currentY - 35f, bgRight, currentY + 15f, bgPaint);
                        linePaint.setColor(color); linePaint.setAlpha((int)(255 * current)); linePaint.clearShadowLayer();
                        canvas.drawLine(bgLeft + 2f, currentY - 35f, bgLeft + 2f, currentY + 15f, linePaint); 
                    } else { 
                        int themeCard2 = ClickGuiView.themeCardBg();
                        bgPaint.setShader(null); bgPaint.setColor(Color.argb((int)(120 * current), Color.red(themeCard2), Color.green(themeCard2), Color.blue(themeCard2)));
                        canvas.drawRect(bgLeft, currentY - 35f, bgRight, currentY + 15f, bgPaint);
                    }

                    if (style != 3) { 
                        linePaint.setColor(color); linePaint.setAlpha((int)(255 * current));
                        if (style == 1 && glowInt > 0) linePaint.setShadowLayer(glowInt / 4f, 0, 0, color); else linePaint.clearShadowLayer();
                        float lineX = isRight ? pivotX + offsetX : pivotX + offsetX;
                        canvas.drawLine(lineX, currentY - 35f, lineX, currentY + 15f, linePaint);
                    }
                }

                textPaint.setColor(color); textPaint.setAlpha((int)(255 * current));
                tagPaint.setColor(ClickGuiView.themeTextSub()); tagPaint.setAlpha((int)(255 * current));

                float nameX = isRight ? (pivotX - item.tagWidth - item.nameWidth - 12f + offsetX) : (pivotX + 12f + offsetX);
                float tagX = nameX + item.nameWidth;

                canvas.drawText(item.name, nameX, currentY, textPaint);
                if (!item.tag.isEmpty()) canvas.drawText(item.tag, tagX, currentY, tagPaint);

                currentY += (isBottom ? -45f : 45f) * current;
                renderIndex++;
            }
        }
        canvas.restore();
        if (needsUpdate) postInvalidateOnAnimation();
    }

    private static class DisplayItem {
        ClickGuiView.Module mod; String name, tag; float nameWidth, tagWidth, totalWidth;
        DisplayItem(ClickGuiView.Module m, String n, String t, float nw, float tw) { mod=m; name=n; tag=t; nameWidth=nw; tagWidth=tw; totalWidth=nw+tw; }
    }
}
