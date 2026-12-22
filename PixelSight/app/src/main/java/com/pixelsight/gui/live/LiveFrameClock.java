package com.pixelsight.gui.live;

/**
 * 逐函数搬运 ref/live/LiveFrameClock.kt。页面所有实时背景共用的一个时钟：
 * 按显示帧步进、30s 无触摸休息、触摸唤醒、app 隐藏/Saver 时 held、加减速平滑、单步最多 0.25s。
 * seconds 只在绘制块里读；这里的决策逻辑是纯代码，测试可直接驱动。
 */
public final class LiveFrameClock {
    public static final long IDLE_AFTER_NANOS = 30_000_000_000L;
    public static final long MAX_STEP_NANOS = 250_000_000L;
    public static final long EASE_IN_NANOS = 900_000_000L;
    public static final long EASE_OUT_NANOS = 1_500_000_000L;
    private static final long NONE = Long.MIN_VALUE;
    private static final long NANOS_PER_SECOND = 1_000_000_000L;

    private final long idleAfterNanos;
    private float seconds;
    private int users;
    private long last = NONE, lastActive = NONE;
    private boolean touched, idle;
    private float level = 1f;
    private boolean held;

    public LiveFrameClock() { this(IDLE_AFTER_NANOS); }
    public LiveFrameClock(long idleAfterNanos) { this.idleAfterNanos = idleAfterNanos; }

    public float seconds() { return seconds; }
    public float speed() { return ease(level); }
    public boolean resting() { return idle; }
    public boolean wantsFrames() { return users > 0 && !held && !idle; }
    public boolean held() { return held; }

    public void setHeld(boolean value) {
        if (held == value) return;
        held = value;
        if (!value) restart();   // 回到前台也算活动：空闲倒计时重新开始
        wake();
    }
    public void acquire() { users++; if (users == 1) restart(); wake(); }
    public void release() { if (users > 0) users--; }
    public void touch() { restart(); wake(); }

    private void restart() {
        touched = true;
        if (idle) {
            idle = false;
            level = 0f;      // 唤醒后从静止重新加速
            last = NONE;      // 休息的时间不计入，时间从停下的地方继续
        }
    }
    private void wake() { /* 宿主调度器据此重新排帧 */ }

    /** 一帧（monotonic nanos）；返回本帧背景时间是否前进。 */
    public boolean frame(long nanos) {
        if (lastActive == NONE || touched) { lastActive = nanos; touched = false; }
        boolean used = users > 0 && !held;
        long quiet = lastActive == NONE ? 0L : nanos - lastActive;
        if (used && quiet >= idleAfterNanos) { idle = true; level = 0f; }
        boolean running = used && !idle;
        boolean steps = running && last != NONE && nanos > last;
        if (!running) {
            last = NONE;
        } else if (last == NONE) {
            last = nanos;
        } else if (steps) {
            long dt = Math.min(nanos - last, MAX_STEP_NANOS);
            float toRest = clamp(((float) (idleAfterNanos - quiet)) / EASE_OUT_NANOS, 0f, 1f);
            float before = ease(level);
            level = clamp(Math.min(toRest, level + ((float) dt) / EASE_IN_NANOS), 0f, 1f);
            seconds += ((before + ease(level)) / 2f) * ((float) dt / NANOS_PER_SECOND);
            last = nanos;
        }
        return steps;
    }

    private static float ease(float x) { return x * x * (3f - 2f * x); }
    private static float clamp(float v, float lo, float hi) { return v < lo ? lo : (v > hi ? hi : v); }
}
