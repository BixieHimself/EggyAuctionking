"""情报历史整合：3.png 信号 + 详情切换 + 白框抓取，对外只留两个接口。

对外：
    view_intel_history()   查框架攒下来的累积记录，不碰画面
    check_intel_now()      现场查当前这一屏最新的，读完立刻把白框关回格子

内部自动链路：
    3.png 绿框一直读，文字里含「即将揭晓情报」→ 等 2 秒 → 点详情展开
    → 抓白框历史文字 → 追加存档 → 点详情关回格子。
    系统情报过多时新条目会把旧的挤出画面，存档就是留给判断程序兜底的。

开新一局时，结算 watcher 点到「再来一局」会调 clear() 清掉全部存档。
"""
from __future__ import annotations

from time import time
from typing import TYPE_CHECKING

from numpy import asarray, float32

if TYPE_CHECKING:
    from .api import Framework

from .grid import _peaks

MIN_TICK_INTERVAL = 0.25
GRID_LINE_MIN = 3


class IntelMemoryHub:
    def __init__(self, fw: "Framework"):
        self.fw = fw
        self.records: list[dict] = []
        self.reveal_delay = 2.0
        self.min_interval = MIN_TICK_INTERVAL
        self.pending = False
        self._deadline = 0.0
        self._signal_seen = False
        self._last_tick = 0.0
        self._busy = False
        self._next_index = 1
        self.last_error: str | None = None

    # ---------- 白框判据 ----------
    def _white_crop(self, frame, *, hires: bool = False):
        for c in self.fw.registry.all():
            if c.color == "white":
                if hires:
                    # OCR 识字用未压缩采集原帧按框等比换算的裁块；
                    # 格线判据仍用归一帧（阈值按标注尺度标定）。
                    return self.fw.crop_box(c.box)
                x1, y1, x2, y2 = c.box.as_list()
                return frame[y1:y2, x1:x2]
        raise RuntimeError("包里没有白框（拍卖屏格子矩阵）")

    @staticmethod
    def _grid_lines(crop) -> tuple[int, int]:
        g = asarray(crop).astype(float32).mean(2)
        return len(_peaks(g.mean(0))), len(_peaks(g.mean(1)))

    def probe_view(self) -> str:
        """看白框内容判详情按钮处于哪一边，并把内部记账同步成画面实况。

        格线明显 = 还是格子矩阵，对应上角/未展开，要先点详情。
        没有格线 = 历史文字已经在白框里，对应下角/已展开，不用再点开。
        """
        frame = self.fw.latest_frame()
        if frame is None:
            return self.fw.detail_hub.view
        xs, ys = self._grid_lines(self._white_crop(frame))
        view = "grid" if xs >= GRID_LINE_MIN and ys >= GRID_LINE_MIN else "history"
        self.fw.detail_hub.view = view
        return view

    def _read_white(self) -> tuple[str | None, str | None]:
        """★ 整个自动链路里唯一唤醒 OCR 的地方：白框确实是历史态才读。"""
        frame = self.fw.latest_frame()
        if frame is None:
            return None, "还没有收到任何画面，外部程序要先 push_frame"
        try:
            return self.fw._read_text(self._white_crop(frame, hires=True),
                                      scope="white_history"), None
        except Exception as e:
            return None, str(e)

    # ---------- 存档 ----------
    def _add(self, text: str | None, *, source: str, view_before: str = "") -> dict:
        """只追加，不覆盖。连续两条完全相同的不重复记，避免同一屏刷出多条。"""
        if not text or not text.strip():
            return {"saved": False, "reason": "文字为空，不存档"}
        if self.records and self.records[-1]["text"] == text \
                and self.records[-1]["source"] == source:
            return {"saved": False, "reason": "与上一条相同，不重复追加",
                    "record_index": self.records[-1]["index"]}
        cur = self.fw.frames.latest()
        rec = {
            "index": self._next_index,
            "ts": cur[1] if cur else time(),
            "seq": cur[0] if cur else 0,
            "text": text,
            "source": source,
            "view_before": view_before,
        }
        self._next_index += 1
        self.records.append(rec)
        return {"saved": True, "record_index": rec["index"]}

    def view_history(self) -> dict:
        """★ 查看历史：只读框架里的累积记录，不触发任何点击、不改画面。"""
        return {
            "count": len(self.records),
            "records": [dict(r) for r in self.records],
            "note": "每次抓到一条就往后追加；开新的一局时由结算流程清空",
        }

    def clear(self) -> dict:
        """开新的一局了，上一局情报作废。"""
        n = len(self.records)
        self.records = []
        self.pending = False
        self._signal_seen = False
        self._deadline = 0.0
        return {"cleared": n, "count": 0}

    # ---------- 一次现场抓取 ----------
    def _capture(self, *, timeout: float, source: str) -> dict:
        """查当前这一屏。

        上角（白框是格子）：点详情展开 → 确认白框真的变成历史态 → 这时才 OCR。
        下角（历史文字已在白框）：不重复点开，直接 OCR。
        两条读完都点一下详情，把白框翻回上角恢复格子。
        """
        view_before = self.probe_view()
        detail_clicks = []
        errors = []

        if view_before == "grid":
            opened = self.fw.detail_hub.toggle(wait=True, timeout=timeout)
            detail_clicks.append(opened.get("click"))
            if not opened.get("ok"):
                errors.append(opened.get("detail") or "展开点击没发出去")
            if opened.get("wait_timed_out"):
                errors.append(opened.get("detail") or "等展开画面超时")
            # 没切成历史态 = 白框还是格子。格子不进 OCR，也不存档。
            if self.probe_view() != "history":
                self.fw.detail_hub.view = "grid"
                return {
                    "ok": False, "text": None, "view_before": "grid",
                    "detail_clicks": detail_clicks,
                    "detail_click_count": len(detail_clicks),
                    "restored_to_grid": True,
                    "wait_timed_out": bool(opened.get("wait_timed_out")),
                    "detail": "白框没切成历史态，格子不进 OCR，也不存档",
                    "saved": False,
                }

        text, err = self._read_white()          # ★ 只在这一下唤醒 OCR
        if err:
            errors.append(err)

        closed = self.fw.detail_hub.toggle(wait=True, timeout=timeout)
        detail_clicks.append(closed.get("click"))
        if closed.get("wait_timed_out"):
            errors.append(closed.get("detail") or "等关回格子超时")

        # 两条分支收尾一样：点一下详情翻回上角，白框回到格子，不挡验宝点格
        self.fw.detail_hub.view = "grid"
        saved = self._add(text, source=source, view_before=view_before)
        return {
            "ok": bool(text) and not err,
            "text": text,
            "view_before": view_before,
            "detail_clicks": detail_clicks,
            "detail_click_count": len(detail_clicks),
            "restored_to_grid": True,
            "wait_timed_out": bool(closed.get("wait_timed_out")),
            "detail": "；".join(e for e in errors if e),
            **saved,
        }

    def check_now(self, *, timeout: float = 2.0) -> dict:
        """★ 现在立马查：现场跑一轮，把当前这一屏最新的历史返回给程序。"""
        if self._busy:
            return {"ok": False, "text": None, "detail": "正在跑一次情报抓取，稍后再查",
                    "restored_to_grid": True}
        self._busy = True
        try:
            out = self._capture(timeout=timeout, source="now")
            out["note"] = "读完已点详情把白框关回格子；这一份也追加进了累积存档"
            return out
        finally:
            self._busy = False

    # ---------- 自动链路：挂在 push_frame 上，不用程序启动 ----------
    def _signal_matched(self) -> bool:
        """3.png「即将揭晓情报」纯图片匹配，不唤醒 OCR。"""
        frame = self.fw.latest_frame()
        if frame is None:
            return False
        try:
            return bool(self.fw.visual.match("intel_reveal", frame)["matched"])
        except Exception as e:
            self.last_error = str(e)
            return False

    def tick(self, *, force: bool = False) -> dict:
        """每帧调一次。带节流；不阻塞收帧，2 秒延迟靠后续帧到点触发。"""
        if self._busy:
            return {"ran": False, "detail": "正在抓取，跳过本次检测"}
        now = time()
        if not force and now - self._last_tick < self.min_interval:
            return {"ran": False, "detail": "节流跳过"}
        self._last_tick = now
        self.last_error = None

        matched = self._signal_matched()
        # 边沿触发：从没匹配变成匹配才算一次，连续帧不重复排队
        if matched and not self._signal_seen:
            self._signal_seen = True
            self.pending = True
            self._deadline = now + max(0.0, self.reveal_delay)
        elif not matched:
            self._signal_seen = False

        if not (self.pending and now >= self._deadline):
            return {"ran": True, "matched": matched, "pending": self.pending,
                    "detail": "等 2 秒后抓取" if self.pending else "绿框检测中"}

        self._busy = True
        try:
            out = self._capture(timeout=2.0, source="auto")
        finally:
            self._busy = False
            self.pending = False
            self._deadline = 0.0
        return {"ran": True, "matched": True, "pending": False,
                "captured": out.get("ok"), "record_index": out.get("record_index"),
                "text": out.get("text"), "detail": out.get("detail")}
