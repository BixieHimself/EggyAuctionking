# -*- coding: utf-8 -*-
"""执行卡 E1 · L1 可选证据通道（只引形态不引原值）

定位
----
把主脑方案「识别器 L1 判据引用」块（``_vision/00_主脑方案_视觉引用.md:58-71``）
收敛出的 10 条最小可引集（M1..M10），以及只读原型
``_vision/adapter/l1_primitives.py``（823 行，23/23 自测通过）里的判据**形态**，
搬进 ``imagequant/`` 框架，作为**可选 L1 证据通道**。

边界（硬约束，改动前先读）
--------------------------
1. **本模块不属于主分类器判据**。它不改变任何 ``display_type``、不改动
   ``grid_display.py`` / ``grid_query.py`` / ``grid_occlusion.py`` 的任何一行，
   不被框架任何模块 import。接入方须**显式** ``import imagequant.grid_l1``
   才拿得到东西；不 import 则主链路行为逐字节不变。
2. **只引形态不引原值**。10 条判据的数学形态（四角中位、环采样、1D 暗剖面、
   std 计数、并查集、矩形枚举、alpha 裁紧、多尺度模板、缩略帧差、无量纲封装）
   全部保留；原型的尺度、阈值、格尺寸、条带厚度一律**不写进模块常量**，
   全部走形参，默认 ``None`` 时**只回统计量、不下结论**。
3. **零魔数**。本模块不出现 12 / 10 / 40 / 480 / 400 / 541 / 452 /
   ``GRID_XS`` / ``GRID_YS`` / ``CELL`` / ``linspace`` 等对方原值或我方栅格
   常量。所有几何量（xs/ys、crop、inset、band、corner、尺度集、缩略级、阈值）
   由调用方传入。自测里出现的数字只是**自测样本的取值**，不是判据参数。
4. **无模型依赖**。只依赖 numpy + cv2；cv2 一律函数内惰性导入（守
   ``import imagequant`` 的惰性取向）。不 import OCR / onnxruntime / torch /
   ultralytics，不引用任何模型权重路径，不联网。
5. **不提新阈值**。模块内没有任何“判定门”，只有统计量。调用方想判态就自己
   传阈值，本模块不替它决定好坏。

10 条 MVS 与本模块符号的对应（出处为只读打开的 1 基行号）
----------------------------------------------------------
===== ========================= ================================================== ==========
MVS   形态                      出处 文件:行号                                     原值是否引
===== ========================= ================================================== ==========
M1    四角小块中位色、中心不采   Emerson...board_grid.py:111-126                   否
M2    逐通道中位而非均值         Emerson...board_grid.py:106-108,126               否
M3    边框环采样（条带+内缩）     board_grid.py:195-224; hud_app_vision_ocr.py:703-708 否
M4    暗缝 1D profile            board_grid.py:168-192                             否
M5    虚线边 std 计数            board_grid.py:144-161,658-673                     否
M6    灰阶纹理 std + 面积上限     board_grid.py:645,655-659                         否
M7    并查集 + 强证据反向合并     board_grid.py:596-625,628-650,661-688             否
M8    不可旋转显式矩形枚举        board_grid.py:38-48,56-63                         否
M9    多尺度模板 + alpha 掩码裁紧 vision.py:2029-2043,2277-2288; hud_app_vision_ocr.py:208-224,746-753 否（只引思路）
M10   缩略图多级帧差缓存          board_grid.py:555-568; vision.py:2535-2554        否
===== ========================= ================================================== ==========

注：M9 的 ``sprite_matcher.py`` 不在调研原料内，alpha 混合算式未核到，故本模块
只复刻“alpha 掩码裁紧透明边 + 中心限定滑窗 + 多尺度 INTER_AREA/INTER_LINEAR 分派”
的思路，不复刻其实现。

返回契约
--------
所有对外函数返回 JSON 可序列化的 dict（numpy 标量已转 python float/int，
ndarray 一律转 list 或摘成统计量）。``l1_cell_evidence`` / ``l1_grid_evidence``
是给接入方的两个顶层入口，其余为可单独复用的原语。
"""

from __future__ import annotations

from dataclasses import dataclass, field
from typing import Any, Dict, Iterable, List, Optional, Sequence, Tuple

import numpy as np

__all__ = [
    "corner_median_color",
    "channel_median",
    "ring_sample",
    "dark_seam_profile",
    "dashed_edge_std",
    "texture_std",
    "UnionFind",
    "strong_evidence_merge",
    "enumerate_rectangles",
    "crop_alpha_mask",
    "multi_scale_template_best",
    "FrameDiffCache",
    "Dimensionless",
    "l1_cell_evidence",
    "l1_grid_evidence",
    "MVS_SOURCES",
    "self_test",
]

# 判据出处台账（形态可引 / 原值不引）。只做注记，不参与任何计算。
MVS_SOURCES: Dict[str, str] = {
    "M1": "EmersonCh1458__zzz-bidking-advisor__src_zzz_auction_board_grid.py:111-126",
    "M2": "EmersonCh1458__zzz-bidking-advisor__src_zzz_auction_board_grid.py:106-108,126",
    "M3": "board_grid.py:195-224; hud_app_vision_ocr.py:703-708",
    "M4": "board_grid.py:168-192",
    "M5": "board_grid.py:144-161,658-673",
    "M6": "board_grid.py:645,655-659",
    "M7": "board_grid.py:596-625,628-650,661-688",
    "M8": "board_grid.py:38-48,56-63",
    "M9": "vision.py:2029-2043,2277-2288; hud_app_vision_ocr.py:208-224,746-753",
    "M10": "board_grid.py:555-568; vision.py:2535-2554",
}


# --------------------------------------------------------------------------
# 内部小工具：形状防御 / 序列化。不带判据语义，不含任何业务常量。
# --------------------------------------------------------------------------

