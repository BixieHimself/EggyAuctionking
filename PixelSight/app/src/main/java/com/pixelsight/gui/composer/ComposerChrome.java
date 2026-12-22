package com.pixelsight.gui.composer;

import com.pixelsight.gui.theme.Appearance;
import com.pixelsight.gui.theme.Argb;

/**
 * Port of the reference {@code native/ui/kit-chat/.../kitchat/composer/*.kt} rules the chat's
 * running composer reads: {@code ComposerGlow.kt} / {@code MovingPart.kt} (the running glow),
 * {@code KitComposerBox.kt} (the pill, the slab, the Stop ring's sizes),
 * {@code KitComposerStatusStrip.kt} (chips / model / Stop strip), {@code KitComposerStop.kt},
 * {@code KitSteerBox.kt} and {@code KitWorkingMark.kt}. Numbers are verbatim from the Kotlin.
 */
public final class ComposerChrome {

    /** {@code KitGlowChoice} (MovingPart.kt): Off / Classic / Soft, on by default and Classic. */
    public enum KitGlowChoice {
        Off, Classic, Soft;
        public static KitGlowChoice of(boolean on, boolean soft) {
            if (!on) return Off;
            return soft ? Soft : Classic;
        }
    }
    /** Only one thing moves around the composer at a time. */
    public enum MovingPart { Glow, StopRing, None }
    public enum GlowDraw { None, Travel, Still, Hairline }

    /** {@code kitComposerSlab()}: Glass on the chat's overlaid bottom block is one slab of glass. */
    public static boolean kitComposerSlab(Appearance.Style style, boolean liquidChrome) {
        return liquidChrome && style == Appearance.Style.Glass;
    }

    /** {@code KitComposerGlowDefaults}: the composer pill's corner. */
    public static final float CORNER = 26f, WIDE_CORNER = 18f;

    /** {@code GlowGeometry} (MovingPart.kt): the ring, halo and wash numbers. */
    public static final class GlowGeometry {
        public static final float CLASSIC_STROKE_DP = 1.6f, HALO_BLUR_DP = 18f, HALO_SPREAD_DP = 1f;
        public static final float SOFT_LINE_DP = 2.2f, SOFT_WASH_DP = 12f, SOFT_WASH_BLUR_DP = 7f;
        public static final float SOFT_LINE_PEAK = .75f, SOFT_WASH_PEAK = .22f, SOFT_CALM_STRENGTH = .5f;
        public static final float HAIRLINE_DP = 1f;
        public static final float HALO_FLOOR = .15f, HALO_CEILING = .35f, HALO_STILL = (HALO_FLOOR + HALO_CEILING) / 2f;
        public static final float CLASSIC_FRAME_PHASE = .57f, SOFT_FRAME_PHASE = .08f;
        private GlowGeometry() {}
    }

    /** {@code GlowColours}: accent and a lighter shade of it, never amber. */
    public static final class GlowColours {
        public static final float CLASSIC_BASE_ALPHA = .28f, SOFT_LOW = .12f;
        public static final float PARTNER_DARK = .55f, PARTNER_LIGHT = .30f;
        public final int primary, partner, base;
        public GlowColours(int primary, int partner) {
            this.primary = primary; this.partner = partner;
            this.base = new Argb(primary).withAlpha(Argb.alpha(primary) / 255f * CLASSIC_BASE_ALPHA);
        }
        /** Flutter's {@code Color.lerp}: straight sRGB channels (Compose's Oklab is NOT used). */
        public static int srgbLerp(int a, int b, float t) { return Argb.lerp(a, b, t); }
        public static GlowColours glowColours(int accent, int text1, boolean dark) {
            return new GlowColours(accent, srgbLerp(accent, text1, dark ? PARTNER_DARK : PARTNER_LIGHT));
        }
        /** Classic sweep: dim ring with one soft highlight brightening into partner over a third of the lap. */
        public int[] classicColors() {
            return new int[]{base, primary, partner, primary, base, base};
        }
        public float[] classicStops() {
            return new float[]{0f, .10f, .18f, .26f, .38f, 1f};
        }
        /** Soft-ring sweep at [share] of the line's peak (the wash is .22/.75 of it). */
        public int[] softColors(float share) {
            float peak = GlowGeometry.SOFT_LINE_PEAK;
            return new int[]{tint(primary, peak * share), tint(partner, peak * share),
                    tint(partner, SOFT_LOW * share), tint(primary, SOFT_LOW * share),
                    tint(primary, peak * share)};
        }
        public float[] softStops() { return new float[]{0f, .30f, .55f, .80f, 1f}; }
        private static int tint(int c, float a) {
            return new Argb(c).withAlpha(Argb.alpha(c) / 255f * a);
        }
    }

