"""白框格子物品统计：一个接口给出七个品质各有几个、各占几格。

程序传整帧进来，框架按 5.4.2.1.png 白框规定范围裁出格子矩阵，切 10 列 × 8 行。
画面需要滑动才能看全，框架只按当前这一屏能看到的算，不拼整张地图。

彩色品质判定从主包（三分卷合并的 22759 条玩法解包）里的官方品质贴图
实测模板来，不再是拍的色相分段：86×86 小色罩按自身 alpha≈82.8 叠到
unexposed 灰 109 底板后，六品质各有一组 (H,S,V)，按 H 圆周距离 + S/V
加权取最近邻。白档不参与彩色最近邻，走低饱和中性分支（与旧版一致）。
三张标定图（全空图 / 彩色物品图 / 暗色半透明整帧）标准答案逐项不变。

中性/白/未知闸口、UI 高亮装饰闸口、边框切分参数仍来自三张标定图，没动。
换素材或改分辨率时仍需重新标定 CALIB_SIZE 与下方常量。
"""
from __future__ import annotations

import json
from functools import lru_cache
from os import path as ospath

from numpy import (
    arctan2, array, asarray, cos, deg2rad, float32, ndarray, rad2deg,
    sin, stack, uint8,
)
from PIL import Image

from .gameplay import (
    LEGAL_CELL_COUNTS, QUALITIES, fingerprints, grid_bounds, hsv,
)
from .cfgtable import cfg_legal_areas, cfg_legal_shapes

_TEMPLATE_ASSET = ospath.join(
    ospath.dirname(__file__), "assets", "gameplay", "品质模板_主包.json"
)
_COLOR_QUALITIES = ("绿", "蓝", "紫", "金", "红")   # 白走中性分支，不进最近邻


@lru_cache(maxsize=1)
def quality_templates() -> dict:
    """主包品质贴图实测模板，运行时只读资产，不在 Python 里抄数值。"""
    with open(_TEMPLATE_ASSET, encoding="utf-8") as f:
        return json.load(f)


def _nearest_quality(hm: float, sm: float, vm: float) -> str:
    """彩色格 → 六品质里离官方叠后模板最近的一个（白档除外）。

    权重是量纲归一化（90°≈1、ΔS0.167≈1、ΔV0.33≈1），不是标定阈值；
    来源见 assets/gameplay/品质模板_主包.json。
    """
    asset = quality_templates()
    tpl = asset["叠后模板"]
    w = asset["最近邻权重"]
    best, bd = None, 1e18
    for q in _COLOR_QUALITIES:
        th, ts, tv = tpl[q]["H"], tpl[q]["S"], tpl[q]["V"]
        d = (w["wH"] * ((abs(hm - th) % 360.0)
                        if (abs(hm - th) % 360.0) <= 180
                        else 360 - (abs(hm - th) % 360.0)) ** 2
             + w["wS"] * (sm - ts) ** 2
             + w["wV"] * (vm - tv) ** 2) ** 0.5
        if d < bd:
            best, bd = q, d
    return best


CALIB_W, CALIB_H = 445, 368

COLOR_MIN_RATIO = 0.06
UI_DECOR_MAX_VAL = 0.80  # 官方品质罩合成后 V 0.31~0.35；UI 装饰 V 0.9+
WHITE_MIN_VAL = 0.215
UNKNOWN_MIN_VAL = 0.13
NEUTRAL_MAX_SAT = 0.40
CYAN_EDGE_LOOKAHEAD = 2
REFLECTION_COL_RATIO = 0.7
RECT_CUT_MIN_CELLS = 6
INCOMPLETE_MIN_WIDTH = 4

