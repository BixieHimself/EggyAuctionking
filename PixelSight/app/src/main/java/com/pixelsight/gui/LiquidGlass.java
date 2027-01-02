package com.pixelsight.gui;

import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.os.Build;

/**
 * 真正的液态玻璃：iOS 27 Liquid Glass 的原生等价实现。
 *
 * 算法按 NEORUAA/Glasmio（Apache-2.0）从 iOS 27 QuartzCore AIR 复原的 AGSL 移植：
 *   glass/render/optics/GlassSdf.kt            supercircle SDF + 边界法线
 *   glass/render/optics/NativeGlassRefraction.kt nativeGlassDisplacement 位移曲线
 *                                              与 7 段光谱色散
 *   glass/render/effects/Lens.kt               SDF 折射（按法线偏移采样背景）
 *   glass/render/highlight/NativeGlassEdges.kt  边缘 key/fill 高光
 *
 * 与"伪玻璃"（半透明渐变 + backdrop-filter 模糊）的本质区别：玻璃不是一块盖在
 * 背景上的白膜，而是按形状 SDF 的法线把背景采样坐标折弯——边缘折射最强、
 * 中心归零，并带色散与随法线变化的边缘高光。这里用 android.graphics.RuntimeShader
 * 把 AGSL 直接挂到 Canvas Paint 上，输入 shader 是同一张背景图（center-crop 对齐），
 * 因此不依赖 Compose、不需要 NVCF/额外依赖，也不改坐标系。
 *
 * AGSL RuntimeShader 需要 API 33；低版本由调用方保留原伪玻璃回退。
 */
public final class LiquidGlass {

    private LiquidGlass() {}

