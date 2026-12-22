package com.pixelsight.ai;

import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * X7：任意触摸动作轮询与回执。
 *
 * <p>后台 daemon 线程每 700ms POST /actions/poll {} → {"ok":true,"actions":[{id,action,x1,y1,x2,y2,duration_ms}...]}，
 * 取到动作后 handler.post 到主线程，由 {@link AiAccessibilityService#performTouch(JSONObject)} 派发手势：
 * 无障碍服务未连接（get()==null）时直接 reportResult(id,false)。
 * 回执走 reportResult → 线程安全队列 → 同一轮询线程 POST /actions/ack {id,ok}（绝不在主线程发 HTTP）。
 *
 * <p>字段与 X5/X6 契约逐字对齐，不改名；异常一律静默重试，不刷日志，不影响其他链路。
 * 本文件不复用 AiTools.postJson（private，属 X1 文件范围不动），改为同语义自实现（HttpURLConnection，超时 10000ms）。
 */
public final class AiActionPoller {

    private static final String BRIDGE_BASE = "http://127.0.0.1:8012";
    private static final String PATH_POLL = "/actions/poll";
    private static final String PATH_ACK = "/actions/ack";
    /** Y2/Y3：语义树请求拉取（消费式）与结果回传；与动作通道同线程、同 HTTP 客户端、同超时。 */
    private static final String PATH_NODES_POLL = "/screen/nodes/poll";
    private static final String PATH_NODES_RESULT = "/screen/nodes/result";
    private static final long POLL_INTERVAL_MS = 700L;
    private static final int HTTP_TIMEOUT_MS = 10000;

    /** passiveRunning-style 启停布尔 + 去重：start() 幂等，重复调用不新建线程。 */
    private static volatile boolean passiveRunning = false;
    private static volatile Thread worker = null;

    /** 主线程 Handler：构造时绑定主 Looper，start() 在任何线程调用都安全。 */
    private static final Handler handler = new Handler(Looper.getMainLooper());

    /** 待 ack 队列：reportResult（可能来自 Binder/主线程回调）入队，轮询线程出队发送。 */
    private static final ConcurrentLinkedQueue<Ack> pendingAcks = new ConcurrentLinkedQueue<>();

    /** 已提交派发的动作 id 去重：performTouch 内部回调与 submitted=false 可能双报，同一个 id 只回执一次。 */
    private static final ConcurrentLinkedQueue<String> reportedIds = new ConcurrentLinkedQueue<>();
    private static final int DEDUP_MAX = 128;

    private static final class Ack {
        final String id;
        final boolean ok;

        Ack(String id, boolean ok) {
            this.id = id;
            this.ok = ok;
        }
    }

    private AiActionPoller() {
    }

    /** 幂等启动：已启动/正在启动直接返回；后台 daemon 线程开始轮询。 */
    public static void start() {
        if (AiEnv.isFormal()) return; // 正式包全部走进程内工具，不轮询本机桥
        if (passiveRunning) return;
        synchronized (AiActionPoller.class) {
            if (passiveRunning) return;
            passiveRunning = true;
            Thread t = new Thread(new Runnable() {
                @Override public void run() { loop(); }
            }, "EggyAuctionking-ActionPoll");
            t.setDaemon(true);
            worker = t;
            t.start();
        }
    }

    /**
     * 幂等停止：与 {@link #start()} 同一把锁，避免与幂等 start 竞态。
     * 置 passiveRunning=false、中断 worker、清空回执与去重队列、置 worker=null；
     * 停止后允许再次 start() 重新起轮询线程。异常一律吞掉不外抛。
     */
    public static void stop() {
        if (!passiveRunning && worker == null) return;
        synchronized (AiActionPoller.class) {
            passiveRunning = false;
            Thread t = worker;
            worker = null;
            if (t != null) {
                try { t.interrupt(); } catch (Throwable ignored) {}
            }
            try { pendingAcks.clear(); } catch (Throwable ignored) {}
            try { reportedIds.clear(); } catch (Throwable ignored) {}
        }
    }

    /** 回执入口：可在任意线程调用（Binder 回调、主线程、轮询线程）；入队后由轮询线程 POST，不在主线程发 HTTP。 */
    public static void reportResult(String id, boolean ok) {
        if (id == null || id.isEmpty()) return;
        if (reportedIds.contains(id)) return;
        reportedIds.offer(id);
        while (reportedIds.size() > DEDUP_MAX) reportedIds.poll();
        pendingAcks.offer(new Ack(id, ok));
    }

    private static void loop() {
        while (passiveRunning) {
            try {
                drainAcks();
                pollOnce();
                // Y2：同一轮询线程顺带处理语义树请求，不新增线程
                pollNodesOnce();
            } catch (Throwable ignored) {
                // 静默重试：不刷日志、不退线程
            }
            try {
                Thread.sleep(POLL_INTERVAL_MS);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                passiveRunning = false;
                return;
            }
        }
    }

    private static void pollOnce() {
        String body = post(BRIDGE_BASE + PATH_POLL, "{}");
        if (body == null || body.length() == 0) return;
        JSONObject resp;
        try {
            resp = new JSONObject(body);
        } catch (Throwable t) {
            return;
        }
        if (!resp.optBoolean("ok", false)) return;
        JSONArray actions = resp.optJSONArray("actions");
        if (actions == null || actions.length() == 0) return;
        for (int i = 0; i < actions.length(); i++) {
            JSONObject spec = actions.optJSONObject(i);
            if (spec == null) continue;
            final JSONObject action = spec;
            final String id = action.optString("id", null);
            // 无障碍未连接：不派发，直接回执失败
            if (AiAccessibilityService.get() == null) {
                reportResult(id, false);
                continue;
            }
            // 派发必须切主线程；performTouch 内部按 GestureResultCallback 自行 reportResult
            handler.post(new Runnable() {
                @Override public void run() {
                    try {
                        AiAccessibilityService svc = AiAccessibilityService.get();
                        if (svc == null) {
                            reportResult(id, false);
                        } else {
                            svc.performTouch(action);
                        }
                    } catch (Throwable ignored) {
                        reportResult(id, false);
                    }
                }
            });
        }
    }

    private static void drainAcks() {
        while (true) {
            Ack ack = pendingAcks.poll();
            if (ack == null) break;
            try {
                JSONObject payload = new JSONObject();
                payload.put("id", ack.id);
                payload.put("ok", ack.ok);
                post(BRIDGE_BASE + PATH_ACK, payload.toString());
            } catch (Throwable ignored) {
                // 发送失败静默丢弃：下轮由桥接侧 5s 超时降级返回
            }
        }
    }

    /**
     * Y2：语义树请求拉取与回传，由轮询线程每轮调用（不新增线程）。
     *
     * <p>POST /screen/nodes/poll {} → {"ok":true,"requests":[{"id":"n1","max_nodes":60}]}（消费式，取走即删）；
     * 每个请求调 AiAccessibilityService.get().dumpNodes(maxNodes)（Y1 提供，返回 JSONArray），
     * 服务未连接或异常时 nodes 为空数组；再 POST /screen/nodes/result {"id","ok","nodes"}。
     * 不解析、不缓存节点（注册表在桥接侧），不发 ack；异常一律静默，绝不影响动作轮询与回执链路。
     */
    private static void pollNodesOnce() {
        String body = post(BRIDGE_BASE + PATH_NODES_POLL, "{}");
        if (body == null || body.length() == 0) return;
        JSONObject resp;
        try {
            resp = new JSONObject(body);
        } catch (Throwable t) {
            return;
        }
        if (!resp.optBoolean("ok", false)) return;
        JSONArray requests = resp.optJSONArray("requests");
        if (requests == null || requests.length() == 0) return;
        for (int i = 0; i < requests.length(); i++) {
            JSONObject req = requests.optJSONObject(i);
            if (req == null) continue;
            final String id = req.optString("id", null);
            if (id == null || id.isEmpty()) continue;
            int maxNodes = req.optInt("max_nodes", 60);
            JSONArray nodes = null;
            boolean ok = false;
            try {
                AiAccessibilityService svc = AiAccessibilityService.get();
                if (svc != null) {
                    nodes = svc.dumpNodes(maxNodes);
                }
                if (nodes == null) nodes = new JSONArray();
                ok = true;
            } catch (Throwable ignored) {
                nodes = new JSONArray();
                ok = false;
            }
            try {
                JSONObject payload = new JSONObject();
                payload.put("id", id);
                payload.put("ok", ok);
                payload.put("nodes", nodes);
                post(BRIDGE_BASE + PATH_NODES_RESULT, payload.toString());
            } catch (Throwable ignored) {
                // 回传失败静默丢弃：桥接侧超时降级
            }
        }
    }

    /** 与 AiTools.postJson 同语义的最小 POST：JSON body、超时 10000ms、读字符串；任何异常返回 null。 */
    private static String post(String url, String json) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(HTTP_TIMEOUT_MS);
            conn.setReadTimeout(HTTP_TIMEOUT_MS);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
            OutputStream os = null;
            try {
                os = conn.getOutputStream();
                os.write(bytes);
                os.flush();
            } finally {
                if (os != null) { try { os.close(); } catch (Throwable ignored) {} }
            }
            int code = conn.getResponseCode();
            InputStream stream = code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream();
            if (stream == null) return null;
            try {
                return readStream(stream);
            } finally {
                try { stream.close(); } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (conn != null) { try { conn.disconnect(); } catch (Throwable ignored) {} }
        }
    }

    private static String readStream(InputStream in) {
        try {
            byte[] buf = new byte[4096];
            StringBuilder sb = new StringBuilder();
            int n;
            while ((n = in.read(buf)) > 0) sb.append(new String(buf, 0, n, StandardCharsets.UTF_8));
            return sb.toString().trim();
        } catch (Throwable t) {
            return "";
        }
    }
}