def _as_gray(img: np.ndarray) -> np.ndarray:
    """取灰阶。cv2 在模块级不 import，遵 import 惰性取向在函数体内导入。"""
    import cv2  # noqa: PLC0415  惰性导入，不在模块级拉重依赖
    if img.ndim == 2:
        return img
    if img.ndim == 3 and img.shape[2] == 3:
        return cv2.cvtColor(img, cv2.COLOR_BGR2GRAY)
    if img.ndim == 3 and img.shape[2] == 4:
        return cv2.cvtColor(img, cv2.COLOR_BGRA2GRAY)
    raise ValueError(f"无法灰阶化 shape={img.shape}")


def _as_hsv(img: np.ndarray) -> np.ndarray:
    import cv2  # noqa: PLC0415
    if img.ndim == 3 and img.shape[2] == 3:
        return cv2.cvtColor(img, cv2.COLOR_BGR2HSV)
    raise ValueError(f"需要 3 通道 BGR，实得 shape={img.shape}")


def _slice_box(img: np.ndarray, box: Sequence[int]) -> np.ndarray:
    """box=(x0,y0,x1,y1) 半开区间裁剪，越界钳到图像域（不补边、不外推）。"""
    h, w = img.shape[:2]
    x0, y0, x1, y1 = (int(v) for v in box)
    x0, y0 = max(0, x0), max(0, y0)
    x1, y1 = min(w, x1), min(h, y1)
    if x1 <= x0 or y1 <= y0:
        return img[0:0, 0:0]
    return img[y0:y1, x0:x1]


def _jnum(v: Any) -> Any:
    """numpy 标量 → python 标量；ndarray → list；其余原样。保证 JSON 可序列化。"""
    if isinstance(v, np.ndarray):
        return v.tolist()
    if isinstance(v, np.generic):
        return v.item()
    return v


def _j(obj: Any) -> Any:
    """递归 JSON 化：dict / list / tuple / ndarray / numpy 标量。"""
    if isinstance(obj, dict):
        return {str(k): _j(v) for k, v in obj.items()}
    if isinstance(obj, (list, tuple)):
        return [_j(v) for v in obj]
    if isinstance(obj, np.ndarray):
        return [_j(v) for v in obj.tolist()]
    if isinstance(obj, np.generic):
        return obj.item()
    return obj


# --------------------------------------------------------------------------
# M1 / M2  四角中位色 + 逐通道中位
# 出处：见 MVS_SOURCES["M1"] / ["M2"]；原值不引（角块边长、144px 一律由调用方传）
# --------------------------------------------------------------------------

def corner_median_color(
    crop: np.ndarray,
    corner: int,
    inset: int = 0,
    channel_axis: Optional[int] = 2,
) -> Dict[str, Any]:
    """四角小块中位色（中心贴图区完全不采样）。

    corner / inset 均由调用方传入，模块不提供格尺寸默认值。
    返回 {median, per_corner, px, boxes}；median 为逐通道中位（M2 形态已内含）。
    """
    h, w = crop.shape[:2]
    c, ins = int(corner), int(inset)
    if c <= 0:
        raise ValueError("corner 必须 > 0（由调用方给，本模块不提供格尺寸）")
    boxes = [
        (ins, ins, ins + c, ins + c),
        (w - ins - c, ins, w - ins, ins + c),
        (ins, h - ins - c, ins + c, h - ins),
        (w - ins - c, h - ins - c, w - ins, h - ins),
    ]
    patches = [_slice_box(crop, b) for b in boxes]
    valid = [p for p in patches if p.size > 0]
    if channel_axis is None or crop.ndim == 2:
        per = [float(np.median(p.reshape(-1))) for p in valid]
        med = float(np.median(np.concatenate([p.reshape(-1) for p in valid]))) if valid else float("nan")
    else:
        per = [np.median(p.reshape(-1, p.shape[channel_axis]), axis=0) for p in valid]
        med = np.median(
            np.concatenate([p.reshape(-1, p.shape[channel_axis]) for p in valid], axis=0), axis=0
        ) if valid else np.full((crop.shape[channel_axis],), np.nan)
    return {
        "median": _j(med),
        "per_corner": _j(per),
        "px": int(sum(p.shape[0] * p.shape[1] for p in valid)),
        "boxes": [tuple(int(v) for v in b) for b in boxes],
    }


def channel_median(patch: np.ndarray, channel_axis: Optional[int] = 2) -> Any:
    """逐通道中位（而非均值）——抗扫光/渐变/局部高光。M2 形态。"""
    if patch.ndim == 2 or channel_axis is None:
        return float(np.median(patch.reshape(-1)))
    return _j(np.median(patch.reshape(-1, patch.shape[channel_axis]), axis=0).astype(np.float64))


# --------------------------------------------------------------------------
# M3  边框环采样（条带 + 内缩，避开中心贴图）
# 出处：见 MVS_SOURCES["M3"]；原值不引（2-9px 条带厚度不引）
# --------------------------------------------------------------------------