# 边框分割参数 (亮度下限, 饱和度下限, 边界强度阈值)
# 半透明物品没有彩色边框，改走矩形切分，不在此表内
SPLIT_CFG = {
    "白": (0.24, 0.20, 0.24),
    "绿": (0.30, 0.20, 0.44),
    "紫": (0.40, 0.20, 0.32),
    "蓝": (0.35, 0.20, 0.12),
    "金": (0.30, 0.20, 0.30),
    "红": (0.30, 0.20, 0.30),
}


def _classify(hue, sat, val, xs, ys, rows, cols):
    labels = {}
    for i in range(rows):
        for j in range(cols):
            sl = (slice(ys[i] + 3, ys[i + 1] - 3),
                  slice(xs[j] + 3, xs[j + 1] - 3))
            hh, ss, vv = hue[sl], sat[sl], val[sl]
            colored = (ss > 0.40) & (vv > 0.22)
            if colored.mean() > COLOR_MIN_RATIO:
                if float(vv[colored].mean()) > UI_DECOR_MAX_VAL:
                    labels[(i, j)] = "."
                    continue
                ang = deg2rad(hh[colored])
                hm = (rad2deg(arctan2(sin(ang).mean(),
                                            cos(ang).mean())) + 360) % 360
                # 主包官方品质贴图叠板后的 (H,S,V) 模板最近邻，
                # 替掉原来拍的 100/175/235/310/10/60 色相分段。
                q = _nearest_quality(hm, float(ss[colored].mean()),
                                     float(vv[colored].mean()))
            else:
                v, s = float(vv.mean()), float(ss.mean())
                if s < NEUTRAL_MAX_SAT:
                    q = "白" if v > WHITE_MIN_VAL else (
                        "未知" if v > UNKNOWN_MIN_VAL else ".")
                else:
                    q = "."
            labels[(i, j)] = q
    return labels


def _refine(base, rows, cols):
    """返回最终标签 + 由青色边缘改判成未知的格子集合。

    半透明白物品带青蓝调边缘，紧邻未知格时按未知处理。
    彩色物品密集的画面里，孤立的低饱和亮格多为反光，过滤掉。
    """
    lab = dict(base)
    for (i, j) in [p for p in lab if lab[p] == "蓝"]:
        if any(lab.get((i, j + k)) == "未知"
               for k in range(1, CYAN_EDGE_LOOKAHEAD + 1)):
            lab[(i, j)] = "未知"
    recolored = {p for p in lab if lab[p] == "未知" and base[p] == "蓝"}
    if recolored:
        white = {p for p in lab if lab[p] == "白"}
        for p in list(white):
            y, x = p
            nbr = sum(1 for dy, dx in ((1, 0), (-1, 0), (0, 1), (0, -1))
                      if (y + dy, x + dx) in white)
            if x < REFLECTION_COL_RATIO * cols and y > 0 and nbr == 0:
                lab[p] = "."
    return lab, recolored


def _borders(sat, val, xs, ys, vth, sth):
    edge = (sat > sth) & (val > vth)

    def vb(i, j):
        x = xs[j + 1]
        return float(edge[ys[i] + 3:ys[i + 1] - 3,
                          max(0, x - 2):x + 3].mean())

    def hb(i, j):
        y = ys[i + 1]
        return float(edge[max(0, y - 2):y + 3,
                          xs[j] + 3:xs[j + 1] - 3].mean())

    return vb, hb


def _split(seeds, sat, val, xs, ys, vth, sth, th):
    vb, hb = _borders(sat, val, xs, ys, vth, sth)
    seen, out = set(), []
    for seed in seeds:
        if seed in seen:
            continue
        queue, cells = [seed], []
        seen.add(seed)
        while queue:
            y, x = queue.pop()
            cells.append((y, x))
            for dy, dx in ((1, 0), (-1, 0), (0, 1), (0, -1)):
                ny, nx = y + dy, x + dx
                if (ny, nx) not in seeds or (ny, nx) in seen:
                    continue
                strong = (hb(min(y, ny), x) if x == nx
                          else vb(y, min(x, nx)))
                if strong > th:
                    continue
                seen.add((ny, nx))
                queue.append((ny, nx))
        out.append(cells)
    return out


