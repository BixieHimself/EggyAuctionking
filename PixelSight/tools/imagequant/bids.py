"""6 历史出价页：把「历史出价」表格正确解析成结构化数据并返回。

点 5.4.2.1.png 的「历史出价」红框后打开第 6 页，6.png 三个框：
    6.png#green#0  [258,45,455,101]     标题「历史出价」
    6.png#green#1  [180,170,1094,540]   整张表格：表头 第1/5轮~第5/5轮，
                                        4 个玩家 × 5 轮的出价（未出价显示 --）
    6.png#red#2    [1056,41,1121,106]   右上角 X 关闭按钮

问题：直接 read("6.png#green#1") 会把整张表 OCR 成一坨文字，
判断程序根本对不上「哪个玩家在第几轮出了多少钱」。跟白框格子一样，
这里按表格线切成单元格，逐格 OCR，返回结构化数据。

框架只负责「切格 + OCR + 组装」，不判断谁出价高、不判断该不该跟价。
实际点击（打开 / 关闭）仍交给 ③（ActionSink）。
"""
from __future__ import annotations

from time import sleep, time
from typing import TYPE_CHECKING

from numpy import asarray, diff, float32, mean, median, ndarray, where

if TYPE_CHECKING:
    from .api import Framework

from .models import Action, ActionResult

TABLE_SOURCE_PNG = "6.png"
TABLE_COLOR = "green"
NO_BID_MARKS = {"--", "—", "-", "－", "", "――", "-- --"}


# ---------- 表格线检测 ----------
def _groups(vals: ndarray, thresh: float, gap: int = 3) -> list[int]:
    idx = where(vals > thresh)[0]
    groups: list[list[int]] = []
    for x in idx:
        if groups and x - groups[-1][-1] <= gap:
            groups[-1].append(x)
        else:
            groups.append([x])
    return [int(mean(g)) for g in groups]


def detect_table_lines(crop_rgb: ndarray) -> dict:
    """返回 {"xs":[...], "ys":[...]}（相对裁图的坐标）。

    表格线是贯穿整行/整列的浅色细线，用「该列/行浅色像素占比 > 0.55」
    找，比用文字投影稳。竖线里第一列（玩家名列）浅棕背景会造成假线，
    用「等距外推」把真正的数据列线补齐、把假线剔掉。
    """
    g = asarray(crop_rgb).astype(float32).mean(2)
    bright = g > 140
    colratio = bright.mean(0)
    rowratio = bright.mean(1)

    ry = _groups(rowratio, 0.55)
    cx = _groups(colratio, 0.55)

    # 竖线：找近似等距的一组（数据列间距 ~148px），往前外推到左边界
    xs: list[int] = []
    if len(cx) >= 3:
        diffs = diff(cx)
        step = float(median(diffs[diffs > 60])) if (diffs > 60).any() else 148.0
        # 从最靠右的线出发，保留与等距序列吻合的
        anchor = cx[-1]
        seq = [anchor]
        for c in reversed(cx[:-1]):
            if abs((seq[0] - c) - step) <= 20:
                seq.insert(0, c)
        if len(seq) >= 3:
            first = seq[0]
            while first - step > 20:
                first = int(round(first - step))
                seq.insert(0, first)
            seq.insert(0, 0)                     # 绿框左边界
            # 最后一条检测线若已贴近右边界，就别再加一条 6px 的窄列
            if g.shape[1] - seq[-1] > step * 0.4:
                seq.append(g.shape[1])
            xs = sorted(set(seq))
    if len(xs) < 4:                              # 兜底：6 列均分
        xs = [int(round(k * g.shape[1] / 6)) for k in range(7)]
    if len(ry) < 3:                              # 兜底：5 行均分
        ry = [int(round(k * g.shape[0] / 5)) for k in range(6)]

    return {"xs": xs, "ys": ry}