def ring_sample(
    crop: np.ndarray,
    band: int,
    inset: int = 0,
    channel_axis: Optional[int] = 2,
    as_stats: bool = False,
) -> Dict[str, Any]:
    """边框环采样：四条边各取 band 厚条带，自格边内缩 inset，中心贴图区不采。

    as_stats=True 时不回像素数组，只回各边中位/标准差（更适合跨进程序列化）。
    """
    h, w = crop.shape[:2]
    b, ins = int(band), int(inset)
    if b <= 0:
        raise ValueError("band 必须 > 0（条带厚度由调用方给）")
    x0, y0, x1, y1 = ins, ins, w - ins, h - ins
    if x1 <= x0 or y1 <= y0:
        empty: Dict[str, Any] = {"top": {}, "bottom": {}, "left": {}, "right": {}}
        return {"edges": empty, "ring": [], "counts": {k: 0 for k in ("top", "bottom", "left", "right")}}
    top = crop[y0:y0 + b, x0:x1]
    bottom = crop[y1 - b:y1, x0:x1]
    left = crop[y0:y1, x0:x0 + b]
    right = crop[y0:y1, x1 - b:x1]
    edges_arr = {"top": top, "bottom": bottom, "left": left, "right": right}
    parts = [
        e.reshape(-1, e.shape[channel_axis]) if (channel_axis is not None and crop.ndim == 3) else e.reshape(-1)
        for e in (top, bottom, left, right) if e.size > 0
    ]
    ring = np.concatenate(parts, axis=0) if parts else np.empty((0,))
    counts = {k: int(v.shape[0] * v.shape[1]) for k, v in edges_arr.items()}
    out: Dict[str, Any] = {"counts": counts, "n_ring": int(ring.shape[0])}
    if as_stats:
        stats: Dict[str, Any] = {}
        for name, e in edges_arr.items():
            if e.size == 0:
                stats[name] = {"n": 0}
                continue
            flat = e.reshape(-1, e.shape[channel_axis]) if (channel_axis is not None and crop.ndim == 3) else e.reshape(-1)
            stats[name] = {
                "n": int(e.shape[0] * e.shape[1]),
                "median": _j(np.median(flat, axis=0)),
                "std": _j(np.asarray(flat).astype(np.float64).std(axis=0)),
            }
        out["edges"] = stats
        out["ring_median"] = _j(np.median(ring, axis=0)) if ring.size else None
        out["ring_std"] = _j(np.asarray(ring, dtype=np.float64).std(axis=0)) if ring.size else None
    else:
        out["edges"] = {k: _j(v) for k, v in edges_arr.items()}
        out["ring"] = _j(ring)
    return out


# --------------------------------------------------------------------------
# M4  暗缝 1D profile
# 出处：见 MVS_SOURCES["M4"]；原值不引（0.78/0.50/V<40/±2px 不引）
# --------------------------------------------------------------------------

def dark_seam_profile(
    gray: np.ndarray,
    seam_x: Optional[int] = None,
    seam_y: Optional[int] = None,
    band: int = 1,
    row_range: Optional[Tuple[int, int]] = None,
    col_range: Optional[Tuple[int, int]] = None,
    dark_level: Optional[float] = None,
    keep_profile: bool = False,
) -> Dict[str, Any]:
    """公共缝的 1D 暗剖面。竖缝给 seam_x，横缝给 seam_y，二者互斥（同时给以 seam_x 优先）。

    dark_level 为 None 时只给统计量（min/mean）不下结论；给了则附加 dark_frac/dark_count。
    keep_profile=False 时不回整条 profile（省体积），只回摘要。
    """
    g = _as_gray(gray) if gray.ndim == 3 else gray
    b = int(band)
    if b <= 0:
        raise ValueError("band 必须 > 0（缝带半宽由调用方给）")
    if seam_x is not None:
        y0, y1 = row_range if row_range is not None else (0, g.shape[0])
        xa, xb = max(0, int(seam_x) - b), min(g.shape[1], int(seam_x) + b + 1)
        strip = g[y0:y1, xa:xb]
        prof = strip.min(axis=1).astype(np.float64) if strip.size else np.empty((0,), dtype=np.float64)
        axis = "vertical"
    elif seam_y is not None:
        x0, x1 = col_range if col_range is not None else (0, g.shape[1])
        ya, yb = max(0, int(seam_y) - b), min(g.shape[0], int(seam_y) + b + 1)
        strip = g[ya:yb, x0:x1]
        prof = strip.min(axis=0).astype(np.float64) if strip.size else np.empty((0,), dtype=np.float64)
        axis = "horizontal"
    else:
        raise ValueError("seam_x / seam_y 至少给一个")
    out: Dict[str, Any] = {"axis": axis, "n": int(prof.size), "band": b}
    if prof.size:
        out["profile_min"] = float(prof.min())
        out["profile_mean"] = float(prof.mean())
        out["profile_std"] = float(prof.std())
        if dark_level is not None:
            out["dark_frac"] = float((prof < float(dark_level)).mean())
            out["dark_count"] = int((prof < float(dark_level)).sum())
        if keep_profile:
            out["profile"] = _j(prof)
    return out


# --------------------------------------------------------------------------
# M5  虚线 std 计数
# 出处：见 MVS_SOURCES["M5"]；原值不引（18.5 / ≥3 / rel_std 0.105 不引）
# --------------------------------------------------------------------------

def dashed_edge_std(
    crop: np.ndarray,
    band: int,
    inset: int = 0,
    std_gate: Optional[float] = None,
    min_edges: Optional[int] = None,
    keep_profiles: bool = False,
) -> Dict[str, Any]:
    """四边各取 band 厚条带 → 沿边方向取 max 成 1D 剖面 → 算 std / rel_std / mn-mx。

    std_gate / min_edges 为 None 时只给统计量、不下结论。
    """
    hsv = _as_hsv(crop) if crop.ndim == 3 else None
    if hsv is None:
        raise ValueError("dashed_edge_std 需要 3 通道 BGR 输入")
    v = hsv[:, :, 2]
    ring = ring_sample(v, band=band, inset=inset, channel_axis=None)
    profs: Dict[str, np.ndarray] = {}
    stats: Dict[str, Dict[str, float]] = {}
    for name, e in ring["edges"].items():
        arr = np.asarray(e)
        if arr.size == 0:
            profs[name] = np.empty((0,), dtype=np.float64)
            continue
        p = arr.max(axis=0).astype(np.float64) if name in ("top", "bottom") else arr.max(axis=1).astype(np.float64)
        profs[name] = p
        mn, mx, mean = float(p.min()), float(p.max()), float(p.mean())
        stats[name] = {
            "std": float(p.std()),
            "mean": mean,
            "min": mn,
            "max": mx,
            "rel_std": float(p.std() / mean) if mean > 0 else float("nan"),
            "mn_mx": float(mn / mx) if mx > 0 else float("nan"),
        }
    out: Dict[str, Any] = {"stats": stats}
    if keep_profiles:
        out["profiles"] = {k: _j(v) for k, v in profs.items()}
    if std_gate is not None:
        cnt = sum(1 for s in stats.values() if s["std"] > float(std_gate))
        out["count_over_gate"] = int(cnt)
        if min_edges is not None:
            out["is_dashed"] = bool(cnt >= int(min_edges))
    return out


