"""格子查询格式 · 在老格式后面补「未知轮廓」与「只有轮廓」的坐标。

代码依据（完整解包 134 个 .luac 逐字节读到底）：

- `common_config.lua`：`DisplayType` 五级 `HIDDEN/QUALITY/OUTLINE/
  QUALITY_OUTLINE/FULL` = 1..5；`Quality` 六个 = WHITE/GREEN/BLUE/
  PURPLE/ORANGE/RED。`HIDDEN` 不是第七品质。
- `Ogc3Player._write_display`：每件下发 `row/col/w/h/quality/display_type/
  display_slot`。`display_slot` 是随机 (dr,dc)，**品质色点只挂一格**；
  轮廓是整件 w×h 矩形。所以「只有品质」在画面上是一个孤立色点，
  「只有轮廓」是一个矩形框，两者必须分开报。
- `server_game_collection.lua` 的 691 件藏品 size=[w,h]：轮廓一定是矩形，
  合法占格数只有 `{1,2,3,4,6,8,9,12,15,16,20,25}`。据此把只有轮廓的
  连通格补成最小外接矩形，**多格就把每一格的坐标都列全**（4 格给 4 个坐标）。
- `player_handlers.lua` main 顶层 pc 35-66 三档验宝表：
  `QUALITY → QUALITY_OUTLINE`（点一下补轮廓）、
  `OUTLINE → QUALITY_OUTLINE`（点一下补品质）。判断程序拿到坐标后
  先判这个品质值不值得验宝，值就 `fw.inspect_cell(Y, X)`。

坐标口径与 `fw.inspect_cell(Y, X)` 完全一致：
  **Y = 横列 1..10，X = 竖行 1..总行数**（总行数 = 格数/10，拼接长图的全局行号）。

本模块只往已有 `qualities` 字典里**追加**字段，不改 count / cells_total /
items 里任何一个原有值，三张标定图的旧标准答案不受影响。
历史缓存只管「本轮最后一次查询结果」，不含任何触发器监听/时序代码。
"""
from __future__ import annotations

from collections import defaultdict
from time import time
from typing import Any

from numpy import asarray, ndarray

from .gameplay import legal_shapes
from .grid_display import (
    DISPLAY_NAMES, LEGAL_CELL_COUNTS, OUTLINE, QUALITY, QUALITY_NAMES,
    QUALITY_OUTLINE, analyze_grid_display, inspect_transition,
)

# 老格式七栏：未知 + 六个品质。「以此类推覆盖所有的品质」= 六栏全加字段。
_ALL_SLOTS = ("未知",) + tuple(QUALITY_NAMES)


def _coord_of(cell: dict, *, role: str = "quality_only",
              level: int = 1) -> dict:
    """一格 → 一个可直接喂给 inspect_cell 的坐标条目。

    `level` 由外部通道注入（`InspectUp` 会抬档）；默认 1 与旧版一致。
    """
    y, x = int(cell["Y"]), int(cell["X"])
    t = inspect_transition(cell["display_type"], level)
    return {
        "Y": y, "X": x,
        "row": x, "col": y,
        "quality": cell.get("quality_name") or "未知",
        "display_type": cell["display_type"],
        "display_name": cell.get("display_name")
                        or DISPLAY_NAMES.get(cell["display_type"], "?"),
        "inspect_next": t["to_name"],
        "inspect_gained": t["gained"],
        "inspect_call": f"inspect_cell(Y={y}, X={x})",
        "role": role,
    }


