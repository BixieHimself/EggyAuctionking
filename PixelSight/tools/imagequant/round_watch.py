"""整局会话状态机：0.png 起点 → 整局 → 结算 → 回卷，外加反向接口。

一圈：
  waiting_first_round  0.png 纯模板匹配，命中即拉起，全程不 OCR
  first_round_seen     拉起其余识别，但**还不通知开始**；
                       字消失也靠图片匹配连续两次不命中
  running              0 休眠、推 start；结算绿框靠图片匹配「结束」
  settling             绿框命中 → 推 end、除两蓝外全死、唤醒 OCR + 两蓝；
                       OCR 只服务中间蓝，点完「前往鉴定」中间自己休息
  appraising           OCR 转到右边蓝，服务「加速鉴定」→「再来一局」；
                       点完再来一局 = 新一局，两蓝死、其余仍死、OCR 睡、
                       清存档、只唤醒 0.png

反向只推两个事件：start / end（三选一另外单独一条通道）。
判断程序自己按这两个状态睡或醒：结束之后、没开始之前它不会调任何东西。

对外接口自始至终全开着，框架不因为休眠去关闭它们。休眠只管框架
每帧自动跑的识别与自动点击。

0.png / 轮次大字全程走 visual_match 图片匹配，不调 OCR。
OCR 只在结算段服务两块蓝字（前往鉴定 / 加速鉴定 / 再来一局）。
"""
from __future__ import annotations

from re import compile as re_compile
from time import time
from typing import TYPE_CHECKING

from transitions import Machine

if TYPE_CHECKING:
    from .api import Framework

from .models import Action

ZERO_PNG = "轮次大字"                 # 0.png
GREEN_ID = "10.9.7.8.png#green#2"    # 结算信号「结束」（图片匹配，不 OCR）
MID_BLUE_ID = "10.9.7.8.png#blue#0"  # 「前往鉴定」
RIGHT_BLUE_ID = "10.9.7.8.png#blue#1"  # 「加速鉴定」/「再来一局」

# 0.png 轮次大字：纯模板匹配。命中即视为第 1 轮出现，不再唤醒 OCR 读艺术字。
# 实机证据：模板「0 轮次.jpg」那个艺术字 1，真 RapidOCR 只读出「第\n轮」，
# 读数字不可靠，索性整段交给图片匹配。
FIRST_ROUND_GONE_CONFIRM = 2        # 图片连续两次不匹配才算字消失

END_SIGNAL = "结束"
GO_APPRAISAL = "前往鉴定"
SPEED_APPRAISAL = "加速鉴定"
PLAY_AGAIN = "再来一局"

SIGNALS = {
    "first_round": "第1轮",
    "end": END_SIGNAL,
    "go_appraisal": GO_APPRAISAL,
    "speed_appraisal": SPEED_APPRAISAL,
    "play_again": PLAY_AGAIN,
}

EV_START = "start"
EV_END = "end"
REVERSE_EVENTS = (EV_START, EV_END)

MIN_TICK_INTERVAL = 0.15

WATCHER_STATES = [
    "waiting_first_round", "first_round_seen", "running", "settling", "appraising",
]
WATCHER_TRANSITIONS = [
    {"trigger": "see_first_round", "source": "waiting_first_round",
     "dest": "first_round_seen"},
    {"trigger": "first_round_gone", "source": "first_round_seen", "dest": "running"},
    {"trigger": "see_end", "source": "running", "dest": "settling"},
    # 宽松开局：判断程序第一次调框架工具即可直接进 running，不必等 0.png 命中+字消失
    {"trigger": "_mark_running", "source": ["waiting_first_round", "first_round_seen"],
     "dest": "running"},
    {"trigger": "go_appraisal", "source": "settling", "dest": "appraising"},
    {"trigger": "play_again", "source": "*", "dest": "waiting_first_round"},
    {"trigger": "reset_state", "source": "*", "dest": "waiting_first_round"},
]


def _norm(text) -> str:
    """去空白：真 RapidOCR 会把「再来一局」读成「再来 一局」。"""
    return "".join(str(text or "").split())


