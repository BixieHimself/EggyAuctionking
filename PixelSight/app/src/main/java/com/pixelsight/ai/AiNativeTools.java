package com.pixelsight.ai;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.AssetManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 正式版（自包含包）的应用内原生工具执行器：不经过任何本地端口 / 127 桥接。
 * 能力来源：
 *  - 无障碍服务（控件树 dumpNodes、同步手势 performTouchSync、原生截屏 takeScreenshotSync、文本输入 setTextByRef）
 *  - 免费联网搜索（DuckDuckGo HTML 端点，无需任何密钥）
 *  - 包内静态房间真值（assets/rooms/*.json）
 * 纯画面识图类工具（格子矩阵/验宝/情报卡自动读取等）在正式版明确降级报错，由模型用 screenshot + 自身视觉判断。
 */
public final class AiNativeTools {
    private AiNativeTools() {}

    private static final long NODE_TTL_MS = 10_000L;
    private static final Object regLock = new Object();
    private static final Map<Integer, int[]> nodeCenters = new HashMap<>();
    private static long nodeRegTs = 0L;

    private static final Object monLock = new Object();
    private static final Map<String, JSONObject> monitors = new HashMap<>();
    private static int monSeq = 0;

    private static final String[][] ROOM_NAMES = {
            {"1001", "潮玩工坊", "喊价模式，低档"},
            {"1002", "船骨海湾", "喊价模式，中档"},
            {"1003", "占星高塔", "显示价格与排名"},
            {"1004", "时空迷城", "显示价格与排名"},
            {"1005", "奇幻剧场", "显示价格与排名"},
            {"1006", "辉光之庭", "显示价格与排名，最贵档"},
            {"1007", "玫瑰古堡", "仅显示排名"},
            {"1008", "魔法学院", "仅显示排名"},
    };

    /**
     * 语义工具（组件/格子/出价/情报）全部属于内嵌 imagequant 框架，不是无障碍控件树。
     * 游戏是自绘画面，不会向外暴露"格数/第几轮/价值大于"这类控件；这些名字来自
     * Framework.Registry 从标注包加载的语义组件（绿框/蓝框），read() 裁框跑 OCR，
     * click() 取框中心产出动作交给 ActionSink。文件里的无障碍控件树实现不是这些语义
     * 工具的本体，而是框架没起来时的降级兜底：让 AI 在冷启动/权限未给的窗口里仍能
     * 读控件、点按钮、输入文字，结果会明确标注 degraded 与 source=accessibility，
     * 不会被当成画面语义组件事实。
     */
    private static boolean isFrameworkTool(String name) {
        if (name == null) return false;
        switch (name) {
            case "snapshot": case "read": case "click": case "input_text":
            case "bid_price": case "confirm_bid": case "give_up_bid":
            case "info_cards": case "info_decide": case "open_bid_history":
            case "inspect_cell": case "read_grid_count": case "grid_cells":
            case "check_intel_now":
                return true;
            default: return false;
        }
    }

