"""格子视野滑动拼接。

白框视口固定 8 行，地图可向下延伸。read_grid_items() 调一次，框架自己
发滑动指令、收帧、拼接、识别，判断程序不参与滑动过程。

位移求解不再自己写模板匹配：直接用搬运自
xudaniel/scroll-screenshot-stitcher (MIT) 的匹配内核，见
grid_stitch_vendor.py。它用 6 带边缘描述符 + 垂直高通 + MAD 归一化、
FFT NCC 全候选、分离次优、全分辨率 NCC 精修，最后按 similarity 与
distinct_margin 两道阈值 fail-closed。技能弹窗帧与干净帧的 similarity
只有 0.649，低于原项目默认的 0.82，直接拒绝，不会再拼出并不存在的
7 行 / 130 格；真实 1~5 行位移的 similarity 是 0.968~0.988。

本文件只保留三件本项目特有的事：整格量化、帧间投票求绝对 top、
按 top 覆盖式贴成长图。长图再交给 analyze_grid_items 出七品质统计。
"""
from __future__ import annotations

from collections import Counter, defaultdict
from dataclasses import dataclass, field

from numpy import (argsort, asarray, clip, float32, median, ndarray,
                   percentile, stack, uint8, zeros)
from numpy import abs as np_abs
from PIL import Image

from .grid_stitch_vendor import (
    fft_normalized_cross_correlation, match_shift,
    select_distinct_candidates,
)

CELL_COLS = 10
CELL_MIN_OVERLAP = 3
CELL_MIN_SIMILARITY = 0.70
CELL_MIN_MARGIN = 0.01

VIEW_W, VIEW_H, CELL_H = 445, 368, 46
ROWS_PER_VIEW = 8
MAX_SHIFT_ROWS = 5


@dataclass
class StitchResult:
    long_rgb: ndarray
    rows: int
    used: int
    tops: list[int | None]
    warnings: list[str] = field(default_factory=list)


def _norm(rgb: ndarray) -> ndarray:
    a = asarray(rgb)
    if a.ndim == 2:
        a = stack([a] * 3, axis=-1)
    if a.shape[2] == 4:
        a = a[:, :, :3]
    im = Image.fromarray(a.astype(uint8))
    if im.size != (VIEW_W, VIEW_H):
        im = im.resize((VIEW_W, VIEW_H), Image.LANCZOS)
    return asarray(im).astype(uint8)


def masked_delta(a: ndarray, b: ndarray) -> float:
    """两帧画面平均绝对差，只作诊断，不参与「有没有滚动」的判定。

    之前拿它当判据吃过亏：技能弹窗让画面差 25.7，看着像滚动，
    其实两屏内容完全没动。现在判定只看 vendor 的匹配置信度。
    """
    va, vb = _norm(a).astype(float), _norm(b).astype(float)
    return float(np_abs(va - vb).mean())


def _cell_descriptor(rgb: ndarray) -> ndarray:
    """把一屏切成 8 行 × 10 列，每行取每格 RGB 均值与方差当指纹。

    格子吸附式滚动里，所有元素都贴在 46px 网格上，整格平移后网格线
    完全重合，像素级匹配（搬来的 vendor 内核）会判 0；但「哪几行有东西」
    会跟着滚。这个描述符就是让 vendor 的 FFT NCC 作用在格内容行序列上。
    垂直中值/MAD 归一化照搬 row_descriptor 的思路，抗整体亮度漂移。
    """
    v = _norm(rgb).astype(float32)
    feats = []
    for r in range(ROWS_PER_VIEW):
        row = []
        for c in range(CELL_COLS):
            x0, x1 = round(c * VIEW_W / CELL_COLS), round((c + 1) * VIEW_W / CELL_COLS)
            cell = v[r * CELL_H:(r + 1) * CELL_H, x0:x1]
            row += list(cell.mean((0, 1))) + [float(cell.std())]
        feats.append(row)
    d = asarray(feats, dtype=float32)
    med = median(d, axis=0, keepdims=True)
    mad = median(np_abs(d - med), axis=0, keepdims=True)
    return clip((d - med) / (1.4826 * mad + 1e-3), -6, 6).astype(float32)


