"""白框格子矩阵：自动切格，让「格子的详内容」能逐格判断 / 逐格点。

你指出的问题：白框现在只有一整块 [378,90,899,531]，判断程序根本看不了
每个格子里是什么。放大原图看，格线很清楚：实测 10 列 × 8 行 = 80 格
（正好对上画面里的「80格」；130/160 格同理按检测到的线切）。

做法：不改顶层组件表（30 个组件、所有已交付 id 都不动），
按当前帧的网格线把白框动态切成 N×M 个子格，每个子格给：
    index / row / col / box(原图坐标) / center / 可单独 crop、OCR、点击
点击仍然交给 ③（ActionSink），框架自己不落地、不判断格子里是什么。
"""
from __future__ import annotations

from typing import TYPE_CHECKING

from numpy import asarray, diff, float32, mean, median, ndarray

if TYPE_CHECKING:
    from .api import Framework

from .models import Action, ActionResult

GRID_MIN_LINES = 3


def _peaks(profile: ndarray, w: int = 5, thresh: float = 0.8) -> list[int]:
    """找比左右邻域都亮的细线（格线偏蓝灰）。"""
    out = []
    for i in range(w, len(profile) - w):
        left = profile[i - w:i].mean()
        right = profile[i + 1:i + 1 + w].mean()
        if profile[i] - (left + right) / 2 > thresh:
            out.append(i)
    grouped: list[list[int]] = []
    for x in out:
        if grouped and x - grouped[-1][-1] <= 3:
            grouped[-1].append(x)
        else:
            grouped.append([x])
    return [int(mean(g)) for g in grouped]


def _regularize(lines: list[int], size: int, expected: int | None,
                step_hint: float | None = None) -> list[int]:
    """把检测到的线规整成等距网格边界。

    格子是正方形，所以横竖间距一致：横线容易被格子里的内容干扰，
    优先用竖线间距 step_hint 来定行数，而不是被污染的中位数带偏。
    """
    if len(lines) < GRID_MIN_LINES:
        return []
    if expected and expected >= 2:
        n = expected
        step = step_hint or (lines[-1] - lines[0]) / (len(lines) - 1)
        start = lines[0]
        bounds = [int(round(start + k * step)) for k in range(n + 1)]
        bounds = [max(0, min(size, b)) for b in bounds]
        if bounds[-1] < size - 1:
            bounds[-1] = size
        return sorted(set(bounds))
    # 未被内容干扰的前几条线更可信
    early = lines[:6]
    step = step_hint or float(median(diff(early)))
    if step <= 0:
        return []
    n = max(2, int(round(size / step)))
    return [int(round(k * size / n)) for k in range(n + 1)]


def detect_grid(crop_rgb: ndarray, rows: int | None = None,
                cols: int | None = None) -> dict:
    """返回子格边界：{"xs": [...], "ys": [...], "rows": R, "cols": C}。"""
    g = asarray(crop_rgb).astype(float32).mean(2)
    raw_xs = _peaks(g.mean(0))
    raw_ys = _peaks(g.mean(1))
    xs = _regularize(raw_xs, g.shape[1], cols)
    # 横竖各自用「前几条干净线」定间距：白框 521×441，
    # 实测竖距 ~50（10 列）、横距 ~55（8 行）= 80 格，格子不是严格正方形。
    hint = None
    if len(raw_ys) < GRID_MIN_LINES and len(raw_xs) >= 3:
        hint = float(median(diff(raw_xs[:8])))
    ys = _regularize(raw_ys, g.shape[0], rows, step_hint=hint)
    if len(xs) < 3 or len(ys) < 3:
        # 兜底：按 10×8 均分（画面里最常见的 80 格）
        C, R = cols or 10, rows or 8
        xs = [int(round(k * g.shape[1] / C)) for k in range(C + 1)]
        ys = [int(round(k * g.shape[0] / R)) for k in range(R + 1)]
    return {"xs": xs, "ys": ys,
            "rows": len(ys) - 1, "cols": len(xs) - 1}