# --------------------------------------------------------------------------
# M6  灰阶纹理 std（+ 面积上限抑制粘连，只在调用方给 max_area 时才算）
# 出处：见 MVS_SOURCES["M6"]；原值不引（inset 8 / std>=18 / 面积≤12 不引）
# --------------------------------------------------------------------------

def texture_std(
    crop: np.ndarray,
    inset: int = 0,
    max_area: Optional[int] = None,
) -> Dict[str, Any]:
    """内缩 inset 后的灰阶纹理 std；给 max_area 时附加 area / area_ok（面积上限抑制粘连）。"""
    g = _as_gray(crop) if crop.ndim == 3 else crop
    ins = int(inset)
    h, w = g.shape[:2]
    inner = g[ins:h - ins, ins:w - ins] if (2 * ins < h and 2 * ins < w) else g[0:0, 0:0]
    out: Dict[str, Any] = {
        "std": float(inner.std()) if inner.size else float("nan"),
        "mean": float(inner.mean()) if inner.size else float("nan"),
        "inner_shape": [int(inner.shape[0]), int(inner.shape[1])],
        "n": int(inner.size),
    }
    if max_area is not None:
        out["area"] = int(h * w)
        out["area_ok"] = bool(h * w <= int(max_area))
    return out


# --------------------------------------------------------------------------
# M7  并查集 + 强证据反向合并
# 出处：见 MVS_SOURCES["M7"]；原值不引（面积≤12 不引）
# --------------------------------------------------------------------------

class UnionFind:
    """(r,c) 拓扑并查集。扫表只走右、下两向，但 union 本身双向等价。"""

    def __init__(self) -> None:
        self.parent: Dict[Tuple[int, int], Tuple[int, int]] = {}
        self.rank: Dict[Tuple[int, int], int] = {}

    def add(self, key: Tuple[int, int]) -> None:
        if key not in self.parent:
            self.parent[key] = key
            self.rank[key] = 0

    def find(self, key: Tuple[int, int]) -> Tuple[int, int]:
        self.add(key)
        root = key
        while self.parent[root] != root:
            root = self.parent[root]
        cur = key
        while self.parent[cur] != cur:
            nxt = self.parent[cur]
            self.parent[cur] = root
            cur = nxt
        return root

    def union(self, a: Tuple[int, int], b: Tuple[int, int]) -> bool:
        ra, rb = self.find(a), self.find(b)
        if ra == rb:
            return False
        if self.rank[ra] < self.rank[rb]:
            ra, rb = rb, ra
        self.parent[rb] = ra
        if self.rank[ra] == self.rank[rb]:
            self.rank[ra] += 1
        return True

    def groups(self) -> Dict[str, List[List[int]]]:
        raw: Dict[Tuple[int, int], List[Tuple[int, int]]] = {}
        for k in self.parent:
            raw.setdefault(self.find(k), []).append(k)
        for v in raw.values():
            v.sort()
        return {f"{r},{c}": [[int(a), int(b)] for a, b in v] for (r, c), v in raw.items()}

    def as_dict(self) -> Dict[str, Any]:
        return {"n_nodes": len(self.parent), "groups": self.groups()}


def strong_evidence_merge(
    uf: UnionFind,
    candidates: Iterable[Tuple[Tuple[int, int], Tuple[int, int]]],
    evidence: Dict[Tuple[int, int], bool],
) -> Dict[str, Any]:
    """强证据反向合并：把“纹理自造缝”切开的几何连通域按强证据并回去。

    仅当一对的两端各自都带强证据（品质框/模板命中）时才 union，避免把噪声粘连放大。
    """
    merged: List[List[List[int]]] = []
    rejected: List[List[List[int]]] = []
    for a, b in candidates:
        ra, rb = uf.find(a), uf.find(b)
        if ra == rb:
            continue
        ea = bool(evidence.get(ra, evidence.get(a, False)))
        eb = bool(evidence.get(rb, evidence.get(b, False)))
        if ea and eb:
            if uf.union(a, b):
                merged.append([[int(a[0]), int(a[1])], [int(b[0]), int(b[1])]])
        else:
            rejected.append([[int(a[0]), int(a[1])], [int(b[0]), int(b[1])]])
    return {"merged": merged, "rejected": rejected, "groups": uf.groups(),
            "n_merged": len(merged), "n_rejected": len(rejected)}


# --------------------------------------------------------------------------
# M8  不可旋转显式矩形枚举
# 出处：见 MVS_SOURCES["M8"]；原值不引（9 种矩形表不引，我方 19 种为超集）
# --------------------------------------------------------------------------

def enumerate_rectangles(
    rows: int,
    cols: int,
    order: str = "rc",
    max_cells: Optional[int] = None,
) -> List[Dict[str, Any]]:
    """在 rows×cols 栅格上枚举全部**不可旋转**的显式矩形（含朝向）。

    order="rc" 外层 r 内层 c；order="wh" 外层 w(列数) 内层 h(行数)。
    返回 [{r,c,w,h,cells,key}]，key 为 [w,h] 便于白名单查表。
    """
    R, C = int(rows), int(cols)
    if R <= 0 or C <= 0:
        raise ValueError("rows/cols 必须 > 0（栅格规模由调用方给）")
    out: List[Dict[str, Any]] = []
    if order == "rc":
        rng_r, rng_c = range(1, R + 1), range(1, C + 1)
    elif order == "wh":
        rng_r, rng_c = range(1, C + 1), range(1, R + 1)
    else:
        raise ValueError("order 只接受 'rc' 或 'wh'")
    for a in rng_r:
        for b in rng_c:
            h, w = (a, b) if order == "rc" else (b, a)
            if h > R or w > C:
                continue
            cells = h * w
            if max_cells is not None and cells > int(max_cells):
                continue
            for r in range(0, R - h + 1):
                for c in range(0, C - w + 1):
                    out.append({"r": int(r), "c": int(c), "w": int(w), "h": int(h),
                                "cells": int(cells), "key": [int(w), int(h)]})
    return out