def _norm_bid(text: str | None) -> dict:
    """把 OCR 文本格式化成「出价数字 / 未出价」。只做格式化，不做博弈判断。

    只认「纯数字 + 可选 $ / , / 空格 / 小数点」，避免把
    「第1/5轮」「凸荔13」这类文字里的数字误当金额。
    """
    raw = (text or "").strip()
    if raw in NO_BID_MARKS:
        return {"text": raw, "value": None, "status": "未出价"}
    cleaned = raw.replace("，", ",").replace(",", "").replace("$", "") \
                 .replace("￥", "").replace(" ", "").replace(".", "")
    if cleaned.isdigit() and cleaned:
        return {"text": raw, "value": int(cleaned), "status": "已出价"}
    return {"text": raw, "value": None, "status": "无法解析"}


class BidTableHub:
    def __init__(self, fw: "Framework"):
        self.fw = fw

    def _source(self) -> str:
        # 最新 pro 包把这张标注层从 6.png 改名为 7.png。框架代码按旧包写，
        # 直接拿常量精确比 c.source_png 会全落空；统一走 registry 的别名解析，
        # 旧包与 pro 包都不用再各维护一份编号表。
        return self.fw.registry.resolve_png(TABLE_SOURCE_PNG)

    def _table(self):
        src = self._source()
        cs = [c for c in self.fw.registry.all()
              if c.source_png == src and c.color == TABLE_COLOR
              and c.box.w > 400]
        if not cs:
            raise RuntimeError(f"{src} 里没找到表格大绿框")
        return cs[0]

    def _title_comp(self):
        src = self._source()
        cs = [c for c in self.fw.registry.all()
              if c.source_png == src and c.color == TABLE_COLOR
              and c.box.w <= 400]
        return cs[0] if cs else None

    def _close_comp(self):
        src = self._source()
        cs = [c for c in self.fw.registry.all()
              if c.source_png == src and c.color == "red"]
        return cs[0] if cs else None

    def _cells_geometry(self, frame, *, rows=None, cols=None) -> dict:
        c = self._table()
        x1, y1, x2, y2 = c.box.as_list()
        crop = frame[y1:y2, x1:x2]
        lines = detect_table_lines(crop)
        xs, ys = lines["xs"], lines["ys"]

        # rows/cols 由判断程序传入时强制等分（比如它从别处知道有几轮）
        if rows and rows >= 2:
            ys = [int(round(k * (y2 - y1) / rows)) for k in range(rows + 1)]
        if cols and cols >= 2:
            xs = [int(round(k * (x2 - x1) / cols)) for k in range(cols + 1)]

        cells = []
        for r in range(len(ys) - 1):
            for cc in range(len(xs) - 1):
                bx1, bx2 = x1 + xs[cc], x1 + xs[cc + 1]
                by1, by2 = y1 + ys[r], y1 + ys[r + 1]
                cells.append({
                    "row": r, "col": cc,
                    "box": [bx1, by1, bx2, by2],
                    "center": [(bx1 + bx2) // 2, (by1 + by2) // 2],
                })
        return {
            "table_box": [x1, y1, x2, y2], "xs": [x1 + v for v in xs],
            "ys": [y1 + v for v in ys],
            "rows": len(ys) - 1, "cols": len(xs) - 1,
            "cells": cells,
        }

    def _ocr_box(self, frame, box: list[int]) -> tuple[str | None, str | None]:
        x1, y1, x2, y2 = box
        try:
            return self.fw._read_text(frame[y1:y2, x1:x2], scope="bid_table"), None
        except Exception as e:
            return None, str(e)

    # ---------- 核心：一次解析整张表并返回 ----------
    def parse(self, *, rows=None, cols=None) -> dict:
        _seq, _ts, frame = self.fw.frames.require()
        geo = self._cells_geometry(frame, rows=rows, cols=cols)
        by_rc = {(c["row"], c["col"]): c for c in geo["cells"]}

        # 按 (行,列) 缓存 OCR 结果：表头 / 玩家名 / 出价格各跑一次，不重复调真实 OCR
        cache: dict[tuple[int, int], tuple[str | None, str | None]] = {}

        def ocr_rc(r: int, cc: int):
            key = (r, cc)
            if key not in cache:
                cache[key] = self._ocr_box(frame, by_rc[key]["box"])
            return cache[key]

        # 表头（第 0 行）与玩家名（第 0 列），用来给每个出价格贴标签
        rounds, players = [], []
        errors = []
        for cc in range(1, geo["cols"]):
            txt, err = ocr_rc(0, cc)
            rounds.append((txt or "").strip())
            if err:
                errors.append(f"表头[{cc}]: {err}")
        for r in range(1, geo["rows"]):
            txt, err = ocr_rc(r, 0)
            players.append((txt or "").strip())
            if err:
                errors.append(f"玩家[{r}]: {err}")

        # 组装结构化数据（左上角空格不 OCR）
        bids, cells_out = [], []
        by_player: dict[str, dict] = {}
        for r in range(geo["rows"]):
            for cc in range(geo["cols"]):
                cell = by_rc[(r, cc)]
                if r == 0 and cc == 0:
                    txt, err = "", None
                else:
                    txt, err = ocr_rc(r, cc)
                if err:
                    errors.append(f"格[{r},{cc}]: {err}")
                info = {"row": r, "col": cc, "box": cell["box"],
                        "center": cell["center"], "text": txt}
                if r == 0 and cc == 0:
                    info["kind"] = "corner"
                elif r == 0:
                    info["kind"] = "header"
                    info["round"] = rounds[cc - 1] if cc - 1 < len(rounds) else ""
                elif cc == 0:
                    info["kind"] = "player"
                    info["player"] = players[r - 1] if r - 1 < len(players) else ""
                else:
                    player = players[r - 1] if r - 1 < len(players) else f"玩家{r}"
                    rnd = rounds[cc - 1] if cc - 1 < len(rounds) else f"轮{cc}"
                    parsed = _norm_bid(txt)
                    info.update({"kind": "bid", "player": player, "round": rnd, **parsed})
                    bids.append({"player": player, "round": rnd, **parsed})
                    by_player.setdefault(player, {})[rnd] = parsed
                cells_out.append(info)

        # 整块 OCR 原文，兜底（万一表格线没切准，判断程序还能自己看）
        x1, y1, x2, y2 = geo["table_box"]
        raw_text, raw_err = self._ocr_box(frame, [x1, y1, x2, y2])
        if raw_err:
            errors.append(f"整表: {raw_err}")

        title, title_err = None, None
        tc = self._title_comp()
        if tc is not None:
            title, title_err = self._ocr_box(frame, tc.box.as_list())
        if title_err:
            errors.append(f"标题: {title_err}")

        # ★ 把表格拼成文字：判断程序「请求历史出价」时直接拿这一坨文字，
        #   结构化的 cells / bids / by_player 也一并保留。
        head = (title or "历史出价").strip() or "历史出价"
        lines = [head, "玩家\\轮次\t" + "\t".join(rounds)]
        for r, player in enumerate(players, start=1):
            row = []
            for cc in range(1, geo["cols"]):
                txt, _ = ocr_rc(r, cc)            # 复用缓存，不重复跑 OCR
                row.append((txt or "").strip() or "--")
            lines.append(player + "\t" + "\t".join(row))
        table_text = "\n".join(lines)

        return {
            "ok": True,
            "text": table_text,                   # ★ 表格 → 文字
            "table_text": table_text,             # 同值别名，方便找
            "title": (title or "").strip(),
            "rounds": rounds,
            "players": players,
            "rows": geo["rows"], "cols": geo["cols"],
            "cell_count": len(cells_out),
            "cells": cells_out,                  # 每格：kind / 标签 / text / box / center
            "bids": bids,                        # 只列出价格，20 条
            "by_player": by_player,              # {玩家: {轮次: {text,value,status}}}
            "raw_text": raw_text,                # 整表 OCR 兜底
            "lines": {"xs": geo["xs"], "ys": geo["ys"]},
            "errors": errors,
            "note": "框架只切格+OCR+组装，不判断谁出价高、不决定跟不跟价",
        }

    # ---------- 单格 ----------
    def crop_cell(self, row: int, col: int):
        _seq, _ts, frame = self.fw.frames.require()
        geo = self._cells_geometry(frame)
        for c in geo["cells"]:
            if c["row"] == row and c["col"] == col:
                x1, y1, x2, y2 = c["box"]
                return frame[y1:y2, x1:x2]
        raise ValueError(f"没有第 {row} 行第 {col} 列（共 {geo['rows']}×{geo['cols']}）")

    def read_cell(self, row: int, col: int) -> dict:
        crop = self.crop_cell(row, col)
        try:
            txt, err = self.fw._read_text(crop, scope="bid_table"), None
        except Exception as e:
            txt, err = None, str(e)
        return {"row": row, "col": col, "text": txt, **_norm_bid(txt), "error": err}

    # ---------- 关闭（点击交给 ③） ----------
    def close(self) -> ActionResult:
        comp = self._close_comp()
        if comp is None:
            return ActionResult(False, {}, detail=f"{self._source()} 里没有红框（关闭按钮）")
        return self.fw.execute(Action("click", comp.id, extra={"close_bid_history": True}))

    # ---------- 便捷组合：点「历史出价」→ 等新帧 → 解析返回 ----------
    def open_and_parse(self, *, timeout: float = 2.0, rows=None, cols=None) -> dict:
        """判断程序决定要看历史出价时调一次：点开 + 等新帧 + 返回解析结果。
        框架不做判断，只是把「点 → 等 → 解析」串起来省一次往返。"""
        openers = self.fw.registry.by_name("历史出价")
        if not openers:
            return {"ok": False, "detail": "没找到「历史出价」红框组件"}
        prev = self.fw.frames.latest()
        prev_seq = prev[0] if prev else None
        click = self.fw.execute(Action("click", openers[0].id,
                                       extra={"open_bid_history": True}))
        if not click.ok:
            return {"ok": False, "detail": "打开指令没发出去", "click": click.to_dict()}

        deadline = time() + max(0.0, timeout)
        got_new = False
        while time() < deadline:
            cur = self.fw.frames.latest()
            if cur is not None and cur[0] != prev_seq:
                got_new = True
                break
            sleep(0.01)
        if not got_new:
            return {"ok": True, "opened": False, "wait_timed_out": True,
                    "detail": f"等新画面超时（{timeout}s）：点击已交给 ③，但 ① 还没送进历史出价页",
                    "click": click.to_dict()}
        result = self.parse(rows=rows, cols=cols)
        result["opened"] = True
        result["wait_timed_out"] = False
        result["click"] = click.to_dict()
        return result

    # ---------- ★ 请求历史出价：点开 → 变文字返回 → 自动点 X 关闭 ----------
    def request(self, *, timeout: float = 2.0, rows=None, cols=None,
                auto_close: bool = True, wait_close: float = 0.8) -> dict:
        """判断程序「请求历史出价」就调这一个。

        点「历史出价」→ 等 ① 送进第 6 页 → 把表格变成文字（text）+ 结构化数据
        → **自动点右上角 X 关闭**，关闭指令交给 ③，不影响后续流程。
        """
        result = self.open_and_parse(timeout=timeout, rows=rows, cols=cols)
        if not result.get("ok") or not result.get("opened"):
            result["closed"] = False
            result["detail"] = result.get("detail", "历史出价页没打开，未执行关闭")
            return result
        if not auto_close:
            result["closed"] = False
            return result

        prev = self.fw.frames.latest()
        prev_seq = prev[0] if prev else None
        cl = self.close()
        result["closed"] = cl.ok
        result["close_click"] = cl.to_dict()

        # 等 ① 送回关闭后的画面（短超时，超时也照常返回，绝不阻塞后续）
        deadline = time() + max(0.0, wait_close)
        back = False
        while time() < deadline:
            cur = self.fw.frames.latest()
            if cur is not None and cur[0] != prev_seq:
                back = True
                break
            sleep(0.01)
        result["returned_to_previous_page"] = back
        result["detail"] = (
            "表格已变成文字返回，并自动点了 X 关闭，不影响后续"
            if cl.ok else "表格已返回，但关闭指令没发出去，请检查 ③"
        )
        result["note"] = "请求历史出价 = 点开 + 文字/结构化返回 + 自动关闭，一条接口搞定"
        return result