def _outline_blocks(display: dict | None, *, level: int = 1
                    ) -> tuple[list[dict], int]:
    """把「只有轮廓、没有品质」的格子连成矩形块，每块展开**全部**格坐标。

    轮廓是整件 w×h 矩形（`_write_display` 下发 w/h），逐格检测只会亮在
    四边，内部格可能判成 HIDDEN，所以对连通域取最小外接矩形补齐，
    保证 4 格就返回 4 个坐标、不漏一格。
    """
    if not display or not display.get("cells"):
        return [], 0
    seeds = {(int(c["X"]) - 1, int(c["Y"]) - 1)
             for c in display["cells"]
             if c["display_type"] == OUTLINE}
    if not seeds:
        return [], 0
    seen: set[tuple[int, int]] = set()
    comps: list[list[tuple[int, int]]] = []
    for s in sorted(seeds):
        if s in seen:
            continue
        queue, comp = [s], []
        seen.add(s)
        while queue:
            r, c = queue.pop()
            comp.append((r, c))
            for nr, nc in ((r + 1, c), (r - 1, c), (r, c + 1), (r, c - 1)):
                if (nr, nc) in seeds and (nr, nc) not in seen:
                    seen.add((nr, nc))
                    queue.append((nr, nc))
        comps.append(comp)

    items = []
    for comp in comps:
        r0 = min(r for r, _ in comp)
        r1 = max(r for r, _ in comp)
        c0 = min(c for _, c in comp)
        c1 = max(c for _, c in comp)
        coords = []
        for r in range(r0, r1 + 1):
            for c in range(c0, c1 + 1):
                t = inspect_transition(OUTLINE, level)
                coords.append({
                    "Y": c + 1, "X": r + 1,
                    "row": r + 1, "col": c + 1,
                    "quality": "未知",
                    "display_type": OUTLINE,
                    "display_name": "OUTLINE",
                    "inspect_next": t["to_name"],
                    "inspect_gained": t["gained"],
                    "inspect_call": f"inspect_cell(Y={c+1}, X={r+1})",
                    "role": "outline_only",
                })
        n = len(coords)
        rect = [r1 - r0 + 1, c1 - c0 + 1]
        # 形状真值双来源：配置表 03312 原文（19 种 w×h，含朝向）
        # + 主资源 691 件还原 CSV。两者逐条对撞全等，03312 为准。
        # 朝向不可交换：1×2 与 2×1 是两种藏品，不做旋转归一化。
        from .cfgtable import cfg_legal_areas, cfg_legal_shapes
        cfg_shapes = cfg_legal_shapes()
        legacy_shapes = legal_shapes()
        shape_legal = tuple(rect) in cfg_shapes
        candidates = [list(s) for s in sorted(cfg_shapes)
                      if s[0] * s[1] == n]
        items.append({
            "quality": "未知",          # 只有轮廓 → 归到未知栏、写「未知」
            "cells": n,
            "visible_cells": len(comp),
            "rect": rect,
            "box": [r0, c0, r1, c1],
            "coords": coords,           # ★ N 格就 N 个坐标，一个不少
            "legal_cells": n in cfg_legal_areas(),
            "legal_cells_source": "配置表 03312（12 种合法占格）",
            # 形状不成立时判断程序该谨慎用坐标；坐标一个不删
            "shape_legal": shape_legal,
            "shape_candidates": candidates,
            "shape_source": "配置表 03312（19 种 w×h 含朝向）+ 玩法包 691 件还原",
            "shape_sources_agree": cfg_shapes == legacy_shapes,
            "shape_legacy_rotated": ((rect[1], rect[0]) in legacy_shapes
                                     and not shape_legal),
            "incomplete": False,
            "edges": [],
            "note": ("display_type=OUTLINE（只有轮廓、没有品质）；"
                     "点一下补品质变 QUALITY_OUTLINE"),
        })
    items.sort(key=lambda d: -d["cells"])
    return items, sum(it["cells"] for it in items)


