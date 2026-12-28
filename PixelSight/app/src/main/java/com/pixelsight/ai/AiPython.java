package com.pixelsight.ai;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.AssetManager;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;

/**
 * 正式包内嵌 Python 识图引擎（Chaquopy）的反射桥。
 *
 * 预览壳的 ui.dex 不包含 Chaquopy 运行时，因此这里全部用反射访问
 * com.chaquo.python.Python / AndroidPlatform；类不存在时静默降级返回 null，
 * 预览模式继续走原有本机工具桥。
 *
 * 所有调用都在进程内完成，不打开、不访问任何本地端口。
 */
public final class AiPython {
    private static final String TAG = "EggyPython";
    private static final String ASSET_ARCHIVE = "py/imagequant_archive.zip";
    private static final String ARCHIVE_NAME = "imagequant_archive.zip";
    /** 真实文件系统 python 包根目录：绕开 Chaquopy AssetFinder 在分身/多用户下未落盘的虚拟层。 */
    private static final String PYROOT_NAME = "python_real_root";

    private static final Object LOCK = new Object();
    private static boolean initializing = false;
    private static boolean available = false;
    /** 启动失败后给一段冷却：否则 pollActions(120ms)/pollEvents(250ms)/逐帧 pushFrame
     *  每次都会重跑 Chaquopy 启动与素材包解压，手机发烫且日志刷屏。 */
    private static long lastFailedAt = 0L;
    private static final long RETRY_COOLDOWN_MS = 5000L;
    private static String lastError = "";
    private static Object bridgeModule;
    private static Method callAttr;
    /** 标注包画布尺寸（框架组件框/模板/动作坐标的坐标系）。由 configure 返回，0 表示未取到。 */
    private static int canvasW = 0, canvasH = 0;

