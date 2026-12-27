package com.pixelsight.ai;

import android.content.Context;
import android.content.SharedPreferences;

import com.pixelsight.gui.ClickGuiView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * AI 可调用工具的唯一入口。
 * 只暴露本类声明的这批工具，AI 不能调用其它工具；清单可随需求增删。
 * 工具统一经本机桥接服务（preview/tools_server.py）转发执行，或按需联网搜索。
 * 悬浮界面打开时，除 web_search 外的工具都会挂起，直到界面关闭，避免录屏采集到自己的悬浮窗。
 */
public class AiTools {

    public interface Callbacks {
        void onWaiting(String name);
    }

    public interface MonitorListener {
        void onMonitorDone(String taskId, String result);
    }

    /** 被动输入监听：情报卡等事件由桥接推送，回调正文直接送进模型上下文。 */
    public interface PassiveListener {
        void onPassiveEvent(String content);
    }

    static volatile MonitorListener monitorListener;
    private static final Set<String> watchedTasks = Collections.synchronizedSet(new HashSet<String>());
    private static volatile PassiveListener passiveListener;
    private static final Object passiveLock = new Object();
    private static volatile boolean passiveRunning = false;
    private static volatile long passiveLastSeq = 0L;
    private static volatile boolean pythonBootStarted = false;
    private static volatile boolean actionPollerRunning = false;
    /** 桥接进程启动标识（epoch），来自 /events/poll 的 epoch 字段；变化时判定桥接已重启。 */
    private static volatile String passiveEpoch = "";
    private static String bridgeBase = "";
    private static boolean prefsLoaded = false;
    private static Context appContext;

    public static void setMonitorListener(MonitorListener l) { monitorListener = l; }

    public static void setPassiveListener(PassiveListener l) {
        passiveListener = l;
        ensurePassiveEvents();
    }

    /** 急停时停止被动事件轮询；后续重新注册监听会按需重新启动。 */
    public static void stopPassiveEvents() {
        passiveRunning = false;
    }

    public static synchronized void ensureLoaded(Context ctx) {
        if (ctx != null) {
            appContext = ctx.getApplicationContext();
            AiEnv.init(appContext);
        }
        if (prefsLoaded || ctx == null) return;
        prefsLoaded = true;
        if (AiEnv.isFormal()) {
            // 正式包全部走内嵌 Python 与原生工具，不使用任何本机工具桥地址
            bridgeBase = "";
            return;
        }
        try {
            SharedPreferences sp = ctx.getApplicationContext().getSharedPreferences("pixelsight_ai", Context.MODE_PRIVATE);
            String u = sp.getString("tool_bridge_url", "");
            if (u != null && !u.trim().isEmpty()) bridgeBase = u.trim();
        } catch (Throwable ignored) {}
        // 预览壳默认连接本机工具桥；此默认值只在非正式包生效
        if (bridgeBase == null || bridgeBase.trim().isEmpty()) bridgeBase = "http://127.0.0.1:8012";
    }

    /**
     * AI 运行框架自举：权限就绪 / Activity resume / 无障碍服务连上时调用。
     * 之前 AiPython.ensureStarted 只在 callTool/pollEvents/pushFrame 里被动触发，
     * 而这三处分别被权限门、被动事件门的 hasAccessibility 卡住、或依赖录屏授权，
     * 导致正式包内嵌 Python 框架从未启动、AI 永远调不到识图工具。
     * 这里主动起引擎与被动事件轮询，幂等、可重复调用。
     */
    public static synchronized void ensureRuntime(Context ctx) {
        if (ctx == null) return;
        ensureLoaded(ctx);                    // 内含 AiEnv.init 与 appContext 赋值
        if (AiEnv.isFormal()) {
            // 映射采集是唯一帧源：框架起来后每帧模板匹配才产生被动事件。
            // 授权结果只在 9001 那一刻启动过一次，服务被回收/框架后起时这里幂等拉起。
            try { com.pixelsight.shell.AiCaptureService.resume(appContext); }
            catch (Throwable ignored) {}
        }
        if (AiEnv.isFormal() && !pythonBootStarted) {
            pythonBootStarted = true;
            // Chaquopy 启动 + 加载 numpy/opencv/Framework 耗时数秒，必须离主线程，
            // 否则无障碍服务 onServiceConnected / Activity onCreate 会 ANR。
            final Context app = ctx.getApplicationContext();
            Thread boot = new Thread(() -> {
                try { AiPython.isAvailable(app); } catch (Throwable ignored) {}
            }, "EggyAuctionking-PythonBoot");
            boot.setDaemon(true);
            boot.start();
        }
        ensurePassiveEvents();
        if (AiEnv.isFormal()) ensureActionPoller();
    }

    public static void setBridgeBase(String url) {
        if (url != null && !url.trim().isEmpty()) bridgeBase = url.trim().replaceAll("/+$", "");
    }

    private static JSONObject prop(String type, String desc) throws Exception {
        JSONObject o = new JSONObject();
        o.put("type", type);
        o.put("description", desc);
        return o;
    }

    private static JSONObject objSchema(String[] required, JSONObject props) throws Exception {
        JSONObject s = new JSONObject();
        s.put("type", "object");
        s.put("properties", props);
        if (required != null && required.length > 0) {
            JSONArray r = new JSONArray();
            for (String x : required) r.put(x);
            s.put("required", r);
        }
        return s;
    }

