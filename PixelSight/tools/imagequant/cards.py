"""三选一情报卡接口。

模板图（5 自选情报.jpg + 5.png）放大核对过：
- 一个绿框 [952,69,1131,579] 竖着框住三张情报卡（十品判读 / 红品清点 / 家居鉴报）
- 右边 6 个红框，每卡两个、一上一下：上面蓝色循环箭头 +「2/2」= 刷新，下面黄色对勾 = 确定
- 底部「全局刷新次数：6/6」= 3 张卡 × 每张 2 次

按你的定法：
- **刷新次数不从视图读**。卡出现时默认每张 2 次，框架自己记账，刷新一次减 1。
- 接口**一次性返回三张卡**：每张卡的文字内容 + 这张卡还剩几次刷新次数。
- **刷新了文字就会变，所以要重新返回**：info_decide(卡号,"refresh") 发完点击后，
  等 ① 送进刷新后的新卡面，三张卡全部重新 OCR，返回里直接带新文字；
  带超时降级，不再只丢一个 text_pending。
- 判断程序的选择只有两种：刷新 / 确定，并跟上 1/2/3 序号。
- 实际点击交给外面那个「做实际点击的东西」：这里只把 click 指令交给 ActionSink，
  框架自己不落地。

三个东西的分工（你这次说全了）：
    ① 一个东西传入画面        -> FrameHub.push_frame
    ② 判断的东西来调用它      -> snapshot / read / info_cards
    ③ 判断结果回来，点击交给另外一个东西 -> ActionSink
"""
from __future__ import annotations

from dataclasses import dataclass, field
from typing import TYPE_CHECKING

from numpy import abs as np_abs, int16

if TYPE_CHECKING:
    from .api import Framework

from .models import Action

CARD_COUNT = 3
REFRESH_PER_CARD = 2
CARD_SOURCE_PNG = "5.png"   # 用户点名的 5png；5.4.2.1.png 的红框是验宝按钮，不混进来

# 刷新后等新帧：卡面文字变了才算「重新返回」到位。
# 判据是该卡区域像素平均差，不用 OCR 反复跑，也不替判断程序做任何决定。
CARD_CHANGE_THRESHOLD = 3.0   # 0~255 平均绝对差，换掉整块文字时明显大于普通帧波动
DEFAULT_WAIT_TIMEOUT = 2.0    # 秒；没接真实执行器 / 没送新帧时不会一直卡住


@dataclass
class InfoCard:
    index: int                       # 1 / 2 / 3
    box: list[int]                   # 绿框按三段切出来的这张卡文字区
    refresh_component_id: str        # 框架内部句柄（上面的红框 = 刷新）
    confirm_component_id: str        # 框架内部句柄（下面的红框 = 确定）
    text: str | None = None
    text_pending: bool = False       # 刚刷新过，文字要等新帧才准
    pending_since_seq: int | None = None  # 刷新时的帧序号，旧帧不许抹掉 pending
    refresh_left: int = REFRESH_PER_CARD
    error: str | None = None

    def to_dict(self) -> dict:
        """对外只给「卡N刷新 / 卡N确定」语义名，不给内部句柄。"""
        return {
            "index": self.index,
            "text": self.text,
            "text_pending": self.text_pending,
            "refresh_left": self.refresh_left,
            "box": self.box,
            "refresh_button": f"卡{self.index}刷新",
            "confirm_button": f"卡{self.index}确定",
            "error": self.error,
        }


class NullChoiceSink:
    """三选一通道默认：只记日志，不往外推。"""

    def deliver(self, event: dict) -> bool:
        return False


class CallbackChoiceSink(NullChoiceSink):
    def __init__(self, fn):
        self.fn = fn

    def deliver(self, event: dict) -> bool:
        self.fn(event)
        return True


