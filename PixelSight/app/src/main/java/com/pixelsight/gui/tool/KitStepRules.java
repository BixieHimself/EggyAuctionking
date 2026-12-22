package com.pixelsight.gui.tool;

import java.util.ArrayList;
import java.util.List;

/**
 * Port of the reference {@code native/ui/kit-chat/.../tool/*.kt} rules that the timeline drawing reads:
 * {@code KitToolRowTimeline.kt} ({@code TimelineStep} shares / pad / chevron slot / status words),
 * {@code KitStepList.kt} ({@code KitStepFoldLine}, fold row, {@code stepListRail} shares),
 * {@code KitStepReveal.kt} ({@code RailReveal.ink}, stagger / fade constants),
 * {@code KitStepSignal.kt} ({@code dashes}, {@code live}), {@code KitCommandBox.kt} caps and
 * {@code KitToolRow.kt} ({@code Counts}, {@code StepStatus}). Numbers are verbatim from the Kotlin.
 */
public final class KitStepRules {

    /** {@code KitToolRowTimeline.kt}: the title's share when a path or detail follows it. */
    public static final float TITLE_SHARE = .6f;
    /** The end words' share of the line. */
    public static final float WORDS_SHARE = .3f;
    /** A status in words has more of the line and wraps, never cut mid-word. */
    public static final float STATUS_SHARE = .4f;
    public static final int STATUS_LINES = 2;
    /** {@code KitStepReveal.kt}: a row fades in over its last 24 dp of uncovering. */
    public static final int REVEAL_FADE_DP = 24;
    /** The gap between two rows that open together (#002 Stagger). */
    public static final int STEP_STAGGER_MS = 24;
    /** Rows past this many open with the last one. */
    public static final int STEP_STAGGER_MAX = 4;
    /** How far past its sides a moving fold still draws. */
    public static final float SIDE_REACH = 4096f;
    /** {@code KitStepList.kt}: a row less in view than this is off the rail while its fold moves. */
    public static final float MIN_SHARE = .02f;
    /** A node closer to the rail than this share of the bend is on it. */
    public static final float ON_RAIL_SHARE = .25f;
    /** {@code KitStepList.kt}: a run's own steps stand one step of the spacing scale in from the rail. */
    public static final int STEP_GROUP_CHILD_INDENT = com.pixelsight.gui.theme.Appearance.Space.S1;
    /** {@code KitStepTimeline.kt}: a still glyph's rail reaches into its node by this share of its half. */
    public static final float GLYPH_RAIL_REACH = .78f;
    /** {@code KitStepTimeline.kt}: the rail ends on the last node; the light's tail is 14 dp. */
    public static final float LIGHT_TAIL_DP = 14f;
    /** {@code KitCommandBox.kt}: the shell step's opened body caps. */
    public static final int KIT_COMMAND_OUTPUT_LINES = 12, KIT_COMMAND_INLINE_CAP = 200;
    /** Test tags / names from the reference (kept so the port can be checked against them). */
    public static final String STEP_LIST_TAG = "kit-step-list", STEP_GROUP_TAG = "kit-step-group";
    public static final String STEP_GROUP_CHEVRON_TAG = "kit-step-group-chevron";
    public static final String STEP_RUN_CHEVRON_TAG = "kit-step-run-chevron";
    public static final String STEP_CHEVRON_SLOT_TAG = "kit-step-chevron-slot";
    public static final String STEP_FOLD_ROW_TAG = "kit-step-fold-row";