    private static void addTool(JSONArray arr, String name, String desc, JSONObject params) throws Exception {
        JSONObject fn = new JSONObject();
        fn.put("name", name);
        fn.put("description", desc);
        fn.put("parameters", params);
        JSONObject tool = new JSONObject();
        tool.put("type", "function");
        tool.put("function", fn);
        arr.put(tool);
    }

    /** 固定工具集：只暴露这几个，AI 不能调用其它工具。 */
    public static JSONArray toolsJson() {
        JSONArray arr = new JSONArray();
        try {
            JSONObject none = objSchema(new String[0], new JSONObject());
            JSONObject pageProp = new JSONObject();
            pageProp.put("page", prop("string", "可选，指定画面页编号或名称，如 5 / 历史出价"));

            JSONObject nameProp = new JSONObject();
            nameProp.put("name", prop("string", "组件语义名，例如 第几轮、格数、价值大于、历史出价、鉴宝"));

            JSONObject clickProps = new JSONObject();
            clickProps.put("name", prop("string", "要点按的组件语义名；与 ref/view_id/content_desc 任选其一"));
            clickProps.put("ref", prop("integer", "可选，screen_nodes 返回的节点 ref，直接点该节点中心点"));
            clickProps.put("view_id", prop("string", "可选，控件资源 id 短名，按后缀匹配"));
            clickProps.put("content_desc", prop("string", "可选，控件 content-desc 文本，忽略大小写"));
            clickProps.put("index", prop("integer", "可选，同名/同选择器命中多个时取第 N 个，默认 0"));

            JSONObject inputProps = new JSONObject();
            inputProps.put("name", prop("string", "可输入组件的语义名"));
            inputProps.put("text", prop("string", "要输入的文本"));

            JSONObject bidProps = new JSONObject();
            bidProps.put("price", prop("integer", "最终出价金额，必须传最终价"));
            bidProps.put("reset", prop("boolean", "改价时传 true，会先清空旧输入"));

            JSONObject decideProps = new JSONObject();
            decideProps.put("card", prop("integer", "情报卡序号 1/2/3"));
            decideProps.put("decision", prop("string", "refresh 刷新这张卡，或 confirm 确定这张卡"));

            JSONObject cellProps = new JSONObject();
            cellProps.put("y", prop("integer", "格子行坐标 Y"));
            cellProps.put("x", prop("integer", "格子列坐标 X"));

            JSONObject monitorProps = new JSONObject();
            monitorProps.put("tool", prop("string", "要后台执行的工具名，例如 view_intel_history、read、open_bid_history"));
            monitorProps.put("args", prop("object", "该工具的参数对象"));
            monitorProps.put("note", prop("string", "给这次后台任务的简短说明"));

            JSONObject checkProps = new JSONObject();
            checkProps.put("task_id", prop("string", "start_monitor 返回的任务 id"));

            JSONObject searchProps = new JSONObject();
            searchProps.put("query", prop("string", "联网搜索关键词，1–1000 字"));

            addTool(arr, "snapshot", "一次读当前帧上所有可输出语义组件的情况（当前页、识别文本）；语义组件由内嵌识图框架从标注包登记，不是系统无障碍控件树。", objSchema(new String[0], pageProp));
            addTool(arr, "screenshot", "截当前整屏一帧作为图片回传给模型原生看图，不裁剪、不按窗口切图；图上坐标即屏幕物理像素，据图判断后可直接调 touch，无需换算。", objSchema(new String[0], new JSONObject()));
            // screen_nodes：无障碍控件树（结构化文本），与 screenshot（图片）并列，互不替代。
            // 游戏自绘画面下它只有一层层空 View，必须让 AI 一眼看到 semantic=false 并换路。
            JSONObject nodesProps = new JSONObject();
            nodesProps.put("max_nodes", prop("integer", "最多返回的控件数，默认 60、上限 120"));
            addTool(arr, "screen_nodes",
                    "读取系统无障碍控件树（ref/类型/文字/边界/中心点/可点击），ref 可用于 touch 的 ref1/ref2。"
                    + "游戏是自绘画面时通常只返回一层层无文字的空 View，结果带 semantic=false/view_shell=true，"
                    + "nodes 的 ref/center 仍可用于 touch 定位区域。",
                    objSchema(new String[0], nodesProps));
            // read_map：框架裁「地图名」绿框喂 OCR，按识别文字匹配房间真值表，
            // 直接返回地图名与该房间的品质上限说明；AI 不需要先截图或传地图文字。
            JSONObject mapProps = new JSONObject();
            mapProps.put("room_id", prop("integer", "可选，已确认的房间号 999/1000/1001-1008；不传时按本局画面识别"));
            addTool(arr, "read_map",
                    "读取当前地图名、房间号、玩法与该地图品质上限（六档品质上限/权重/藏品总数区间）；直接调用即可，框架会识别画面上的地图名并匹配房间真值表。",
                    objSchema(new String[0], mapProps));
            addTool(arr, "read", "按语义名读识图框架登记的绿框/蓝框组件（如 格数、第几轮、价值大于）：裁下该框跑 OCR 返回文字。", objSchema(new String[]{"name"}, nameProp));
            addTool(arr, "click", "点击画面上的组件（红框/蓝框）：按语义名 name，或 screen_nodes 的 ref，或 view_id / content_desc + index；框架按框算点位并交外部执行器落地。", objSchema(new String[0], clickProps));
            // touch：坐标级自由触摸，语义名 click 无法命中时的兜底；坐标口径与 dispatchGesture 一致（物理像素），与 grid_cells 的格子行列不同层
            JSONObject touchProps = new JSONObject();
            touchProps.put("action", prop("string", "触摸动作类型：tap 点一下，swipe 滑动，long_press 长按"));
            touchProps.put("x1", prop("integer", "起点横坐标，屏幕物理像素坐标（与 dispatchGesture 一致，非格子行列）"));
            touchProps.put("y1", prop("integer", "起点纵坐标，屏幕物理像素坐标（与 dispatchGesture 一致，非格子行列）"));
            touchProps.put("x2", prop("integer", "swipe 终点横坐标（屏幕物理像素）；tap、long_press 时忽略"));
            touchProps.put("y2", prop("integer", "swipe 终点纵坐标（屏幕物理像素）；tap、long_press 时忽略"));
            touchProps.put("duration_ms", prop("integer", "可选，动作时长毫秒：swipe 为滑动耗时（越小越快），long_press 为按压时长；tap 默认 16，swipe 默认 300，long_press 默认 600"));
            touchProps.put("speed", prop("string", "可选，仅 swipe 且未给 duration_ms 时生效：fast=150ms、normal=300ms、slow=600ms"));
            touchProps.put("ref1", prop("integer", "A 点也可用 screen_nodes 返回的控件 ref 取其边界中心；与 x1,y1 互斥且优先"));
            touchProps.put("ref2", prop("integer", "swipe 的 B 点也可用控件 ref 取中心；与 x2,y2 互斥且优先；A 用像素、B 用控件可混用"));
            addTool(arr, "touch",
                    "任意触摸：tap/long_press 起点可由 x1,y1 或 ref1 指定；swipe 起点 A 与终点 B 各自可由像素或控件 ref 指定，允许混用。一般先用语义工具，仅兜底时用。",
                    objSchema(new String[]{"action"}, touchProps));
            addTool(arr, "input_text", "向指定可输入组件输入文字。", objSchema(new String[]{"name", "text"}, inputProps));
            addTool(arr, "bid_price", "通过数字键盘输入最终出价，必须传最终价格；改价时 reset=true。不会自动确认出价。", objSchema(new String[]{"price"}, bidProps));
            addTool(arr, "confirm_bid", "点击确认出价按钮。", none);
            addTool(arr, "give_up_bid", "点击本轮弃权。", none);
            // info_cards 不再作为 AI 可调用工具暴露：情报卡改为 choice_cards 被动事件推送，
            // 事件正文已含三张卡文字与剩余刷新次数；桥接侧 _call_tool("info_cards") 保留，仅供构造事件正文。
            addTool(arr, "info_decide", "对三选一情报卡做决定：刷新某张卡或确定某张卡，返回最新文字。", objSchema(new String[]{"card", "decision"}, decideProps));
            addTool(arr, "open_bid_history", "点开历史出价并自动读取整张表的结构化数据后关闭。", none);
            addTool(arr, "inspect_cell", "对格子矩阵中 Y,X 位置使用验宝。", objSchema(new String[]{"y", "x"}, cellProps));
            addTool(arr, "read_grid_count", "读取藏品箱格子总数（如 80 格 / 130 格）。", none);
            addTool(arr, "grid_cells", "读取格子矩阵每格的位置、坐标与内容概览。", none);
            addTool(arr, "view_intel_history", "查看框架累积的情报历史记录，不碰画面（不依赖画面时机，保留主动）。", none);
            // 框架内部状态的唯一 AI 入口：逐帧模板匹配 / 门控 / 触发器 / 角色技能弹窗 /
            // 按钮灰态 / 模板框 / 键盘与按钮框等只读汇总。此前这些状态全写在框架里，
            // 但没有任何工具能读、也不推事件，AI 只能用 OCR 文字，等于用不了框架。
            JSONObject stateProps = new JSONObject();
            stateProps.put("section", prop("string", "可选，只读某一段状态；不传返回全部。例如 character_skill / intel_popup / visual_trigger / template_boxes"));
            addTool(arr, "framework_state",
                    "只读汇总内嵌识图框架的内部状态：每帧模板匹配、门控、触发器、角色技能情报弹窗、按钮灰态、标注层模板框、出价键盘与面板按钮、最近一次格子自动查询。不推帧、不点击、不改历史。",
                    objSchema(new String[0], stateProps));
            // check_intel_now 不再作为 AI 可调用工具暴露：情报揭晓时机由画面模板决定，盲调必落错帧；
            // 改为 intel_revealed 被动事件附带文字。桥接侧 _call_tool("check_intel_now") 与
            // actionPhrase 分支保留，仅供兜底。
            addTool(arr, "start_monitor", "把耗时工具放到后台运行并立即返回 task_id，AI 可以继续做其他事，之后用 check_monitor 查询。", objSchema(new String[]{"tool", "args", "note"}, monitorProps));
            addTool(arr, "check_monitor", "查询后台任务状态；完成后返回结果。", objSchema(new String[]{"task_id"}, checkProps));
            addTool(arr, "web_search", "免费联网搜索（内置 DuckDuckGo，无需任何密钥），返回标题、链接和摘要；悬浮窗打开时也允许立即执行。", objSchema(new String[]{"query"}, searchProps));
        } catch (Throwable ignored) {}
        return arr;
    }