def _components(seeds):
    seen, out = set(), []
    for seed in seeds:
        if seed in seen:
            continue
        queue, cells = [seed], []
        seen.add(seed)
        while queue:
            y, x = queue.pop()
            cells.append((y, x))
            for dy, dx in ((1, 0), (-1, 0), (0, 1), (0, -1)):
                nxt = (y + dy, x + dx)
                if nxt in seeds and nxt not in seen:
                    seen.add(nxt)
                    queue.append(nxt)
        out.append(cells)
    return out


def _is_rect(cells):
    rows = {r for r, _ in cells}
    cols = {c for _, c in cells}
    return len(cells) == len(rows) * len(cols)


def _rect_cut(comp, rows, cols):
    """两个半透明物品贴在一起时，按矩形边界拆成两块。

    半透明块没有彩色边框，格线亮度也几乎一致，只能按形状拆。
    """
    if len(comp) <= RECT_CUT_MIN_CELLS or _is_rect(comp):
        return [comp]
    for k in range(cols - 1):
        left = [p for p in comp if p[1] <= k]
        right = [p for p in comp if p[1] > k]
        if left and right and _is_rect(left) and _is_rect(right):
            return [left, right]
    for k in range(rows - 1):
        up = [p for p in comp if p[0] <= k]
        down = [p for p in comp if p[0] > k]
        if up and down and _is_rect(up) and _is_rect(down):
            return [up, down]
    return [comp]


def _split_to_legal(comp, rows, cols, depth: int = 0):
    """把不在合法占格集合里的大块，按矩形切成合法子块。

    集合是双来源：主资源 691 件还原 CSV（`gameplay.LEGAL_CELL_COUNTS`）
    ∪ 配置表 03312 原文的 12 种占格。两者逐条对撞全等，任一为准都不改数值。
    切不动就原样保留，不丢格子。
    """
    legal = set(LEGAL_CELL_COUNTS) | set(cfg_legal_areas())
    if len(comp) in legal or depth >= 3:
        return [comp]
    for k in range(cols - 1):
        left = [p for p in comp if p[1] <= k]
        right = [p for p in comp if p[1] > k]
        if left and right and _is_rect(left) and _is_rect(right):
            return (_split_to_legal(left, rows, cols, depth + 1)
                    + _split_to_legal(right, rows, cols, depth + 1))
    for k in range(rows - 1):
        up = [p for p in comp if p[0] <= k]
        down = [p for p in comp if p[0] > k]
        if up and down and _is_rect(up) and _is_rect(down):
            return (_split_to_legal(up, rows, cols, depth + 1)
                    + _split_to_legal(down, rows, cols, depth + 1))
    return [comp]