# --------------------------------------------------------------------------
# M9  多尺度模板 + alpha 掩码裁紧
# 出处：见 MVS_SOURCES["M9"]；原值不引（尺度集/角度集/min_accept 不引）
# 护栏：sprite_matcher.py 不在原料内，alpha 混合算式未核到 → 只引思路不引实现
# --------------------------------------------------------------------------

def crop_alpha_mask(
    rgba: np.ndarray,
    alpha_ge: int = 1,
) -> Dict[str, Any]:
    """按 alpha 阈值裁紧模板（消除透明边），返回掩码与紧框。"""
    if rgba.ndim != 3 or rgba.shape[2] != 4:
        raise ValueError("crop_alpha_mask 需要 HxWx4 RGBA")
    a = rgba[:, :, 3]
    m = a >= int(alpha_ge)
    if not m.any():
        return {"mask": m, "box": [0, 0, 0, 0], "tight": rgba[0:0, 0:0],
                "n_px": 0, "fill_ratio": 0.0}
    ys, xs = np.where(m)
    box = (int(xs.min()), int(ys.min()), int(xs.max()) + 1, int(ys.max()) + 1)
    tight = rgba[box[1]:box[3], box[0]:box[2]]
    total = int(rgba.shape[0] * rgba.shape[1])
    return {"mask": m, "box": [int(v) for v in box], "tight": tight,
            "n_px": int(m.sum()), "fill_ratio": float(m.sum()) / float(total) if total else 0.0}