class GridView:
    def __init__(self, fw: "Framework"):
        self.fw = fw
        self._cache: tuple[int, dict] | None = None

    def _white(self):
        cs = [c for c in self.fw.registry.all() if c.color == "white"]
        if not cs:
            raise RuntimeError("包里没有白框（拍卖屏格子矩阵）")
        return cs[0]

    def cells(self, *, rows: int | None = None, cols: int | None = None,
              use_cache: bool = True) -> dict:
        """切格。返回每个子格的编号 / 行列 / 框 / 中心点，按行优先从 1 开始。"""
        _seq, _ts, frame = self.fw.frames.require()
        if use_cache and self._cache and self._cache[0] == _seq and rows is None and cols is None:
            return self._cache[1]
        white = self._white()
        x1, y1, x2, y2 = white.box.as_list()
        crop = frame[y1:y2, x1:x2]
        g = detect_grid(crop, rows=rows, cols=cols)
        out = []
        idx = 0
        for r in range(g["rows"]):
            for c in range(g["cols"]):
                idx += 1
                cx1, cx2 = x1 + g["xs"][c], x1 + g["xs"][c + 1]
                cy1, cy2 = y1 + g["ys"][r], y1 + g["ys"][r + 1]
                out.append({
                    "index": idx,
                    "row": r + 1, "col": c + 1,
                    "box": [cx1, cy1, cx2, cy2],
                    "center": [(cx1 + cx2) // 2, (cy1 + cy2) // 2],
                })
        result = {
            "rows": g["rows"], "cols": g["cols"], "count": len(out),
            "white_box": [x1, y1, x2, y2],
            "lines": {"xs": [x1 + v for v in g["xs"]], "ys": [y1 + v for v in g["ys"]]},
            "cells": out,
            "note": "子格不是顶层组件，不进 list_components；点击仍交给 ActionSink",
        }
        self._cache = (_seq, result)
        return result

    def crop_cell(self, index: int) -> ndarray:
        """第 index 格的裁图，交给判断程序自己看。"""
        cell = self._find(index)
        _seq, _ts, frame = self.fw.frames.require()
        x1, y1, x2, y2 = cell["box"]
        return frame[y1:y2, x1:x2]

    def read_cell(self, index: int) -> str:
        """第 index 格单独 OCR（格子里的藏品文字 / 品质提示）。"""
        return self.fw._read_text(self.crop_cell(index), scope="grid_cell")

    def read_all(self, *, rows=None, cols=None) -> list[dict]:
        """逐格 OCR 一次给全；框架只返回文字，不判断哪格值钱。"""
        return [{"index": c["index"], "row": c["row"], "col": c["col"],
                 "box": c["box"], "text": self.read_cell(c["index"])}
                for c in self.cells(rows=rows, cols=cols)["cells"]]

    def click_cell(self, index: int, **extra):
        """验宝点格子：点该格中心，指令交给 ③（ActionSink）。
        你说「点框取中心可行」，这里同样取子格中心。

        白框整块是 OUTPUT 组件（不是 CLICK），子格点击是「白框区域内的点」，
        所以直接交给 ③，不走顶层组件的 kinds 校验。
        """
        cell = self._find(index)
        action = Action(
            "click", self._white().id,
            point=tuple(cell["center"]),
            extra={"grid_cell": index, "row": cell["row"], "col": cell["col"], **extra},
        )
        try:
            delivered = bool(self.fw.sink.deliver(action))
        except Exception as e:
            return ActionResult(False, action.to_dict(), detail=f"动作落地失败：{e}")
        return ActionResult(True, action.to_dict(), delivered=delivered)

    def _find(self, index: int) -> dict:
        for c in self.cells()["cells"]:
            if c["index"] == index:
                return c
        raise ValueError(f"没有第 {index} 格（共 {len(self.cells()['cells'])} 格）")
