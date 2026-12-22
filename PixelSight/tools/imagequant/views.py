"""「详情」toggle：白框在 格子矩阵 ↔ 情报历史记录 之间切换。

你描述的链路（判断程序自己串，框架不做任何判断）：
    ① 判断程序读 3.png 绿框文字，看到「即将揭晓情报」
    ② 判断程序点 5.4.2.1.png 的「详情」蓝框
    ③ 白框从格子变成情报历史记录（就是 4 提示详.jpg 中间那块
       「第1/5轮 系统提示 / 竞拍信息…」列表），文字返回给判断程序
    ④ 判断程序再点一下「详情」，历史记录又变回格子

框架只提供接口 + 记一个显示状态（grid / history），跟刷新次数一样是记账，
不是判断。实际点击仍然交给 ③（ActionSink）。

另外白框「格子详内容看不了」的问题在 grid.py：自动切格、逐格裁图/OCR/点击。
"""
from __future__ import annotations

from time import sleep, time
from typing import TYPE_CHECKING

from numpy import abs as np_abs, int16

if TYPE_CHECKING:
    from .api import Framework

from .models import Action

INTEL_REVEAL_SIGNAL = "即将揭晓情报"
# pro 包新增「4 角色技能情报.jpg」：弹窗正文第一行固定带这个标签，
# 技能名（如「运气游戏」）会变，标签不会。
CHAR_SKILL_SIGNAL = "【角色技能】"
REGION_CHANGE_THRESHOLD = 3.0
DEFAULT_WAIT_TIMEOUT = 2.0


class DetailViewHub:
    def __init__(self, fw: "Framework"):
        self.fw = fw
        self.view = "grid"          # "grid" | "history"
        self.toggle_count = 0

    def _detail_component(self):
        cs = self.fw.registry.by_name("详情")
        if not cs:
            raise RuntimeError("没找到名为「详情」的组件（5.4.2.1.png#blue#1）")
        return cs[0]

    def _white(self):
        cs = [c for c in self.fw.registry.all() if c.color == "white"]
        if not cs:
            raise RuntimeError("没找到白框（拍卖屏格子矩阵）")
        return cs[0]

    def _white_crop(self, frame):
        x1, y1, x2, y2 = self._white().box.as_list()
        return frame[y1:y2, x1:x2]

    # ---------- ① 信号：读 3.png 绿框文字（框架不判断） ----------
    def signal(self) -> dict:
        """读 3.png 那个绿框的文字，原样返回。判断程序自己比对
        INTEL_REVEAL_SIGNAL（「即将揭晓情报」），框架不替它决定。"""
        cs = self.fw.registry.by_name("系统情报")
        if not cs:
            raise RuntimeError("没找到名为「系统情报」的组件（3.png#green#0）")
        obs = self.fw.read(cs[0].id)
        return {
            "name": cs[0].name or "系统情报",
            "text": obs.text,
            "error": obs.error,
            "match_signal": INTEL_REVEAL_SIGNAL,
            "matched": bool(obs.text and INTEL_REVEAL_SIGNAL in obs.text),
        }

    # ---------- ②③④ 详情 toggle ----------
    def _wait_for_change(self, prev_seq, prev_crop, timeout):
        deadline = time() + max(0.0, timeout)
        while True:
            cur = self.fw.frames.latest()
            if cur is not None:
                seq, _ts, frame = cur
                if seq != prev_seq:
                    try:
                        now = self._white_crop(frame)
                        if prev_crop is None or now.shape != prev_crop.shape:
                            return seq, frame
                        diff = float(np_abs(now.astype(int16) - prev_crop.astype(int16)).mean())
                        if diff >= REGION_CHANGE_THRESHOLD:
                            return seq, frame
                    except Exception:
                        return seq, frame
            if time() >= deadline:
                return None, None
            sleep(0.01)

    def toggle(self, *, wait: bool = True,
               timeout: float = DEFAULT_WAIT_TIMEOUT) -> dict:
        """点一下「详情」，在 格子 ↔ 情报历史记录 之间切换。

        切到 history 时，把白框里所有情报历史文字重新 OCR 返回给判断程序；
        切回 grid 时返回 view="grid"，并附带格子矩阵信息（见 grid_cells）。
        """
        comp = self._detail_component()
        prev = self.fw.frames.latest()
        prev_seq = prev[0] if prev else None
        prev_crop = self._white_crop(prev[2]) if prev else None

        click = self.fw.execute(Action("click", comp.id, extra={"detail_toggle": True}))
        if not click.ok:
            return {"ok": False, "view": self.view, "click": click.to_dict(),
                    "detail": "详情点击指令没发出去，显示状态不变"}

        old_view = self.view
        self.view = "history" if self.view == "grid" else "grid"
        self.toggle_count += 1

        waited = False
        timed_out = False
        if wait:
            _seq, new_frame = self._wait_for_change(prev_seq, prev_crop, timeout)
            if new_frame is not None:
                waited = True
            else:
                timed_out = True

        # 点详情本身不 OCR。白框是格子态时永远不转文字；
        # 只有情报链路确认白框已是历史态，才按需唤醒 OCR 读一次。
        detail = ""
        if timed_out:
            detail = (f"等白框切换超时（{timeout}s）：点击指令已交给 ③，"
                      "但 ① 还没送进切换后的画面")
        return {
            "ok": True,
            "view": self.view,
            "old_view": old_view,
            "toggle_count": self.toggle_count,
            "ocr_used": False,
            "history_updated": waited and self.view == "history",
            "wait_timed_out": timed_out,
            "click": click.to_dict(),
            "detail": detail,
            "note": "再调一次 toggle() 就切回去；点详情不 OCR，白框转文字由情报链路按需唤醒",
        }

    def read_history(self) -> dict:
        """当前是历史视图时，把白框里所有情报历史文字返回给判断程序。"""
        if self.view != "history":
            return {"ok": False, "view": self.view, "text": None,
                    "detail": "当前白框是格子矩阵，不是情报历史记录；先 toggle_detail()"}
        try:
            text = self.fw._read_text(self.fw.crop(self._white().id),
                                      scope="intel_history")
        except Exception as e:
            return {"ok": False, "view": self.view, "text": None, "detail": str(e)}
        return {"ok": True, "view": "history", "text": text,
                "note": "原样返回 OCR 文字，框架不解析、不判断哪条情报重要"}

    def state(self) -> dict:
        return {"view": self.view, "toggle_count": self.toggle_count,
                "signal": INTEL_REVEAL_SIGNAL}