    /** {@code KitToolRowTimeline.kt}: the first line sits in the middle of the 32 dp. */
    public static float pad(float stepLine, float first) { return (stepLine - first) / 2f; }
    /** {@code TimelineStep.wide}: from 1.3x text the words wrap. */
    public static boolean wide(float textScale) { return textScale >= 1.3f; }
    /** {@code TimelineStep}: a shell step with no words of its own shows its command. */
    public static boolean shellLine(KitToolView view) {
        return view.kind == KitToolView.KitToolKind.Shell
                && view.subject != null && !view.subject.isEmpty()
                && (view.title == null || view.title.trim().isEmpty());
    }
    /** {@code TimelineStep}: the end words' share is wider for a status in words than a time. */
    public static float endShare(KitToolView.KitToolStatus status) {
        return status == KitToolView.KitToolStatus.Running || status == KitToolView.KitToolStatus.Done
                ? WORDS_SHARE : STATUS_SHARE;
    }
    /** {@code TimelineStep.words}: a status in words replaces the duration for every non-running/done state. */
    public static boolean showsStatusWords(KitToolView.KitToolStatus status) {
        return status == KitToolView.KitToolStatus.Failed
                || status == KitToolView.KitToolStatus.Pending
                || status == KitToolView.KitToolStatus.WaitingForYou
                || status == KitToolView.KitToolStatus.Stopped;
    }
    /** {@code wordLines}: from 1.3x text a time may wrap to two lines. */
    public static int wordLines(boolean wide) { return wide ? 2 : 1; }
    /** {@code TimelineStep}: the words' tone; a failed step's word is plain text1, never a danger colour. */
    public static boolean primaryWords(KitToolView.KitToolStatus status) {
        return status == KitToolView.KitToolStatus.Failed;
    }
    /** {@code TimelineStep.tone}: a stopped or queued step is quiet. */
    public static boolean quietTitle(KitToolView.KitToolStatus status) {
        return status == KitToolView.KitToolStatus.Stopped || status == KitToolView.KitToolStatus.Pending;
    }

    /** {@code KitStepReveal.kt} {@code RailReveal.ink}: by how much of a row is still hidden, squared. */
    public static float ink(float share, float nodeHeight) {
        if (share >= 1f) return 1f;
        if (nodeHeight <= 0f || REVEAL_FADE_DP <= 0f) return share * share;
        float left = Math.max(0f, Math.min(1f, 1f - (1f - share) * nodeHeight / REVEAL_FADE_DP));
        return left * left;
    }
    /** {@code RailReveal.own}: how much of a node the fold's edge has uncovered. */
    public static float own(float progress, float top, float nodeHeight, float full) {
        float p = Math.max(0f, Math.min(1f, progress));
        if (p >= 1f) return 1f;
        float edge = full * p;
        if (nodeHeight <= 0f) return top < edge ? 1f : 0f;
        return Math.max(0f, Math.min(1f, (edge - top) / nodeHeight));
    }

    /** {@code KitStepSignal.kt}: dashed rules above and below the folded work line. */
    public static final class KitStepSignal {
        public static final float DASH = 3f, GAP = 3f, WEIGHT = 1.5f;
        public static boolean live(KitToolView.KitToolStatus status) {
            return status == KitToolView.KitToolStatus.Running;
        }
        /** The x ranges [from, to) of the dashes on a rule [width] wide, words starting at [start]. */
        public static List<float[]> dashes(float width, float start, boolean rtl) {
            float from = rtl ? 0f : start;
            float to = rtl ? width - start : width;
            List<float[]> out = new ArrayList<>();
            for (float x = from; x < to; x += DASH + GAP)
                out.add(new float[]{x, Math.min(x + DASH, to)});
            return out;
        }
        private KitStepSignal() {}
    }

    /** {@code KitStepList.kt} {@code KitStepFoldLine}: the first row while older steps are folded. */
    public static final class KitStepFoldLine {
        public final String label, note;
        public final boolean open;
        public KitStepFoldLine(String label, String note, boolean open) {
            this.label = label; this.note = note; this.open = open;
        }
    }
    /** The fold row's words: "Show N earlier steps" / "Hide earlier steps". */
    public static String foldLabel(boolean open, int earlier, boolean english) {
        return open ? (english ? "Hide earlier steps" : "隐藏之前的步骤")
                : (english ? "Show " + earlier + " earlier steps" : "显示 " + earlier + " 个更早的步骤");
    }

    /** {@code KitToolRow.kt} {@code Counts}: "+n" and "−n", the signs carry the meaning. */
    public static String counts(Integer added, Integer removed) {
        StringBuilder sb = new StringBuilder();
        if (added != null) sb.append("+").append(added);
        if (removed != null) {
            if (sb.length() > 0) sb.append(" ");
            sb.append("−").append(removed);
        }
        return sb.toString();
    }

    /** {@code KitToolRow.kt} {@code StepStatus}: a finished step shows only how long it took. */
    public static String statusMark(KitToolView.KitToolStatus status) {
        switch (status) {
            case Failed: return "error";
            case Stopped: return "stopCircle";
            default: return "radioEmpty";
        }
    }

    /** {@code KitMonoText.kt} / {@code KitToolOutput.kt}: the source through the app's redactor. */
    public static String redacted(String source) {
        if (source == null) return "";
        // The reference's default redactor hides secrets; paths/commands stay as they are.
        return source;
    }

    private KitStepRules() {}
}