    /**
     * 当前运行用户 ID，仅用于诊断展示，绝不参与任何路径拼接。
     * 官方口径：路径一律走 Context.getFilesDir()，系统按 userId 自动映射
     * /data/user/{userId}/<pkg>/files；硬编码 /data/data 或 /data/user/0 在
     * 工作资料/应用分身/隐私空间下必然失效。
     * minSdk 26 >= API 24，Context.getUserId() 可用；反射兜底避免厂商裁剪。
     */
    private static String currentUserId(Context ctx) {
        try {
            Object v = Context.class.getMethod("getUserId").invoke(ctx);
            if (v instanceof Number) return String.valueOf(((Number) v).intValue());
        } catch (Throwable ignored) {}
        try {
            Object am = ctx.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                Object v = am.getClass().getMethod("getCurrentUser").invoke(am);
                if (v instanceof Number) return String.valueOf(((Number) v).intValue());
            }
        } catch (Throwable ignored) {}
        return "unknown";
    }

    /** 框架坐标系尺寸；动作落地时按屏幕物理像素同比换算回去。 */
    public static int[] canvasSize() { return new int[]{canvasW, canvasH}; }

    private AiPython() {}

    public static boolean isAvailable(Context ctx) {
        ensureStarted(ctx);
        return available;
    }

    public static String lastError() { return lastError == null ? "" : lastError; }

    private static void ensureStarted(Context ctx) {
        if (available) return;
        synchronized (LOCK) {
            if (available || initializing) return;
            if (System.currentTimeMillis() - lastFailedAt < RETRY_COOLDOWN_MS) return;
            initializing = true;
            try {
                if (ctx == null) ctx = AiEnv.context();
                if (ctx == null) { lastError = "no context"; return; }
                Context app = ctx.getApplicationContext();
                if (app == null) app = ctx;
                File archive = ensureArchive(app);
                if (archive == null) { lastError = "archive asset missing"; return; }
                // extractPackages 在系统映射的 /data/user/{userId}（应用分身/隐私空间/多用户）下会让
                // Chaquopy 的 AssetFinder.__init__ 去 open() 一个并未落盘的 .py，导致
                // `from imagequant import ...` 抛 FileNotFoundError、框架永远起不来。
                // 这里把素材包完整解压到真实目录，由 eggy_bridge 前置 meta_path finder 装载。
                File pyRoot = ensurePyRoot(app, archive);

                Class<?> pythonCls = Class.forName("com.chaquo.python.Python");
                Class<?> platformCls = Class.forName("com.chaquo.python.android.AndroidPlatform");
                // Chaquopy 16+ 的 Platform 是 Python 的嵌套类 Python.Platform
                // （二进制名 com.chaquo.python.Python$Platform），不是顶层 com.chaquo.python.Platform。
                // 以前写顶层名，Class.forName 直接抛 ClassNotFoundException，整个内嵌 Python
                // 引擎从未启动过：识图工具、被动事件、语义组件读取全部失效，AI 等于瞎子。
                // 用 AndroidPlatform 的父类拿签名最稳，不受 Chaquopy 版本类名调整影响。
                Class<?> platformBase = platformCls.getSuperclass();
                Object platform = platformCls.getConstructor(Context.class).newInstance(app);

                boolean started = false;
                try {
                    Method isStarted = pythonCls.getMethod("isStarted");
                    Object v = isStarted.invoke(null);
                    started = v instanceof Boolean && (Boolean) v;
                } catch (Throwable ignored) {}
                if (!started) {
                    Method start = pythonCls.getMethod("start", platformBase);
                    start.invoke(null, platform);
                }

                Object py = pythonCls.getMethod("getInstance").invoke(null);
                Method getModule = py.getClass().getMethod("getModule", String.class);
                Object module = getModule.invoke(py, "eggy_bridge");
                if (module == null) { lastError = "module eggy_bridge missing"; return; }
                Method invoke = module.getClass().getMethod("callAttr", String.class, Object[].class);
                // 路径全部由 Context 给出，显式传 filesDir 与当前 userId（仅诊断）。
                // 不再让 Python 侧靠 dirname(archive) 猜目录，也不假设任何用户编号。
                String filesDir = app.getFilesDir().getAbsolutePath();
                String userId = currentUserId(app);
                String conf = callMethod(module, invoke, "configure", new Object[]{
                        archive.getAbsolutePath(),
                        pyRoot == null ? "" : pyRoot.getAbsolutePath(),
                        filesDir, userId});
                // configure 只是预热：返回 ok/loaded 才是真的可用。以前不看结果就标记 available，
                // 导致框架没起来时每个工具都返回 ok=false，AI 反复重试 OCR/识图工具。
                if (conf == null) { lastError = "python configure returned null"; return; }
                try {
                    org.json.JSONObject o = new org.json.JSONObject(conf);
                    if (!o.optBoolean("ok", false) || !o.optBoolean("loaded", false)) {
                        lastError = "python configure failed: " + o.optString("error", conf)
                                + " | pyroot=" + (pyRoot == null ? "null" : pyRoot.getAbsolutePath())
                                + " | filesDir=" + filesDir
                                + " | userId=" + userId
                                + " | loader=" + o.optString("loader", "n/a");
                        Log.w(TAG, lastError);
                        return;   // 保留下次重检自动重试
                    }
                } catch (Throwable te) {
                    lastError = "python configure invalid: " + summarize(conf);
                    return;
                }
                Log.i(TAG, "embedded python configured: " + summarize(conf));
                try {
                    org.json.JSONArray cv = new org.json.JSONObject(conf).optJSONArray("canvas");
                    if (cv != null && cv.length() >= 2 && cv.optInt(0) > 0 && cv.optInt(1) > 0) {
                        canvasW = cv.optInt(0);
                        canvasH = cv.optInt(1);
                    }
                } catch (Throwable ignored) {}
                bridgeModule = module;
                callAttr = invoke;
                available = true;
                lastError = "";
            } catch (Throwable t) {
                lastError = t.getClass().getSimpleName() + ": " + String.valueOf(t.getMessage());
                Log.w(TAG, "embedded python unavailable: " + lastError);
            } finally {
                if (!available) lastFailedAt = System.currentTimeMillis();
                initializing = false;
            }
        }
    }

    private static String callMethod(Object module, Method invoke, String name, Object[] args) throws Exception {
        Object r = invoke.invoke(module, new Object[]{name, args == null ? new Object[0] : args});
        return r == null ? null : String.valueOf(r);
    }

    private static String call(String name, Object... args) {
        Object module;
        Method invoke;
        synchronized (LOCK) {
            module = bridgeModule;
            invoke = callAttr;
        }
        if (module == null || invoke == null) return null;
        try {
            return callMethod(module, invoke, name, args);
        } catch (Throwable t) {
            Log.w(TAG, "python call " + name + " failed: " + t);
            return null;
        }
    }

    /** 调用内嵌 Python 工具；不可用时返回 null，由调用方降级。 */
    public static String callTool(Context ctx, String name, String argsJson) {
        ensureStarted(ctx);
        if (!available) return null;
        return call("call_tool", name, argsJson == null ? "{}" : argsJson);
    }

    /**
     * 消费内嵌框架的动作队列（fw.click / input_text / bid_price 等经 ActionSink 入队），
     * 返回 JSON 数组字符串。正式包不经 127 桥，必须进程内取走并派发成无障碍手势，
     * 否则框架说"已点"但设备什么都没发生。
     */
    public static String pollActions(Context ctx) {
        ensureStarted(ctx);
        if (!available) return null;
        return call("poll_actions");
    }

    /** 拉取被动事件；不可用时返回 null。 */
    public static String pollEvents(Context ctx, long afterSeq) {
        ensureStarted(ctx);
        if (!available) return null;
        return call("poll_events", afterSeq);
    }

    /**
     * 把 JPEG 帧直接送入内嵌识图引擎；不可用时返回 false。
     * 用 base64 字符串传参，不依赖 Chaquopy 对 Java byte[] 的转换口径（不同版本行为不一致，
     * 曾导致 push_frame_jpeg 里 bytes(data) 失败、帧永远进不去，OCR/识图全链路无数据）。
     */
    public static boolean pushFrame(Context ctx, byte[] jpeg) {
        ensureStarted(ctx);
        if (!available || jpeg == null || jpeg.length == 0) return false;
        String b64 = android.util.Base64.encodeToString(jpeg, android.util.Base64.NO_WRAP);
        String r = call("push_frame_jpeg_b64", b64);
        return r != null && (r.contains("\"ok\":true") || r.contains("\"ok\": true"));
    }

    /** assets 内素材包的内容指纹（长度 + CRC32）。版本号恒定 1.0.0:1，覆盖安装后
     *  素材包内容更新却永远不会被重拷，框架一直读旧标注；必须按内容判定。 */
    private static String archiveFingerprint(Context app) {
        try {
            java.util.zip.CRC32 crc = new java.util.zip.CRC32();
            byte[] buf = new byte[16384];
            long len = 0;
            InputStream in = app.getAssets().open(ASSET_ARCHIVE);
            try {
                int n;
                while ((n = in.read(buf)) > 0) { crc.update(buf, 0, n); len += n; }
            } finally { try { in.close(); } catch (Throwable ignored) {} }
            return len + ":" + Long.toHexString(crc.getValue());
        } catch (Throwable t) {
            return "";
        }
    }

    /**
     * 把素材包解压成真实文件系统目录（其下应有 imagequant/__init__.py 与 assets/）。
     *
     * Chaquopy 的 extractPackages 在 /data/user/11 这类分身/多用户路径下，AssetFinder
     * 会报 FileNotFoundError: .../AssetFinder/tools/java/android/importer.py line 475，
     * 路径前缀是系统按 userId 映射的 /data/user/{userId}，绝不写死任何编号。
     * 使 `import imagequant` 整体失败；framework configure 随后返回
     * "imagequant 尚未就绪"，AI 只能反复截屏与读控件树。用内容指纹判重，覆盖安装
     * 后素材包更新会自动重解压。
     */
    private static File ensurePyRoot(Context app, File archive) {
        try {
            File root = new File(app.getFilesDir(), PYROOT_NAME);
            String ver = archiveFingerprint(app);
            SharedPreferences sp = app.getSharedPreferences("pixelsight_py", Context.MODE_PRIVATE);
            File probe = new File(root, "imagequant/__init__.py");
            if (!ver.isEmpty() && probe.isFile() && ver.equals(sp.getString("pyroot_ver", ""))) return root;

            File tmpRoot = new File(app.getFilesDir(), PYROOT_NAME + ".tmp");
            deleteRecursively(tmpRoot);
            if (!tmpRoot.mkdirs()) return null;
            java.util.zip.ZipFile zf = new java.util.zip.ZipFile(archive);
            try {
                java.util.Enumeration<? extends java.util.zip.ZipEntry> en = zf.entries();
                byte[] buf = new byte[16384];
                while (en.hasMoreElements()) {
                    java.util.zip.ZipEntry e = en.nextElement();
                    if (e.isDirectory()) continue;
                    String name = e.getName();
                    // 防 zip slip：规范化后必须仍在 tmpRoot 之内
                    File out = new File(tmpRoot, name);
                    String cp = out.getCanonicalPath();
                    String base = tmpRoot.getCanonicalPath();
                    if (!cp.startsWith(base + File.separator)) continue;
                    File dir = out.getParentFile();
                    if (dir != null && !dir.exists() && !dir.mkdirs()) continue;
                    InputStream in = zf.getInputStream(e);
                    OutputStream os = new FileOutputStream(out);
                    try {
                        int n;
                        while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
                    } finally {
                        try { in.close(); } catch (Throwable ignored) {}
                        try { os.close(); } catch (Throwable ignored) {}
                    }
                }
            } finally {
                try { zf.close(); } catch (Throwable ignored) {}
            }
            File check = new File(tmpRoot, "imagequant/__init__.py");
            if (!check.isFile()) { deleteRecursively(tmpRoot); return null; }
            deleteRecursively(root);
            if (!tmpRoot.renameTo(root)) {
                // 部分厂商文件系统对目录 rename 会失败；退回递归复制，不能静默返回 null，
                // 否则 configure 又退回单参旧路径，AssetFinder 报错原样复现。
                Log.w(TAG, "pyroot rename failed, fallback to copy");
                if (!root.mkdirs() && !root.isDirectory()) { deleteRecursively(tmpRoot); return null; }
                if (!copyRecursively(tmpRoot, root)) { deleteRecursively(tmpRoot); return null; }
                deleteRecursively(tmpRoot);
            }
            sp.edit().putString("pyroot_ver", ver).apply();
            return new File(root, "imagequant/__init__.py").isFile() ? root : null;
        } catch (Throwable t) {
            Log.w(TAG, "extract pyroot failed: " + t);
            return null;
        }
    }

    private static boolean copyRecursively(File src, File dst) {
        if (src == null || !src.isDirectory()) return false;
        try {
            File[] kids = src.listFiles();
            if (kids == null) return false;
            byte[] buf = new byte[16384];
            for (File k : kids) {
                File out = new File(dst, k.getName());
                if (k.isDirectory()) {
                    if (!out.exists() && !out.mkdirs()) return false;
                    if (!copyRecursively(k, out)) return false;
                } else {
                    InputStream in = new FileInputStream(k);
                    OutputStream os = new FileOutputStream(out);
                    try {
                        int n;
                        while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
                    } finally {
                        try { in.close(); } catch (Throwable ignored) {}
                        try { os.close(); } catch (Throwable ignored) {}
                    }
                }
            }
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "pyroot copy failed: " + t);
            return false;
        }
    }

    private static void deleteRecursively(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteRecursively(k);
        }
        f.delete();
    }

    /** 将 APK assets 内的素材包复制到应用私有目录，供 imagequant 直接以文件系统路径读取。 */
    private static File ensureArchive(Context app) {
        try {
            File out = new File(app.getFilesDir(), ARCHIVE_NAME);
            String ver = archiveFingerprint(app);
            SharedPreferences sp = app.getSharedPreferences("pixelsight_py", Context.MODE_PRIVATE);
            if (!ver.isEmpty() && out.isFile() && out.length() > 0 && ver.equals(sp.getString("archive_ver", ""))) return out;

            File tmp = new File(app.getFilesDir(), ARCHIVE_NAME + ".tmp");
            AssetManager am = app.getAssets();
            InputStream in = am.open(ASSET_ARCHIVE);
            OutputStream os = new FileOutputStream(tmp);
            try {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
                os.flush();
            } finally {
                try { in.close(); } catch (Throwable ignored) {}
                try { os.close(); } catch (Throwable ignored) {}
            }
            if (out.exists()) out.delete();
            if (!tmp.renameTo(out)) {
                // rename 失败时退回直接流拷贝
                copyFile(tmp, out);
                tmp.delete();
            }
            sp.edit().putString("archive_ver", ver).apply();
            return out.isFile() && out.length() > 0 ? out : null;
        } catch (Throwable t) {
            Log.w(TAG, "copy archive failed: " + t);
            return null;
        }
    }

    private static void copyFile(File src, File dst) throws Exception {
        InputStream in = new FileInputStream(src);
        OutputStream os = new FileOutputStream(dst);
        try {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
            os.flush();
        } finally {
            try { in.close(); } catch (Throwable ignored) {}
            try { os.close(); } catch (Throwable ignored) {}
        }
    }

    private static String summarize(String s) {
        if (s == null) return "";
        return s.length() > 240 ? s.substring(0, 240) + "..." : s;
    }
}