    public static boolean supported() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU;
    }

    /** 移植 Glasmio 的 SDF / 折射 / 色散 / 边缘高光，单位一律是画布像素。 */
    private static final String AGSL =
            "uniform shader content;\n" +
            "uniform float2 origin;\n" +
            "uniform float2 size;\n" +
            "uniform float radius;\n" +
            "uniform float height;\n" +
            "uniform float amount;\n" +
            "uniform float chromatic;\n" +
            "uniform float edgeDensity;\n" +
            "uniform float blurRadius;\n" +
            "uniform float tint;\n" +
            "uniform float dark;\n" +
            "\n" +
            "float2 safeNormal(float2 v) { return v / max(length(v), 0.000001); }\n" +
            "\n" +
            "// GlassSdf.kt: nativeGlassRoundedField（iOS 27 supercircle_sdf）\n" +
            "float3 glassField(float2 p) {\n" +
            "    float2 halfExtent = size * 0.5;\n" +
            "    float2 local = p - halfExtent;\n" +
            "    float r = max(radius, 0.001);\n" +
            "    float expandedRadius = r * 1.5286649465560913;\n" +
            "    float2 curvature = clamp(2.8915570351735034 -\n" +
            "        1.4457785175867517 * (halfExtent * 2.0) / expandedRadius, 0.0, 1.0);\n" +
            "    float baseRadius = mix(expandedRadius, r, max(curvature.x, curvature.y));\n" +
            "    float2 edge = abs(local) - halfExtent;\n" +
            "    float2 circle = edge + baseRadius;\n" +
            "    float interior = min(max(circle.x, circle.y), 0.0);\n" +
            "    float2 z = max((edge + expandedRadius) / expandedRadius, 0.0);\n" +
            "    float largest = max(z.x, z.y);\n" +
            "    float t = largest > 0.0 ? clamp(min(z.x, z.y) / largest, 0.0, 1.0) : 0.0;\n" +
            "    float d = length(z);\n" +
            "    float polynomial = ((((-0.926054 * t + 3.15601) * t - 3.64122) * t +\n" +
            "        1.26803) * t + 0.268531) * t * t;\n" +
            "    float raw = d + 1.0 - 1.0 / (1.0 - polynomial * clamp(d, 0.0, 1.0));\n" +
            "    float alternate = 0.3458344340324402 +\n" +
            "        0.6541655659675598 * length(max(1.5286649465560913 * z - 0.528665, 0.0));\n" +
            "    float weight = clamp((z.y > z.x ? 1.0 : -1.0) * (t - 1.0) + 0.5, 0.0, 1.0);\n" +
            "    float corrected = mix(mix(raw, alternate, curvature.x),\n" +
            "        mix(raw, alternate, curvature.y), weight);\n" +
            "    float distance = interior + expandedRadius * float(half(corrected - 1.0));\n" +
            "    float2 positiveNormal = safeNormal(max(circle, 0.0));\n" +
            "    if (positiveNormal.x + positiveNormal.y <= 0.0)\n" +
            "        positiveNormal = circle.x > circle.y ? float2(1.0, 0.0) : float2(0.0, 1.0);\n" +
            "    float2 normal = positiveNormal *\n" +
            "        float2(local.x < 0.0 ? -1.0 : 1.0, local.y < 0.0 ? -1.0 : 1.0);\n" +
            "    return float3(distance, safeNormal(normal));\n" +
            "}\n" +
            "\n" +
            "// NativeGlassRefraction.kt: nativeGlassDisplacement(sd, 1/height, -amount)\n" +
            "float glassDisplacement(float sd) {\n" +
            "    float u = clamp(-sd / max(height, 0.001), 0.0, 1.0);\n" +
            "    return -amount * (1.0 - clamp(sqrt(u * (2.0 - u)), 0.0, 1.0));\n" +
            "}\n" +
            "\n" +
            "// Blur.kt / ProgressiveBackdropBlur / GlassDiffusion: 材质基底必须是化开的背景，\n" +
            "// 只做 SDF 折射会让中心位移归零后原样透传，看起来就是一块纯透明玻璃。\n" +
            "// 12 tap 黄金角螺旋近似高斯，中心也保留磨砂厚度。\n" +
            "float3 blurSample(float2 c, float radius) {\n" +
            "    float3 sum = float3(0.0);\n" +
            "    float total = 0.0;\n" +
            "    for (int i = 0; i < 12; ++i) {\n" +
            "        float t = (float(i) + 0.5) / 12.0;\n" +
            "        float ang = t * 31.41592653589793;\n" +
            "        float r = sqrt(t) * radius;\n" +
            "        float w = 1.0 - 0.5 * t;\n" +
            "        sum += content.eval(c + float2(cos(ang), sin(ang)) * r).rgb * w;\n" +
            "        total += w;\n" +
            "    }\n" +
            "    return sum / total;\n" +
            "}\n" +
            "\n" +
            "// NativeGlassSpectralFunctions: 7 段加权光谱采样（不透明背景可直除，无需 premul 洗牌）\n" +
            "half3 aberrate(float2 coordinate, float2 delta) {\n" +
            "    float3 result = float3(0.0);\n" +
            "    for (int band = 0; band < 7; ++band) {\n" +
            "        float offset = (3.0 - float(band)) * (1.0 / 3.0);\n" +
            "        half4 s = content.eval(coordinate + delta * offset);\n" +
            "        float rw = max(1.0 - float(band) * (1.0 / 3.0), 0.0) * 0.5;\n" +
            "        float gw = max(1.0 - abs(float(band) - 3.0) * (1.0 / 3.0), 0.0) * (1.0 / 3.0);\n" +
            "        float bw = max(1.0 - float(6 - band) * (1.0 / 3.0), 0.0) * 0.5;\n" +
            "        result += float3(s.r * rw, s.g * gw, s.b * bw);\n" +
            "    }\n" +
            "    return half3(result.r, result.g, result.b);\n" +
            "}\n" +
            "\n" +
            "half4 main(float2 coordinate) {\n" +
            "    float2 p = coordinate - origin;\n" +
            "    float3 field = glassField(p);\n" +
            "    float sd = field.x;\n" +
            "    if (sd > 0.0) return half4(0.0, 0.0, 0.0, 0.0);\n" +
            "    float2 n = field.yz;\n" +
            "    float2 disp = n * glassDisplacement(sd);\n" +
            "    float2 at = coordinate + disp;\n" +
            "    // ① 材质基底：模糊/漫射后的背景，中心也有厚度，不再是纯透明\n" +
            "    float3 base = blurSample(at, blurRadius);\n" +
            "    // ② 7 段光谱色散只混在靠边折射带（中心位移归零，无需色差）\n" +
            "    float2 halfExtent = size * 0.5;\n" +
            "    float2 point = p - halfExtent;\n" +
            "    float crossTerm = clamp(point.x * point.y /\n" +
            "        max(halfExtent.x * halfExtent.y, 0.0001), -1.0, 1.0);\n" +
            "    float2 delta = disp * crossTerm * chromatic / max(amount, 0.001);\n" +
            "    float edgeBand = 1.0 - smoothstep(0.0, height * 2.0, -sd);\n" +
            "    float3 rgb = mix(base, float3(aberrate(at, delta)), edgeBand * 0.55);\n" +
            "    // ③ Vibrancy：玻璃后面比原背景更鲜活\n" +
            "    float luma = dot(rgb, float3(0.2126, 0.7152, 0.0722));\n" +
            "    rgb = mix(float3(luma, luma, luma), rgb, 1.18);\n" +
            "    // ④ 材质 tint：浅色乳白偏冷 / 深色烟灰\n" +
            "    float3 tintColor = dark > 0.5 ? float3(0.10, 0.105, 0.115) : float3(0.97, 0.98, 1.0);\n" +
            "    rgb = mix(rgb, tintColor, tint);\n" +
            "    // ⑤ NavigationInnerShadows：靠边内侧暗化，玻璃有厚度而不是贴纸\n" +
            "    float inner = 1.0 - smoothstep(0.0, 6.0 * edgeDensity, -sd);\n" +
            "    rgb *= 1.0 - inner * (dark > 0.5 ? 0.22 : 0.10);\n" +
            "    // ⑥ NativeGlassEdges：key/fill 定向边缘高光，随法线变化\n" +
            "    float density = max(edgeDensity, 0.0001);\n" +
            "    float strip = 0.5333333333333333 * density;\n" +
            "    float edge = 1.0 - smoothstep(0.0, strip * 3.0, -sd);\n" +
            "    float key = max(dot(n, normalize(float2(-0.6, -0.8))), 0.0);\n" +
            "    float fill = max(dot(n, normalize(float2(0.6, 0.8))), 0.0);\n" +
            "    float rim = edge * (0.62 * key + 0.30 * fill) * (dark > 0.5 ? 0.65 : 1.0);\n" +
            "    rgb += float3(rim, rim, rim);\n" +
            "    return half4(clamp(half3(rgb), half3(0.0), half3(1.0)), 1.0);\n" +
            "}\n";

    /**
     * 造一枚液态玻璃 Paint。
     *
     * @param backdrop 面板背景原图（未被玻璃覆盖前的同一张图）
     * @param dst      该图 center-crop 后落在本 View 画布上的目标矩形
     * @param glass    玻璃形状的包围矩形（画布坐标），与面板圆角裁剪一致
     * @param radius   玻璃圆角
     */
    public static Paint paint(Bitmap backdrop, RectF dst, RectF glass, float radius,
                              boolean light, float density) {
        if (!supported() || backdrop == null || backdrop.isRecycled()) return null;
        try {
            RuntimeShader shader = new RuntimeShader(AGSL);
            BitmapShader content = new BitmapShader(backdrop,
                    Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            Matrix m = new Matrix();
            m.setScale(dst.width() / (float) backdrop.getWidth(),
                    dst.height() / (float) backdrop.getHeight());
            m.postTranslate(dst.left, dst.top);
            content.setLocalMatrix(m);
            shader.setInputShader("content", content);
            shader.setFloatUniform("origin", glass.left, glass.top);
            shader.setFloatUniform("size", glass.width(), glass.height());
            shader.setFloatUniform("radius", radius);
            shader.setFloatUniform("height", 28f * density);
            shader.setFloatUniform("amount", 20f * density);
            shader.setFloatUniform("chromatic", 7f * density);
            shader.setFloatUniform("edgeDensity", density);
            shader.setFloatUniform("blurRadius", 4.5f * density);
            shader.setFloatUniform("tint", light ? 0.16f : 0.22f);
            shader.setFloatUniform("dark", light ? 0f : 1f);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            p.setShader(shader);
            return p;
        } catch (Throwable ignored) {
            return null;
        }
    }
}