    /** {@code GlowPlan}: the resolved look of the glow for one (choice, level, Saver) combination. */
    public static final class GlowPlan {
        public final GlowDraw draw;
        public final boolean soft, halo, loops;
        public final float strength, framePhase;
        public final int lapMillis;
        GlowPlan(GlowDraw draw, boolean soft, float strength, int lapMillis,
                 boolean halo, boolean loops, float framePhase) {
            this.draw = draw; this.soft = soft; this.strength = strength; this.lapMillis = lapMillis;
            this.halo = halo; this.loops = loops; this.framePhase = framePhase;
        }
    }
    /** {@code glowPlan}: Full travels and breathes, Calm a still lit ring, Off nothing, Saver a hairline. */
    public static GlowPlan glowPlan(KitGlowChoice choice, Appearance.MotionLevel level,
                                   boolean saver, boolean stillFrame) {
        boolean soft = choice == KitGlowChoice.Soft;
        int lap = soft ? Appearance.MotionTokens.GLOW_SOFT_LAP : Appearance.MotionTokens.GLOW_CLASSIC_LAP;
        float frame = soft ? GlowGeometry.SOFT_FRAME_PHASE : GlowGeometry.CLASSIC_FRAME_PHASE;
        if (choice == KitGlowChoice.Off) return new GlowPlan(GlowDraw.None, soft, 0f, lap, false, false, frame);
        if (saver) return new GlowPlan(GlowDraw.Hairline, soft, 1f, lap, false, false, frame);
        if (level == Appearance.MotionLevel.Off) return new GlowPlan(GlowDraw.None, soft, 0f, lap, false, false, frame);
        if (level == Appearance.MotionLevel.Calm)
            return new GlowPlan(GlowDraw.Still, soft, soft ? GlowGeometry.SOFT_CALM_STRENGTH : 1f, lap, !soft, false, frame);
        return new GlowPlan(GlowDraw.Travel, soft, 1f, lap, !soft, !stillFrame, frame);
    }
    /** The share of a lap reached after [elapsedMs] at [speed] laps-per-lap-time. */
    public static float lapPhase(long elapsedMs, int lapMillis, float speed) {
        if (lapMillis <= 0 || speed <= 0f) return 0f;
        double laps = (double) elapsedMs * speed / lapMillis;
        return (float) (laps - Math.floor(laps));
    }
    /** Classic halo alpha for a lap phase: .25 - .10 × cos(4π·phase), two breaths per lap. */
    public static float haloAlpha(Float phase) {
        if (phase == null) return GlowGeometry.HALO_STILL;
        return GlowGeometry.HALO_STILL
                - (GlowGeometry.HALO_CEILING - GlowGeometry.HALO_FLOOR) / 2f
                * (float) Math.cos(4f * Math.PI * phase);
    }
    /** A fade's eased progress (Flutter {@code easeOutCubic}) after [elapsedMs] of [durationMs]. */
    public static float fadeProgress(long elapsedMs, float durationMs) {
        if (durationMs <= 0f) return 1f;
        float p = Math.max(0f, Math.min(1f, elapsedMs / durationMs));
        float q = 1f - p;
        return 1f - q*q*q;
    }

    /** {@code ComposerGlow.kt} constants / tags. */
    public static final String GLOW_TAG = "kit-composer-glow";
    public static final float HALO_ROOM_DP = 24f, JOINED_HALO_ROOM_DP = 64f;
    public static final float FULL_TURN = 360f, QUARTER = .25f;
    /** {@code movingPart}: Calm and Off move nothing; only one moving part at a time. */
    public static MovingPart movingPart(Appearance.MotionLevel level, boolean glowOn) {
        if (level != Appearance.MotionLevel.Full) return MovingPart.None;
        return glowOn ? MovingPart.Glow : MovingPart.StopRing;
    }

    /** {@code KitComposerBox.kt}: the visible Send disc (40), the Stop ring's outer size (44). */
    public static final float DISC = 40f, RING = 44f;
    /** {@code FlutterKitTokens.COMPOSER_STOP_SQUARE} = 14, {@code COMPOSER_ACTION_SIZE} = 40. */
    public static final float STOP_SQUARE = 14f, ACTION_SIZE = 40f;
    public static final int COMPOSER_MODEL_MIN_CHARS = 12;
    public static final float COMPOSER_CHAR_DP = 7.2f, COMPOSER_CHIP_FRAME_DP = 58f;
    public static final int COMPOSER_APPROVAL_CHARS = 15, COMPOSER_GAP_DP = 8;
    public static final float ACTIVE_CHIP_TINT = .22f, SLAB_CHIP_TINT = .08f;
    public static final float COMPOSER_CHIP_TAIL_MIN = 96f;
    public static final int COMPOSER_CHIP_WORDS_MAX = 180;
    public static final String COMPOSER_CHIP_FACE_TAG = "kit-composer-chip-face";

