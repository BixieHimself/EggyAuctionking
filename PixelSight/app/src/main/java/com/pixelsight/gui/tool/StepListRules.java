package com.pixelsight.gui.tool;

import com.pixelsight.ai.AIChatStore;

import java.util.List;

/**
 * 逐函数搬自完整参考代码的「规则层」，之前只搬了绘制层，AI 聊天的因果全靠猜：
 * <ul>
 * <li>{@code KitStepTimeline.kt} 的 {@code kitWorkIcon(read, searched, listed, edited, ran, fetched, delegated, other)}：
 *     按一段工作里各类工具的数量挑引导图标，数量最大者胜、平局按固定顺序、全 0 为 tools。</li>
 * <li>{@code status/KitStepTree.kt} 的 {@code StepTreeRules.open(children)} / {@code shown()} /
 *     {@code accentSegments()}：展开、折叠、显示上限、trunk 进度色的判定。</li>
 * <li>{@code KitStepReveal.kt} 的 stagger / fade 常量，与 {@code KitStepList.kt} 的 MIN_SHARE、ON_RAIL_SHARE。</li>
 * </ul>
 * 参考里一个「work line」的图标由 {@code KitStepTimeline.iconFor} 的计数决定，不是固定 terminal；
 * 树是 {@code Parallel}（子代理，安静 trunk + 圆角分支）还是 {@code Sequence}（一个 agent 的步骤，S-bend）
 * 由 {@code KitStepGroup} / {@code KitStepList} 决定，不是「连续工具调用 >= 3 就并成一行」。
 */
public final class StepListRules {

    /** {@code StepTreeDims}: 显示上限与深度。 */
    public static final int MAX_SHOWN = 5, MAX_DEPTH = 2;
    /** {@code KitStepReveal.kt}: 行展开的错开节奏与淡入距离。 */
    public static final int STEP_STAGGER_MS = 24, STEP_STAGGER_MAX = 4, REVEAL_FADE_DP = 24;
    /** {@code KitStepList.kt}: 行可见度低于此值不进 rail；离 rail 小于 1/4 bend 视为在同一列。 */
    public static final float MIN_SHARE = .02f, ON_RAIL_SHARE = .25f;

    /** {@code KitTreeStepState}，工程里由 {@code Msg.toolStatus} 映射。 */
    public enum TreeState { NotStarted, Working, NeedsYou, Done, Failed }

    /** {@code AIChatStore.Msg.toolStatus} → {@code KitTreeStepState}。 */
    public static TreeState stateOf(AIChatStore.Msg m) {
        if (m == null) return TreeState.NotStarted;
        String s = m.toolStatus == null ? "" : m.toolStatus;
        if ("running".equals(s) || "queued".equals(s)) return TreeState.Working;
        if ("waiting".equals(s)) return TreeState.NeedsYou;
        if ("error".equals(s)) return TreeState.Failed;
        if ("done".equals(s)) return TreeState.Done;
        return TreeState.NotStarted;
    }

    /** {@code StepTreeRules.open}: 其下任一步 Working / NeedsYou / Failed（含递归）则自动展开，全部 Done 则折叠。 */
    public static boolean open(List<AiState> children) {
        if (children == null) return false;
        for (AiState s : children) {
            if (s.state == TreeState.Working || s.state == TreeState.NeedsYou
                    || s.state == TreeState.Failed) return true;
            if (s.children != null && open(s.children)) return true;
        }
        return false;
    }

    /** 最简的树结点，供 {@link #open} 递归判定。 */
    public static final class AiState {
        public final TreeState state;
        public final List<AiState> children;
        public AiState(TreeState s) { this(s, null); }
        public AiState(TreeState s, List<AiState> c) { state = s; children = c; }
        public static AiState of(AIChatStore.Msg m) { return new AiState(stateOf(m)); }
    }

    /** {@code StepTreeRules.accentSegments}: trunk 的 accent 只到 Done，进入 Working/NeedsYou 后停止。 */
    public static int accentSegments(List<TreeState> states) {
        int n = 0;
        for (int i = 1; i < states.size(); i++) {
            TreeState s = states.get(i);
            if (s == TreeState.Done) { n++; continue; }
            if (s == TreeState.Working || s == TreeState.NeedsYou) return n + 1;
            return n;
        }
        return n;
    }

    /** {@code StepTreeRules.shown}: 超过 5 个按紧急度保留最多 5 个，顺序不变。 */
    public static int[] shownStates(boolean all, List<TreeState> states) {
        int n = states.size();
        int[] out = new int[all || n <= MAX_SHOWN ? n : MAX_SHOWN];
        if (out.length == n) { for (int i = 0; i < n; i++) out[i] = i; return out; }
        // urgency: NeedsYou 0, Failed 1, Working 2, Done 3, NotStarted 4；进度大的优先，最后按原顺序破平局。
        Integer[] idx = new Integer[n]; for (int i = 0; i < n; i++) idx[i] = i;
        java.util.Arrays.sort(idx, (a, b) -> {
            int ua = urgency(states.get(a)), ub = urgency(states.get(b));
            if (ua != ub) return ua - ub;
            return a - b;
        });
        java.util.Set<Integer> keep = new java.util.HashSet<>();
        for (int i = 0; i < out.length; i++) keep.add(idx[i]);
        int k = 0;
        for (int i = 0; i < n; i++) if (keep.contains(i)) out[k++] = i;
        return out;
    }
    private static int urgency(TreeState s) {
        switch (s) {
            case NeedsYou: return 0;
            case Failed: return 1;
            case Working: return 2;
            case Done: return 3;
            default: return 4;
        }
    }

    /** {@code KitStepTimeline.kt:211 kitWorkIcon} 的八个计数，顺序即平局优先级。 */
    public static final class Tally {
        public int edited, ran, fetched, delegated, searched, read, listed, other;
        public int[] counts() {
            return new int[]{edited, ran, fetched, delegated, searched, read, listed, other};
        }
    }
    /** 对应上面八个计数的引导图标（参考里的 KitIcons 名）。 */
    private static final String[] GLYPHS = {
        "editNote", "terminal", "globe", "agent", "search", "fileText", "folderOpen", "tools"
    };

    /** 把一段步骤按 {@code KitToolView.kindOf} 归入 {@code kitWorkIcon} 的八类计数。 */
    public static Tally tally(List<AIChatStore.Msg> msgs) {
        Tally t = new Tally();
        if (msgs == null) return t;
        for (AIChatStore.Msg m : msgs) {
            if (m == null) continue;
            KitToolView.KitToolKind k = KitToolView.kindOf(m.toolName);
            switch (k) {
                case Edit: case Write: case Patch: t.edited++; break;
                case Shell: t.ran++; break;
                case WebFetch: t.fetched++; break;
                case SubAgent: t.delegated++; break;
                case Search: t.searched++; break;
                case Read: t.read++; break;
                case List: t.listed++; break;
                default: t.other++; break;
            }
        }
        return t;
    }

    /** {@code kitWorkIcon}: 最大计数胜，平局靠 {@link #GLYPHS} 的顺序（先者胜），全 0 为 tools。 */
    public static String kitWorkIcon(Tally t) {
        if (t == null) return "tools";
        int[] c = t.counts();
        int best = 0;
        for (int i = 1; i < c.length; i++) if (c[i] > c[best]) best = i;
        return c[best] == 0 ? "tools" : GLYPHS[best];
    }

    private StepListRules() {}
}