    public static String actionPhrase(String name, String argsJson) {
        JSONObject a = new JSONObject();
        try { if (argsJson != null && !argsJson.trim().isEmpty()) a = new JSONObject(argsJson); } catch (Throwable ignored) {}
        try {
            if ("snapshot".equals(name)) return ClickGuiView.tr("读取当前画面", "Read screen state");
            if ("read".equals(name)) return ClickGuiView.tr("读取 ", "Read ") + a.optString("name", "");
            if ("click".equals(name)) return ClickGuiView.tr("点击 ", "Click ") + a.optString("name", "");
            if ("touch".equals(name)) return ClickGuiView.tr("正在操作屏幕 ", "Touching screen ") + a.optString("action", "");
            if ("screenshot".equals(name)) return ClickGuiView.tr("正在截屏", "Taking screenshot");
            if ("screen_nodes".equals(name)) return ClickGuiView.tr("正在读取界面控件", "Reading UI nodes");
            if ("read_map".equals(name)) return ClickGuiView.tr("读取当前地图", "Read map");
            if ("input_text".equals(name)) return ClickGuiView.tr("输入到 ", "Input to ") + a.optString("name", "");
            if ("bid_price".equals(name)) return ClickGuiView.tr("输入出价 ", "Enter bid ") + a.optString("price", "");
            if ("confirm_bid".equals(name)) return ClickGuiView.tr("确认出价", "Confirm bid");
            if ("give_up_bid".equals(name)) return ClickGuiView.tr("放弃本轮出价", "Give up bid");
            if ("info_cards".equals(name)) return ClickGuiView.tr("读取情报卡", "Read info cards");
            if ("info_decide".equals(name)) {
                String d = "refresh".equals(a.optString("decision")) ? ClickGuiView.tr("刷新", "Refresh") : ClickGuiView.tr("确定", "Confirm");
                return d + " " + ClickGuiView.tr("情报卡 ", "card ") + a.optString("card", "");
            }
            if ("open_bid_history".equals(name)) return ClickGuiView.tr("读取历史出价", "Read bid history");
            if ("inspect_cell".equals(name)) return ClickGuiView.tr("验宝格子 ", "Inspect cell ") + a.optString("y", "?") + "," + a.optString("x", "?");
            if ("read_grid_count".equals(name)) return ClickGuiView.tr("读取格子数量", "Read grid count");
            if ("grid_cells".equals(name)) return ClickGuiView.tr("读取格子内容", "Read grid cells");
            if ("view_intel_history".equals(name)) return ClickGuiView.tr("查看情报历史", "View intel history");
            if ("check_intel_now".equals(name)) return ClickGuiView.tr("查看当前情报", "Check current intel");
            if ("start_monitor".equals(name)) return ClickGuiView.tr("后台运行 ", "Run in background ") + a.optString("tool", "");
            if ("check_monitor".equals(name)) return ClickGuiView.tr("查询后台任务", "Check background task");
            if ("web_search".equals(name)) return ClickGuiView.tr("联网搜索 ", "Web search ") + a.optString("query", "");
        } catch (Throwable ignored) {}
        return name;
    }

