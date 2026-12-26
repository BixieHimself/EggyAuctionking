package com.pixelsight.ai;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Base64;

import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.Text;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions;

import java.util.concurrent.TimeUnit;

/**
 * 内嵌识图框架的 OCR 后端实现。
 *
 * <p>imagequant 的 OCREngine 默认用 RapidOCR(onnxruntime)，但 Android 上没有
 * onnxruntime 的 Python wheel（Chaquopy 官方原生包仓库也没有），因此框架预留的
 * {@code set_backend()} 扩展点在这里接上 ML Kit 文本识别 v2 中文版。该依赖是 bundled，
 * 模型随 APK 静态链接，安装即可用，不依赖 Google Play 服务动态下载。
 *
 * <p>调用链：Framework._read_text → OCRScope.read → OCREngine.read →
 * eggy_bridge._JavaOcrBackend.read（把 RGB ndarray 编码成 PNG base64）→ 本类 readBase64。
 * OCR 默认 sleep，只把画面上的字变成文字时才唤醒一次，不参与逐帧模板匹配。
 * 必须在后台线程调用（Tasks.await 禁止主线程）。
 */
public final class AiNativeOcr {

    private static final long TIMEOUT_S = 8L;

    private AiNativeOcr() {}

    /** 输入 PNG 的 base64（组件框裁图），返回识别文本；失败抛异常让框架如实报错，不返回假空串。 */
    public static String readBase64(String b64) {
        if (b64 == null || b64.isEmpty()) return "";
        Bitmap bm = null;
        TextRecognizer recognizer = null;
        try {
            byte[] raw = Base64.decode(b64, Base64.DEFAULT);
            bm = BitmapFactory.decodeByteArray(raw, 0, raw.length);
            if (bm == null) throw new IllegalStateException("OCR 输入图片解码失败");
            recognizer = TextRecognition.getClient(new ChineseTextRecognizerOptions.Builder().build());
            InputImage image = InputImage.fromBitmap(bm, 0);
            Text result = Tasks.await(recognizer.process(image), TIMEOUT_S, TimeUnit.SECONDS);
            String text = result == null ? "" : result.getText();
            return text == null ? "" : text;
        } catch (Throwable t) {
            throw new RuntimeException("OCR 失败: " + t.getClass().getSimpleName() + ": " + t.getMessage(), t);
        } finally {
            if (recognizer != null) {
                try { recognizer.close(); } catch (Throwable ignored) {}
            }
            if (bm != null) {
                try { bm.recycle(); } catch (Throwable ignored) {}
            }
        }
    }
}
