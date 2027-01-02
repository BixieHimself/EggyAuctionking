package com.pixelsight.gui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;

import com.pixelsight.gui.theme.Effects;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * 新空白面板：尺寸与圆角沿用老版本面板（居中、78%×90%、appPanelCorner 圆角），
 * 整块面板由一张图片铺满（center-crop），无任何其他内容。
 * 面板打开即显示（不依赖悬浮球），视频背景在面板四周可见。
 * 预览壳从 8011 的 uploads 拉图；正式包优先读 assets/panel.jpg。
 */
public class NewImagePanelView extends View {

    private static final String ASSET_NAME = "panel.jpg";
    private static final String PREVIEW_URL =
            "http://127.0.0.1:8011/uploads/22b20b68d5c355821d8d9b3378d3f7cb.jpeg";

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint edgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF panelRect = new RectF();
    private final RectF dst = new RectF();
    private final Path clipPath = new Path();
    private Bitmap bitmap;
    private Bitmap blurredBitmap;
    private boolean loading;
    private static java.lang.ref.WeakReference<NewImagePanelView> sInstance;

    public NewImagePanelView(Context ctx) {
        super(ctx);
        setWillNotDraw(false);
        sInstance = new java.lang.ref.WeakReference<>(this);
        loadAsync();
    }

    /** 外观偏好变化后让面板按新圆角/主题重绘。 */
    public static void invalidateInstance() {
        NewImagePanelView v = sInstance == null ? null : sInstance.get();
        if (v != null) v.invalidate();
    }

    private void loadAsync() {
        if (loading) return;
        loading = true;
        final Context ctx = getContext();
        new Thread(() -> {
            Bitmap bmp = null;
            try {
                bmp = loadFromAssets(ctx);
            } catch (Throwable ignored) {}
            if (bmp == null && !com.pixelsight.ai.AiEnv.isFormal()) {
                try {
                    bmp = loadFromHttp();
                } catch (Throwable ignored) {}
            }
            final Bitmap result = bmp;
            if (result != null) {
                Bitmap blur = null;
                try { blur = makeBlurred(result); } catch (Throwable ignored) {}
                final Bitmap blurResult = blur;
                post(() -> {
                    bitmap = result;
                    blurredBitmap = blurResult;
                    invalidate();
                });
            }
        }, "new-panel-img").start();
    }