def cell_match_shift(a: ndarray, b: ndarray) -> tuple[int, float, float, bool]:
    """格内容行序列的重叠位移，返回 (行数, similarity, margin, accepted)。

    直接复用搬来的 fft_normalized_cross_correlation / select_distinct_candidates
    与同一套 fail-closed 阈值；只是把输入从像素边缘描述符换成格内容指纹。
    正数表示 b 相对 a 向下滚；往复滑动正反各算一次。
    """
    da, db = _cell_descriptor(a), _cell_descriptor(b)

    def one_way(first, second):
        lags, scores = fft_normalized_cross_correlation(
            first, second, min_overlap=CELL_MIN_OVERLAP,
            max_overlap=ROWS_PER_VIEW)
        cands = select_distinct_candidates(lags, scores, count=3, separation=1)
        if not cands:
            return 0.0, 0.0, 0
        lag, score = cands[0]
        second_best = next((s for l, s in cands[1:] if abs(l - lag) > 1), 0.0)
        return float(score), float(score - second_best), int(lag)

    sim, margin, lag = one_way(da, db)
    sign = 1
    if sim < CELL_MIN_SIMILARITY or margin < CELL_MIN_MARGIN or lag <= 0:
        bsim, bmargin, blag = one_way(db, da)
        if bsim > sim:
            sim, margin, lag, sign = bsim, bmargin, blag, -1
    accepted = bool(sim >= CELL_MIN_SIMILARITY
                    and margin >= CELL_MIN_MARGIN and lag > 0)
    rows = sign * lag if accepted else 0
    if accepted and abs(rows) > MAX_SHIFT_ROWS:
        return 0, sim, margin, False
    return rows, sim, margin, accepted


def masked_shift(a: ndarray, b: ndarray) -> tuple[int, float, bool]:
    """返回 (整格行数, similarity, accepted)。

    两种滚动都要能接：格子吸附式（元素贴网格，像素平移看不出来）走格内容
    行序列；真实像素平移走搬来的 vendor 内核。两者都 fail-closed，
    只取被接受的那个；都接受时优先格内容模式（本框架是格子场景）。
    """
    va, vb = _norm(a), _norm(b)
    vrows, vsim, _vmargin, vaccepted = match_shift(va, vb, CELL_H)
    if vaccepted and abs(vrows) > MAX_SHIFT_ROWS:
        vaccepted, vrows = False, 0
    crows, csim, _cmargin, caccepted = cell_match_shift(va, vb)
    if caccepted:
        return crows, csim, True
    if vaccepted:
        return vrows, vsim, True
    return 0, max(vsim, csim), False


def _pair_shift(a: ndarray, b: ndarray) -> tuple[int, float, bool]:
    return masked_shift(a, b)


def _edges(views: list[ndarray], step_rows: int | None):
    """相邻帧两两配对，再补每帧与首帧的配对；只保留可信边。"""
    n = len(views)
    pairs = [(i, i + 1) for i in range(n - 1)]
    pairs += [(0, j) for j in range(2, n)]
    out = []
    for i, j in pairs:
        s, sim, accepted = _pair_shift(views[i], views[j])
        if not accepted or s == 0 or abs(s) > MAX_SHIFT_ROWS:
            continue
        if step_rows is not None and abs(s) != step_rows:
            continue
        out.append((i, j, s))
    return out