def attach_unknown_outline(out: dict, image: ndarray | None = None, *,
                           display: dict | None = None,
                           rows: int | None = None,
                           cols: int | None = None,
                           inspect_level: int = 1,
                           item_groups: list[dict] | None = None) -> dict:
    """★ 在查询结果的每个品质字段后面追加「未知轮廓 N 个 + 坐标」。

    老格式原值一个不动：
        qualities[白] = {count, cells_total, items:[{cells, ...}], ...}

    追加（六个品质全都有，一次覆盖）：
        qualities[白]["known_outline"]  = 品质+轮廓齐的件数/占格数
        qualities[白]["unknown_outline"] = {
            label: "还有N个未知轮廓的白色品质",
            count, coords:[{Y,X,...,inspect_call}, ...],
            action: "值就按 coords 调 fw.inspect_cell(Y,X)"
        }

    未知栏额外追加（只有轮廓、没有品质）：
        qualities[未知]["outline_only"] = {
            label, count, cells_total,
            items:[{quality:"未知", cells:N, coords:[N个坐标]}, ...]
        }
        —— 2/3/4 格这种非一格的，coords 里就是 2/3/4 个坐标，全列。

    另加顶层 `query_lines`，每行就是「品质…；还有N个… [坐标]」。
    """
    if "qualities" not in out:
        return out
    qdict = out["qualities"]
    r = int(rows or out.get("rows") or 8)
    c = int(cols or out.get("cols") or 10)

    if display is None and image is not None:
        try:
            display = analyze_grid_display(asarray(image), rows=r, cols=c,
                                           item_groups=item_groups)
        except Exception as e:
            out["unknown_outline_error"] = str(e)
            display = None

    cells = display["cells"] if display else []
    # 只有品质（孤立色点）→ 按品质分桶
    q_only: dict[str, list[dict]] = defaultdict(list)
    for cell in cells:
        if (cell["display_type"] == QUALITY
                and cell.get("quality_name") in QUALITY_NAMES):
            q_only[cell["quality_name"]].append(cell)
    # 只有轮廓（矩形框）→ 连块 + 全坐标
    blocks, outline_cells = _outline_blocks(display, level=inspect_level)
    hidden_n = sum(1 for x in cells if x.get("display_name") == "HIDDEN")

    lines: list[str] = []
    total_unknown_quality = 0
    for q in _ALL_SLOTS:
        info = qdict.get(q)
        if info is None:
            info = {"count": 0, "cells_total": 0, "items": []}
            qdict[q] = info
        items = info.get("items") or []
        known_n = len(items)
        known_cells = sum(int(it.get("cells", 0)) for it in items)

        # 品质+轮廓齐：老格式里就有品质和占格数，这里只做一份说明
        info["known_outline"] = {
            "count": known_n,
            "cells_total": known_cells,
            "note": "品质+轮廓齐，占格数取自原 items[].cells（老格式原值）",
        }

        if q == "未知":
            # 只有轮廓、没有品质 → 归未知栏、写「未知」、带格数与全部坐标
            info["outline_only"] = {
                "label": (f"还有{len(blocks)}个只有轮廓的未知藏品"
                          f"（共{outline_cells}格）"),
                "count": len(blocks),
                "cells_total": outline_cells,
                "items": blocks,
                "coords": [d for it in blocks for d in it["coords"]],
                "note": ("display_type=OUTLINE，没有品质；N 格就给 N 个坐标，"
                         "多格不漏"),
                "action": ("判断程序先判值不值，值就按 coords 里任意 Y/X "
                           "调 fw.inspect_cell(Y, X)；点完补品质"),
            }
            info["unknown_outline"] = {
                "label": (f"还有{hidden_n}个未揭示格子"
                          "（HIDDEN 是显示态不是品质，不参与验宝）"),
                "count": 0, "coords": [],
                "note": "HIDDEN 不是品质",
                "action": "",
            }
            coord_text = ", ".join(
                f"(Y={d['Y']},X={d['X']})"
                for d in info["outline_only"]["coords"])
            lines.append(
                f"未知：品质+轮廓 {known_n}件 {known_cells}格；"
                f"{info['outline_only']['label']}"
                + (f" [{coord_text}]" if coord_text else ""))
        else:
            coords = [_coord_of(x, level=inspect_level)
                      for x in q_only[q]]
            info["unknown_outline"] = {
                "label": f"还有{len(coords)}个未知轮廓的{q}色品质",
                "count": len(coords),
                "coords": coords,
                "note": ("display_type=QUALITY（有品质点、无轮廓）；"
                         "点一下补轮廓变 QUALITY_OUTLINE"),
                "action": ("判断程序先判这个品质值不值得验宝，值就按 coords "
                           "里的 Y/X 调 fw.inspect_cell(Y, X)"),
            }
            total_unknown_quality += len(coords)
            coord_text = ", ".join(
                f"(Y={d['Y']},X={d['X']})" for d in coords)
            lines.append(
                f"{q}：品质+轮廓 {known_n}件 {known_cells}格；"
                f"{info['unknown_outline']['label']}"
                + (f" [{coord_text}]" if coord_text else ""))

    out["unknown_outline_total"] = total_unknown_quality
    out["outline_only_count"] = len(blocks)
    out["outline_only_cells"] = outline_cells
    out["query_lines"] = lines
    out["coord_note"] = ("Y=横列1..10，X=竖行1..总行数（拼接后全局行号）；"
                         "与 fw.inspect_cell(Y, X) 同一口径")
    out["outline_coord_note"] = ("只有轮廓的藏品按整件 w×h 矩形展开，"
                                 "N 格返回 N 个坐标，4 格就 4 个")
    if display is not None:
        out["display_counts"] = display["display_counts"]
        out["quality_counts_from_display"] = display["quality_counts"]
        out["display_type_note"] = display["note"]
        # 只有外部显式注入件几何时才加标记：不传时返回结构与旧版逐键一致。
        if item_groups is not None:
            out["item_source"] = display.get("item_source", "server")
    return out