    /**
     * 生成预模糊小图（后台线程）：缩到宽 480 后做两遍盒式模糊，
     * 模糊半径 = 短边 5%。绘制时按同一 center-crop 目标矩形放大，和原图对齐。
     */
    private static Bitmap makeBlurred(Bitmap src) {
        int targetW = 480;
        int sw = targetW;
        int sh = Math.max(1, Math.round(src.getHeight() * (targetW / (float) src.getWidth())));
        Bitmap small = Bitmap.createScaledBitmap(src, sw, sh, true);
        int[] px = new int[sw * sh];
        small.getPixels(px, 0, sw, 0, 0, sw, sh);
        int radius = Math.max(1, Math.round(Math.min(sw, sh) * 0.012f));
        // 两遍盒式模糊逼近高斯
        for (int pass = 0; pass < 2; pass++) {
            boxBlurHorizontal(px, sw, sh, radius);
            boxBlurVertical(px, sw, sh, radius);
        }
        Bitmap out = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888);
        out.setPixels(px, 0, sw, 0, 0, sw, sh);
        if (small != out) small.recycle();
        return out;
    }

    private static void boxBlurHorizontal(int[] px, int w, int h, int r) {
        int[] line = new int[w];
        for (int y = 0; y < h; y++) {
            int base = y * w;
            System.arraycopy(px, base, line, 0, w);
            for (int x = 0; x < w; x++) {
                int a = 0, rr = 0, gg = 0, bb = 0, n = 0;
                int from = Math.max(0, x - r), to = Math.min(w - 1, x + r);
                for (int k = from; k <= to; k++) {
                    int c = line[k];
                    a += (c >>> 24) & 0xFF;
                    rr += (c >> 16) & 0xFF;
                    gg += (c >> 8) & 0xFF;
                    bb += c & 0xFF;
                    n++;
                }
                px[base + x] = ((a / n) << 24) | ((rr / n) << 16) | ((gg / n) << 8) | (bb / n);
            }
        }
    }

    private static void boxBlurVertical(int[] px, int w, int h, int r) {
        int[] line = new int[h];
        for (int x = 0; x < w; x++) {
            for (int y = 0; y < h; y++) line[y] = px[y * w + x];
            for (int y = 0; y < h; y++) {
                int a = 0, rr = 0, gg = 0, bb = 0, n = 0;
                int from = Math.max(0, y - r), to = Math.min(h - 1, y + r);
                for (int k = from; k <= to; k++) {
                    int c = line[k];
                    a += (c >>> 24) & 0xFF;
                    rr += (c >> 16) & 0xFF;
                    gg += (c >> 8) & 0xFF;
                    bb += c & 0xFF;
                    n++;
                }
                px[y * w + x] = ((a / n) << 24) | ((rr / n) << 16) | ((gg / n) << 8) | (bb / n);
            }
        }
    }

    private Bitmap loadFromAssets(Context ctx) throws Exception {
        if (ctx == null) return null;
        try (InputStream in = ctx.getAssets().open(ASSET_NAME)) {
            return decodeSampled(in);
        }
    }

    private Bitmap loadFromHttp() throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(PREVIEW_URL).openConnection();
        conn.setConnectTimeout(3000);
        conn.setReadTimeout(8000);
        try (InputStream in = conn.getInputStream()) {
            return decodeSampled(in);
        } finally {
            conn.disconnect();
        }
    }

    /** 两遍解码：先读尺寸算采样率，再按屏幕宽度降采样，避免 4760px 原图占几十 MB。 */
    private Bitmap decodeSampled(InputStream in) throws Exception {
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        byte[] data = bos.toByteArray();

        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
        int w = bounds.outWidth, h = bounds.outHeight;
        int targetW = Math.max(1, getResources().getDisplayMetrics().widthPixels);
        int sample = 1;
        while (w / (sample * 2) >= targetW && h / (sample * 2) >= 1) sample *= 2;

        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
        return BitmapFactory.decodeByteArray(data, 0, data.length, opts);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int vw = getWidth(), vh = getHeight();
        if (vw <= 0 || vh <= 0) return;

        // 与老面板普通形态一致：居中、78% × 90%，再整体缩小到 0.7 倍
        float curW = vw * 0.78f * 0.7f, curH = vh * 0.90f * 0.7f;
        float left = (vw - curW) / 2f, top = (vh - curH) / 2f;
        panelRect.set(left, top, left + curW, top + curH);
        // 圆角更圆：在老面板圆角基础上加倍，至少 56px，且不超过短边一半
        float cornerRadius = Math.min(Math.min(curW, curH) * 0.5f,
                Math.max(ClickGuiView.panelCornerPx() * 2f, 56f));

        // 面板轻阴影：浅色用很淡的投影，深色用略重的投影托住玻璃
        boolean light = ClickGuiView.isLightTheme;
        bgPaint.setColor(ClickGuiView.themePanelBg());
        bgPaint.setShadowLayer(30f, 0, 15f,
                Color.parseColor(light ? "#25000000" : "#52000000"));
        canvas.drawRoundRect(panelRect, cornerRadius, cornerRadius, bgPaint);
        bgPaint.clearShadowLayer();

        // 面板圆角裁剪：视频背景从面板四周露出
        clipPath.reset();
        clipPath.addRoundRect(panelRect, cornerRadius, cornerRadius, Path.Direction.CW);
        canvas.save();
        canvas.clipPath(clipPath);

        float leftW = panelRect.width() / 3f;
        float splitX = panelRect.left + leftW;

        Bitmap b = bitmap;
        if (b != null && !b.isRecycled()) {
            // 整块面板先铺满图片（center-crop），半透明层盖在图片上面
            float scale = Math.max(panelRect.width() / (float) b.getWidth(),
                    panelRect.height() / (float) b.getHeight());
            float dw = b.getWidth() * scale;
            float dh = b.getHeight() * scale;
            float dx = panelRect.centerX() - dw / 2f;
            float dy = panelRect.centerY() - dh / 2f;
            dst.set(dx, dy, dx + dw, dy + dh);
            canvas.drawBitmap(b, null, dst, paint);
        } else {
            // 图片加载前的占位底色
            bgPaint.setColor(ClickGuiView.themePanelBg());
            canvas.drawRect(panelRect, bgPaint);
        }

        // 右侧 2/3 玻璃：真正的液态玻璃，不是一块盖在背景上的半透明白膜。
        // 按 NEORUAA/Glasmio 从 iOS 27 QuartzCore AIR 复原的 AGSL 做 SDF 折射：
        // 形状法线折弯背景采样坐标（边缘最强、中心归零）+ 7 段光谱色散 +
        // vibrancy + 随法线变化的 key/fill 边缘高光，见 LiquidGlass.java。
        // 玻璃形状取整块面板（与上面的圆角裁剪完全一致），绘制时再裁到右侧 2/3；
        // 分界线处在 SDF 深层内部（位移已归零），左 1/3 原图与玻璃自然衔接，
        // 不会像伪玻璃那样出现一条突兀的亮边。
        float density = getResources().getDisplayMetrics().density;
        float hairline = Math.max(1f, density);
        Paint liquid = (b != null && !b.isRecycled())
                ? LiquidGlass.paint(b, dst, panelRect, cornerRadius, light, density) : null;
        if (liquid != null) {
            canvas.save();
            canvas.clipRect(splitX, panelRect.top, panelRect.right, panelRect.bottom);
            canvas.drawRoundRect(panelRect, cornerRadius, cornerRadius, liquid);
            canvas.restore();
        } else {
            // API < 33（或 AGSL 构造失败）回退：RuntimeShader 需要 API 33，
            // 此时保留原来的模糊 + 半透明渐变伪玻璃，保证登录页仍可读。
            Bitmap bb = blurredBitmap;
            if (bb != null && !bb.isRecycled()) {
                canvas.save();
                canvas.clipRect(splitX, panelRect.top, panelRect.right, panelRect.bottom);
                canvas.drawBitmap(bb, null, dst, paint);
                canvas.restore();
            }
            int glassTop = light ? Color.argb(104, 255, 255, 255) : Color.argb(105, 30, 31, 35);
            int glassBottom = light ? Color.argb(74, 255, 255, 255) : Color.argb(75, 14, 15, 18);
            bgPaint.setShader(new LinearGradient(0f, panelRect.top, 0f, panelRect.bottom,
                    glassTop, glassBottom, Shader.TileMode.CLAMP));
            canvas.drawRect(splitX, panelRect.top, panelRect.right, panelRect.bottom, bgPaint);
            bgPaint.setShader(null);
            // 回退态才画这些手工亮边；真液态玻璃的高光由 AGSL 按 SDF 法线生成。
            bgPaint.setStyle(Paint.Style.STROKE);
            bgPaint.setStrokeWidth(hairline);
            bgPaint.setColor(light ? Color.argb(150, 255, 255, 255) : Color.argb(58, 255, 255, 255));
            canvas.drawLine(splitX + cornerRadius * 0.25f, panelRect.top + hairline * 0.5f,
                    panelRect.right - cornerRadius * 0.25f, panelRect.top + hairline * 0.5f, bgPaint);
            bgPaint.setColor(light ? Color.argb(52, 255, 255, 255) : Color.argb(26, 255, 255, 255));
            canvas.drawLine(splitX, panelRect.top + cornerRadius * 0.35f,
                    splitX, panelRect.bottom - cornerRadius * 0.35f, bgPaint);
        }
        canvas.restore();

        // 液态玻璃分支额外走一遍项目现有的边缘处理（ClickGuiView.drawGlassHighlight 同款公式）：
        // 1.5px 描边 + RimLight 四边定向线；不加整面 sheen，透明度保持原样。
        // 只裁到右侧 2/3，左 1/3 原图不出现玻璃亮边。这里不加任何模糊层、不改 tint。
        if (liquid != null) drawLiquidEdge(canvas, splitX, panelRect, cornerRadius, light);

        // 整块面板外沿的 1px 玻璃边
        bgPaint.setStyle(Paint.Style.STROKE);
        bgPaint.setStrokeWidth(hairline);
        bgPaint.setColor(light ? Color.argb(98, 255, 255, 255) : Color.argb(40, 255, 255, 255));
        RectF borderRect = new RectF(panelRect);
        borderRect.inset(hairline * 0.5f, hairline * 0.5f);
        canvas.drawRoundRect(borderRect, cornerRadius, cornerRadius, bgPaint);
        bgPaint.setStyle(Paint.Style.FILL);
        bgPaint.setAlpha(255);
    }

    /**
     * 边缘处理照项目现有 {@code ClickGuiView.drawGlassHighlight} 的公式，不另写一套几何：
     * effects/FrostPolicy.kt 的 frostTint + effects/RimLight.kt 的四边定向亮线
     * （FALLOFF 1.6 / FLOOR .35，光向 (0.7071,-0.7071)）。
     * 与 Glasmio AGSL 内的原生 key/fill 高光叠加，让玻璃轮廓真正显形。
     */
    private void drawLiquidEdge(Canvas canvas, float splitX, RectF rect, float radius, boolean light) {
        Effects.FrostConditions cond = new Effects.FrostConditions(false, false, false, true, true);
        Effects.FrostSpec frost = Effects.FrostPolicy.spec(
                Effects.FrostRole.Composer, Effects.FrostStrength.Balanced, !light, cond);
        float frostTint = frost == null ? 1f : Math.max(0f, Math.min(1f, frost.tintAlpha));
        canvas.save();
        canvas.clipRect(splitX, rect.top, rect.right, rect.bottom);

        int hiAlpha = Math.min(255, (int) ((light ? 0x60 : 0x25) * frostTint));
        edgePaint.setShader(null);
        edgePaint.setStyle(Paint.Style.STROKE);
        edgePaint.setStrokeWidth(1.5f);
        edgePaint.setColor(Color.argb(hiAlpha, 255, 255, 255));
        canvas.drawRoundRect(rect.left + 1, rect.top + 1, rect.right - 1, rect.bottom - 1,
                radius, radius, edgePaint);

        // RimLight: 四边按外法线与对角光的余弦取定向亮线
        float w = rect.width() - 2f, h = rect.height() - 2f;
        float[][] edges = {{rect.left + 1, rect.top + 1, rect.right - 1, rect.top + 1},
                           {rect.right - 1, rect.top + 1, rect.right - 1, rect.bottom - 1},
                           {rect.right - 1, rect.bottom - 1, rect.left + 1, rect.bottom - 1},
                           {rect.left + 1, rect.bottom - 1, rect.left + 1, rect.top + 1}};
        float lx = 0.7071f, ly = -0.7071f;
        edgePaint.setStyle(Paint.Style.STROKE);
        edgePaint.setStrokeWidth(1.5f);
        for (float[] e : edges) {
            float nx = e[1] == e[3] ? 0f : (e[2] > e[0] ? 0f : 1f) * (e[3] > e[1] ? 1f : -1f);
            float ny = e[0] == e[2] ? (e[3] > e[1] ? 1f : -1f) : 0f;
            if (e[1] == e[3]) nx = 0f;
            float lit = Effects.RimLight.lit(nx * lx + ny * ly);
            int a = Math.min(255, (int) (255f * (light ? .30f : .72f) * lit * frostTint));
            edgePaint.setColor(Color.argb(a, 255, 255, 255));
            canvas.drawLine(e[0], e[1], e[2], e[3], edgePaint);
        }
        canvas.restore();
    }
}