    /**
     * 调内嵌框架并解包 _dispatch_tool 的包装层：{"ok":true,"tool":..,"result":{...}}。
     * 以前直接把包装层丢给 AI：内层 ok=false / error 被外层 ok=true 掩盖，
     * isErrorResult 判成成功、AI 以为读到了内容；模型还得自己拆一层 result。
     * 这里统一返回内层真实结果，并保证根上有 ok 字段。
     */
    private static String frameworkTool(String name, JSONObject args) {
        String py = AiPython.callTool(AiEnv.context(), name, args == null ? "{}" : args.toString());
        if (py == null) return null;
        try {
            JSONObject root = new JSONObject(py);
            if (!root.optBoolean("ok", false)) {
                JSONObject e = new JSONObject();
                e.put("ok", false);
                e.put("error", root.optString("error", "识图框架工具执行失败"));
                return e.toString();
            }
            JSONObject r = root.optJSONObject("result");
            if (r == null) {
                Object v = root.opt("result");
                JSONObject wrap = new JSONObject();
                wrap.put("ok", true);
                wrap.put("result", v == null ? "" : v);
                return wrap.toString();
            }
            if (!r.has("ok")) {
                String innerErr = r.optString("error", "");
                r.put("ok", innerErr.isEmpty());
            }
            return r.toString();
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * 框架未就绪时的降级执行：把已有的无障碍控件树实现接进链路，保住"AI 不全瞎"。
     * 这些实现本来就是为这条降级写的，之前被 isFrameworkTool 首行拦成不可达死代码。
     * 但它们的适用前提是目标界面确实有控件树语义；游戏自绘画面 dump 出来全是空 View，
     * 此时直接换成「screenshot 看图 + touch 坐标」的明确指引，不再喂噪声。
     * 返回 null 表示该语义工具没有对等降级，调用方如实报框架未就绪。
     */
    private static String accessibilityFallback(String name, JSONObject args) throws Exception {
        // 先判适用场景：控件树降级是为系统界面/普通 App 写的，游戏自绘画面全是空 View，
        // 走下去只会返回「未找到组件」。能力保留，但不往没有语义的树上套。
        if (!hierarchyHasSemantics(dump(120))) return noHierarchyResult(name);
        if ("snapshot".equals(name)) return snapshot();
        if ("read".equals(name)) return read(args);
        if ("click".equals(name)) return clickByName(args);
        if ("input_text".equals(name)) return inputText(args);
        if ("confirm_bid".equals(name)) return clickFirst(new String[]{"确认出价", "确认", "确定"}, "确认出价");
        if ("give_up_bid".equals(name)) return clickFirst(new String[]{"本轮弃权", "弃权"}, "本轮弃权");
        if ("open_bid_history".equals(name)) return openBidHistory();
        if ("info_decide".equals(name)) return infoDecide(args);
        if ("bid_price".equals(name)) return bidPrice(args);
        return null;
    }

    /** 给降级结果打标：AI 必须能一眼看出这不是内嵌框架的画面语义结果。 */
    private static String markDegraded(String raw, String name) {
        try {
            JSONObject o = new JSONObject(raw);
            o.put("degraded", true);
            o.put("source", "accessibility");
            o.put("note", "内嵌识图框架未就绪，" + name
                    + " 本次走系统无障碍控件树降级（该界面确实有文字/可点控件）；"
                    + "这不是画面标注包的语义组件，请结合 screenshot 看图自行判断");
            return o.toString();
        } catch (Throwable ignored) {
            return raw;
        }
    }

    public static String execute(String name, JSONObject args, AiTools.Callbacks cb) {
        JSONObject out = new JSONObject();
        try {
            if (args == null) args = new JSONObject();
            if (isFrameworkTool(name)) {
                // 正式包正解：进程内调 tools_server._dispatch_tool -> Framework。
                String py = frameworkTool(name, args);
                if (py != null) return py;   // 框架内层真实结果或失败，原样交给 AI
                // 框架没起来：走无障碍控件树降级，保住冷启动/权限未给时的基本能力。
                // 结果打 degraded 标记，AI 知道这是系统控件树而非画面语义组件。
                String fb = accessibilityFallback(name, args);
                if (fb != null) {
                    try {
                        JSONObject chk = new JSONObject(fb);
                        if ("no_accessibility_semantics".equals(chk.optString("reason"))) return fb;
                    } catch (Throwable ignored) {}
                    return markDegraded(fb, name);
                }
                out.put("ok", false);
                out.put("error", "识图框架未就绪（" + AiPython.lastError()
                        + "）；" + name + " 暂无对等降级能力，请确认映射采集在跑、框架已启动，"
                        + "或改用 screenshot 看图自行判断");
                return out.toString();
            }
            if ("screen_nodes".equals(name)) return screenNodes(args);
            if ("touch".equals(name)) return touch(args);
            if ("screenshot".equals(name)) return screenshot();
            if ("view_intel_history".equals(name)) {
                String py = frameworkTool(name, args);
                if (py != null) return py;
                return viewIntelHistory();   // 引擎没就绪时读真实本地累积记录，不让 AI 卡在重试
            }
            if ("read_map".equals(name)) return readMap(args);
            if ("start_monitor".equals(name)) return startMonitor(args);
            if ("check_monitor".equals(name)) return checkMonitor(args);
            if ("web_search".equals(name)) return webSearch(args);
            out.put("ok", false);
            out.put("error", "未知工具：" + name);
        } catch (Throwable e) {
            try {
                out = new JSONObject();
                out.put("ok", false);
                out.put("error", e.getClass().getSimpleName() + ": " + String.valueOf(e.getMessage()));
            } catch (Throwable ignored) {}
        }
        return out.toString();
    }

    /** 内嵌 Python 工具结果是否真的成功；失败结果一律视为"引擎未就绪"走降级。 */
    private static boolean pyOk(String py) {
        try { return new JSONObject(py).optBoolean("ok", false); }
        catch (Throwable ignored) { return false; }
    }

    // ---------- 基础：无障碍服务 / 控件树注册表 ----------

    private static AiAccessibilityService svc() {
        return AiAccessibilityService.instance;
    }

    /**
     * 控件树读取带重试（Operit getUIHierarchyWithRetry 口径）：无障碍服务刚连上、
     * 窗口切换、服务短暂不可用时，一次性 dump 常返回空树；以前直接把 0 节点当
     * "界面为空"发给 AI，导致看控件/点控件全部落空。
     */
    private static JSONArray dump(int max) {
        for (int attempt = 0; attempt < 3; attempt++) {
            AiAccessibilityService s = svc();
            if (s == null) {
                if (attempt == 2) return null;
            } else {
                JSONArray arr = s.dumpNodes(max);
                if (arr != null && arr.length() > 0) {
                    refreshRegistry(arr);
                    return arr;
                }
            }
            if (attempt < 2) {
                try { Thread.sleep(250L); } catch (InterruptedException e) { break; }
            }
        }
        return null;
    }

    private static void refreshRegistry(JSONArray nodes) {
        if (nodes == null) return;
        synchronized (regLock) {
            nodeCenters.clear();
            for (int i = 0; i < nodes.length(); i++) {
                JSONObject n = nodes.optJSONObject(i);
                if (n == null) continue;
                JSONArray c = n.optJSONArray("center");
                if (c == null || c.length() < 2) continue;
                nodeCenters.put(n.optInt("ref", -1), new int[]{c.optInt(0), c.optInt(1)});
            }
            nodeRegTs = System.currentTimeMillis();
        }
    }

    private static int[] refCenter(int ref) {
        synchronized (regLock) {
            if (System.currentTimeMillis() - nodeRegTs > NODE_TTL_MS) return null;
            int[] c = nodeCenters.get(ref);
            return c == null ? null : new int[]{c[0], c[1]};
        }
    }

    private static int parseIntSafe(Object o, int def) {
        try {
            if (o == null) return def;
            if (o instanceof Number) return ((Number) o).intValue();
            return Integer.parseInt(String.valueOf(o).trim());
        } catch (Throwable t) {
            return def;
        }
    }

    private static int[] centerOf(JSONObject node) {
        if (node == null) return null;
        JSONArray c = node.optJSONArray("center");
        if (c == null || c.length() < 2) return null;
        return new int[]{c.optInt(0), c.optInt(1)};
    }

    private static int[] boundsOf(JSONObject node) {
        if (node == null) return null;
        JSONArray c = node.optJSONArray("bounds");
        if (c == null || c.length() < 4) return null;
        return new int[]{c.optInt(0), c.optInt(1), c.optInt(2), c.optInt(3)};
    }

    private static boolean isEmptyText(String s) {
        return s == null || s.trim().isEmpty();
    }

    /**
     * 无障碍控件树是否真的带语义。游戏是自绘画面（SurfaceView/Unity 之类），
     * dump 出来只会是一层套一层的空 View：没有 text、没有 view_id、没有 content_desc，
     * clickable 也基本为假。这种树不能拿来找「格数/确认出价/数字键盘」——
     * 找必然是「未找到组件」，还会让 AI 反复撞同一面墙。
     * 只有系统界面/普通 App/设置页这类真控件树才值得走控件树降级。
     */
    private static boolean hierarchyHasSemantics(JSONArray nodes) {
        if (nodes == null || nodes.length() == 0) return false;
        for (int i = 0; i < nodes.length(); i++) {
            JSONObject n = nodes.optJSONObject(i);
            if (n == null) continue;
            if (!nodeText(n).isEmpty()) return true;
            if (!isEmptyText(n.optString("view_id", ""))) return true;
            if (!isEmptyText(n.optString("content_desc", ""))) return true;
            if (n.optBoolean("clickable", false) || n.optBoolean("editable", false)) return true;
        }
        return false;
    }

    /** 自绘画面无控件树语义时的统一提示：一次说清换哪条路，不让 AI 反复撞控件树。 */
    private static String noHierarchyResult(String name) {
        try {
            JSONObject o = new JSONObject();
            o.put("ok", false);
            o.put("degraded", true);
            o.put("source", "surface_view");
            o.put("reason", "no_accessibility_semantics");
            o.put("error", "当前是自绘游戏画面，无障碍控件树只有一层层空 View（无文字/资源 id/可点语义），"
                    + name + " 的控件树降级不适用。先用 screenshot 看图判断坐标，再用 touch 按像素点击；"
                    + "或等内嵌识图框架启动后用框架语义工具。不要反复调用控件树类工具");
            return o.toString();
        } catch (Throwable ignored) {
            return "{\"ok\":false,\"error\":\"自绘画面无控件树，请用 screenshot 看图 + touch 点击\"}";
        }
    }

    private static String nodeText(JSONObject n) {
        if (n == null) return "";
        String t = n.optString("text", "");
        return t == null ? "" : t.trim();
    }

    /** 按名称找节点：先精确、再包含；可点击优先、文字节点优先。 */
    private static JSONObject findByName(JSONArray nodes, String name) {
        return findByName(nodes, name, 0);
    }

    /** 同名节点可按 index 选第 N 个（Operit clickElement 的 index 口径）。 */
    private static JSONObject findByName(JSONArray nodes, String name, int index) {
        if (nodes == null || isEmptyText(name)) return null;
        String q = name.trim().toLowerCase();
        JSONObject contains = null;
        JSONObject containsClickable = null;
        int exactSeen = 0, containSeen = 0;
        for (int i = 0; i < nodes.length(); i++) {
            JSONObject n = nodes.optJSONObject(i);
            if (n == null) continue;
            String t = nodeText(n).toLowerCase();
            if (t.isEmpty()) continue;
            if (t.equals(q)) { if (exactSeen++ >= index) return n; continue; }
            if (t.contains(q)) {
                if (containSeen++ < index) continue;
                if (contains == null) contains = n;
                if (n.optBoolean("clickable", false)) containsClickable = n;
            }
        }
        return containsClickable != null ? containsClickable : contains;
    }

    private static JSONObject findClickableByKeywords(JSONArray nodes, String[] keywords) {
        if (nodes == null || keywords == null) return null;
        for (String kw : keywords) {
            String k = kw.toLowerCase();
            for (int pass = 0; pass < 2; pass++) {
                for (int i = 0; i < nodes.length(); i++) {
                    JSONObject n = nodes.optJSONObject(i);
                    if (n == null) continue;
                    if (pass == 0 && !n.optBoolean("clickable", false)) continue;
                    String t = nodeText(n).toLowerCase();
                    if (t.isEmpty()) continue;
                    if (t.contains(k)) return n;
                }
            }
        }
        return null;
    }

    private static boolean tapCenter(JSONObject node) {
        int[] c = centerOf(node);
        return c != null && tapPoint(c[0], c[1]);
    }

    /** 所有点击最终统一到一条手势路径（Operit clickElement / tap 都走 performClick(x,y)）。 */
    private static boolean tapPoint(int x, int y) {
        AiAccessibilityService s = svc();
        if (s == null) return false;
        try {
            JSONObject spec = new JSONObject();
            spec.put("action", "tap");
            spec.put("x1", x);
            spec.put("y1", y);
            spec.put("duration_ms", 16L);
            return s.performTouchSync(spec);
        } catch (Throwable t) {
            return false;
        }
    }

    private static String err(String msg) {
        try {
            JSONObject o = new JSONObject();
            o.put("ok", false);
            o.put("error", msg);
            return o.toString();
        } catch (Throwable t) {
            return "{\"ok\":false,\"error\":\"unknown\"}";
        }
    }

    // ---------- 工具实现 ----------

    private static String screenNodes(JSONObject args) throws Exception {
        int max = Math.max(1, Math.min(120, args.optInt("max_nodes", 60)));
        JSONArray nodes = dump(max);
        if (nodes == null || nodes.length() == 0) {
            return err("控件树读取失败或为空：请确认已在 AI 权限页开启无障碍服务，"
                    + "且目标应用未开启防截屏/隐私遮挡；可稍后重试或改用 screenshot 看图");
        }
        boolean semantic = hierarchyHasSemantics(nodes);
        JSONObject out = new JSONObject();
        out.put("ok", true);
        out.put("node_count", nodes.length());
        out.put("nodes", nodes);
        out.put("semantic", semantic);
        if (!semantic) {
            out.put("view_shell", true);
            out.put("note", "当前是自绘游戏画面，控件树只有一层层空 View，没有文字/资源 id/可点语义；"
                    + "别把它们当按钮或组件。nodes 的 ref/center 仍可用于 touch 的 ref1/ref2 定位区域，"
                    + "画面语义用框架 read/snapshot，看图用 screenshot，点击用 touch 像素坐标");
        }
        return out.toString();
    }

    private static String touch(JSONObject args) throws Exception {
        AiAccessibilityService s = svc();
        if (s == null) return err("无障碍服务未连接：请先在 AI 权限页开启无障碍");
        String action = args.optString("action", "").trim();
        if (!"tap".equals(action) && !"swipe".equals(action) && !"long_press".equals(action)) {
            return err("action 必须是 tap|swipe|long_press");
        }
        double x1, y1, x2 = 0, y2 = 0;
        Object r1 = args.opt("ref1");
        if (r1 != null && !"null".equals(String.valueOf(r1)) && !String.valueOf(r1).trim().isEmpty()) {
            int[] pt = refCenter(parseIntSafe(r1, -1));
            if (pt == null) return err("ref1/ref2 对应控件不存在或已过期，请重新 screen_nodes");
            x1 = pt[0];
            y1 = pt[1];
        } else {
            if (args.opt("x1") == null || args.opt("y1") == null) return err("x1/y1 必须为数值");
            x1 = args.optDouble("x1", Double.NaN);
            y1 = args.optDouble("y1", Double.NaN);
            if (Double.isNaN(x1) || Double.isNaN(y1)) return err("x1/y1 必须为数值");
        }
        if ("swipe".equals(action)) {
            Object r2 = args.opt("ref2");
            if (r2 != null && !"null".equals(String.valueOf(r2)) && !String.valueOf(r2).trim().isEmpty()) {
                int[] pt = refCenter(parseIntSafe(r2, -1));
                if (pt == null) return err("ref1/ref2 对应控件不存在或已过期，请重新 screen_nodes");
                x2 = pt[0];
                y2 = pt[1];
            } else {
                x2 = args.optDouble("x2", Double.NaN);
                y2 = args.optDouble("y2", Double.NaN);
                if (Double.isNaN(x2) || Double.isNaN(y2)) return err("swipe 需提供数值 x2/y2");
            }
        }
        long durationMs;
        Object dm = args.opt("duration_ms");
        if (dm != null && !"null".equals(String.valueOf(dm)) && !String.valueOf(dm).trim().isEmpty()) {
            durationMs = args.optLong("duration_ms", 0);
            if (durationMs <= 0) return err("duration_ms 必须为整数");
        } else {
            String speed = args.optString("speed", "");
            if ("swipe".equals(action) && "fast".equals(speed)) durationMs = 150;
            else if ("swipe".equals(action) && "slow".equals(speed)) durationMs = 600;
            else if ("swipe".equals(action)) durationMs = 300;
            else if ("long_press".equals(action)) durationMs = 600;
            else durationMs = 16;
        }
        JSONObject spec = new JSONObject();
        spec.put("action", action);
        spec.put("x1", x1);
        spec.put("y1", y1);
        if ("swipe".equals(action)) {
            spec.put("x2", x2);
            spec.put("y2", y2);
        }
        spec.put("duration_ms", durationMs);
        boolean ok = s.performTouchSync(spec);
        JSONObject out = new JSONObject();
        out.put("ok", ok);
        if (!ok) {
            out.put("error", "手势未完成（被系统取消或无障碍服务未连接）");
        } else {
            out.put("action", action);
            out.put("x1", x1);
            out.put("y1", y1);
            if ("swipe".equals(action)) {
                out.put("x2", x2);
                out.put("y2", y2);
            }
            out.put("duration_ms", durationMs);
        }
        return out.toString();
    }

    private static String screenshot() throws Exception {
        AiAccessibilityService s = svc();
        if (s == null) return err("无障碍服务未连接：请先在 AI 权限页开启无障碍服务并确认开关已打开");
        // 自家面板/HUD 是 TYPE_APPLICATION_OVERLAY，无障碍整屏截屏与 MediaProjection 镜像
        // 都会把它一起合成进画面；开着面板截图时模型拿到的就是一整张近黑的自家面板。
        // 取帧期间把自家窗口临时透明，取完恢复，不摘窗口、不动坐标系。
        com.pixelsight.overlay.OverlayWindow.beginCapture();
        try {
            return screenshotInternal(s);
        } finally {
            com.pixelsight.overlay.OverlayWindow.endCapture();
        }
    }

    private static String screenshotInternal(AiAccessibilityService s) throws Exception {
        // 优先走映射采集帧（AiCaptureService 的 MediaProjection，与用户录屏/直播同源）：
        // 部分机型无障碍整屏截屏会得到大面积黑色画面，映射帧不受影响。
        // 旧壳没有该口子（NoSuchMethodError）或采集未开启时静默回退到无障碍截屏。
        try {
            if (com.pixelsight.shell.AiCaptureService.isActive()) {
                byte[] rgba = com.pixelsight.shell.AiCaptureService.takeAiFrame(400L);
                if (rgba != null) {
                    JSONObject m = captureFrameToJpeg(rgba,
                            com.pixelsight.shell.AiCaptureService.aiWidth(),
                            com.pixelsight.shell.AiCaptureService.aiHeight(), s);
                    if (m != null) return m.toString();
                }
            }
        } catch (Throwable ignored) {}
        // 安卓 14+：窗口级截图不含悬浮窗，面板/小窗开着也能截到真实游戏画面。
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            JSONObject w = s.takeScreenshotOfWindowSync();
            if (w.optBoolean("ok", false)) {
                w.put("note", "当前屏快照（窗口级，不含悬浮窗）");
                return w.toString();
            }
            // 窗口级失败：原因透传给 AI，不再静默吞掉。若因防截屏（错误码 6）被拒，
            // 整屏回退同样是黑的（系统合成时涂黑该窗口），在 note 里直接说明并让 AI 改走控件树；
            // 其余情况回退整屏并裁剪到目标窗口区域，避免整屏里自家暗色背景被当成画面主体。
            String winErr = w.optString("error", "");
            boolean secure = w.optBoolean("secure", false);
            JSONObject r = s.takeScreenshotSync(true);
            if (r.optBoolean("ok", false)) {
                if (secure) {
                    r.put("note", "注意：这张图大概率大部分是黑色——目标应用开启了防截屏（FLAG_SECURE），"
                            + "系统在合成截屏时会把该窗口涂黑，肉眼可见但截屏截不到。"
                            + "请改用 screen_nodes 读取界面控件树了解画面，不要依赖此图。");
                } else {
                    r.put("note", "整屏快照（窗口级截图失败：" + winErr + "）；已裁剪到目标应用窗口区域。");
                }
            }
            return r.toString();
        }
        JSONObject r = s.takeScreenshotSync(true);
        if (r.optBoolean("ok", false)) {
            r.put("note", "当前屏快照（已裁剪到目标应用窗口区域，未找到目标窗口时为整屏）");
        }
        return r.toString();
    }

    /** 映射采集帧（RGBA）→ JPEG base64 JSON。整屏帧裁剪到目标应用窗口区域，
     *  避免自家暗色背景/灵动岛被 AI 当成画面主体；转换或裁剪失败返回 null（调用方回退）。 */
    private static JSONObject captureFrameToJpeg(byte[] rgba, int w, int h, AiAccessibilityService s) {
        try {
            if (w <= 0 || h <= 0 || rgba == null || rgba.length < w * h * 4) return null;
            android.graphics.Bitmap bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888);
            bmp.copyPixelsFromBuffer(java.nio.ByteBuffer.wrap(rgba));
            boolean cropped = false;
            try {
                android.graphics.Rect gb = s.gameWindowBounds();
                if (gb != null) {
                    android.graphics.Rect clip = new android.graphics.Rect(gb);
                    if (clip.intersect(0, 0, w, h) && clip.width() > 8 && clip.height() > 8) {
                        android.graphics.Bitmap part = android.graphics.Bitmap.createBitmap(
                                bmp, clip.left, clip.top, clip.width(), clip.height());
                        bmp.recycle();
                        bmp = part;
                        cropped = true;
                    }
                }
            } catch (Throwable ignored) {}
            int bw = bmp.getWidth(), bh = bmp.getHeight();
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, bos);
            bmp.recycle();
            JSONObject out = new JSONObject();
            out.put("ok", true);
            out.put("image_base64", android.util.Base64.encodeToString(bos.toByteArray(), android.util.Base64.NO_WRAP));
            out.put("mime", "image/jpeg");
            out.put("width", bw);
            out.put("height", bh);
            if (cropped) out.put("cropped_to_window", true);
            out.put("note", "当前屏快照（映射采集帧，与录屏同源；已裁剪到目标应用窗口区域"
                    + (cropped ? "" : "，未找到目标窗口，为整屏") + "）");
            return out;
        } catch (Throwable t) {
            return null;
        }
    }

    private static String snapshot() throws Exception {
        JSONArray nodes = dump(120);
        if (nodes == null) return err("无障碍服务未连接：请先在 AI 权限页开启无障碍");
        Context ctx = AiEnv.context();
        int w = 0, h = 0;
        if (ctx != null) {
            try {
                android.util.DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
                w = dm.widthPixels;
                h = dm.heightPixels;
            } catch (Throwable ignored) {}
        }
        JSONArray obs = new JSONArray();
        for (int i = 0; i < nodes.length(); i++) {
            JSONObject n = nodes.optJSONObject(i);
            if (n == null) continue;
            String text = nodeText(n);
            if (text.isEmpty() && !n.optBoolean("clickable", false)) continue;
            JSONObject o = new JSONObject();
            o.put("name", text);
            o.put("text", text);
            o.put("type", n.optString("type", ""));
            o.put("center", n.optJSONArray("center"));
            o.put("bounds", n.optJSONArray("bounds"));
            o.put("clickable", n.optBoolean("clickable", false));
            o.put("ref", n.optInt("ref", -1));
            obs.put(o);
        }
        JSONObject out = new JSONObject();
        out.put("ok", true);
        out.put("page_guess", "unknown");
        List<Integer> canvas = new ArrayList<>();
        canvas.add(w);
        canvas.add(h);
        out.put("canvas", new JSONArray(canvas));
        out.put("observations", obs);
        out.put("source", "accessibility");
        out.put("semantic", hierarchyHasSemantics(nodes));
        out.put("note", "内嵌识图框架未就绪，本次为系统控件树降级结果；若 semantic=false 说明是自绘画面的空 View 层，"
                + "observations 不含画面语义，请用 screenshot 看图或等待框架启动");
        return out.toString();
    }

    private static String read(JSONObject args) throws Exception {
        String name = args.optString("name", "").trim();
        JSONArray nodes = dump(120);
        if (nodes == null) return err("无障碍服务未连接：请先在 AI 权限页开启无障碍");
        JSONObject hit = findByName(nodes, name);
        if (hit == null) return err("未找到组件：" + name + "（可先 screen_nodes 查看当前界面）");
        StringBuilder sb = new StringBuilder(nodeText(hit));
        int[] b = boundsOf(hit);
        for (int i = 0; i < nodes.length(); i++) {
            JSONObject n = nodes.optJSONObject(i);
            if (n == null || n == hit) continue;
            int[] nb = boundsOf(n);
            if (b != null && nb != null && nb[0] >= b[0] && nb[1] >= b[1] && nb[2] <= b[2] && nb[3] <= b[3]) {
                String t = nodeText(n);
                if (!t.isEmpty() && sb.indexOf(t) < 0) sb.append(' ').append(t);
            }
        }
        JSONObject out = new JSONObject();
        out.put("ok", true);
        out.put("name", name);
        out.put("text", sb.toString().trim());
        out.put("center", hit.optJSONArray("center"));
        out.put("bounds", hit.optJSONArray("bounds"));
        out.put("ref", hit.optInt("ref", -1));
        return out.toString();
    }

    private static String clickByName(JSONObject args) throws Exception {
        String name = args.optString("name", "").trim();
        String viewId = args.optString("view_id", "").trim();
        String desc = args.optString("content_desc", "").trim();
        int index = Math.max(0, args.optInt("index", 0));
        int ref = args.optInt("ref", -1);
        JSONArray nodes = dump(120);
        if (nodes == null) return err("无障碍服务未连接或控件树为空：请先开启无障碍服务再 screen_nodes");
        JSONObject hit = null;
        if (ref > 0) {
            // 与 touch 的 ref 口径一致：先按 ref 找节点中心，走同一条手势路径
            int[] c = refCenter(ref);
            if (c == null) return err("ref 已过期，请重新 screen_nodes");
            if (!tapPoint(c[0], c[1])) return err("点击手势未完成：ref=" + ref);
            JSONObject out = new JSONObject();
            out.put("ok", true); out.put("action", "click"); out.put("ref", ref);
            out.put("center", new JSONArray(java.util.Arrays.asList(c[0], c[1])));
            return out.toString();
        }
        if (!viewId.isEmpty() || !desc.isEmpty()) {
            // 照 Operit clickElement 的 resourceId / contentDesc + index 选择器
            int seen = 0;
            for (int i = 0; i < nodes.length(); i++) {
                JSONObject n = nodes.optJSONObject(i);
                if (n == null) continue;
                String id = n.optString("view_id", "");
                String cd = n.optString("content_desc", "");
                boolean ok = true;
                if (!viewId.isEmpty()) ok &= id.endsWith(viewId);
                if (!desc.isEmpty()) ok &= desc.equalsIgnoreCase(cd);
                if (!ok) continue;
                if (seen++ < index) continue;
                hit = n; break;
            }
        } else {
            hit = findByName(nodes, name, index);
        }
        if (hit == null) return err("未找到组件：" + name + "（可先 screen_nodes 查看当前界面）");
        int[] c = centerOf(hit);
        if (c == null) return err("组件缺少坐标：" + name);
        if (!tapCenter(hit)) return err("点击手势未完成：" + name);
        JSONObject out = new JSONObject();
        out.put("ok", true);
        out.put("action", "click");
        out.put("name", name);
        out.put("clicked", nodeText(hit));
        List<Integer> pt = new ArrayList<>();
        pt.add(c[0]);
        pt.add(c[1]);
        out.put("center", new JSONArray(pt));
        return out.toString();
    }

    private static String inputText(JSONObject args) throws Exception {
        String name = args.optString("name", "").trim();
        String text = args.optString("text", "");
        JSONArray nodes = dump(120);
        if (nodes == null) return err("无障碍服务未连接：请先在 AI 权限页开启无障碍");
        JSONObject hit = null;
        JSONObject editable = null;
        String q = name.toLowerCase();
        for (int i = 0; i < nodes.length(); i++) {
            JSONObject n = nodes.optJSONObject(i);
            if (n == null || !n.optBoolean("editable", false)) continue;
            if (editable == null) editable = n;
            String t = nodeText(n).toLowerCase();
            if (!q.isEmpty() && (t.equals(q) || t.contains(q))) {
                hit = n;
                break;
            }
        }
        if (hit == null && q.isEmpty()) hit = editable;
        if (hit == null) return err("未找到可输入组件：" + name + "（可先 screen_nodes 确认可输入控件）");
        AiAccessibilityService s = svc();
        if (s == null) return err("无障碍服务未连接：请先在 AI 权限页开启无障碍");
        tapCenter(hit);
        try { Thread.sleep(200L); } catch (InterruptedException ignored) {}
        boolean ok = s.setTextByRef(hit.optInt("ref", -1), text);
        JSONObject out = new JSONObject();
        out.put("ok", ok);
        if (!ok) out.put("error", "输入失败：系统拒绝向该控件设置文本");
        else {
            out.put("name", name);
            out.put("text", text);
        }
        return out.toString();
    }

    private static String clickFirst(String[] keywords, String label) throws Exception {
        JSONArray nodes = dump(120);
        if (nodes == null) return err("无障碍服务未连接：请先在 AI 权限页开启无障碍");
        JSONObject hit = findClickableByKeywords(nodes, keywords);
        if (hit == null) return err("未找到按钮：" + label + "（可先 screen_nodes 查看当前界面后用 touch）");
        if (!tapCenter(hit)) return err("点击手势未完成：" + label);
        JSONObject out = new JSONObject();
        out.put("ok", true);
        out.put("clicked", nodeText(hit));
        out.put("center", hit.optJSONArray("center"));
        return out.toString();
    }

    private static String openBidHistory() throws Exception {
        JSONArray nodes = dump(120);
        if (nodes == null) return err("无障碍服务未连接：请先在 AI 权限页开启无障碍");
        JSONObject hit = findClickableByKeywords(nodes, new String[]{"历史出价"});
        if (hit == null) return err("未找到按钮：历史出价（可先 screen_nodes 查看当前界面后用 touch）");
        if (!tapCenter(hit)) return err("点击手势未完成：历史出价");
        try { Thread.sleep(900L); } catch (InterruptedException ignored) {}
        JSONArray after = dump(120);
        StringBuilder sb = new StringBuilder();
        JSONArray lines = new JSONArray();
        if (after != null) {
            for (int i = 0; i < after.length(); i++) {
                JSONObject n = after.optJSONObject(i);
                if (n == null) continue;
                String t = nodeText(n);
                if (t.isEmpty()) continue;
                if (sb.indexOf(t) < 0) {
                    sb.append(t).append('\n');
                    lines.put(t);
                }
            }
        }
        AiAccessibilityService s = svc();
        if (s != null) {
            try { s.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK); } catch (Throwable ignored) {}
        }
        JSONObject out = new JSONObject();
        out.put("ok", true);
        out.put("table_text", sb.toString().trim());
        out.put("lines", lines);
        out.put("note", "已返回上一页");
        return out.toString();
    }

    private static String infoDecide(JSONObject args) throws Exception {
        int card = Math.max(1, Math.min(3, args.optInt("card", 1)));
        String decision = args.optString("decision", "confirm");
        boolean refresh = "refresh".equals(decision);
        String[] kw = refresh ? new String[]{"刷新", "换一张", "换"} : new String[]{"确定", "确认", "选择"};
        JSONArray nodes = dump(120);
        if (nodes == null) return err("无障碍服务未连接：请先在 AI 权限页开启无障碍");
        List<JSONObject> hits = new ArrayList<>();
        for (int i = 0; i < nodes.length(); i++) {
            JSONObject n = nodes.optJSONObject(i);
            if (n == null || !n.optBoolean("clickable", false)) continue;
            String t = nodeText(n);
            if (t.isEmpty()) continue;
            for (String k : kw) {
                if (t.contains(k)) {
                    hits.add(n);
                    break;
                }
            }
        }
        if (hits.isEmpty()) return err("未找到情报卡操作按钮（刷新/确定）；请先 screen_nodes 查看当前界面后用 touch");
        Collections.sort(hits, new Comparator<JSONObject>() {
            @Override public int compare(JSONObject a, JSONObject b) {
                int[] ca = centerOf(a);
                int[] cb = centerOf(b);
                if (ca == null || cb == null) return 0;
                if (ca[1] != cb[1]) return ca[1] - cb[1];
                return ca[0] - cb[0];
            }
        });
        JSONObject target = hits.get(Math.min(hits.size() - 1, card - 1));
        if (!tapCenter(target)) return err("点击手势未完成：情报卡操作");
        try { Thread.sleep(600L); } catch (InterruptedException ignored) {}
        JSONArray after = dump(120);
        JSONArray texts = new JSONArray();
        StringBuilder sb = new StringBuilder();
        if (after != null) {
            for (int i = 0; i < after.length(); i++) {
                JSONObject n = after.optJSONObject(i);
                if (n == null) continue;
                String t = nodeText(n);
                if (t.isEmpty() || sb.indexOf(t) >= 0) continue;
                sb.append(t).append('\n');
                texts.put(t);
            }
        }
        JSONObject out = new JSONObject();
        out.put("ok", true);
        out.put("card", card);
        out.put("decision", decision);
        out.put("clicked", nodeText(target));
        out.put("texts", texts);
        out.put("note", "已执行并刷新界面文字；请据 texts 判断");
        return out.toString();
    }

    private static String bidPrice(JSONObject args) throws Exception {
        int price = args.optInt("price", 0);
        boolean reset = args.optBoolean("reset", false);
        if (price <= 0) return err("price 必须为正整数最终价");
        AiAccessibilityService s = svc();
        if (s == null) return err("无障碍服务未连接：请先在 AI 权限页开启无障碍");
        JSONArray nodes = dump(120);
        if (nodes == null) return err("无障碍服务未连接：请先在 AI 权限页开启无障碍");
        Map<String, JSONObject> keys = collectDigitKeys(nodes);
        if (keys.size() < 10) {
            // 尝试打开输入界面：点含「出价」的可点击节点
            JSONObject opener = findClickableByKeywords(nodes, new String[]{"出价", "输入"});
            if (opener != null) {
                tapCenter(opener);
                try { Thread.sleep(500L); } catch (InterruptedException ignored) {}
                nodes = dump(120);
                if (nodes != null) keys = collectDigitKeys(nodes);
            }
        }
        if (keys.size() < 10) {
            return err("未找到数字键盘控件（需要 0-9 数字按钮）；请先 screen_nodes 确认出价输入界面已打开，再用 touch 逐键点击");
        }
        if (reset) {
            JSONObject clear = findClickableByKeywords(nodes, new String[]{"清空", "清除", "C"});
            if (clear != null) {
                tapCenter(clear);
                try { Thread.sleep(150L); } catch (InterruptedException ignored) {}
            }
        }
        String digits = String.valueOf(price);
        for (int i = 0; i < digits.length(); i++) {
            JSONObject k = keys.get(String.valueOf(digits.charAt(i)));
            if (k == null) return err("数字键盘缺少按键：" + digits.charAt(i));
            if (!tapCenter(k)) return err("按键手势未完成：" + digits.charAt(i));
            try { Thread.sleep(140L); } catch (InterruptedException ignored) {}
        }
        JSONArray after = dump(120);
        if (after != null) {
            JSONObject done = findClickableByKeywords(after, new String[]{"确定", "完成", "回车", "收起", "OK"});
            if (done != null) {
                tapCenter(done);
                try { Thread.sleep(150L); } catch (InterruptedException ignored) {}
            }
        }
        JSONObject out = new JSONObject();
        out.put("ok", true);
        out.put("price", price);
        out.put("reset", reset);
        out.put("note", "已按数字键盘输入最终价并尝试收起键盘；不会自动点确认出价，请核对后再调 confirm_bid");
        return out.toString();
    }

    private static Map<String, JSONObject> collectDigitKeys(JSONArray nodes) {
        Map<String, JSONObject> keys = new HashMap<>();
        for (int i = 0; i < nodes.length(); i++) {
            JSONObject n = nodes.optJSONObject(i);
            if (n == null || !n.optBoolean("clickable", false)) continue;
            String t = nodeText(n);
            if (t.length() == 1 && t.charAt(0) >= '0' && t.charAt(0) <= '9' && !keys.containsKey(t)) {
                keys.put(t, n);
            }
        }
        return keys;
    }

    /**
     * 框架未就绪时的真实本地情报累积：从会话历史里捞被动事件（monitor）与
     * 情报类工具的历史结果。以前这里恒返回 ok:true + 空 records，是"正式版无自动
     * 情报记录"的假空壳，AI 查历史永远查不到东西还以为查过了。
     */
    private static String viewIntelHistory() throws Exception {
        JSONArray records = new JSONArray();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (AIChatStore.Session s : AIChatStore.sessions) {
            if (s == null || s.messages == null) continue;
            for (AIChatStore.Msg m : s.messages) {
                if (m == null) continue;
                String body = null;
                long at = s.updatedAt;
                if ("monitor".equals(m.role) && m.content != null && !m.content.trim().isEmpty()) {
                    body = m.content.trim();
                    at = m.toolUpdatedAt > 0L ? m.toolUpdatedAt : at;
                } else if (m.isTool() && m.toolResult != null && !m.toolResult.trim().isEmpty()
                        && ("check_intel_now".equals(m.toolName) || "info_cards".equals(m.toolName)
                            || "view_intel_history".equals(m.toolName) || "open_bid_history".equals(m.toolName))) {
                    body = m.toolResult.trim();
                    at = m.toolUpdatedAt > 0L ? m.toolUpdatedAt : at;
                }
                if (body == null || !seen.add(body)) continue;
                JSONObject r = new JSONObject();
                r.put("text", body.length() > 4000 ? body.substring(0, 4000) : body);
                r.put("at", at);
                records.put(r);
            }
        }
        JSONObject out = new JSONObject();
        out.put("ok", true);
        out.put("records", records);
        out.put("total", records.length());
        out.put("source", "local_chat_history");
        out.put("note", "内嵌框架未就绪，以下为本地会话累积的被动情报/历史结果；不是框架内的完整记录");
        return out.toString();
    }

    // ---------- read_map：先识「地图名」再查房间真值表（不要求 AI 先给房间号） ----------

    private static String readMap(JSONObject args) throws Exception {
        // ① 内嵌识图引擎可用（gradle 完整打包 Chaquopy）时走引擎：OCR 左上绿框「地图名」→ 查表 → 写缓存
        Context ctx = AiEnv.context();
        if (ctx != null) {
            try {
                String py = frameworkTool("read_map", args);
                // 引擎"启动了但工具失败"时不能把 ok=false 直接丢给 AI，否则会一直重试；
                // 继续走下面的 Java 侧降级（name / room_id 查静态真值表）。
                if (py != null && pyOk(py)) return py;
            } catch (Throwable ignored) {}
        }
        // ② 引擎不可用：AI 原生识图回填——先 screenshot 看左上绿框「地图名」，把文字作为 name 传入
        String name = args.optString("name", "").trim();
        if (name.isEmpty()) name = args.optString("ocr_text", "").trim();
        if (!name.isEmpty()) return readMapByName(name);
        // ③ 已知房间号时仍可直查
        int rid = args.optInt("room_id", 0);
        if (rid > 0) return readMapBrief(rid, "tool", null);
        return err("缺地图信息：请先调 screenshot 查看本局画面左上角绿框「地图名」，把看到的文字作为 name 传入（无需房间号）；或已确认房间号时传 room_id。");
    }

    /** OCR 文本归一化：去空白与常见中英文标点，保留中文名主体（对齐 room_map._norm_ocr）。 */
    private static String normOcr(String text) {
        if (text == null) return "";
        StringBuilder sb = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isWhitespace(c) || c == '\u3000') continue;
            if (":：,，.。、;；!！?？\"'「」『』（）()[]【】-—_/\\|".indexOf(c) >= 0) continue;
            sb.append(c);
        }
        return sb.toString();
    }

    /** 地图名文字 → 房间真值：对 1001-1008 中文名做包含匹配，唯一命中才返回，绝不猜房间号。 */
    private static String readMapByName(String ocrText) throws Exception {
        String norm = normOcr(ocrText);
        if (norm.isEmpty()) return err("地图名文字为空");
        ArrayList<String[]> hits = new ArrayList<>();
        for (String[] row : ROOM_NAMES) {
            String zh = normOcr(row[1]);
            if (!zh.isEmpty() && norm.contains(zh)) hits.add(row);
        }
        if (hits.isEmpty()) {
            return err("地图名「" + ocrText + "」未匹配到房间真值表；请重看 screenshot 里左上角绿框文字（只认 1001-1008 中文名）");
        }
        if (hits.size() > 1) {
            StringBuilder cs = new StringBuilder();
            for (String[] h : hits) {
                if (cs.length() > 0) cs.append(" / ");
                cs.append(h[0]).append(" ").append(h[1]);
            }
            return err("地图名多义命中，需人工确认：" + cs);
        }
        String[] row = hits.get(0);
        JSONObject out = new JSONObject(readMapBrief(Integer.parseInt(row[0]), "vision", ocrText));
        if (out.optBoolean("ok", false)) out.put("matched_name", row[1]);
        return out.toString();
    }

    private static String readMapBrief(int rid, String source, String ocrText) throws Exception {
        if (rid != 999 && rid != 1000 && (rid < 1001 || rid > 1008)) {
            return err("room_id 不在 999/1000/1001-1008 范围内");
        }
        JSONObject out = new JSONObject();
        out.put("ok", true);
        out.put("room_id", rid);
        out.put("source", source);
        if (ocrText != null && !ocrText.isEmpty()) out.put("ocr_text", ocrText);
        for (String[] row : ROOM_NAMES) {
            if (row[0].equals(String.valueOf(rid))) {
                out.put("name_zh", row[1]);
                out.put("mode", row[2]);
                break;
            }
        }
        if (rid == 999 || rid == 1000) {
            out.put("note", "999/1000 的品质上限由服务端开局下发，静态表不持有");
            return out.toString();
        }
        Context ctx = AiEnv.context();
        if (ctx == null) return err("应用上下文不可用");
        try {
            AssetManager am = ctx.getAssets();
            String[] files = am.list("rooms");
            String match = null;
            if (files != null) {
                for (String f : files) {
                    if (f.startsWith(rid + "_") && f.endsWith(".json")) {
                        match = f;
                        break;
                    }
                }
            }
            if (match == null) return err("未找到房间真值：" + rid);
            InputStream is = am.open("rooms/" + match);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
            is.close();
            JSONObject j = new JSONObject(new String(bos.toByteArray(), StandardCharsets.UTF_8));
            if (j.has("品质上限")) out.put("quality_cap", j.opt("品质上限"));
            if (j.has("品质权重")) out.put("quality_weight", j.opt("品质权重"));
            if (j.has("藏品总数区间")) out.put("sum_range", j.opt("藏品总数区间"));
            return out.toString();
        } catch (Throwable t) {
            return err("读取房间真值失败：" + t.getClass().getSimpleName());
        }
    }

    private static String startMonitor(JSONObject args) throws Exception {
        String tool = args.optString("tool", "").trim();
        if (tool.isEmpty() || "start_monitor".equals(tool) || "check_monitor".equals(tool) || "web_search".equals(tool)) {
            return err("start_monitor 需要可后台执行的工具名");
        }
        JSONObject subArgs = args.optJSONObject("args");
        if (subArgs == null) subArgs = new JSONObject();
        final String taskId;
        synchronized (monLock) {
            monSeq++;
            taskId = "mon_" + System.currentTimeMillis() + "_" + monSeq;
            JSONObject m = new JSONObject();
            m.put("status", "running");
            m.put("tool", tool);
            m.put("note", args.optString("note", ""));
            monitors.put(taskId, m);
        }
        final String tname = tool;
        final JSONObject targs = subArgs;
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                JSONObject m = new JSONObject();
                String res = "{\"ok\":false,\"error\":\"unknown\"}";
                try {
                    res = execute(tname, targs, null);
                    JSONObject r = new JSONObject(res);
                    boolean ok = r.optBoolean("ok", true);
                    m.put("status", ok ? "done" : "error");
                    m.put("result", res);
                    if (!ok) m.put("error", r.optString("error", ""));
                } catch (Throwable e) {
                    try {
                        m.put("status", "error");
                        m.put("error", String.valueOf(e));
                    } catch (Throwable ignored) {}
                }
                synchronized (monLock) { monitors.put(taskId, m); }
                AiTools.MonitorListener l = AiTools.monitorListener;
                if (l != null) {
                    try { l.onMonitorDone(taskId, res); } catch (Throwable ignored) {}
                }
            }
        }, "EggyAuctionking-NativeMonitor");
        t.setDaemon(true);
        t.start();
        JSONObject out = new JSONObject();
        out.put("ok", true);
        out.put("status", "running");
        out.put("task_id", taskId);
        out.put("tool", tool);
        out.put("note", args.optString("note", ""));
        return out.toString();
    }

    private static String checkMonitor(JSONObject args) throws Exception {
        String taskId = args.optString("task_id", "").trim();
        JSONObject m;
        synchronized (monLock) { m = monitors.get(taskId); }
        if (m == null) return err("未找到后台任务：" + taskId);
        JSONObject out = new JSONObject();
        out.put("ok", true);
        out.put("task_id", taskId);
        for (java.util.Iterator<String> it = m.keys(); it.hasNext(); ) {
            String k = it.next();
            out.put(k, m.opt(k));
        }
        return out.toString();
    }

    // ---------- 联网搜索：免费实现（DuckDuckGo，无需任何密钥） ----------

    private static String webSearch(JSONObject args) throws Exception {
        String query = args.optString("query", "").trim();
        if (query.isEmpty() || query.length() > 1000) return err("query 需为 1–1000 字");
        return webSearchDuckDuckGo(query);
    }

    /** 免费搜索：抓 DuckDuckGo 无 JS 结果页解析标题/链接/摘要；html 端点失败或空结果时回退 lite 端点。 */
    private static String webSearchDuckDuckGo(String query) throws Exception {
        Map<String, String> headers = new HashMap<>();
        headers.put("User-Agent", "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36");
        headers.put("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8");
        String enc = URLEncoder.encode(query, "UTF-8");
        Exception last = null;
        try {
            String html = httpJson("GET", "https://html.duckduckgo.com/html/?q=" + enc, headers, null, 20000);
            JSONArray results = parseDdgResults(html,
                    Pattern.compile("<a[^>]*class=\"result__a\"[^>]*href=\"([^\"]+)\"[^>]*>(.*?)</a>", Pattern.DOTALL),
                    Pattern.compile("class=\"result__snippet\"[^>]*>(.*?)</a>", Pattern.DOTALL));
            if (results.length() > 0) return ddgOut(query, "duckduckgo", results);
        } catch (Exception ex) {
            last = ex;
        }
        try {
            String html = httpJson("GET", "https://lite.duckduckgo.com/lite/?q=" + enc, headers, null, 20000);
            JSONArray results = parseDdgResults(html,
                    Pattern.compile("<a[^>]*class=\"result-link\"[^>]*href=\"([^\"]+)\"[^>]*>(.*?)</a>", Pattern.DOTALL),
                    Pattern.compile("class=\"result-snippet\"[^>]*>(.*?)</td>", Pattern.DOTALL));
            if (results.length() > 0) return ddgOut(query, "duckduckgo-lite", results);
        } catch (Exception ex) {
            last = ex;
        }
        if (last != null) return err("免费搜索失败：" + last.getMessage());
        return ddgOut(query, "duckduckgo", new JSONArray());
    }

    /** 解析结果页：链接列表按顺序对齐摘要列表，最多 8 条，跳过站内跳转链接。 */
    private static JSONArray parseDdgResults(String html, Pattern linkPattern, Pattern snippetPattern) {
        JSONArray results = new JSONArray();
        ArrayList<String> urls = new ArrayList<>();
        ArrayList<String> titles = new ArrayList<>();
        Matcher lm = linkPattern.matcher(html);
        while (lm.find() && titles.size() < 8) {
            String u = resolveDdgUrl(lm.group(1));
            String t = stripHtml(lm.group(2));
            if (u.startsWith("http") && !t.isEmpty() && !u.contains("duckduckgo.com")) {
                urls.add(u);
                titles.add(t);
            }
        }
        if (titles.isEmpty()) return results;
        Matcher sm = snippetPattern.matcher(html);
        ArrayList<String> snips = new ArrayList<>();
        while (sm.find() && snips.size() < titles.size()) snips.add(stripHtml(sm.group(1)));
        try {
            for (int i = 0; i < titles.size(); i++) {
                JSONObject r = new JSONObject();
                r.put("title", titles.get(i));
                r.put("url", urls.get(i));
                r.put("snippet", i < snips.size() ? snips.get(i) : "");
                results.put(r);
            }
        } catch (Throwable ignored) {}
        return results;
    }

    /** DuckDuckGo 链接多为 //duckduckgo.com/l/?uddg=<编码后的真实URL> 跳转，解出真实地址。 */
    private static String resolveDdgUrl(String href) {
        if (href == null) return "";
        int i = href.indexOf("uddg=");
        if (i >= 0) {
            String u = href.substring(i + 5);
            int amp = u.indexOf('&');
            if (amp >= 0) u = u.substring(0, amp);
            try {
                return URLDecoder.decode(u, "UTF-8");
            } catch (Throwable ignored) {
                return u;
            }
        }
        if (href.startsWith("//")) return "https:" + href;
        return href;
    }

    private static String stripHtml(String s) {
        if (s == null) return "";
        return decodeEntities(s.replaceAll("(?is)<[^>]*>", " ")).replaceAll("\\s+", " ").trim();
    }

    /** 覆盖常用命名实体与数字/十六进制实体，够用于搜索结果片段。 */
    private static String decodeEntities(String s) {
        if (s.indexOf('&') < 0) return s;
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); ) {
            char c = s.charAt(i);
            if (c == '&') {
                int semi = s.indexOf(';', i);
                if (semi > i && semi - i <= 10) {
                    String ent = s.substring(i + 1, semi);
                    String dec = namedEntity(ent);
                    if (dec == null && ent.length() > 1 && ent.charAt(0) == '#') {
                        try {
                            int cp = ent.charAt(1) == 'x' || ent.charAt(1) == 'X'
                                    ? Integer.parseInt(ent.substring(2), 16)
                                    : Integer.parseInt(ent.substring(1));
                            dec = String.valueOf((char) cp);
                        } catch (Throwable ignored) {}
                    }
                    if (dec != null) {
                        sb.append(dec);
                        i = semi + 1;
                        continue;
                    }
                }
            }
            sb.append(c);
            i++;
        }
        return sb.toString();
    }

    private static String namedEntity(String ent) {
        switch (ent) {
            case "amp": return "&";
            case "lt": return "<";
            case "gt": return ">";
            case "quot": return "\"";
            case "apos": return "'";
            case "nbsp": return " ";
            default: return null;
        }
    }

    private static String ddgOut(String query, String provider, JSONArray results) throws Exception {
        JSONObject out = new JSONObject();
        out.put("ok", true);
        out.put("provider", provider);
        out.put("query", query);
        out.put("results", results);
        return out.toString();
    }

    private static String httpJson(String method, String urlStr, Map<String, String> headers, JSONObject body, int readTimeoutMs) throws Exception {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setRequestMethod(method);
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(readTimeoutMs);
            if (headers != null) {
                for (Map.Entry<String, String> e : headers.entrySet()) conn.setRequestProperty(e.getKey(), e.getValue());
            }
            if (body != null) {
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
                OutputStream os = conn.getOutputStream();
                os.write(bytes);
                os.close();
            }
            int code = conn.getResponseCode();
            InputStream in = code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream();
            StringBuilder sb = new StringBuilder();
            if (in != null) {
                BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
                String line;
                while ((line = br.readLine()) != null) sb.append(line).append('\n');
                br.close();
            }
            String text = sb.toString().trim();
            if (code < 200 || code >= 300) {
                String brief = text.length() > 200 ? text.substring(0, 200) : text;
                throw new RuntimeException("搜索服务返回 HTTP " + code + (brief.isEmpty() ? "" : "：" + brief));
            }
            return text;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

}