    /** {@code KitComposerStatusStrip.kt}: the model chip's least room inside the strip. */
    public static float modelMin(float s3, float glyph, float s2, float s1, float labelWidth) {
        return s3 * 2 + glyph * 2 + s2 + s1 + labelWidth + 1f;
    }
    /** {@code KitComposerStop.kt}: the test handle of the Stop target. */
    public static final String STOP_TAG = "kit-composer-stop";
    /** {@code KitComposerStopRing}: the ring turns on {@code MotionTokens.STOP_RING_LAP}. */
    public static int stopRingLap() { return Appearance.MotionTokens.STOP_RING_LAP; }

    /** {@code KitWorkingMark.kt}: a 270° arc turning on a 16 dp mark, stroke .14 of its size. */
    public static final float WORKING_ARC_SWEEP = 270f, WORKING_FULL_TURN = 360f;
    public static final float WORKING_STROKE_SHARE = .14f, WORKING_SIZE_DP = 16f;

    /** {@code KitSteerBoxRules}: the widget's small composer. */
    public static final class KitSteerBoxRules {
        public static final int MAX_LENGTH = 8000;
        public static final int FIELD_LINES_MIN = 3, FIELD_LINES_MAX = 5;
        public enum Phase { Ready, Dictating, Sending, Sent }
        public static boolean idle(Phase phase, String blockedReason) {
            return phase == Phase.Ready && blockedReason == null;
        }
        public static boolean fieldEnabled(Phase phase, String blockedReason) {
            return idle(phase, blockedReason) || phase == Phase.Dictating;
        }
        public static boolean canSend(Phase phase, String blockedReason, String text) {
            return idle(phase, blockedReason) && text != null && !text.trim().isEmpty();
        }
        public static boolean canClose(Phase phase) { return phase != Phase.Sending; }
        private KitSteerBoxRules() {}
    }

    /** The "Jump to latest" pill stands on the message box (JoinOutline.kt c26): PILL_SINK_DP = 8,
     * REACH_PILL_DP = 56; the running glow follows the one joined body's outline. */
    public static final float PILL_HEIGHT_DP = 32f;
    public static final String JUMP_TAG = "kit-jump-to-latest";

    /* ---- Steering a running turn (docs/design/steering-contract.md, widgets-v2-contract.md) ---- */

    /** {@code steerMode}: steer / afterReply / restart / unknown. Only {@code Steer} may be called steering;
     *  afterReply is OpenCode 1 ("Sends after this reply"), restart is "Stop and send", unknown has no action. */
    public enum SteerMode { Steer, AfterReply, Restart, Unknown }
    /** The copy/state of one steering attempt (the contract's "Plain copy" table). */
    public enum SteerPhase { Idle, Sending, Added, Ended }

    /** 运行态的发送动作就叫「发送」（不再是「加入本轮」）；右边另有一个独立的「停止」。
     *  ChatGPUI / OnyxAgent 等成熟客户端的 composer 都是 send + stop 两个动作并列。 */
    public static final String ADD_TO_TURN_EN = "Send", ADD_TO_TURN_ZH = "发送";
    public static final String STOP_EN = "Stop", STOP_ZH = "停止";
    /** 输入框 placeholder 随回合状态切换（用户指定的三句）。 */
    public static final String HINT_IDLE_EN = "Type a message...", HINT_IDLE_ZH = "输入消息...";
    public static final String HINT_RUNNING_EN = "Guide it while running...", HINT_RUNNING_ZH = "在运行时引导它...";
    public static final String HINT_STOPPED_EN = "Ask the AI...", HINT_STOPPED_ZH = "向 AI 提问...";
    /** Optional explanation: the composer's note line, NOT the field's hint (steer-not-queue QA). */
    public static final String AGENT_READS_EN = "The agent will read this while it works.";
    public static final String AGENT_READS_ZH = "AI 会在执行时读取";
    public static final String SENDING_EN = "Sending...", SENDING_ZH = "发送中…";
    public static final String ADDED_EN = "Added to this turn", ADDED_ZH = "已加入本轮";
    public static final String TURN_ENDED_EN = "That turn has finished. Your message is still here.";
    public static final String TURN_ENDED_ZH = "本轮已结束，你的消息还在这里。";
    public static final String AFTER_REPLY_EN = "Send after this reply", AFTER_REPLY_ZH = "本轮结束后发送";
    public static final String NO_STEER_EN = "This connection can't add to a running turn.";
    public static final String NO_STEER_ZH = "当前连接无法加入正在运行的回合。";
    /** The composer's note line cross-fades ({@code KitSwap}, 150 ms quick pace). */
    public static final int NOTE_FADE_MS = 150;