def _match(signal: str, text: str) -> bool:
    return _norm(signal) in _norm(text)


# ---------- 反向通道（跟 ActionSink 对称） ----------
class EventSink:
    def deliver(self, event: dict) -> bool:
        raise NotImplementedError


class NullEventSink(EventSink):
    """默认：事件只记在日志里，不往外推。"""

    def deliver(self, event: dict) -> bool:
        return False


class CallbackEventSink(EventSink):
    """最省事：外部给一个函数，框架主动把事件交给判断程序。"""

    def __init__(self, fn):
        self.fn = fn

    def deliver(self, event: dict) -> bool:
        self.fn(event)
        return True


class RoundWatcher:
    def __init__(self, fw: "Framework"):
        self.fw = fw
        self.running = True                 # 会话从 0.png 自动起，不用判断程序启动
        self.auto_tick = True
        self.sink: EventSink = NullEventSink()
        self.machine = Machine(
            model=self, states=WATCHER_STATES, initial="waiting_first_round",
            transitions=WATCHER_TRANSITIONS, auto_transitions=False,
        )
        self._last_tick = 0.0
        self._last_right_text = ""
        self._go_clicked = False
        self._speed_clicked = False
        self._again_clicked = False
        self._gone_count = 0
        self._start_emitted = False          # start 事件只推一次，两条开局路径共用
        self._started_by: str | None = None  # 谁拉起的整局：first_round / ai_first_call
        self.events: list[dict] = []
        self.last_error: str | None = None
        self.last_ocr: dict = {}

    # ---------- 唤醒 / 休眠（框架内部自动识别的总闸） ----------
    @property
    def zero_awake(self) -> bool:
        return self.state in ("waiting_first_round", "first_round_seen")

    @property
    def recognition_awake(self) -> bool:
        """其余识别（3.png 自动链路、三选一检测）什么时候被拉起。"""
        return self.state in ("first_round_seen", "running")

    @property
    def blue_awake(self) -> bool:
        return self.state in ("settling", "appraising")

    # ---------- 配置 ----------
    def start(self, *, auto_tick: bool = True) -> "RoundWatcher":
        self.running = True
        self.auto_tick = auto_tick
        return self

    def stop(self) -> "RoundWatcher":
        self.running = False
        return self

    def mark_started(self, *, source: str = "ai_first_call") -> dict:
        """宽松开局：判断程序第一次调框架工具即视为已开局，一直维持到结算。

        不再以「0.png 第1轮模板命中 + 连续两次不命中确认字消失」作为唯一门槛；
        模板路径原样保留，两条路谁先到算谁。标记幂等：已在 running / settling /
        appraising 就什么都不做，直到「再来一局」回卷后才允许下一局再标。
        """
        if self.state not in ("waiting_first_round", "first_round_seen"):
            return {"changed": False, "state": self.state,
                    "started_by": self._started_by, "detail": "已在整局/结算中，无需重复标记"}
        self._mark_running()
        self._started_by = source
        ev = None
        if not self._start_emitted:
            ev = self._emit(
                EV_START, "判断程序首次调用框架工具，已开局（宽松开局，不等第1轮模板）",
                source_png="0.png", started_by=source)
            self._start_emitted = True
        return {"changed": True, "state": self.state, "started_by": source,
                "recognition_awake": self.recognition_awake, "event": ev}

    def _rewind(self) -> None:
        self.play_again()
        self._last_right_text = ""
        self._go_clicked = False
        self._speed_clicked = False
        self._again_clicked = False
        self._gone_count = 0
        self._start_emitted = False
        self._started_by = None
        self.last_ocr = {}
        self.fw.ocr_scope.sleep()

    def reset(self) -> "RoundWatcher":
        """手动回到起点：只留 0.png 醒着，其余全休眠，OCR 也睡。"""
        self._rewind()
        return self

    def set_sink(self, sink: EventSink) -> "RoundWatcher":
        self.sink = sink
        return self

    # ---------- 反向事件：只有 start / end ----------
    def _emit(self, event_type: str, message: str, *, source_png: str, **kw) -> dict:
        cur = self.fw.frames.latest()
        seq, ts = (cur[0], cur[1]) if cur else (0, time())
        ev = {
            "event": event_type, "message": message,
            "state": self.state, "seq": seq, "ts": ts,
            "source_png": source_png,
            **kw,
        }
        self.events.append(ev)
        if len(self.events) > 100:
            self.events = self.events[-100:]
        try:
            ev["delivered"] = bool(self.sink.deliver(ev))
        except Exception as e:
            ev["delivered"] = False
            ev["deliver_error"] = str(e)
        return ev

    # ---------- OCR 小工具（只在结算段按框服务） ----------
    def _read(self, component_id: str, *, scope: str, keep: bool = True) -> str:
        try:
            c = self.fw.registry.get(component_id)
            _seq, _ts, frame = self.fw.frames.require()
            return (self.fw._read_text(c.box.crop(frame), scope=scope, keep=keep) or "").strip()
        except Exception as e:
            self.last_error = str(e)
            return ""

    def _read_name(self, name: str, *, scope: str) -> str:
        try:
            cs = self.fw.registry.by_name(name)
            if not cs:
                return ""
            _seq, _ts, frame = self.fw.frames.require()
            return (self.fw._read_text(cs[0].box.crop(frame), scope=scope) or "").strip()
        except Exception as e:
            self.last_error = str(e)
            return ""

    def _visual(self, name: str, frame) -> dict:
        if frame is None:
            return {"matched": False, "score": 0.0, "threshold": 0.45,
                    "error": "还没有画面"}
        return self.fw.visual.match(name, frame)

    # ---------- 一次检测 ----------
    def tick(self, *, force: bool = False) -> dict:
        """一帧检测。push_frame 自动调；auto_tick=False 时由判断程序手动驱动。

        图片匹配没成功，整段不唤醒 OCR。
        """
        if not self.running:
            return {"ran": False, "state": self.state, "detail": "会话未启动"}
        now = time()
        if not force and now - self._last_tick < MIN_TICK_INTERVAL:
            return {"ran": False, "state": self.state, "detail": "节流跳过"}
        self._last_tick = now
        self.last_error = None

        frame = self.fw.latest_frame()

        # 其余识别只在被拉起时自动跑；判断程序主动调的接口不受这个闸管
        if self.recognition_awake:
            try:
                self.fw.intel_memory.tick()
            except Exception as e:
                self.fw.intel_memory.last_error = str(e)

        clicked: list[dict] = []
        emitted: list[dict] = []

        # —— 起点：0.png 纯模板匹配，命中即拉起，不调 OCR ——
        if self.state == "waiting_first_round":
            m = self._visual("first_round", frame)
            self.last_ocr = {"first_round_match": m}
            if not m["matched"]:
                return {"ran": True, "state": self.state,
                        "recognition_awake": self.recognition_awake,
                        "detail": "0.png 模板没命中，未拉起",
                        "clicks": clicked, "events": emitted}
            self.see_first_round()
            self._gone_count = 0
            return {"ran": True, "state": self.state,
                    "recognition_awake": self.recognition_awake,
                    "detail": "0.png 模板命中，已拉起识别，等字消失",
                    "clicks": clicked, "events": emitted}

        # —— 等第1轮的字消失：全靠图片匹配，不再 OCR ——
        if self.state == "first_round_seen":
            m = self._visual("first_round", frame)
            self.last_ocr = {"first_round_match": m}
            if m["matched"]:
                self._gone_count = 0
            else:
                self._gone_count += 1
                if self._gone_count >= FIRST_ROUND_GONE_CONFIRM:
                    self.first_round_gone()
                    self._started_by = "first_round"
                    if not self._start_emitted:
                        emitted.append(self._emit(
                            EV_START, "第1轮的字消失了，0.png 休眠，开始",
                            source_png="0.png", started_by="first_round"))
                        self._start_emitted = True
            return {"ran": True, "state": self.state,
                    "recognition_awake": self.recognition_awake,
                    "detail": "等第1轮的字消失（图片匹配）",
                    "clicks": clicked, "events": emitted}

        # —— 整局：结算绿框「结束」纯图片匹配，不 OCR ——
        if self.state == "running":
            m = self._visual("round_end", frame)
            self.last_ocr = {"round_end_match": m}
            if m["matched"]:
                self.see_end()
                self.fw.ocr_scope.set_scope("mid_blue")   # 唤醒 OCR，先服务中间蓝
                emitted.append(self._emit(
                    EV_END, "检测到「结束」，除两蓝外全休眠，OCR 唤醒服务中间蓝",
                    source_png="10.9.7.8.png", round_end_score=m["score"]))
            return {"ran": True, "state": self.state,
                    "detail": "绿框图片匹配结束中",
                    "clicks": clicked, "events": emitted}

        # —— 结算：中间蓝点完「前往鉴定」自己休眠，OCR 转到右边 ——
        if self.state == "settling":
            mid = self._read(MID_BLUE_ID, scope="mid_blue")
            self.last_ocr = {"mid": mid}
            if _match(GO_APPRAISAL, mid) and not self._go_clicked:
                r = self.fw.execute(Action("click", MID_BLUE_ID,
                                           extra={"round_watcher": "go_appraisal"}))
                clicked.append({"target": "中间结算按钮", "ok": r.ok,
                                "result": r.to_dict()})
                self._go_clicked = True
                self.go_appraisal()
                self.fw.ocr_scope.set_scope("right_blue")
            return {"ran": True, "state": self.state,
                    "mid_text": mid, "detail": "OCR 服务中间蓝中",
                    "clicks": clicked, "events": emitted}

        # —— 结算：右边蓝「加速鉴定」/「再来一局」——
        right = self._read(RIGHT_BLUE_ID, scope="right_blue")
        self.last_ocr = {"right": right}
        right_changed = right != self._last_right_text
        self._last_right_text = right

        if _match(PLAY_AGAIN, right) and not self._again_clicked:
            r = self.fw.execute(Action("click", RIGHT_BLUE_ID,
                                       extra={"round_watcher": "play_again"}))
            clicked.append({"target": "右边结算按钮", "ok": r.ok,
                            "result": r.to_dict()})
            self._again_clicked = True
            cleared = self.fw.intel_memory.clear()
            self._rewind()                       # 两蓝死、其余仍死、OCR 睡、只醒 0.png
            return {"ran": True, "state": self.state,
                    "right_text": right,
                    "history_cleared": cleared["cleared"],
                    "detail": "已点再来一局，清掉上一局存档，恢复 0.png",
                    "clicks": clicked, "events": emitted}

        if _match(SPEED_APPRAISAL, right) and right_changed and not self._speed_clicked:
            r = self.fw.execute(Action("click", RIGHT_BLUE_ID,
                                       extra={"round_watcher": "speed_appraisal"}))
            clicked.append({"target": "右边结算按钮", "ok": r.ok,
                            "result": r.to_dict()})
            self._speed_clicked = True
        if not _match(SPEED_APPRAISAL, right):
            self._speed_clicked = False

        return {"ran": True, "state": self.state,
                "right_text": right, "detail": "OCR 服务右边蓝中",
                "clicks": clicked, "events": emitted}

    # ---------- 状态查询 ----------
    def state_dict(self) -> dict:
        return {
            "running": self.running, "auto_tick": self.auto_tick,
            "state": self.state,
            "zero_awake": self.zero_awake,
            "recognition_awake": self.recognition_awake,
            "started_by": self._started_by,
            "start_emitted": self._start_emitted,
            "blue_awake": self.blue_awake,
            "mid_blue": "检测中" if self.state == "settling" else "休眠",
            "right_blue": "检测中" if self.state == "appraising" else "休眠",
            "green": "检测中" if self.state == "running" else "休眠",
            "signals": SIGNALS,
            "reverse_events": list(REVERSE_EVENTS),
            "events_recent": self.events[-8:],
            "last_ocr": self.last_ocr,
            "ocr": self.fw.ocr_scope.state(),
            "last_error": self.last_error,
            "sink": type(self.sink).__name__,
            "note": "反向只推 start / end；对外接口始终开放，判断程序自己按这两个状态睡或醒",
        }