def display_qualities(analysis: dict) -> dict:
    """从 `analyze_grid_display` 结果构造同构的 `qualities` 字典。

    供 `read_grid_display` 用：品质+轮廓齐的按轮廓矩形合并计占格，
    只有品质的进 unknown_outline.coords，只有轮廓的进未知栏
    outline_only.items（每块带全部坐标）。
    """
    cells = analysis.get("cells") or []
    q: dict[str, Any] = {
        k: {"count": 0, "cells_total": 0, "items": [],
            "unknown_outline": {"label": "", "count": 0,
                                "coords": [], "note": ""}}
        for k in _ALL_SLOTS
    }
    for cell in cells:
        name = cell.get("quality_name") or ""
        dt = cell["display_type"]
        if dt in (QUALITY_OUTLINE, 5) and name in q:   # FULL 也归已知
            q[name]["count"] += 1
            q[name]["cells_total"] += 1
            q[name]["items"].append({
                "cells": 1,
                "box": [cell["row"] - 1, cell["col"] - 1,
                        cell["row"] - 1, cell["col"] - 1],
                "visible_cells": 1, "incomplete": False, "edges": [],
            })
        elif dt == QUALITY and name in q:
            q[name]["unknown_outline"]["coords"].append(_coord_of(cell))
        elif cell.get("display_name") == "HIDDEN":
            q["未知"]["count"] += 1

    blocks, outline_cells = _outline_blocks(analysis)
    for k, info in q.items():
        n = len(info["unknown_outline"]["coords"])
        info["unknown_outline"]["count"] = n
        info["unknown_outline"]["label"] = (
            f"还有{n}个未知轮廓的{k}色品质" if k != "未知" else
            "HIDDEN 不是品质，不参与验宝补轮廓")
        info["unknown_outline"]["note"] = (
            "display_type=QUALITY，点一下补轮廓" if k != "未知" else "")
        info["known_outline"] = {"count": info["count"],
                                 "cells_total": info["cells_total"]}
        if k == "未知":
            info["outline_only"] = {
                "label": (f"还有{len(blocks)}个只有轮廓的未知藏品"
                          f"（共{outline_cells}格）"),
                "count": len(blocks), "cells_total": outline_cells,
                "items": blocks,
                "coords": [d for it in blocks for d in it["coords"]],
                "note": "N 格返回 N 个坐标",
                "action": "值就按 coords 里的 Y/X 调 fw.inspect_cell(Y,X)",
            }
    return q