class ChoiceNoticeHub:
    """独立反向通道：跟 start / end 那条完全分开，只传一件事。

    判据不用 OCR：第一张卡旁边上下两个红框，上面像刷新弧、下面像对勾，
    两个都图片匹配命中 = 三选一界面出现。边沿触发，出现只通知一次。
    判断程序收到通知才会去调查看接口，那时 OCR 才醒。
    """

    EVENT = "choice_cards"

    def __init__(self, fw: "Framework"):
        self.fw = fw
        self.sink: NullChoiceSink = NullChoiceSink()
        self.events: list[dict] = []
        self.visible = False
        self.last_error: str | None = None

    def set_sink(self, sink) -> "ChoiceNoticeHub":
        self.sink = sink
        return self

    def _emit(self, detail: dict) -> dict:
        cur = self.fw.frames.latest()
        seq, ts = (cur[0], cur[1]) if cur else (0, 0.0)
        ev = {
            "event": self.EVENT,
            "message": "有三选一自选情报了",
            "seq": seq, "ts": ts,
            "source_png": "5.png",
            "refresh_score": detail.get("refresh", {}).get("score"),
            "check_score": detail.get("check", {}).get("score"),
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

    def tick(self, frame) -> dict:
        """每帧一次。结算之后其余全死，这里也跟着停。"""
        if not self.fw.round_watcher.recognition_awake:
            self.visible = False
            return {"ran": False, "visible": False, "detail": "非整局状态，三选一检测休眠"}
        try:
            d = self.fw.visual.choice_visible(frame)
        except Exception as e:
            self.last_error = str(e)
            return {"ran": False, "visible": False, "detail": str(e)}
        hit = bool(d["visible"])
        emitted = self._emit(d) if hit and not self.visible else None
        self.visible = hit
        return {"ran": True, "visible": hit, "emitted": bool(emitted),
                "detail": "出现，已通知判断程序" if emitted else ""}


class InfoCardHub:
    def __init__(self, fw: "Framework"):
        self.fw = fw
        self.cards: list[InfoCard] = []
        self.active: bool = False
        self.round_seq: int = 0

    # ---------- 从 5.png 建三张卡 ----------
    def _build(self) -> None:
        reg = self.fw.registry
        src = reg.resolve_png(CARD_SOURCE_PNG)
        green = [c for c in reg.all() if c.source_png == src and c.color == "green"]
        reds = [c for c in reg.all() if c.source_png == src and c.color == "red"]
        if not green:
            raise RuntimeError(f"{CARD_SOURCE_PNG} 里没找到绿框（情报卡文字区）")
        if len(reds) < 2 * CARD_COUNT:
            raise RuntimeError(
                f"{CARD_SOURCE_PNG} 里红框只有 {len(reds)} 个，"
                f"需要 {2 * CARD_COUNT} 个（每卡上刷新/下确定）"
            )

        g = green[0].box
        # 红框按 y 排序，两两一组：上面刷新、下面确定
        reds.sort(key=lambda c: (c.box.y1, c.box.x1))
        pairs = [(reds[2 * i], reds[2 * i + 1]) for i in range(CARD_COUNT)]

        # 绿框按相邻两组之间的中点切成三段，一段 = 一张卡的文字
        bounds: list[int] = [g.y1]
        for i in range(CARD_COUNT - 1):
            upper_bottom = pairs[i][1].box.y2
            lower_top = pairs[i + 1][0].box.y1
            bounds.append(int((upper_bottom + lower_top) / 2))
        bounds.append(g.y2)

        self.cards = [
            InfoCard(
                index=i + 1,
                box=[g.x1, bounds[i], g.x2, bounds[i + 1]],
                refresh_component_id=pairs[i][0].id,   # 上面 = 刷新
                confirm_component_id=pairs[i][1].id,   # 下面 = 确定
            )
            for i in range(CARD_COUNT)
        ]

    def _ensure(self) -> None:
        if not self.cards:
            self._build()

    # ---------- 轮次：出现即每张 2 次 ----------
    def begin_round(self) -> dict:
        """显式开一轮新卡组。不调也行：第一次 info_cards() 会自动当「刚出现」初始化。"""
        self._ensure()
        for c in self.cards:
            c.refresh_left = REFRESH_PER_CARD
            c.text = None
            c.text_pending = False
            c.pending_since_seq = None
            c.error = None
        self.active = True
        self.round_seq += 1
        return {"round": self.round_seq, "started": True,
                "cards": [c.to_dict() for c in self.cards]}

    def _auto_start(self) -> bool:
        """卡「出现」= 当前没有活动轮次。默认每张 2 次，不读画面上的 2/2。"""
        if self.active:
            return False
        self.begin_round()
        return True

    # ---------- ① 一次性返回三张卡（文字 + 剩余刷新次数） ----------
    def snapshot(self) -> list[dict]:
        self._ensure()
        started = self._auto_start()
        cur = self.fw.frames.latest()
        seq, _ts, frame = cur if cur else (0, 0, None)

        for c in self.cards:
            c.error = None
            if frame is None:
                c.error = "还没收到画面，外部程序要先 push_frame"
                continue
            try:
                x1, y1, x2, y2 = c.box
                crop = frame[y1:y2, x1:x2]
                c.text = self.fw._read_text(crop, scope="cards")
                # 只有刷新之后真的来过新帧，文字才算更新完；
                # 同一帧反复查不能把旧文字当成刷新后的新文字。
                if c.pending_since_seq is None or seq > c.pending_since_seq:
                    c.text_pending = False
                    c.pending_since_seq = None
            except Exception as e:
                c.error = str(e)
        out = [c.to_dict() for c in self.cards]
        if started and out:
            out[0]["round_started"] = True
        return out

    def state(self) -> dict:
        cards = self.snapshot()
        return {
            "round": self.round_seq,
            "active": self.active,
            "cards": cards,
            # 按你说的「不用管」：3 张卡 × 每张 2 次，这个总数只是顺手推出来的冗余字段，
            # 不单独 OCR、不当额外限制、判断程序不用看它。
            "global_refresh_left": sum(c["refresh_left"] for c in cards),
            "refresh_per_card": REFRESH_PER_CARD,
            "note": "刷新次数由框架记账（出现即每张2次），不从视图读取；"
                    "global_refresh_left 按你说的不用管，不单独 OCR、不当限制",
        }

    # ---------- 刷新后等新帧 ----------
    @staticmethod
    def _card_crop(c: InfoCard, frame):
        x1, y1, x2, y2 = c.box
        return frame[y1:y2, x1:x2]

    def _wait_for_refreshed_frame(self, c, prev_seq, prev_crop, timeout):
        """等 ① 送进「卡面真的变了」的那一帧。只比像素，不做判断、不替谁决定。
        返回 (seq, frame)；超时返回 (None, None)。"""
        import time
        deadline = time.time() + max(0.0, timeout)
        while True:
            cur = self.fw.frames.latest()
            if cur is not None:
                seq, _ts, frame = cur
                if seq != prev_seq:
                    try:
                        now = self._card_crop(c, frame)
                        if prev_crop is None or now.shape != prev_crop.shape:
                            return seq, frame
                        diff = float(np_abs(now.astype(int16) - prev_crop.astype(int16)).mean())
                        if diff >= CARD_CHANGE_THRESHOLD:
                            return seq, frame
                    except Exception:
                        return seq, frame
            if time.time() >= deadline:
                return None, None
            time.sleep(0.01)

    def _reread_all(self, frame) -> None:
        """新帧到了：三张卡全部重新 OCR，把变了的文字重新返回。"""
        for cc in self.cards:
            try:
                cc.text = self.fw._read_text(self._card_crop(cc, frame), scope="cards")
                cc.text_pending = False
                cc.pending_since_seq = None
                cc.error = None
            except Exception as e:
                cc.error = str(e)

    # ---------- ② 判断程序：刷新 / 确定 + 1/2/3 ----------
    def decide(self, card: int, decision: str, *, wait: bool = True,
               timeout: float = DEFAULT_WAIT_TIMEOUT) -> dict:
        """统一入口。decision = "refresh" | "confirm"（也收中文「刷新」「确定」）。

        刷新后文字会变，所以**重新返回**：等 ① 送进新卡面那一帧，三张卡全部
        重新 OCR，返回里直接带刷新后的新文字 + 各自剩余次数。
        wait=False 则退回异步（只给 text_pending），timeout 到了没等到新帧也会降级。
        """
        # 先把当前帧三张卡的文字取好（顺带完成「出现即 2 次」的懒初始化）
        self.snapshot()
        d = {"refresh": "refresh", "刷新": "refresh", "刷技能": "refresh",
             "confirm": "confirm", "确定": "confirm"}.get(str(decision).strip().lower())
        if d is None:
            raise ValueError(f"decision 只能是 refresh/confirm（或刷新/确定），收到：{decision!r}")
        try:
            c = self.cards[int(card) - 1]
        except (IndexError, ValueError):
            raise ValueError(f"卡序号只能是 1/2/3，收到：{card!r}")

        def rejected(detail: str) -> dict:
            """返回形状与成功刷新一致，判断程序不用判空。"""
            return {
                "ok": False, "card": c.index, "decision": d,
                "refresh_left": c.refresh_left,
                "text": c.text, "old_text": c.text,
                "text_changed": False, "text_pending": c.text_pending,
                "refreshed_text_returned": False, "wait_timed_out": False,
                "click": None, "round_active": self.active, "detail": detail,
                "cards": [x.to_dict() for x in self.cards],
            }

        if not self.active:
            return rejected("本轮已结束，要开新的一轮调 begin_round()")

        if d == "refresh":
            if c.refresh_left <= 0:
                return rejected(f"第 {c.index} 张卡的刷新次数已用完（0 次）")
            target = c.refresh_component_id
        else:
            target = c.confirm_component_id

        # 刷新前的样子，用来认「哪一帧才是刷新后的新卡面」
        prev = self.fw.frames.latest()
        prev_seq = prev[0] if prev else None
        prev_crop = self._card_crop(c, prev[2]) if prev else None
        old_text = c.text

        # 实际点击交给外面那个东西：这里只发指令，不落地
        result = self.fw.execute(Action("click", target, extra={"card": c.index, "decision": d}))

        refreshed_text_returned = False
        wait_timed_out = False
        if d == "refresh" and result.ok:
            c.refresh_left -= 1
            c.text_pending = True
            c.pending_since_seq = prev_seq
            if wait:
                _seq, new_frame = self._wait_for_refreshed_frame(c, prev_seq, prev_crop, timeout)
                if new_frame is not None:
                    self._reread_all(new_frame)   # 文字变了 → 重新返回
                    refreshed_text_returned = True
                else:
                    wait_timed_out = True
        elif d == "confirm" and result.ok:
            self.active = False        # 确定 = 本轮结束；下次 info_cards() 自动当新卡组出现

        text_changed = bool(refreshed_text_returned and c.text != old_text)
        detail = ""
        if wait_timed_out:
            detail = (f"等新卡面超时（{timeout}s）：点击指令已交给 ③，"
                      "但 ① 还没送进刷新后的画面；文字仍是旧的，text_pending=True")
        elif refreshed_text_returned and not text_changed:
            detail = "已收到新帧并重新识别，但这张卡文字没变（可能刷新未生效）"

        return {
            "ok": result.ok,
            "card": c.index,
            "decision": d,
            "refresh_left": c.refresh_left,
            "text": c.text,                         # 被刷新那张：刷新后的新文字
            "old_text": old_text,                   # 刷新前文字，方便对照
            "text_changed": text_changed,
            "text_pending": c.text_pending,
            "refreshed_text_returned": refreshed_text_returned,
            "wait_timed_out": wait_timed_out,
            "click": result.to_dict(),
            "round_active": self.active,
            "detail": detail,
            "cards": [x.to_dict() for x in self.cards],  # 三张卡全部重新返回
        }

    def refresh(self, card: int, *, wait: bool = True,
                timeout: float = DEFAULT_WAIT_TIMEOUT) -> dict:
        return self.decide(card, "refresh", wait=wait, timeout=timeout)

    def confirm(self, card: int) -> dict:
        return self.decide(card, "confirm")