def analyze_grid_items(crop_rgb, rows: int = 8, cols: int = 10,
                       *, no_resize: bool = False,
                       overlay_rows: set[int] | None = None) -> dict:
    """输入白框裁图，输出七个品质的物品个数、各自占几格、是否不完整。

    no_resize=True 供滑动拼接版使用：长图已按 rows×46 排好，不再缩放，
    直接按 rows 等分高度，格线位置与单屏口径一致。

    overlay_rows 是整帧模板匹配判出的轮次横幅浮层所盖住的行号，这些行
    的格子不计入任何品质（浮层不是藏品）。默认 None，旧调用完全不受影响。
    """
    crop = asarray(crop_rgb)
    if crop.ndim == 2:
        crop = stack([crop] * 3, axis=-1)
    if crop.shape[2] == 4:
        crop = crop[:, :, :3]
    if no_resize:
        norm = crop.astype(uint8)
    else:
        norm = array(Image.fromarray(crop.astype(uint8))
                        .resize((CALIB_W, CALIB_H), Image.LANCZOS))
    h, w = norm.shape[:2]
    hue, sat, val = hsv(norm)
    xs, ys = grid_bounds(h, w, rows, cols)
    labels, recolored = _refine(
        _classify(hue, sat, val, xs, ys, rows, cols), rows, cols)
    if overlay_rows:
        for p in list(labels):
            if p[0] in overlay_rows:
                labels[p] = "."

    blocks = {}
    for q, (vth, sth, th) in SPLIT_CFG.items():
        seeds = {p for p in labels if labels[p] == q}
        blocks[q] = _split(seeds, sat, val, xs, ys, vth, sth, th) if seeds else []

    unknown = {p for p in labels if labels[p] == "未知"}
    parts = []
    for comp in _components(unknown):
        for cut in _rect_cut(comp, rows, cols):
            parts.extend(_split_to_legal(cut, rows, cols))
    if recolored:
        parts = [b for b in parts if not all(p in recolored for p in b)]
    blocks["未知"] = parts

    # 合法占格校验只作用于「未知」大块（13 格连片问题）。彩色品质栏的切分
    # 口径挂的是三张标定图标准答案，按「功能不变」底线保持原样，不动。

    blue = []
    for blk in blocks["蓝"]:
        if len(blk) > 2:
            for row in sorted({y for y, _ in blk}):
                blue.append([(y, x) for y, x in blk if y == row])
        else:
            blue.append(blk)
    blocks["蓝"] = blue

    qualities = {}
    total_items = total_cells = 0
    for q in QUALITIES:
        items = []
        for blk in blocks[q]:
            rr = [y for y, _ in blk]
            cc = [x for _, x in blk]
            edges = []
            if min(rr) == 0:
                edges.append("上")
            if max(rr) == rows - 1:
                edges.append("下")
            if min(cc) == 0:
                edges.append("左")
            if max(cc) == cols - 1:
                edges.append("右")
            n = len(blk)
            incomplete = (max(rr) == rows - 1 and len(set(rr)) == 1
                          and len(blk) >= 2 and q == "紫")
            if incomplete and len(set(cc)) >= INCOMPLETE_MIN_WIDTH:
                n *= 2
            items.append({
                "cells": n,
                "visible_cells": len(blk),
                "incomplete": incomplete,
                "edges": edges,
                "box": [min(rr), min(cc), max(rr), max(cc)],
            })
        items.sort(key=lambda d: -d["cells"])
        qualities[q] = {
            "count": len(items),
            "cells_total": sum(it["cells"] for it in items),
            "items": items,
        }
        total_items += len(items)
        total_cells += sum(it["cells"] for it in items)
    return {
        "rows": rows,
        "cols": cols,
        "qualities": qualities,
        "total_items": total_items,
        "total_cells": total_cells,
        "overlay_rows": sorted(overlay_rows or []),
        "official_assets": {
            "quality_mask_hues": sorted(
                round(float(v["dominant_hue_deg"]), 1)
                for k, v in fingerprints().items()
                if "goods_bg_leveL" in k),
            "legal_cell_counts": sorted(LEGAL_CELL_COUNTS),
            "legal_cell_counts_03312": sorted(cfg_legal_areas()),
            "legal_shapes_03312": len(cfg_legal_shapes()),
            "sources_agree": (sorted(cfg_legal_areas())
                              == sorted(LEGAL_CELL_COUNTS)),
            "quality_template_source": "主包 04856-04861 官方小色罩叠 unexposed 灰 109 底板实测",
            "quality_template_hues": {q: quality_templates()["叠后模板"][q]["H"]
                                      for q in _COLOR_QUALITIES + ("白",)},
            "quality_classifier": "官方叠后模板最近邻（H 圆周距离 + S/V 加权）",
            "source": "玩法包还原资产 assets/gameplay/ + 配置表 03312 原文 + 主包品质贴图",
        },
        "note": "按当前这一屏可见范围统计；不完整的按可见格数数，"
                "跨屏大物品另标 incomplete",
    }