def _vote_tops(edges, n: int) -> tuple[dict[int, int], list[str]]:
    """多路径投票求每帧绝对 top，冲突取多数，孤立帧丢弃。"""
    cands: dict[int, list[int]] = defaultdict(list)
    degree: dict[int, int] = defaultdict(int)
    for i, j, _ in edges:
        degree[i] += 1
        degree[j] += 1
    if not degree:
        return {0: 0}, [f"{n} 帧两两均无高置信重叠，只保留首帧"]
    anchor = max(degree, key=lambda k: degree[k])
    cands[anchor].append(0)
    resolved: dict[int, int] = {}
    warnings: list[str] = []
    for _ in range(n + 1):
        for i, j, s in edges:
            if i in resolved:
                cands[j].append(resolved[i] + s)
            if j in resolved:
                cands[i].append(resolved[j] - s)
        fresh = {}
        for k, vals in cands.items():
            if k in resolved:
                continue
            if vals:
                fresh[k] = Counter(vals).most_common(1)[0][0]
        if not fresh:
            break
        resolved.update(fresh)
    for i, j, s in edges:
        if i in resolved and j in resolved and resolved[j] != resolved[i] + s:
            warnings.append(f"帧{i}→帧{j} 位移与投票结果不一致，已按多数裁定")
    if len(resolved) < n:
        warnings.append(f"{n - len(resolved)} 帧无可信重叠，已丢弃")
    return resolved, warnings


def stitch_views(frames, *, step_rows: int | None = None) -> StitchResult:
    """把若干白框视口帧拼成完整长图。

    frames 顺序任意、可往复、可重复；相邻两屏需至少重叠 2 行。
    step_rows 给定时只接受该整数步长的位移，用于周期性暗格消歧。
    """
    views = [_norm(f) for f in frames]
    if not views:
        empty = zeros((ROWS_PER_VIEW * CELL_H, VIEW_W, 3), uint8)
        return StitchResult(empty, ROWS_PER_VIEW, 0, [], ["没有收到任何帧"])
    edges = _edges(views, step_rows)
    tops_map, warnings = _vote_tops(edges, len(views))
    if not tops_map:
        empty = zeros((ROWS_PER_VIEW * CELL_H, VIEW_W, 3), uint8)
        return StitchResult(empty, ROWS_PER_VIEW, 0,
                            [None] * len(views), warnings + ["无可信位移"])
    lo = min(tops_map.values())
    tops = [tops_map.get(i) for i in range(len(views))]
    norm_tops = {i: t - lo for i, t in tops_map.items()}
    rows = max(norm_tops.values()) + ROWS_PER_VIEW
    long = zeros((rows * CELL_H, VIEW_W, 3), uint8)
    for i, t in sorted(norm_tops.items(), key=lambda kv: -kv[1]):
        y = t * CELL_H
        long[y:y + VIEW_H] = views[i]
    return StitchResult(long, rows, len(tops_map),
                        [None if t is None else t - lo for t in tops],
                        warnings)


def closed_grid(rgb: ndarray, cols: int = 10) -> tuple[int, int, int]:
    """数图里实际闭合的格子，返回 (格数, 闭合行数, 闭合列数)。

    用户能数到的是「有四条边的格子」，不是按 rows×cols 算出来的位置数。
    按 rows*CELL_H 硬裁会把最后一行的底边格线切掉，那一整行不闭合，
    视觉上就少 cols 个格子：SVID 实测 6 行裁 276 只剩 5 行闭合 = 50 格，
    裁到 280 含第 7 条横线才是 6 行闭合 = 60 格。
    """
    g = _norm(rgb).mean(2).astype(float)

    def peaks(v):
        thr = float(percentile(v, 78))
        out: list[int] = []
        for i in argsort(v)[::-1]:
            i = int(i)
            if v[i] < thr:
                break
            if all(abs(i - j) > 28 for j in out):
                out.append(i)
            if len(out) >= 18:
                break
        return sorted(out)

    xs = peaks(np_abs(g[:, 1:] - g[:, :-1]).mean(0))
    ys = peaks(np_abs(g[1:, :] - g[:-1, :]).mean(1))
    r, c = max(0, len(ys) - 1), max(0, len(xs) - 1)
    return r * c, r, c


GRID_LINE_MARGIN = 4  # 裁图时保留最后一行底边格线，别把闭合行切没