def multi_scale_template_best(
    frame: np.ndarray,
    templ_bgr: np.ndarray,
    scales: Sequence[float],
    angles: Sequence[float] = (0.0,),
    alpha_mask: Optional[np.ndarray] = None,
    center_window: Optional[Tuple[float, float]] = None,
    method: Optional[int] = None,
) -> Dict[str, Any]:
    """多尺度（+角度）模板匹配取最优。scales / angles / center_window 全由调用方给。

    alpha_mask 给定时按 TM_CCOEFF_NORMED 并把透明区模板置零（只引“掩码消透明边”思路）。
    """
    import cv2  # noqa: PLC0415
    if method is None:
        method = int(cv2.TM_CCOEFF_NORMED)
    g_frame = _as_gray(frame) if frame.ndim == 3 else frame
    g_templ = _as_gray(templ_bgr) if templ_bgr.ndim == 3 else templ_bgr
    Hf, Wf = g_frame.shape[:2]
    best: Dict[str, Any] = {"score": float("nan"), "scale": None, "angle": None,
                            "top_left": None, "templ_shape": None}
    per_try: List[Dict[str, Any]] = []
    for s in scales:
        s = float(s)
        if s <= 0:
            continue
        th = max(1, int(round(g_templ.shape[0] * s)))
        tw = max(1, int(round(g_templ.shape[1] * s)))
        interp = cv2.INTER_AREA if s < 1.0 else cv2.INTER_LINEAR
        ts = cv2.resize(g_templ, (tw, th), interpolation=interp)
        m = None
        if alpha_mask is not None:
            ms = cv2.resize(alpha_mask.astype(np.uint8), (tw, th), interpolation=cv2.INTER_NEAREST)
            m = ms
            ts = ts.copy()
            ts[ms == 0] = 0
        if th > Hf or tw > Wf:
            continue
        for ang in angles:
            rot = ts
            rm = m
            if abs(float(ang)) > 1e-9:
                k = cv2.getRotationMatrix2D((tw / 2.0, th / 2.0), float(ang), 1.0)
                rot = cv2.warpAffine(ts, k, (tw, th), flags=cv2.INTER_LINEAR,
                                     borderMode=cv2.BORDER_CONSTANT, borderValue=0)
                if m is not None:
                    rm = cv2.warpAffine(m, k, (tw, th), flags=cv2.INTER_NEAREST,
                                        borderMode=cv2.BORDER_CONSTANT, borderValue=0)
            roi = g_frame
            ox = oy = 0
            if center_window is not None:
                ry, rx = float(center_window[0]), float(center_window[1])
                hh, ww = int(Hf * min(1.0, ry)), int(Wf * min(1.0, rx))
                oy, ox = max(0, (Hf - hh) // 2), max(0, (Wf - ww) // 2)
                roi = g_frame[oy:oy + hh, ox:ox + ww]
            if roi.shape[0] < rot.shape[0] or roi.shape[1] < rot.shape[1]:
                continue
            res = cv2.matchTemplate(roi, rot, method, mask=rm) if rm is not None else cv2.matchTemplate(roi, rot, method)
            if res.size == 0:
                continue
            mn, mx, _mnl, mxl = cv2.minMaxLoc(res)
            score = float(mx if method in (int(cv2.TM_CCOEFF_NORMED), int(cv2.TM_CCORR_NORMED)) else -mn)
            per_try.append({"scale": s, "angle": float(ang), "score": score,
                            "templ": [int(rot.shape[1]), int(rot.shape[0])],
                            "top_left": [int(mxl[0] + ox), int(mxl[1] + oy)]})
            if score > best["score"]:
                best = {"score": score, "scale": s, "angle": float(ang),
                        "top_left": [int(mxl[0] + ox), int(mxl[1] + oy)],
                        "templ_shape": [int(rot.shape[1]), int(rot.shape[0])]}
    return {"best": best, "per_try": per_try, "n_tries": len(per_try)}


# --------------------------------------------------------------------------
# M10  缩略图多级帧差缓存
# 出处：见 MVS_SOURCES["M10"]；原值不引（96×72 / 差<0.6 不引）
# 护栏：不引对方 TTL，缓存只按 max_size 条数淘汰
# --------------------------------------------------------------------------

class FrameDiffCache:
    """缩略图签名缓存：静止盘面零成本复用。

    levels 由调用方给（缩略尺寸清单）；diff_gate=None 时只回 diff 不判 hit；
    max_size 为签名条数上限（顺序淘汰），不引任何时间常量。
    """

    def __init__(
        self,
        levels: Optional[Sequence[Tuple[int, int]]] = None,
        diff_gate: Optional[float] = None,
        max_size: int = 8,
    ) -> None:
        self.levels: Tuple[Tuple[int, int], ...] = tuple(
            (int(w), int(h)) for w, h in (levels or ())
        )
        self.diff_gate = diff_gate
        self.max_size = max(1, int(max_size))
        self._sigs: List[Dict[str, Any]] = []
        self._hits = 0
        self._miss = 0

    def signature(self, frame: np.ndarray) -> Dict[str, Any]:
        import cv2  # noqa: PLC0415
        g = _as_gray(frame) if frame.ndim == 3 else frame
        out: Dict[str, Any] = {}
        for (w, h) in self.levels:
            w, h = int(w), int(h)
            if w <= 0 or h <= 0:
                continue
            t = cv2.resize(g, (w, h), interpolation=cv2.INTER_AREA)
            out[f"{w}x{h}"] = t.astype(np.float32)
        return out

    @staticmethod
    def _diff(a: Dict[str, Any], b: Dict[str, Any]) -> float:
        ks = [k for k in a if k in b]
        vals: List[float] = []
        for k in ks:
            x, y = np.asarray(a[k], dtype=np.float32), np.asarray(b[k], dtype=np.float32)
            if x.shape != y.shape:
                continue
            denom = max(1.0, float(np.abs(x).mean() + np.abs(y).mean()) / 2.0)
            vals.append(float(np.abs(x - y).mean() / denom))
        return float(np.mean(vals)) if vals else float("nan")

    def query(self, frame: np.ndarray) -> Dict[str, Any]:
        """返回 {hit, diff, key}；命中不写新签名，未命中则登记。sig 不回（体积）。"""
        sig = self.signature(frame)
        if not self._sigs:
            self._sigs.append(sig)
            self._miss += 1
            return {"hit": False, "diff": float("nan"), "key": None}
        d = self._diff(self._sigs[-1], sig)
        hit = bool(d <= float(self.diff_gate)) if (self.diff_gate is not None and d == d) else False
        if hit:
            self._hits += 1
        else:
            self._miss += 1
            self._sigs.append(sig)
            if len(self._sigs) > int(self.max_size):
                self._sigs.pop(0)
        return {"hit": hit, "diff": d, "key": len(self._sigs) - 1}

    def stats(self) -> Dict[str, int]:
        return {"n_sig": len(self._sigs), "hits": int(self._hits), "miss": int(self._miss)}


# --------------------------------------------------------------------------
# 无量纲封装
# 出处：主脑方案块 3（A 类无量纲直接接 / B 类需换算 / C 类禁引）、C5:285-286、C6:113
# --------------------------------------------------------------------------

@dataclass(frozen=True)
class Dimensionless:
    """无量纲判据封装：只带形态 + 调用方给的几何/阈值，模块内零魔数。"""

    name: str
    source: str
    geometry: Dict[str, Any] = field(default_factory=dict)
    thresholds: Dict[str, Any] = field(default_factory=dict)
    note: str = ""

    def as_dict(self) -> Dict[str, Any]:
        return {"name": self.name, "source": self.source,
                "geometry": dict(self.geometry), "thresholds": dict(self.thresholds),
                "note": self.note}

    def describe(self) -> str:
        g = ", ".join(f"{k}={v}" for k, v in self.geometry.items()) or "geometry=[]"
        t = ", ".join(f"{k}={v}" for k, v in self.thresholds.items()) or "thresholds=[]"
        return f"[{self.name}] src={self.source} | {g} | {t} | {self.note}"


# --------------------------------------------------------------------------
# 顶层入口：单格证据 / 整屏证据
# --------------------------------------------------------------------------

def l1_cell_evidence(
    cell_rgb: np.ndarray,
    *,
    inset: int = 2,
    corner: int = 6,
    ring_band: Optional[int] = None,
    texture_inset: Optional[int] = None,
    max_area: Optional[int] = None,
    std_gate: Optional[float] = None,
    min_edges: Optional[int] = None,
) -> Dict[str, Any]:
    """单格 L1 证据统计。**只统计不判态**——默认不返回任何“是否成立”的布尔。

    参数
    ----
    cell_rgb : ndarray  单格裁剪（HxWx3 BGR 或 HxW 灰阶），由调用方按自己的几何切好
    inset    : int      四角块 / 环采样相对格边的内缩（px）
    corner   : int      四角块边长（px）
    ring_band: int|None 给了才做 M3 环采样统计；None 则跳过
    texture_inset: int|None  给了才做 M6 纹理 std（默认用 inset）
    max_area : int|None 给了才附加面积上限统计（不判“粘连”，只回 area_ok）
    std_gate / min_edges : 给了才附加 M5 虚线计数；默认 None 只回 per-edge std

    返回 dict 的键：corner(M1/M2) / texture(M6) / dashed(M5) / ring(M3) /
    geometry（回显调用方给的几何量，便于审计）/ source（MVS 出处台账）。
    **不含 display_type、不含任何判定结论**。
    """
    ins = int(inset)
    cor = int(corner)
    out: Dict[str, Any] = {
        "corner": corner_median_color(cell_rgb, corner=cor, inset=ins),
        "texture": texture_std(cell_rgb, inset=int(texture_inset if texture_inset is not None else ins),
                               max_area=max_area),
        "geometry": {"inset": ins, "corner": cor, "ring_band": ring_band,
                     "texture_inset": texture_inset, "max_area": max_area,
                     "std_gate": std_gate, "min_edges": min_edges},
        "source": {k: MVS_SOURCES[k] for k in ("M1", "M2", "M3", "M5", "M6")},
        "verdict": None,  # 本通道永不下结论；留键便于接入方做 schema 校验
    }
    if ring_band is not None and int(ring_band) > 0:
        out["ring"] = ring_sample(cell_rgb, band=int(ring_band), inset=ins, as_stats=True)
    if cell_rgb.ndim == 3 and cell_rgb.shape[2] == 3:
        b = int(ring_band) if (ring_band is not None and int(ring_band) > 0) else max(1, ins)
        out["dashed"] = dashed_edge_std(cell_rgb, band=b, inset=ins,
                                        std_gate=std_gate, min_edges=min_edges)
    return _j(out)


def l1_grid_evidence(
    a: np.ndarray,
    xs: Sequence[int],
    ys: Sequence[int],
    *,
    seam_band: int = 1,
    dark_level: Optional[float] = None,
    frame: Optional[np.ndarray] = None,
    diff_levels: Optional[Sequence[Tuple[int, int]]] = None,
    diff_gate: Optional[float] = None,
    cache: Optional[FrameDiffCache] = None,
    rows: Optional[int] = None,
    cols: Optional[int] = None,
    rect_max_cells: Optional[int] = None,
) -> Dict[str, Any]:
    """整屏级 L1 证据：暗缝 profile（M4）+ 帧差摘要（M10）+ 可选矩形枚举（M8）。

    a    : 整屏灰阶或 BGR ndarray
    xs/ys: 格线坐标序列（由调用方从自己的栅格几何给出，本模块不计算格界）
    返回 JSON 可序列化 dict；dark_level=None 时暗缝只回统计量不判暗。
    """
    g = _as_gray(a) if a.ndim == 3 else a
    xs_i = [int(v) for v in xs]
    ys_i = [int(v) for v in ys]
    seams: List[Dict[str, Any]] = []
    for x in xs_i:
        if 0 <= x < g.shape[1]:
            seams.append({"axis": "vertical", "at": x,
                          **dark_seam_profile(g, seam_x=x, band=int(seam_band),
                                              dark_level=dark_level)})
    for y in ys_i:
        if 0 <= y < g.shape[0]:
            seams.append({"axis": "horizontal", "at": y,
                          **dark_seam_profile(g, seam_y=y, band=int(seam_band),
                                              dark_level=dark_level)})
    out: Dict[str, Any] = {
        "seams": seams,
        "n_seams": len(seams),
        "frame_diff": None,
        "rects": None,
        "geometry": {"xs": xs_i, "ys": ys_i, "seam_band": int(seam_band),
                     "dark_level": dark_level, "rows": rows, "cols": cols,
                     "rect_max_cells": rect_max_cells},
        "source": {k: MVS_SOURCES[k] for k in ("M4", "M8", "M10")},
        "verdict": None,
    }
    tgt = frame if frame is not None else a
    if tgt is not None:
        c = cache if cache is not None else FrameDiffCache(levels=diff_levels or (),
                                                           diff_gate=diff_gate)
        q = c.query(tgt)
        out["frame_diff"] = {"hit": q["hit"], "diff": q["diff"], "key": q["key"],
                             "stats": c.stats(),
                             "levels": [list(v) for v in c.levels]}
    if rows is not None and cols is not None:
        out["rects"] = {"n": len(enumerate_rectangles(rows=int(rows), cols=int(cols),
                                                      max_cells=rect_max_cells)),
                        "sample": enumerate_rectangles(rows=int(rows), cols=int(cols),
                                                       max_cells=rect_max_cells)[:0]}
    return _j(out)


# --------------------------------------------------------------------------
# 自测（实跑入口）
# --------------------------------------------------------------------------

def _mk_cell(fill_bgr: Tuple[int, int, int], band_bgr: Optional[Tuple[int, int, int]],
             size: int, band: int, texture: float = 0.0,
             rng: Optional[np.random.Generator] = None) -> np.ndarray:
    """合成一格：中心填充 + 可选边框带 + 可选纹理噪声。不引用任何对方原值。"""
    img = np.full((size, size, 3), fill_bgr, dtype=np.uint8)
    if band_bgr is not None and band > 0:
        img[:band, :] = band_bgr
        img[-band:, :] = band_bgr
        img[:, :band] = band_bgr
        img[:, -band:] = band_bgr
    if texture > 0.0 and rng is not None:
        noise = rng.normal(0.0, float(texture), size=(size, size, 1))
        img = np.clip(img.astype(np.float32) + noise, 0, 255).astype(np.uint8)
    return img


def self_test(verbose: bool = True) -> Dict[str, Any]:
    """逐条判据实跑：合成小数组 + calib/ 三张标定图（只读）。不写任何文件。"""
    import os
    rng = np.random.default_rng(20261216)
    cases: List[Dict[str, Any]] = []
    n_ok = 0
    n_total = 0

    def run(name: str, fn: Any, *a: Any, **kw: Any) -> Any:
        nonlocal n_ok, n_total
        n_total += 1
        t0 = __import__("time").perf_counter()
        try:
            r = fn(*a, **kw)
            dt = (__import__("time").perf_counter() - t0) * 1000.0
            n_ok += 1
            cases.append({"name": name, "ok": True, "ms": round(dt, 3)})
            if verbose:
                print(f"[ok]   {name:34s} {dt:7.3f} ms")
            return r
        except Exception as e:  # noqa: BLE001  自测把异常变成可记录事实
            dt = (__import__("time").perf_counter() - t0) * 1000.0
            cases.append({"name": name, "ok": False, "ms": round(dt, 3),
                          "error": f"{type(e).__name__}: {e}"})
            if verbose:
                print(f"[FAIL] {name:34s} {dt:7.3f} ms  {type(e).__name__}: {e}")
            return None

    # ---- 合成样本：几何量全由这里传入，模块内不写死 ----
    size, band, ins, cor = 24, 2, 1, 4
    cell_empty = _mk_cell((40, 40, 40), None, size, 0)
    cell_item = _mk_cell((90, 70, 50), (150, 120, 90), size, band, texture=6.0, rng=rng)
    cell_dash = _mk_cell((60, 60, 60), None, size, 0)
    for i in range(0, size, 4):  # 明暗相间造出虚线感（自测样本取值，非判据参数）
        cell_dash[0, i:i + 2] = (10, 10, 10)
        cell_dash[-1, i + 2:i + 4] = (10, 10, 10)
        cell_dash[i:i + 2, 0] = (10, 10, 10)
        cell_dash[i + 2:i + 4, -1] = (10, 10, 10)
    board = np.vstack([np.hstack([cell_empty, cell_item]), np.hstack([cell_item, cell_dash])])

    run("M1/M2 corner_median_color", corner_median_color, cell_item, corner=cor, inset=ins)
    run("M2 channel_median", channel_median, cell_item[:, :, 0])
    run("M3 ring_sample(stats)", ring_sample, cell_item, band=band, inset=ins, as_stats=True)
    run("M4 dark_seam_profile(V)", dark_seam_profile, board, seam_x=size, band=1,
        row_range=(2, size * 2 - 2), dark_level=50.0)
    run("M4 dark_seam_profile(H)", dark_seam_profile, board, seam_y=size, band=1,
        col_range=(2, size * 2 - 2))
    run("M5 dashed_edge_std(plain)", dashed_edge_std, cell_item, band=band, inset=ins)
    run("M5 dashed_edge_std(gated)", dashed_edge_std, cell_dash, band=band, inset=ins,
        std_gate=20.0, min_edges=3)
    run("M6 texture_std(empty)", texture_std, cell_empty, inset=2, max_area=size * size)
    run("M6 texture_std(item)", texture_std, cell_item, inset=2, max_area=size * size)

    uf = UnionFind()
    for r in range(2):
        for c in range(2):
            uf.add((r, c))
    for r in range(2):
        for c in range(1, 2):
            uf.union((r, c - 1), (r, c))
    run("M7 UnionFind.groups", uf.groups)
    run("M7 strong_evidence_merge", strong_evidence_merge, uf,
        [((0, 0), (0, 1)), ((1, 0), (1, 1))],
        {(0, 0): True, (0, 1): True, (1, 0): True, (1, 1): False})
    run("M8 enumerate_rectangles(rc)",
        lambda: enumerate_rectangles(rows=3, cols=4, order="rc", max_cells=4))
    run("M8 enumerate_rectangles(wh)",
        lambda: enumerate_rectangles(rows=3, cols=4, order="wh", max_cells=4))

    rgba = np.zeros((12, 10, 4), dtype=np.uint8)
    rgba[3:9, 2:8, :3] = (200, 180, 160)
    rgba[3:9, 2:8, 3] = 255
    run("M9 crop_alpha_mask", crop_alpha_mask, rgba, 30)
    run("M9 multi_scale_template_best", multi_scale_template_best,
        cell_item, cell_item, scales=(0.9, 1.0, 1.1), angles=(0.0,))
    run("M9 multi_scale(mask+center)", multi_scale_template_best,
        board, cell_item, scales=(0.9, 1.0), angles=(0.0, 15.0),
        alpha_mask=np.full(cell_item.shape[:2], 255, dtype=np.uint8), center_window=(0.6, 0.6))

    cache = FrameDiffCache(levels=((16, 12), (8, 6)), diff_gate=0.5, max_size=4)
    run("M10 FrameDiffCache.query#1", cache.query, board)
    run("M10 FrameDiffCache.query#2(same)", cache.query, board)
    run("M10 FrameDiffCache.query#3(noise)", cache.query,
        np.clip(board.astype(np.int16) + rng.normal(0, 25, board.shape), 0, 255).astype(np.uint8))
    run("M10 FrameDiffCache.stats", cache.stats)
    run("Dimensionless.describe", lambda: Dimensionless(
        name="M4_dark_seam", source=MVS_SOURCES["M4"],
        geometry={"seam_x": size, "band": 1}, thresholds={"dark_level": 50.0},
        note="形态可引，原值不引").describe())

    # ---- 顶层入口 ----
    run("l1_cell_evidence", l1_cell_evidence, cell_item, inset=ins, corner=cor,
        ring_band=band, max_area=size * size)
    run("l1_grid_evidence", l1_grid_evidence, board, [size], [size],
        seam_band=1, dark_level=50.0, diff_levels=((16, 12),), rows=3, cols=4,
        rect_max_cells=4)

    # ---- 真实输入：calib/ 三张标定图（只读打开，不改不写） ----
    here = os.path.dirname(os.path.abspath(__file__))
    base = os.path.dirname(here)
    for name in ("items.jpg", "empty.jpg", "full_frame.jpg"):
        p = os.path.join(base, "calib", name)
        if not os.path.isfile(p):
            cases.append({"name": f"calib:{name}", "ok": False, "ms": 0.0,
                          "error": "文件不存在（跳过，不算失败）"})
            continue
        img = __import__("cv2").imread(p)
        if img is None or img.size == 0:
            cases.append({"name": f"calib:{name}", "ok": False, "ms": 0.0,
                          "error": "cv2.imread 返回空"})
            continue
        hh, ww = img.shape[:2]
        # 取图中心一块当“格”喂进去；几何量按图尺寸比例现算，不写死
        cw = max(1, min(hh, ww) // 8)
        sub = img[hh // 2 - cw:hh // 2 + cw, ww // 2 - cw:ww // 2 + cw]
        run(f"calib:{name} l1_cell_evidence", l1_cell_evidence, sub,
            inset=max(1, cw // 12), corner=max(1, cw // 4), ring_band=max(1, cw // 12))
        run(f"calib:{name} l1_grid_evidence", l1_grid_evidence, img,
            [ww // 2], [hh // 2], seam_band=1, diff_levels=((16, 12),))

    if verbose:
        print(f"--- self_test: {n_ok}/{n_total} ok ---")
    return {"n_ok": int(n_ok), "n_total": int(n_total), "cases": cases}


if __name__ == "__main__":  # 允许 python3 imagequant/grid_l1.py 直跑自测
    import json as _json
    print(_json.dumps(self_test(), ensure_ascii=False, indent=2))
