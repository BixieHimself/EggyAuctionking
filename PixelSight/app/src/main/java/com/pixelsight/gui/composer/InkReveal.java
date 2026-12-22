package com.pixelsight.gui.composer;

/**
 * 「水墨晕染式打字」的逐字出场规则（大厂 UI 魔鬼细节 03）：
 * blur(6px) → 0，每字 120ms，相邻错开 30ms，缓动 cubic-bezier(.16,1,.3,1)。
 * 30 < 120，所以下一个字已经开始晕开时上一个还在收墨（图里红蓝条的叠压）。
 */
public final class InkReveal {
    /** 起始模糊半径，随缓动收敛到 0。 */
    public static final float BLUR_START_PX = 6f;
    /** 一个字从模糊到清晰的时间。 */
    public static final float CHAR_MS = 120f;
    /** 相邻两字的错开时间。 */
    public static final float STAGGER_MS = 30f;
    /** cubic-bezier(.16,1,.3,1) 的控制点。 */
    public static final float X1 = .16f, Y1 = 1f, X2 = .3f, Y2 = 1f;

    // ── 逐常量搬运 OnyxAgent letter-stream.tsx 的 ANSWER_LETTER_PACING / useTypewriter ──
    // 来源：reference-src/搬运/OnyxAgent/src/components/assistant-ui/elements/letter-stream.tsx
    // 图的 120ms/字 ≈ baseCps 10（100ms/字）；长文本用它的自适应追赶，不让出字拖成半小时。
    public static final float ANSWER_BASE_CPS = 10f;
    public static final float ANSWER_INITIAL_DELAY_MS = 160f;
    public static final float ANSWER_FINISH_CPS = 320f;
    public static final float ANSWER_TICK_MS = 20f;
    public static final int REVEAL_CACHE_MAX = 128;
    /** useTypewriter: "Huge backlog while LIVE jumps ahead and type out only the last ~600 chars". */
    public static final int JUMP_BACKLOG = 600;
    /** 长文本跳过前面的字，只让尾部按图的节奏晕开；返回提前的时间量（ms）。 */
    public static long jumpAheadMs(int charCount, float speed) {
        int skip = charCount - JUMP_BACKLOG;
        if (skip <= 0) return 0L;
        return Math.round(skip * STAGGER_MS * speed);
    }
    /** useTypewriter tick 的自适应步子：cps = max(baseCps, backlog)，step = max(1, round(cps*tickMs/1000))。 */
    public static int adaptiveStep(int backlog, float cps, float tickMs) {
        return Math.max(1, Math.round(Math.max(cps, backlog) * tickMs / 1000f));
    }

    private InkReveal() {}

    /** 解 cubic-bezier 的 x(t)=x 再返回 y(t)：牛顿迭代 + 二分兜底。 */
    public static float ease(float x) {
        if (x <= 0f) return 0f;
        if (x >= 1f) return 1f;
        float t = x;
        for (int i = 0; i < 8; i++) {
            float xt = bezier(t, X1, X2) - x;
            float d = bezierDeriv(t, X1, X2);
            if (Math.abs(d) < 1e-6f) break;
            float nt = t - xt / d;
            if (nt < 0f || nt > 1f) break;
            t = nt;
            if (Math.abs(xt) < 1e-5f) break;
        }
        // 兜底：二分保证单调精确
        float lo = 0f, hi = 1f;
        for (int i = 0; i < 20; i++) {
            float mid = (lo + hi) / 2f;
            if (bezier(mid, X1, X2) < x) lo = mid; else hi = mid;
        }
        t = (lo + hi) / 2f;
        return bezier(t, Y1, Y2);
    }

    private static float bezier(float t, float a, float b) {
        float u = 1f - t;
        return 3f * u * u * t * a + 3f * u * t * t * b + t * t * t;
    }
    private static float bezierDeriv(float t, float a, float b) {
        float u = 1f - t;
        return 3f * u * u * a + 6f * u * t * (b - a) + 3f * t * t * (1f - b);
    }

    /** 一个字的线性进度（未开始 0，已完成 1）；speed 为时长倍率（Calm 半速 = 2）。 */
    public static float linear(long now, long start, int charIndex, float speed) {
        float denom = CHAR_MS * speed;
        float dt = now - start - charIndex * STAGGER_MS * speed;
        if (dt <= 0f) return 0f;
        if (dt >= denom) return 1f;
        return dt / denom;
    }
    /** 该字的晕染进度（缓动后）：用于 alpha 与 blur。 */
    public static float progress(long now, long start, int charIndex, float speed) {
        return ease(linear(now, start, charIndex, speed));
    }
    /** blur = 6px × (1 − 缓动进度)。 */
    public static float blur(float progress) { return BLUR_START_PX * (1f - progress); }
    /** 整条消息所有字收完墨所需的总时长。 */
    public static long totalMs(int charCount, float speed) {
        return (long) ((Math.max(0, charCount - 1) * STAGGER_MS + CHAR_MS) * speed) + 16L;
    }
}
