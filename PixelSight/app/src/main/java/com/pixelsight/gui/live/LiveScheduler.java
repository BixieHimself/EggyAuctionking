package com.pixelsight.gui.live;

import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * KitLiveBackground.kt + LiveShaderLayer.kt + LiveFrameClock.kt + rememberLiveTime 的宿主侧完整投影。
 *
 * 参考的关键性能契约（c2-performance 2026-11-15）：
 * - 背景最多 LIVE_LOOK_FPS=15 步/秒，绝不与显示帧（60/90/120Hz）同频；
 * - time 只在 draw block 里读，clock step 只重录背景那一层，页面内容不重绘；Java Canvas 无独立 layer，
 *   就把 shader 的逐像素计算放到后台线程，主线程 onDraw 只做一次 drawBitmap（等价于「内容不重绘」）；
 * - ShaderFrame key 命中缓存就不重算，reducedResolution 的半分辨率照 LiveResolution.of；
 * - 30s 无触摸时钟休息、触摸唤醒、app 隐藏 held、Calm/Off/Saver/测试截图主机只显示一张 still frame，
 *   静止时零调度、零计算。
 */
public final class LiveScheduler {
    public static final int LIVE_LOOK_FPS = 15;
    public static final int GLASS_PICTURE_FPS = LIVE_LOOK_FPS;
    public static final float STILL_SECONDS = 40f;
    private static final long STEP_MS = 1000L / LIVE_LOOK_FPS;

    public final LiveFrameClock clock = new LiveFrameClock();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable request;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "EggyAuctionking-Live-Frame"); t.setDaemon(true); return t;
    });

    private static final class Job {
        final String key, id;
        final RectF dst;
        final float density, time, intensity;
        final boolean dark;
        final int ground, accent, partner, glow, ink;
        Job(String key, String id, RectF dst, float density, float time, float intensity,
            boolean dark, int ground, int accent, int partner, int glow, int ink) {
            this.key = key; this.id = id; this.dst = new RectF(dst);
            this.density = density; this.time = time; this.intensity = intensity;
            this.dark = dark; this.ground = ground; this.accent = accent;
            this.partner = partner; this.glow = glow; this.ink = ink;
        }
    }
    private Job latestJob;
    private boolean workerBusy;

    private volatile boolean animates, ticking, stillFrameHost;
    private volatile String lastKey;
    private long lastTickNanos;

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            ticking = false;
            long now = System.nanoTime();
            if (lastTickNanos == 0L) lastTickNanos = now;
            clock.frame(now);
            lastTickNanos = now;
            if (animates && !stillFrameHost && clock.wantsFrames()) {
                request.run();                 // 新的一帧到了，请求重绘（只 blit 缓存）
                schedule();
            }
        }
    };

    public LiveScheduler(Runnable requestDraw) { this.request = requestDraw; }

    /** 参考：测试和截图主机只定格一张 still frame，时钟不跑。 */
    public void setStillFrameHost(boolean v) { stillFrameHost = v; }

    /** KitLiveBackground: animates = motion.ambientLoops && (plate != null || render == Shader)。 */
    public void setAnimated(boolean v) {
        if (animates == v) return;
        animates = v;
        if (v) { clock.acquire(); schedule(); }
        else { clock.release(); stop(); }
    }
    public void touch() { clock.touch(); if (animates && !stillFrameHost) schedule(); }
    public void setHeld(boolean v) {
        clock.setHeld(v);
        if (v) stop();
        else if (animates && !stillFrameHost) schedule();
    }

    /** rememberLiveTime：动画时按 fps 步进 + STILL_SECONDS；否则定格 STILL_SECONDS。 */
    public float time() {
        if (!animates || stillFrameHost || !clock.wantsFrames()) return STILL_SECONDS;
        return STILL_SECONDS + (float) Math.floor(clock.seconds() * LIVE_LOOK_FPS) / LIVE_LOOK_FPS;
    }

    /** 幂等地按 15fps 排下一帧；绝不跟随 postInvalidateOnAnimation 的显示帧率。 */
    public void schedule() {
        if (ticking || !animates || stillFrameHost || !clock.wantsFrames()) return;
        ticking = true;
        handler.postDelayed(tick, STEP_MS);
    }
    private void stop() {
        ticking = false;
        handler.removeCallbacks(tick);
    }

    /** 提交一帧的后台计算；只保留最新请求，旧帧不会反复顶掉新帧。 */
    public void prepare(final String key, final String id, final RectF dst, final float density,
                        final float time, final float intensity, final boolean dark,
                        final int ground, final int accent, final int partner,
                        final int glow, final int ink) {
        lastKey = key;
        if (LiveLooks.cached(key)) {
            synchronized (this) { latestJob = null; }
            return;
        }
        synchronized (this) {
            latestJob = new Job(key, id, dst, density, time, intensity, dark,
                    ground, accent, partner, glow, ink);
            if (workerBusy) return;
            workerBusy = true;
        }
        worker.execute(this::drainJobs);
    }

    private void drainJobs() {
        for (;;) {
            Job j;
            synchronized (this) {
                j = latestJob;
                latestJob = null;
                if (j == null) { workerBusy = false; return; }
            }
            try {
                if (!LiveLooks.cached(j.key)) {
                    LiveLooks.compute(j.key, j.id, j.dst, j.density, j.time, j.intensity, j.dark,
                            j.ground, j.accent, j.partner, j.glow, j.ink);
                }
            } catch (Throwable ignored) {}
            handler.post(request);
        }
    }

    /** 当前应显示的帧 key（供测试/诊断）。 */
    public String lastKey() { return lastKey; }
    public boolean computing() {
        synchronized (this) { return workerBusy; }
    }
}