    private static String readStream(InputStream in) throws Exception {
        if (in == null) return "";
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) sb.append(line).append('\n');
        }
        return sb.toString().trim();
    }

    private static String postJson(String path, JSONObject payload, int readTimeoutMs) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(bridgeBase + path).openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(3000);
            conn.setReadTimeout(readTimeoutMs);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("User-Agent", "EggyAuctionking-Tools");
            byte[] bytes = payload.toString().getBytes(StandardCharsets.UTF_8);
            try (OutputStream os = conn.getOutputStream()) { os.write(bytes); }
            int code = conn.getResponseCode();
            InputStream stream = code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream();
            String body = readStream(stream);
            if (code < 200 || code >= 300) {
                JSONObject err = new JSONObject();
                err.put("ok", false);
                err.put("error", "工具桥接服务返回 HTTP " + code + (body.isEmpty() ? "" : "：" + (body.length() > 200 ? body.substring(0, 200) : body)));
                return err.toString();
            }
            return body.isEmpty() ? "{\"ok\":false,\"error\":\"工具桥接服务返回空内容\"}" : body;
        } catch (Throwable e) {
            String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            try {
                JSONObject err = new JSONObject();
                err.put("ok", false);
                err.put("error", "无法连接本地工具服务（" + bridgeBase + "）：" + msg);
                return err.toString();
            } catch (Throwable ignored) {
                return "{\"ok\":false,\"error\":\"无法连接本地工具服务\"}";
            }
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** 只有这几类工具真正需要无障碍服务：落地手势、读系统控件树。 */
    private static boolean needsAccessibility(String name) {
        // 会落地成无障碍手势的工具（含框架产动作的语义工具）都要求无障碍服务；
        // 只读类（read/snapshot/格子/情报/地图/framework_state）只需要内嵌框架与映射帧源。
        if (name == null) return false;
        switch (name) {
            case "touch": case "screen_nodes": case "click": case "input_text":
            case "bid_price": case "confirm_bid": case "give_up_bid":
            case "info_decide": case "open_bid_history": case "inspect_cell":
                return true;
            default:
                return false;
        }
    }

    /**
     * 启动框架动作落地线程：Framework.execute() 只把 Action 交给 ActionSink，
     * 队列在 tools_server._actions 里（预览桥时代仅用于 /health 计数）。正式包不经 127 桥，
     * 必须进程内消费并派发成无障碍手势，否则 click/bid_price 说"已点"但屏幕毫无反应。
     */
    public static void ensureActionPoller() {
        if (actionPollerRunning) return;
        synchronized (AiTools.class) {
            if (actionPollerRunning) return;
            actionPollerRunning = true;
        }
        Thread t = new Thread(() -> {
            while (actionPollerRunning) {
                try {
                    String res = AiPython.pollActions(appContext);
                    if (res != null) {
                        JSONObject r = new JSONObject(res);
                        JSONArray acts = r.optJSONArray("actions");
                        if (acts != null) {
                            for (int i = 0; i < acts.length(); i++) {
                                JSONObject a = acts.optJSONObject(i);
                                if (a == null) continue;
                                JSONArray pt = a.optJSONArray("point");
                                if (pt == null || pt.length() < 2) continue;
                                int x = pt.optInt(0), y = pt.optInt(1);
                                AiAccessibilityService svc = AiAccessibilityService.get();
                                if (svc == null) continue;   // 无障碍未连：动作丢弃，不假装落地
                                // 框架点位走标注包画布坐标系，喂帧时已把屏幕帧归一到画布；
                                // 落地手势必须按同一比例放回屏幕物理像素，否则点击必偏。
                                int[] canvas = AiPython.canvasSize();
                                int capW = com.pixelsight.shell.AiCaptureService.aiWidth();
                                int capH = com.pixelsight.shell.AiCaptureService.aiHeight();
                                double sx = (canvas[0] > 0 && capW > 0) ? (double) capW / canvas[0] : 1.0;
                                double sy = (canvas[1] > 0 && capH > 0) ? (double) capH / canvas[1] : 1.0;
                                int px = (int) Math.round(x * sx), py = (int) Math.round(y * sy);
                                String type = a.optString("type", "");
                                JSONObject extra = a.optJSONObject("extra");
                                String text = a.optString("text", "");
                                JSONObject spec = new JSONObject();
                                if ("swipe".equals(type) && extra != null) {
                                    // 框架自动滑动拼接/验宝回顶发的滑动指令：以前一律按 tap 落地，
                                    // L3 编排等于没接上，格子拼接永远只有单屏。
                                    int dy = (int) Math.round(extra.optInt("dy_px", 0) * sy);
                                    int half = Math.abs(dy) / 2;
                                    int y1 = py - half, y2 = py + half;
                                    if (!"down".equals(extra.optString("direction", ""))) {
                                        y1 = py + half; y2 = py - half;   // up：看下面的内容
                                    }
                                    spec.put("action", "swipe");
                                    spec.put("x1", px); spec.put("y1", y1);
                                    spec.put("x2", px); spec.put("y2", y2);
                                    spec.put("duration_ms", 300L);
                                } else {
                                    spec.put("action", "tap");
                                    spec.put("x1", px); spec.put("y1", py);
                                    spec.put("duration_ms", 16L);
                                }
                                if ("input".equals(type) && !text.isEmpty()) {
                                    // 框架 input_text 动作带文字；只 tap 会让"输入"变成点一下
                                    svc.performInputText(px, py, text);
                                } else {
                                    // 必须在本后台线程顺序执行：performTouchSync 用 CountDownLatch
                                    // 等 dispatchGesture 回调（回调排在主线程 Handler）。以前 main.post
                                    // 到主线程再阻塞等待，等于主线程自己等自己 → 每个动作超时 1.5s、
                                    // 连续动作直接 ANR/界面抖动，且手势全部返回失败。
                                    svc.performTouchSync(spec);
                                }
                                // 连点之间给游戏一帧响应，bid_price 拆多个数字键时尤其需要
                                try { Thread.sleep(60L); } catch (InterruptedException e) { break; }
                            }
                        }
                    }
                } catch (Throwable ignored) {}
                try { Thread.sleep(120L); } catch (InterruptedException e) { break; }
            }
        }, "EggyAuctionking-FrameworkActions");
        t.setDaemon(true);
        t.start();
    }

    /**
     * 执行一个工具调用。会阻塞直到可执行（悬浮窗打开时非 web_search 工具会等待界面关闭）。
     */
    public static String execute(String name, String argsJson, Callbacks cb) {
        if (name == null || name.trim().isEmpty()) return "{\"ok\":false,\"error\":\"缺少工具名\"}";
        if (!"web_search".equals(name)) {
            Context ctx = appContext;
            if (AiEnv.isFormal()) {
                // 语义工具（read/格数/情报/出价）走内嵌 Python 框架，只需要映射帧源与框架；
                // 只有真正要落地手势或读无障碍控件树的工具才要求无障碍服务。
                // 以前所有工具一律卡无障碍，等于把框架的语义能力也一起锁死。
                if (needsAccessibility(name) && !AiPermissions.hasAccessibility(ctx)) {
                    return "{\"ok\":false,\"error\":\"工具未执行：无障碍服务未开启或未连接。请在 AI 权限页点『无障碍服务』，在系统设置里打开 EggyAuctionking 开关；返回应用后会自动重检，无需重启。\"}";
                }
            } else {
                boolean capture = AiPermissions.hasScreenCapture(ctx);
                boolean accessibility = AiPermissions.hasAccessibility(ctx);
                if (!capture || !accessibility) {
                    String missing = !capture && !accessibility ? "屏幕录制和无障碍" : !capture ? "屏幕录制" : "无障碍";
                    return "{\"ok\":false,\"error\":\"工具未执行：未获得" + missing + "权限。请先在 AI 接入页授权后再试。\"}";
                }
            }
        }
        boolean gated = !"web_search".equals(name);
        if (gated) {
            // 安卓 14+：截图走窗口级捕获（不含 overlay）+ 手势期窗口穿透，面板开着也能跑。
            // 14 以下：面板必须关闭，或处于小窗状态（遮挡小、点击穿透照常）。
            boolean api34 = android.os.Build.VERSION.SDK_INT >= 34;
            boolean notified = false;
            while (ClickGuiView.isGuiVisible() && !ClickGuiView.isMiniMode() && !api34) {
                if (!notified && cb != null) {
                    notified = true;
                    try { cb.onWaiting(name); } catch (Throwable ignored) {}
                }
                try { Thread.sleep(120L); } catch (InterruptedException e) {
                    return "{\"ok\":false,\"error\":\"工具调用已取消\"}";
                }
            }
        }
        try {
            JSONObject args;
            try { args = (argsJson == null || argsJson.trim().isEmpty()) ? new JSONObject() : new JSONObject(argsJson); }
            catch (Throwable e) { args = new JSONObject(); }
            if (AiEnv.isFormal()) return AiNativeTools.execute(name, args, cb);
            JSONObject req = new JSONObject();
            req.put("name", name);
            req.put("arguments", args);
            if ("web_search".equals(name)) {
                return postJson("/web_search", req, 25000);
            }
            String result = postJson("/tool", req, 120000);
            if ("start_monitor".equals(name)) {
                try {
                    JSONObject r = new JSONObject(result);
                    String taskId = r.optString("task_id", "");
                    if (!taskId.isEmpty() && "running".equals(r.optString("status", ""))) startWatch(taskId);
                } catch (Throwable ignored) {}
            }
            return result;
        } catch (Throwable e) {
            String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            return "{\"ok\":false,\"error\":\"" + msg.replace("\"", "'") + "\"}";
        }
    }

    private static void startWatch(final String taskId) {
        if (!watchedTasks.add(taskId)) return;
        Thread t = new Thread(() -> {
            long deadline = System.currentTimeMillis() + 10 * 60 * 1000L;
            while (System.currentTimeMillis() < deadline) {
                try { Thread.sleep(700L); } catch (InterruptedException e) { break; }
                try {
                    JSONObject req = new JSONObject();
                    req.put("task_id", taskId);
                    String res = postJson("/monitor/check", req, 10000);
                    JSONObject r = new JSONObject(res);
                    String status = r.optString("status", "running");
                    if (!"running".equals(status)) {
                        MonitorListener l = monitorListener;
                        if (l != null) l.onMonitorDone(taskId, res);
                        break;
                    }
                } catch (Throwable ignored) {
                    // 桥接服务可能暂时重启，继续等下一次轮询
                }
            }
            watchedTasks.remove(taskId);
        }, "EggyAuctionking-ToolMonitor");
        t.setDaemon(true);
        t.start();
    }

    /**
     * 确保被动事件轮询线程已启动（幂等，可重复调用）。
     * UI 层在合适的初始化点调用一次；setPassiveListener 也会顺带触发。
     */
    public static void ensurePassiveEvents() {
        if (passiveRunning) return;
        synchronized (passiveLock) {
            if (passiveRunning) return;
            passiveRunning = true;
        }
        Thread t = new Thread(() -> {
            while (passiveRunning) {
                boolean formal = AiEnv.isFormal();
                // 内嵌 Python 框架不依赖无障碍权限：以前这里被 hasAccessibility 卡住，
                // pollEvents 永远不调用，AiPython.ensureStarted 也就永远没机会启动引擎。
                try { Thread.sleep(formal ? 250L : 700L); } catch (InterruptedException e) { break; }
                try {
                    String res;
                    if (formal) {
                        // 正式包内嵌 Python：进程内直接拉取被动事件，不访问本地端口
                        res = AiPython.pollEvents(appContext, passiveLastSeq);
                    } else {
                        JSONObject req = new JSONObject();
                        req.put("after", passiveLastSeq);
                        res = postJson("/events/poll", req, 10000);
                    }
                    if (res == null || res.trim().isEmpty()) continue;
                    JSONObject r = new JSONObject(res);
                    if (!r.optBoolean("ok", false)) continue; // 桥接暂不可用：静默重试
                    long latest = r.optLong("latest", passiveLastSeq);
                    // 桥接重启判定：epoch（桥接进程启动标识）变化且非空、且新实例游标落后于本地游标
                    // => seq 已从 1 重新开始，才重置；仅换实例而 seq 继续增大时不误重置、不重复消费。
                    String epoch = r.optString("epoch", "");
                    if (epoch != null && !epoch.trim().isEmpty() && !epoch.equals(passiveEpoch)) {
                        if (latest < passiveLastSeq) passiveLastSeq = 0L;
                        passiveEpoch = epoch;
                    }
                    JSONArray events = r.optJSONArray("events");
                    if (events != null && events.length() > 0) {
                        // 按 seq 升序逐条回调
                        long maxSeq = passiveLastSeq;
                        for (int i = 0; i < events.length(); i++) {
                            JSONObject ev = events.optJSONObject(i);
                            if (ev == null) continue;
                            long seq = ev.optLong("seq", -1L);
                            if (seq <= passiveLastSeq) continue;
                            String content = formatPassiveEvent(ev);
                            if (content != null && !content.isEmpty()) {
                                PassiveListener l = passiveListener;
                                if (l != null) {
                                    try { l.onPassiveEvent(content); } catch (Throwable ignored) {}
                                }
                            }
                            if (seq > maxSeq) maxSeq = seq;
                        }
                        if (maxSeq > passiveLastSeq) passiveLastSeq = maxSeq;
                    }
                    if (latest > passiveLastSeq) passiveLastSeq = latest;
                } catch (Throwable ignored) {
                    // 桥接服务可能暂时重启或协议未就绪，静默重试，不刷错误、不影响 execute()
                }
            }
        }, "EggyAuctionking-PassiveEvents");
        t.setDaemon(true);
        t.start();
    }

    /**
     * 把桥接事件转成给模型读的中性正文：按 event 类型分派，各自给出中性产品描述。
     * 未知 event 走 message 中性兜底（保持 v1 行为）。
     */
    private static String formatPassiveEvent(JSONObject ev) {
        try {
            String event = ev.optString("event", "");
            if ("choice_cards".equals(event)) {
                return formatChoiceCards(ev);
            }
            if ("intel_revealed".equals(event)) {
                return formatIntelRevealed(ev);
            }
            if ("grid_queried".equals(event)) {
                return formatGridQueried(ev);
            }
            if ("char_skill".equals(event)) {
                return formatCharSkill(ev);
            }
            if ("game_start".equals(event) || "game_end".equals(event)) {
                return formatGameBoundary(ev);
            }
            String msg = ev.optString("message", "");
            return msg == null ? "" : msg.trim();
        } catch (Throwable ignored) {
            return ev == null ? "" : ev.optString("message", "");
        }
    }

    /** choice_cards：三选一情报卡正文；卡文字不可用时给出状态。 */
    private static String formatChoiceCards(JSONObject ev) {
        StringBuilder sb = new StringBuilder();
        sb.append("三选一情报已出现，此时才需要进行选择。");
        JSONArray cards = ev.optJSONArray("cards");
        if (cards != null && cards.length() > 0) {
            for (int i = 0; i < cards.length() && i < 3; i++) {
                JSONObject c = cards.optJSONObject(i);
                if (c == null) continue;
                String text = c.optString("text", c.optString("content", ""));
                int left = c.optInt("refresh_left", c.optInt("remain", -1));
                sb.append("\n情报卡").append(i + 1).append("：")
                  .append(text == null ? "" : text.trim());
                if (left >= 0) sb.append("（剩余刷新次数 ").append(left).append("）");
            }
        } else {
            String message = ev.optString("message", "");
            if (message != null && !message.trim().isEmpty()) sb.append("\n").append(message.trim());
            String note = ev.optString("cards_note", "卡文字暂不可用");
            sb.append("\n").append(note);
        }
        // 桥接顶层实际字段为 global_refresh_left（refresh_per_card 为单卡口径）；
        // refresh_left / remain 仅作旧字段回退，且仅在无卡降级分支输出全局次数。
        int refreshLeft = ev.optInt("global_refresh_left", -1);
        if (refreshLeft < 0) refreshLeft = ev.optInt("refresh_left", -1);
        if (refreshLeft < 0) refreshLeft = ev.optInt("remain", -1);
        int perCard = ev.optInt("refresh_per_card", -1);
        if (refreshLeft >= 0 && (cards == null || cards.length() == 0)) {
            sb.append("\n剩余刷新次数 ").append(refreshLeft);
            if (perCard >= 0) sb.append("（每张卡 ").append(perCard).append("）");
        }
        if (cards != null && cards.length() > 0) {
            sb.append("\n请据以上卡面文字调用 info_decide 做决定。");
        } else {
            sb.append("\n卡文字暂不可用。");
        }
        return sb.toString();
    }

    /** intel_revealed：情报揭晓自动链路结果，事件文字即事实来源。 */
    private static String formatIntelRevealed(JSONObject ev) {
        StringBuilder sb = new StringBuilder();
        sb.append("新情报已揭晓并记入累积历史。");
        String text = ev.optString("text", "");
        if (text != null && !text.trim().isEmpty()) {
            sb.append("\n情报文字：").append(text.trim());
        } else {
            sb.append("\n情报文字暂不可用。");
        }
        int idx = ev.optInt("record_index", -1);
        int total = ev.optInt("record_total", -1);
        if (idx >= 0) sb.append("\n记录序号（全局递增）：").append(idx);
        if (total >= 0) sb.append("\n本局累积记录数：").append(total);
        sb.append("\n如需完整累积历史可调用 view_intel_history。");
        return sb.toString();
    }

    /** 角色技能情报弹窗：出现/消失边沿，带绿框坐标与两路模板分数，不 OCR 文案。 */
    private static String formatCharSkill(JSONObject ev) {
        String msg = ev.optString("message", "");
        if (msg.isEmpty()) msg = ev.optBoolean("visible", false)
                ? "角色技能情报弹窗已出现" : "角色技能情报弹窗已消失";
        StringBuilder sb = new StringBuilder(msg.trim());
        JSONArray box = ev.optJSONArray("box");
        if (box != null && box.length() >= 4) {
            sb.append("；绿框 ").append(box.optInt(0)).append(",").append(box.optInt(1))
              .append("~").append(box.optInt(2)).append(",").append(box.optInt(3));
        }
        if (ev.has("whole_score") || ev.has("band_score")) {
            sb.append("；模板分数 ").append(ev.optDouble("whole_score", 0))
              .append(" / ").append(ev.optDouble("band_score", 0));
        }
        return sb.toString();
    }

    /** grid_queried：格子自动查询链路结果，框架已跑完，不重跑、不碰触发时机。 */
    private static String formatGridQueried(JSONObject ev) {
        StringBuilder sb = new StringBuilder();
        sb.append("格子自动查询已完成，结果已覆盖本轮历史。");
        int roundNo = ev.optInt("round_no", ev.optInt("round", -1));
        if (roundNo >= 0) sb.append("\n轮次：").append(roundNo);
        sb.append("\n查询状态：").append(ev.optBoolean("ok", false) ? "成功" : "未成功");
        String summary = ev.optString("result_summary", "");
        if (summary != null && !summary.trim().isEmpty()) {
            sb.append("\n结果摘要：").append(summary.trim());
        } else {
            sb.append("\n结果摘要暂不可用。");
        }
        sb.append("\n以上为框架自动查询链路的结果。");
        return sb.toString();
    }

    /** game_start / game_end：开局与结算边界，中性描述，标明上下文已切换。 */
    private static String formatGameBoundary(JSONObject ev) {
        StringBuilder sb = new StringBuilder();
        String msg = ev.optString("message", "");
        if (msg != null && !msg.trim().isEmpty()) sb.append(msg.trim());
        else sb.append("game_end".equals(ev.optString("event", "")) ? "本局已结束，进入结算" : "新的一局已开始");
        String state = ev.optString("state", "");
        if (!state.trim().isEmpty()) sb.append("\n状态：").append(state.trim());
        String source = ev.optString("source_png", "");
        if (!source.trim().isEmpty()) sb.append("\n来源帧：").append(source.trim());
        long roundTs = ev.optLong("round_ts", 0L);
        // round_ts 为桥接 e.get("ts") 的 epoch 秒（浮点截断为秒），标注单位避免被当作可读时刻或时长
        if (roundTs > 0L) sb.append("\n时间（epoch 秒）：").append(roundTs);
        // room：game_start 事件附带的当前地图信息（房间号/地图名/玩法/品质上限等）。
        // 渲染失败一律降级，不影响边界正文；game_end 无 room 字段，形态不变。
        try {
            JSONObject room = ev.optJSONObject("room");
            if (room != null && room.optBoolean("ok", false)) {
                int roomId = room.optInt("room_id", 0);
                String nameZh = room.optString("name_zh", "");
                String mode = room.optString("mode", "");
                StringBuilder head = new StringBuilder("\n当前地图：");
                if (roomId > 0) head.append(roomId).append(' ');
                if (nameZh != null && !nameZh.trim().isEmpty()) head.append(nameZh.trim());
                if (mode != null && !mode.trim().isEmpty()) head.append("（").append(mode.trim()).append("）");
                if (head.length() > "\n当前地图：".length()) sb.append(head.toString());
                // 品质上限：按 白→红 顺序读，缺项时写「由服务端开局下发」
                JSONObject cap = room.optJSONObject("quality_cap");
                String capLine = formatQualityLine(cap, new String[]{"白", "绿", "蓝", "紫", "金", "红"});
                sb.append("\n品质上限：").append(capLine == null ? "由服务端开局下发" : capLine);
                // 藏品总数区间 [min, max]
                JSONArray sr = room.optJSONArray("sum_range");
                if (sr != null && sr.length() >= 2) {
                    sb.append("\n藏品总数区间：[").append(sr.optInt(0)).append(", ").append(sr.optInt(1)).append("]");
                }
                // 品质权重（可选）
                JSONObject qw = room.optJSONObject("quality_weight");
                String wLine = formatQualityLine(qw, new String[]{"白", "绿", "蓝", "紫", "金", "红"});
                if (wLine != null) sb.append("\n品质权重：").append(wLine);
                // 缓存跨局未清时明确来源：ocr 为本局左上绿框「地图名」OCR 出的活文字，
                // tool/cache 为 read_map 主动指定；不把上一局地图冒充本局识别结果。
                String roomSource = room.optString("source", "");
                if ("ocr".equals(roomSource)) {
                    sb.append("\n地图来源：本局画面左上绿框「地图名」OCR 识别后查房间真值表");
                } else if ("vision".equals(roomSource)) {
                    sb.append("\n地图来源：AI 识图读左上绿框「地图名」后查房间真值表");
                } else if (roomSource != null && !roomSource.trim().isEmpty()) {
                    sb.append("\n地图来源：由 read_map 主动指定（非本局画面识别），如需更正可再调 read_map");
                }
            } else {
                sb.append("\n当前地图未知");
            }
        } catch (Throwable ignored) {
            // 渲染异常不影响正文
        }
        sb.append("\n该轮上下文已切换，此前轮次的临时判断不再沿用。");
        return sb.toString();
    }

    /** 把六档品质 dict 按给定顺序压成「白15/绿11/…」；入参为空或全缺时返回 null 交由调用方降级。 */
    private static String formatQualityLine(JSONObject q, String[] order) {
        if (q == null) return null;
        StringBuilder b = new StringBuilder();
        for (String k : order) {
            if (!q.has(k) || q.isNull(k)) continue;
            if (b.length() > 0) b.append('/');
            b.append(k).append(q.optInt(k, 0));
        }
        return b.length() > 0 ? b.toString() : null;
    }

    public static boolean isErrorResult(String result) {
        if (result == null) return true;
        String t = result.trim();
        if (t.isEmpty()) return true;
        try {
            JSONObject o = new JSONObject(t);
            if (o.has("ok") && !o.optBoolean("ok", true)) return true;
            if (o.has("status") && "error".equals(o.optString("status", ""))) return true;
        } catch (Throwable ignored) {}
        return t.startsWith("Error") || t.startsWith("Traceback");
    }

    public static String summarize(String result, int maxLen) {
        if (result == null) return "";
        String t = result.replaceAll("\\s+", " ").trim();
        if (t.length() > maxLen) t = t.substring(0, maxLen) + "…";
        return t;
    }
}