    /** The owner's name for this feature: guide the agent while its turn runs, so a person who
     *  sees the work going off course does not have to Stop and send a new message. */
    public static final String STEER_NAME_EN = "Guide it while running";
    public static final String STEER_NAME_ZH = "运行时引导它";

    /**
     * Where the steer message goes (owner: "这条消息会查到它最后一次调用工具并成功返回结果，
     * 在它调用工具返回结果之后，也会把这条消息加上，这样 AI 就可以及时收到").
     * It is inserted right AFTER the last tool call that returned a successful result, and never
     * before any tool reply (tool messages must follow their assistant tool_calls in order).
     * -1 = no successful tool result yet: wait for the next step boundary instead of inserting.
     */
    public static int steerInsertIndex(boolean[] toolRole, boolean[] successResult) {
        int lastSuccess = -1, lastTool = -1;
        for (int i = 0; i < toolRole.length; i++) {
            if (toolRole[i]) lastTool = i;
            if (toolRole[i] && successResult[i]) lastSuccess = i;
        }
        if (lastSuccess < 0) return -1;
        return Math.max(lastSuccess + 1, lastTool + 1);
    }

    /** A steer needs a RUNNING turn that is not stopping and still has a step boundary to consume input. */
    public static boolean steerCapable(boolean running, boolean stopped, int round, int maxRounds) {
        return running && !stopped && round < maxRounds;
    }
    /** Resolve the mode honestly: no step boundary left means the runtime's after-reply behaviour,
     *  never labelled steering (the contract's "Steering not available"). */
    public static SteerMode resolveSteerMode(boolean running, boolean stopped, int round, int maxRounds) {
        if (!running || stopped) return SteerMode.Unknown;
        return steerCapable(running, stopped, round, maxRounds) ? SteerMode.Steer : SteerMode.AfterReply;
    }
    /** One send only: idle phase, steer-capable mode, a running turn and a non-empty draft. */
    public static boolean canSteer(SteerMode mode, SteerPhase phase, boolean running,
                                   boolean stopped, int round, int maxRounds, String text) {
        return mode == SteerMode.Steer && phase == SteerPhase.Idle
                && steerCapable(running, stopped, round, maxRounds)
                && text != null && !text.trim().isEmpty();
    }
    /** The note/action words for a phase: Sending prevents duplicate submission; Added never says "Queued". */
    public static String steerCopy(SteerPhase phase, boolean english) {
        switch (phase) {
            case Sending: return english ? SENDING_EN : SENDING_ZH;
            case Added: return english ? ADDED_EN : ADDED_ZH;
            case Ended: return english ? TURN_ENDED_EN : TURN_ENDED_ZH;
            default: return english ? ADD_TO_TURN_EN : ADD_TO_TURN_ZH;
        }
    }
    /** The note line is shown only while a steer-capable turn runs and a draft exists. */
    public static String noteCopy(boolean english) { return english ? AGENT_READS_EN : AGENT_READS_ZH; }

    /** 输入框 placeholder：运行态 / 刚停止 / 空闲（用户指定的三句）。 */
    public static String hintCopy(boolean running, boolean justStopped, boolean english) {
        if (running) return english ? HINT_RUNNING_EN : HINT_RUNNING_ZH;
        if (justStopped) return english ? HINT_STOPPED_EN : HINT_STOPPED_ZH;
        return english ? HINT_IDLE_EN : HINT_IDLE_ZH;
    }
    public static String stopCopy(boolean english) { return english ? STOP_EN : STOP_ZH; }

    /** ChatGPUI / Expo chat-template 的 composer 几何：按钮 34dp / padding 12 / gap 10。
     *  这里是宿主 px 坐标系，按 LOCKED 的 32px 卡片标题同量级取 96px 宽的并列动作按钮。 */
    public static final float ACTION_BUTTON_W = 96f;
    public static final float ACTION_BUTTON_GAP = 12f;

    private ComposerChrome() {}
}
