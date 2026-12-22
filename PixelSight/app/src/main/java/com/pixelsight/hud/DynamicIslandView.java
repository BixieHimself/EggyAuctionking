package com.pixelsight.hud;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.view.Choreographer;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

import com.pixelsight.gui.ClickGuiView;
import com.pixelsight.gui.PanelAuthView;
import com.pixelsight.gui.tool.KitToolGlyph;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class DynamicIslandView extends View {
    private Paint paint, textPaint, iconPaint;
    private float animProgress = 0f; 
    private RectF pillRect = new RectF();

    private static class IslandNotif {
        String modName; boolean enabled; long startTime;
        IslandNotif(String m, boolean e) { modName = m; enabled = e; startTime = System.currentTimeMillis(); }
    }
    private static List<IslandNotif> queue = new ArrayList<>();

    /** AI 操作态快照：不可变字段 + volatile 引用，跨线程替换无需锁。 */
    public static final class AiStatus {
        public final String phrase;
        public final String appName;
        public final int step;
        public final long startAt;
        public final String state;
        AiStatus(String phrase, String appName, int step, long startAt, String state) {
            this.phrase = phrase == null ? "" : phrase;
            this.appName = appName == null ? "" : appName;
            this.step = step;
            this.startAt = startAt;
            this.state = state == null ? "running" : state;
        }
    }

    public static volatile AiStatus aiStatus;
    static volatile DynamicIslandView instanceRef;
    private static final Handler AI_MAIN = new Handler(Looper.getMainLooper());
    private static final Pattern AI_SECRET_TOKEN = Pattern.compile(
            "(?i)(password|passwd|pwd|token|secret|apikey|api_key|authorization|captcha|otp|verification|card|bankcard|idcard|phone|mobile)");
    private static final Pattern AI_MONEY = Pattern.compile(
            "(?i)(¥|￥|\\$|rmb|cny|usd|元|块|角|分|价格|出价|金额|余额|付款|支付|转账|订单|卡号|验证码|密码)");
    private float aiAlpha = 0f;

    /** 品牌字体（青年体风格：assets/fonts/XiMaiTi.ttf），加载失败回退系统粗体。 */
    private static Typeface brandTf;
    private static boolean brandTfTried;
    private static Typeface brandTypeface(Context ctx) {
        if (!brandTfTried) {
            brandTfTried = true;
            try { brandTf = Typeface.createFromAsset(ctx.getAssets(), "fonts/XiMaiTi.ttf"); }
            catch (Throwable t) { brandTf = null; }
        }
        return brandTf != null ? brandTf : Typeface.DEFAULT_BOLD;
    }

    public static Runnable onLongPressListener;
    private boolean isTouchingPill = false;
    private float touchDownX, touchDownY;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable longPressRunnable = () -> {
        if (isTouchingPill && onLongPressListener != null) {
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            onLongPressListener.run();
            isTouchingPill = false;
        }
    };

    public DynamicIslandView(Context context) {
        super(context);
        instanceRef = this;
        paint = new Paint(Paint.ANTI_ALIAS_FLAG); textPaint = new Paint(Paint.ANTI_ALIAS_FLAG); iconPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        iconPaint.setStyle(Paint.Style.STROKE); iconPaint.setStrokeWidth(5f); iconPaint.setStrokeCap(Paint.Cap.ROUND); iconPaint.setStrokeJoin(Paint.Join.ROUND);
    }

    /** 真实帧率：Choreographer 帧回调按秒窗采样，量的是屏幕实际出帧节奏，不再是写死的 "60 FPS"。 */
    private final Choreographer choreographer = Choreographer.getInstance();
    private long fpsWindowStart = 0L;
    private int fpsFrames = 0, fpsShown = 0;
    private final Choreographer.FrameCallback fpsCallback = new Choreographer.FrameCallback() {
        @Override public void doFrame(long frameTimeNanos) {
            if (fpsWindowStart == 0L) fpsWindowStart = frameTimeNanos;
            fpsFrames++;
            long el = frameTimeNanos - fpsWindowStart;
            if (el >= 1_000_000_000L) {
                int f = Math.round(fpsFrames * 1_000_000_000f / el);
                fpsWindowStart = frameTimeNanos; fpsFrames = 0;
                if (f != fpsShown) { fpsShown = f; postInvalidate(); }
            }
            choreographer.postFrameCallback(this);
        }
    };

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        instanceRef = this;
        choreographer.postFrameCallback(fpsCallback);
    }

    @Override
    protected void onDetachedFromWindow() {
        choreographer.removeFrameCallback(fpsCallback);
        fpsWindowStart = 0L; fpsFrames = 0; fpsShown = 0;
        if (instanceRef == this) instanceRef = null;
        super.onDetachedFromWindow();
    }

    public static void setAiStatus(final String phrase, final String appName, final int step, final long startAt, final String state) {
        final AiStatus next = new AiStatus(phrase, appName, step, startAt, state);
        if (Looper.myLooper() == Looper.getMainLooper()) {
            aiStatus = next;
            refreshAiView();
        } else {
            AI_MAIN.post(() -> {
                aiStatus = next;
                refreshAiView();
            });
        }
    }

    public static void clearAiStatus() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            aiStatus = null;
            refreshAiView();
        } else {
            AI_MAIN.post(() -> {
                aiStatus = null;
                refreshAiView();
            });
        }
    }

    private static void refreshAiView() {
        DynamicIslandView ref = instanceRef;
        if (ref != null) ref.postInvalidateOnAnimation();
    }

    private static String aiDisplayPhrase(String raw) {
        if (raw == null) return "";
        String s = raw.replace('\n', ' ').replace('\r', ' ').trim();
        if (s.isEmpty()) return "AI 操作中";
        // 岛是常驻可见区域：仅做显示层脱敏，不修改 AiTools.actionPhrase。
        String lower = s.toLowerCase();
        if (AI_SECRET_TOKEN.matcher(lower).find()) return "需要你来处理";
        // 金额/卡号/验证码语义命中时只保留动作动词，不带数值。
        if (AI_MONEY.matcher(s).find()) {
            int sp = s.indexOf(' ');
            String verb = sp > 0 ? s.substring(0, sp).trim() : s;
            if (verb.length() > 8) verb = "操作中";
            return verb.isEmpty() ? "AI 操作中" : verb;
        }
        // 去掉引号中的长输入/搜索/消息正文，保留短控件名。
        Matcher qm = Pattern.compile("[\"“‘’‘’]([^\"“”']{0,24})[\"“”']").matcher(s);
        StringBuffer qb = new StringBuffer();
        while (qm.find()) {
            String t = qm.group(1).trim();
            String rep = t.length() <= 12 ? "\"" + t + "\"" : "\"内容已隐藏\"";
            qm.appendReplacement(qb, Matcher.quoteReplacement(rep));
        }
        qm.appendTail(qb);
        s = qb.toString();
        // 去掉金额、卡号、长数字串及混合编号，避免常驻岛泄露原文参数。
        s = s.replaceAll("(?i)(¥|￥|\\$)?\\d[\\d,.:：\\-—/]{3,}(元|块|角|分|rmb|cny|usd)?", "…");
        s = s.replaceAll("\\s+", " ").trim();
        if (s.isEmpty()) return "AI 操作中";
        int n = 0, cut = 0;
        for (int i = 0; i < s.length() && n < 24; i = s.offsetByCodePoints(i, 1)) {
            cut = s.offsetByCodePoints(i, 1);
            n++;
        }
        if (cut < s.length()) return s.substring(0, cut) + "…";
        return s;
    }

    private static String aiElapsed(long startAt) {
        long sec = Math.max(0L, (System.currentTimeMillis() - startAt) / 1000L);
        long m = sec / 60L, s = sec % 60L;
        return m + ":" + (s < 10 ? "0" + s : String.valueOf(s));
    }

    private static int aiStateColor(String state, int accent, float alpha) {
        int rgb;
        if ("waiting".equals(state)) rgb = Color.parseColor("#F59E0B");
        else if ("done".equals(state)) rgb = Color.parseColor("#10B981");
        else if ("stopped".equals(state)) rgb = Color.parseColor("#EF4444");
        else rgb = accent;
        return Color.argb((int) (255f * Math.max(0f, Math.min(1f, alpha))), Color.red(rgb), Color.green(rgb), Color.blue(rgb));
    }

    public static void push(String modName, boolean enabled) {
        ClickGuiView.Module islandMod = ClickGuiView.getModule("DynamicIsland");
        if (islandMod != null && islandMod.enabled) {
            int showAlerts = ((ClickGuiView.Mode) islandMod.settings.get(1)).current;
            if (showAlerts == 1) {
                queue.add(new IslandNotif(modName, enabled));
                if (queue.size() > 5) queue.remove(0); 
            }
        }
    }

    public float getIslandCenterX() { return pillRect.centerX(); }
    public float getIslandCenterY() { return pillRect.centerY(); }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        float x = event.getX(), y = event.getY();
        switch (event.getAction()) {
            case MotionEvent.ACTION_DOWN:
                if (pillRect.contains(x, y)) {
                    isTouchingPill = true; touchDownX = x; touchDownY = y;
                    handler.postDelayed(longPressRunnable, 400); return true; 
                }
                break;
            case MotionEvent.ACTION_MOVE:
                if (isTouchingPill && (Math.abs(x - touchDownX) > 15 || Math.abs(y - touchDownY) > 15)) { isTouchingPill = false; handler.removeCallbacks(longPressRunnable); }
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                isTouchingPill = false; handler.removeCallbacks(longPressRunnable); break;
        }
        return false; 
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (instanceRef != this) instanceRef = this;
        ClickGuiView.Module islandMod = ClickGuiView.getModule("DynamicIsland");
        if (islandMod == null || !islandMod.enabled) return;

        int mode = ((ClickGuiView.Mode) islandMod.settings.get(0)).current; 
        boolean needsUpdate = false;
        long time = System.currentTimeMillis();

        Iterator<IslandNotif> it = queue.iterator();
        while(it.hasNext()) { if(time - it.next().startTime > 2000) it.remove(); }

        AiStatus ai = aiStatus;
        boolean aiVisible = ai != null;
        // 单一开关：AI 态优先独占胶囊；高度、品牌态、AI 两行、模块通知全用它，避免过渡帧叠字。
        boolean drawAi = aiVisible;
        float aiTarget = aiVisible ? 1f : 0f;
        if (Math.abs(aiAlpha - aiTarget) > 0.01f) {
            aiAlpha += (aiTarget - aiAlpha) * 0.15f; needsUpdate = true;
        } else {
            aiAlpha = aiTarget; if (aiAlpha > 0) needsUpdate = true;
        }

        float targetProgress = drawAi ? 1f : ((!queue.isEmpty()) ? 1f : 0f);

        if (Math.abs(animProgress - targetProgress) > 0.01f) {
            animProgress += (targetProgress - animProgress) * 0.15f; needsUpdate = true;
        } else {
            animProgress = targetProgress; if (animProgress > 0) needsUpdate = true;
        }

        float cx = getWidth() / 2f; float top = 30f;
        float baseWidth = mode == 1 ? 400f : 140f; float baseHeight = mode == 1 ? 55f : 45f;
        float expandWidth = 460f;
        // AI 态胶囊固定尺寸（400×55）：无障碍操作期间不再膨胀一倍，避免遮挡画面。
        float aiFixedW = 400f; float aiFixedH = 55f;
        float activeExpandHeight = drawAi ? aiFixedH
                : (!queue.isEmpty() ? Math.max(1, queue.size()) * 65f + 25f : baseHeight);

        float targetW = drawAi ? aiFixedW : expandWidth;
        float curW = baseWidth + (targetW - baseWidth) * animProgress;
        float curH = baseHeight + (activeExpandHeight - baseHeight) * animProgress;

        pillRect.set(cx - curW / 2f, top, cx + curW / 2f, top + curH);

        // 跟随当前主题的浮岛背景（浅色为半透明浅色，深色为半透明深色）
        int islandCard = ClickGuiView.themeCardBg();
        paint.setColor(Color.argb(0xE6, Color.red(islandCard), Color.green(islandCard), Color.blue(islandCard)));
        paint.setShadowLayer(25f, 0, 10f, Color.parseColor("#40000000"));
        canvas.drawRoundRect(pillRect, 40f, 40f, paint);
        paint.clearShadowLayer();

        if (mode == 1 && animProgress < 0.9f && !drawAi) {
            float alpha = 1f - animProgress;
            // 芯片图标代替字母头像：只画一枚 Phosphor cpu（参考 KitIcons 的原路径），不再有彩色圆底。
            iconPaint.setAlpha((int) (255 * alpha));
            KitToolGlyph.draw(canvas, iconPaint, "cpu", pillRect.left + 35f, pillRect.centerY(), 30f,
                    ClickGuiView.themeTextMain());
            iconPaint.setAlpha(255);

            textPaint.setColor(ClickGuiView.themeTextMain());
            textPaint.setTextSize(19f); textPaint.setAlpha((int) (255 * alpha));
            textPaint.setTypeface(brandTypeface(getContext()));
            String uname = PanelAuthView.loginUname;
            if (uname == null || uname.trim().isEmpty()) uname = "EggyAuctionking";
            float maxU = pillRect.width() - 120f; if (maxU < 40f) maxU = 40f;
            float uw = textPaint.measureText(uname);
            if (uw > maxU) textPaint.setTextSize(19f * maxU / uw);
            Paint.FontMetrics fm = textPaint.getFontMetrics();
            float baseY = pillRect.centerY() - (fm.descent + fm.ascent) / 2f;
            canvas.drawText(uname, cx - textPaint.measureText(uname) / 2f, baseY, textPaint);

            textPaint.setColor(ClickGuiView.accentColor());
            canvas.drawText(fpsShown > 0 ? fpsShown + " FPS" : "-- FPS", pillRect.right - 95f, baseY, textPaint);
            textPaint.setAlpha(255);
        }

        // AI 态优先：独占胶囊主体；模块通知在 AI 态结束后才按原逻辑绘制。
        if (drawAi && aiAlpha > 0.01f) {
            float a = Math.min(1f, aiAlpha);
            float dotX = pillRect.left + 40f;
            float dotY = pillRect.centerY();
            boolean breathing = "running".equals(ai.state) || ai.state.isEmpty();
            float dotAlpha = breathing ? (0.50f + 0.50f * (float) Math.sin(time / 300.0)) : 1f;
            paint.setColor(aiStateColor(ai.state, ClickGuiView.accentColor(), a * dotAlpha));
            canvas.drawCircle(dotX, dotY, 7f, paint);

            // 单行显示：只留主文本，垂直居中；超宽时右侧截断加省略号。
            textPaint.setColor(ClickGuiView.themeTextMain());
            textPaint.setAlpha((int)(255 * a));
            textPaint.setTextSize(22f);
            textPaint.setTypeface(brandTypeface(getContext()));
            Paint.FontMetrics fm = textPaint.getFontMetrics();
            String phrase = aiDisplayPhrase(ai.phrase);
            float maxPhraseW = pillRect.right - 24f - (dotX + 24f);
            if (textPaint.measureText(phrase) > maxPhraseW) {
                while (phrase.length() > 1 && textPaint.measureText(phrase + "…") > maxPhraseW) {
                    phrase = phrase.substring(0, phrase.length() - 1);
                }
                phrase = phrase + "…";
            }
            canvas.drawText(phrase, dotX + 24f, dotY - (fm.descent + fm.ascent) / 2f, textPaint);
            needsUpdate = true;
        }

        if (animProgress > 0.1f && !queue.isEmpty() && !drawAi && aiAlpha < 0.5f) {
            float itemY = pillRect.top + 45f;
            for (IslandNotif n : queue) {
                textPaint.setColor(ClickGuiView.themeTextMain());
                textPaint.setTextSize(32f); textPaint.setTypeface(Typeface.DEFAULT_BOLD);
                textPaint.setAlpha((int)(255 * animProgress));
                
                float iconX = pillRect.left + 50f;
                iconPaint.setColor(n.enabled ? Color.parseColor("#10B981") : Color.parseColor("#EF4444"));
                iconPaint.setAlpha((int)(255 * animProgress));
                
                if (n.enabled) {
                    canvas.drawLine(iconX - 10f, itemY, iconX - 2f, itemY + 10f, iconPaint);
                    canvas.drawLine(iconX - 2f, itemY + 10f, iconX + 14f, itemY - 8f, iconPaint);
                } else {
                    canvas.drawLine(iconX - 8f, itemY - 8f, iconX + 8f, itemY + 8f, iconPaint);
                    canvas.drawLine(iconX + 8f, itemY - 8f, iconX - 8f, itemY + 8f, iconPaint);
                }

                Paint.FontMetrics fm = textPaint.getFontMetrics();
                canvas.drawText(n.modName + (n.enabled ? " Enabled" : " Disabled"), iconX + 40f, itemY - (fm.descent + fm.ascent)/2f, textPaint);
                itemY += 65f; 
            }
        }
        if (needsUpdate || !queue.isEmpty() || aiStatus != null) postInvalidateOnAnimation();
    }
}