def query_lines_from_qualities(qualities: dict) -> list[str]:
    """七行文本：品质+轮廓件数/格数 + 未知轮廓数 + 全部坐标。"""
    lines = []
    for k, info in qualities.items():
        ko = info.get("known_outline") or {}
        kn, kc = ko.get("count", 0), ko.get("cells_total", 0)
        if k == "未知":
            oo = info.get("outline_only") or {}
            ds = oo.get("coords") or []
            txt = ", ".join(f"(Y={d['Y']},X={d['X']})" for d in ds)
            lines.append(f"未知：品质+轮廓 {kn}件 {kc}格；"
                         f"{oo.get('label', '还有0个只有轮廓的未知藏品')}"
                         + (f" [{txt}]" if txt else ""))
        else:
            uo = info.get("unknown_outline") or {}
            ds = uo.get("coords") or []
            txt = ", ".join(f"(Y={d['Y']},X={d['X']})" for d in ds)
            lines.append(f"{k}：品质+轮廓 {kn}件 {kc}格；"
                         f"{uo.get('label', '还有0个未知轮廓的该品质')}"
                         + (f" [{txt}]" if txt else ""))
    return lines


def format_query_text(out: dict) -> str:
    """人读的一行行结果，`query_lines` 的文本版。"""
    return "\n".join(out.get("query_lines")
                     or query_lines_from_qualities(out.get("qualities") or {}))


class GridQueryHistory:
    """接口级缓存：**只保存本轮最后一次查询结果**，不保留上一次。

    查询 = 滑动 → 拼接 → 识别 得到的那份数据。旧结果有时效性，
    所以每次查询覆盖式写入；轮次边界一到立刻作废。

    这里只管「存最后一次 / 取最后一次」，**不含触发器监听、事件分类、
    等待稳定、滑动触发** —— 那部分是触发器层的事，由调用方自己接。
    """

    def __init__(self, clock=time):
        self.round_no: int | None = None
        self._last: dict | None = None
        self.query_count = 0
        self._clock = clock

    def store(self, result: dict, *, round_no: int | None = None) -> dict:
        """覆盖式写一次查询；换轮自动清空旧结果。"""
        if (round_no is not None and self.round_no is not None
                and round_no != self.round_no):
            self._last = None        # 旧一轮结果有时效性，不作废会误导判断
        if round_no is not None:
            self.round_no = round_no
        self._last = {
            "ok": bool(result.get("ok", True)),
            "round_no": self.round_no,
            "query_ts": self._clock(),
            "result": result,
            "note": ("本轮最后一次查询（滑动+拼接+识别）；"
                     "旧一轮结果不保留"),
        }
        self.query_count += 1
        return dict(self._last)

    def last_query(self) -> dict:
        """★ 程序调接口拿的最后一次查询结果。"""
        if self._last is None:
            return {"ok": False, "result": None, "round_no": self.round_no,
                    "reason": "本轮还没有查询过格子（旧一轮结果已作废）"}
        return dict(self._last)

    def new_round(self, round_no: int | None = None) -> dict:
        self.round_no = round_no if round_no is not None else (
            (self.round_no or 0) + 1)
        self._last = None
        return {"ok": True, "round_no": self.round_no,
                "history_cleared": True,
                "note": "本轮历史清空，旧一轮结果一条不留"}

    def clear(self) -> dict:
        self._last = None
        return {"ok": True, "history_cleared": True}

    def state(self) -> dict:
        return {"round_no": self.round_no,
                "has_last_query": self._last is not None,
                "query_count": self.query_count,
                "note": "只存本轮最后一次，覆盖式"}
