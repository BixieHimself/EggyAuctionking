"""出价输入（按你这次讲的全部重做）。

模板结构（放大核对过标注层，独立内框不再并成大框）：
- `4.2.1.png` 专门管**上方 / 下方**，2 和 4.1 共用，避免重复画
    · 上方绿框：程序用 `read_total_assets()` 查总资产、`read_current_bid()` 查本轮出价
      （「保险」那行没框，忽略）
    · 下方蓝框：`confirm_bid()` 确认出价，**程序单独调**
- `4.1.png` = 按钮面板，5 个独立框：
    · 本轮弃权 → `give_up_bid()` 单个接口
    · x2.0 当前碾压倍率 → `crush_ratio()` 一个接口给文字 + 是否点
    · 右边 x2.0 → 加载层直接丢弃（只把当前出价乘 2）
    · 红框计算器 → `open_bid_input()` 打开输入界面
    · 上轮出价 → 加载层直接丢弃（点一下把上轮出价覆盖到当前出价）
- `2.png` = 数字键盘，**15 个独立按键框**：
    · 顶行 `0000` = 一次输入 4 个 0，`00` = 一次 2 个 0
    · 最右一竖 3 个按钮：第一行 `back` 退格、第二行 `C` 一键清零、
      最后一行+倒数一行的高键 `enter` = **收起键盘**（不是确认输入）
    · ★ 键盘**只暴露一个输入接口** `bid_price()`

`bid_price()` 的硬规矩（你这次点明的坑）：
    必须传**最终出价**，不是慢慢叠加。
    同一轮第二次想改价（比如第一次 100、想变成 150），不能传 50，
    要传 150 并且带 `reset=True` 表示「清零重新弄」；否则框架核对
    本轮出价时会以为按错。框架会拒绝不合规的调用。
流程：打开输入界面 → 框架拆数字、决定点哪个键 → **自己读本轮出价核对**
    → 按错就点 C 清空重输（或退格修） → 核对通过**自动点回车收起键盘**。
    **绝不自动点确认出价**。
"""
from __future__ import annotations

from re import compile as re_compile, search
from numpy import asarray, float32
from time import sleep, time
from typing import TYPE_CHECKING

from PIL import Image

if TYPE_CHECKING:
    from .api import Framework

from .button_state import button_state, button_states
from .keypad import keypad_keys, panel_buttons
from .models import Action, ActionResult

OPEN_INPUT_ID = "4.1.png#red#2"
KEYBOARD_ID = "2.png#red#0"
CONFIRM_BID_ID = "4.2.1.png#blue#0"
AMOUNT_GREEN_ID = "4.2.1.png#green#1"

PANEL_COMPONENT = {
    "fold": "4.1.png#blue#0",
    "crush_ratio": "4.1.png#blue#0",
    "open_input": OPEN_INPUT_ID,
}

DEFAULT_WAIT_TIMEOUT = 2.0
SCREEN_CHANGE_THRESHOLD = 2.0
MAX_VERIFY_RETRY = 2

_MONEY = re_compile(r"\$?\s*([\d,]+)")


def _money(text: str | None) -> int | None:
    if not text:
        return None
    m = _MONEY.search(text.replace("，", ","))
    if not m:
        return None
    digits = m.group(1).replace(",", "")
    return int(digits) if digits.isdigit() else None


class BidInputHub:
    def __init__(self, fw: "Framework"):
        self.fw = fw
        self._entered_price: str | None = None   # 本轮已成功输入的最终出价
        self._typed_digits: str = ""             # 内部记账（演示/调试用）
        self._keyboard_open = False

    # ---------- 灰态拦截 ----------
    @staticmethod
    def _disabled_reason(st: dict, what: str) -> dict:
        return {"ok": False, "clickable": False, "state": "disabled",
                "button_state": st.get("state", "disabled"),
                "detail": f"按钮不可点（灰态）：{what}没有执行",
                "color_ratio": st.get("color_ratio")}

    def _guard(self, label: str, what: str) -> dict | None:
        """会灰的按钮在点击/输入前先查状态。灰态返回拦截 dict，否则 None。

        只查 GRAYABLE 里那几个；其余按钮不会灰，不检测不拦截。
        """
        st = button_state(self.fw, label)
        if not st.get("ok"):
            return {"ok": False, "clickable": None, "state": "unknown",
                    "button_state": "unknown",
                    "detail": f"无法确认按钮状态，未执行：{st.get('detail')}"}
        if st["clickable"] is False:
            return self._disabled_reason(st, what)
        return None

    # ---------- 真实框查询 ----------
    def keyboard(self) -> dict:
        return keypad_keys(self.fw)

    def buttons(self) -> dict:
        return panel_buttons(self.fw)

    def _key_center(self, label: str) -> tuple[int, int]:
        for k in self.keyboard()["keys"]:
            if k["label"] == label:
                return tuple(k["center"])
        raise ValueError(f"键盘没有这个键：{label!r}")

    def _button(self, label: str) -> dict:
        for b in self.buttons()["buttons"]:
            if b["label"] == label:
                return b
        raise ValueError(f"面板没有这个按钮：{label!r}")

    # ---------- 4.2.1 上方：总资产 / 本轮出价 ----------
    def _green_text(self) -> tuple[str | None, str | None]:
        try:
            obs = self.fw.read(AMOUNT_GREEN_ID)
            return obs.text, obs.error
        except Exception as e:
            return None, str(e)

    @staticmethod
    def _green_lines(text: str | None) -> list[str]:
        return [l.strip() for l in (text or "").splitlines() if l.strip()]

    def read_total_assets(self) -> dict:
        """★ 查总资产（4.2.1 上方绿框第一行）。保险行忽略。"""
        text, err = self._green_text()
        lines = self._green_lines(text)
        hit = next((l for l in lines if ("总财富" in l or "总资产" in l)), None)
        return {"name": "总资产与本轮出价", "text": hit, "value": _money(hit),
                "raw": text, "error": err,
                "note": "保险那行没框，不算，忽略"}

    def read_current_bid(self) -> dict:
        """★ 查本轮出价（4.2.1 上方绿框）。bid_price() 核对就靠它。"""
        text, err = self._green_text()
        lines = self._green_lines(text)
        hit = next((l for l in lines if "本轮出价" in l), None)
        if hit is None and len(lines) >= 2:
            hit = lines[-1]           # OCR 没带标签时退到最后一行
        return {"name": "总资产与本轮出价", "text": hit, "value": _money(hit),
                "raw": text, "error": err}

    # ---------- 4.1 面板 ----------
    def give_up_bid(self, **extra):
        """★ 本轮弃权：单个接口，点 4.1 左上那个按钮，交给 ③。
        按钮灰色时返回「按钮不可点」，不执行点击。"""
        guard = self._guard("fold", "本轮弃权点击")
        if guard is not None:
            return ActionResult(False, {}, detail=guard["detail"],
                                clickable=guard.get("clickable"),
                                button_state=guard.get("button_state"))
        b = self._button("fold")
        return self.fw.execute(Action("click", PANEL_COMPONENT["fold"],
                                     point=tuple(b["center"]),
                                     extra={"panel_button": "本轮弃权", **extra}))

    def crush_ratio(self, *, click: bool = False, **extra) -> dict:
        """★ x2.0 当前碾压倍率：**一个接口**给文字信息 + 是否点。

        click=False 只返回文字/数值/可点状态；click=True 顺带点一下（交给 ③）。
        右边那个孤零零的 x2.0 不对程序暴露、直接忽略。
        """
        b = self._button("crush_ratio")
        try:
            obs = self.fw.read(PANEL_COMPONENT["crush_ratio"])
            text = obs.text
        except Exception:
            text = None
        st = button_state(self.fw, "crush_ratio")
        btn_state = st.get("state", "unknown") if st.get("ok") else "unknown"
        out = {"ok": True, "name": "当前碾压倍率", "text": text, "value": None,
               "clickable": st.get("clickable", True) is not False,
               "button_state": btn_state, "clicked": False, "box": b["box"],
               "note": "右边那个 x2.0 只是把当前出价乘 2，不暴露、忽略"}
        m = search(r"x?\s*([\d.]+)", text or "")
        if m:
            try:
                out["value"] = float(m.group(1))
            except ValueError:
                pass
        if click:
            if out["clickable"] is False:
                g = self._disabled_reason(st, "当前碾压倍率点击")
                out.update({"ok": False, "clicked": False, "state": "disabled",
                            "detail": g["detail"]})
                return out
            r = self.fw.execute(Action("click", PANEL_COMPONENT["crush_ratio"],
                                       point=tuple(b["center"]),
                                       extra={"panel_button": "当前碾压倍率", **extra}))
            out["clicked"] = r.ok
            out["click"] = r.to_dict()
        return out

    # ---------- 打开输入界面 ----------
    def _wait_screen_change(self, prev_seq, prev_small, timeout):
        """③ 执行后 ① 推了**新序号的帧**就算输入界面到了。

        不再要求像素必须变化：同一轮第二次改价时，① 可能仍停在第 2 页，
        再推一张同样的画面像素差为 0，但点击确实已执行、键盘确实已打开。
        """
        deadline = time() + max(0.0, timeout)
        while True:
            cur = self.fw.frames.latest()
            if cur is not None and cur[0] != prev_seq:
                return cur[0], cur[2]
            if time() >= deadline:
                return None, None
            sleep(0.01)

    def open_input(self, *, wait: bool = True,
                   timeout: float = DEFAULT_WAIT_TIMEOUT) -> dict:
        """点 4.1.png 红框（计算器）打开出价输入界面，等 ① 送进键盘页。
        按钮灰色 → 返回「按钮不可点，无法打开输入键盘」，不执行点击。"""
        guard = self._guard("open_input", "打开输入键盘")
        if guard is not None:
            return {"ok": False, "opened": False, **guard,
                    "detail": "按钮不可点（灰态）：无法打开输入键盘"}
        b = self._button("open_input")
        prev = self.fw.frames.latest()
        prev_seq = prev[0] if prev else None
        prev_small = None
        if prev is not None:
            prev_small = asarray(Image.fromarray(prev[2]).resize((64, 32))).astype(float32)
        click = self.fw.execute(Action("click", OPEN_INPUT_ID, point=tuple(b["center"]),
                                       extra={"open_bid_input": True}))
        if not click.ok:
            return {"ok": False, "opened": False, "click": click.to_dict(),
                    "detail": "打开输入界面的点击指令没发出去"}
        waited, timed_out = False, False
        if wait:
            _seq, frame = self._wait_screen_change(prev_seq, prev_small, timeout)
            waited = frame is not None
            timed_out = not waited
        self._keyboard_open = waited or not wait
        return {"ok": True, "opened": self._keyboard_open,
                "clickable": True, "button_state": "enabled",
                "wait_timed_out": timed_out, "click": click.to_dict(),
                "detail": (f"等输入界面超时（{timeout}s）：点击已交给 ③，但 ① 还没送进键盘页"
                           if timed_out else "")}

    # ---------- 内部：拆数字 / 点键 / 核对 ----------
    @staticmethod
    def normalize_price(price) -> str:
        """把判断程序给的最终出价清成纯数字。不做任何估价判断。"""
        raw = str(price).strip()
        if isinstance(price, float) or "." in raw:
            raise ValueError(f"出价必须是整数，不能带小数或浮点：{price!r}")
        digits = "".join(ch for ch in raw if ch.isdigit())
        if not digits:
            raise ValueError(f"价格里没有数字：{price!r}")
        return digits.lstrip("0") or "0"

    @staticmethod
    def split_price(digits: str) -> list[str]:
        """框架自己决定点哪几个键：连续 0 用 0000 / 00 一次输入，少点几下。"""
        out, i = [], 0
        while i < len(digits):
            if digits[i] == "0":
                j = i
                while j < len(digits) and digits[j] == "0":
                    j += 1
                n = j - i
                while n >= 4:
                    out.append("0000"); n -= 4
                while n >= 2:
                    out.append("00"); n -= 2
                if n == 1:
                    out.append("0")
                i = j
            else:
                out.append(digits[i]); i += 1
        return out

    @staticmethod
    def _digits_after(keys: list[str], start: str) -> str:
        """算点完这些键后输入框里应该是什么（内部记账，供演示/校验）。"""
        s = start
        for k in keys:
            if k == "C":
                s = ""
            elif k == "back":
                s = s[:-1]
            elif k in ("0000", "00", "0") or k.isdigit():
                s += k
        return s

    def _click_key(self, label: str, clicks: list, **extra) -> ActionResult:
        center = self._key_center(label)
        r = self.fw.execute(Action("click", KEYBOARD_ID, point=center,
                                   extra={"bid_key": label, **extra}))
        clicks.append(r.to_dict())
        self._typed_digits = self._digits_after([label], self._typed_digits)
        return r

    def _verify(self, target: str) -> dict:
        """★ 框架自己读一下本轮出价，确保没有按错。"""
        cur = self.fw.latest_frame()
        read = self.read_current_bid()
        ok = (read["value"] is not None and read["value"] == int(target))
        return {"ok": ok, "target": int(target), "read": read,
                "has_frame": cur is not None}

    # ---------- ★ 键盘唯一对外输入接口 ----------
    def bid_price(self, final_price, *, reset: bool = False,
                  wait: bool = True, timeout: float = DEFAULT_WAIT_TIMEOUT,
                  max_retry: int = MAX_VERIFY_RETRY, **extra) -> dict:
        """★ 键盘只暴露这一个输入接口。

        :param final_price: **必须是最终出价**，不是增量。
        :param reset: 同一轮第二次改价时**必须 True**，代表「清零重新弄」。
                      例：第一次 100，想变 150 → 传 bid_price(150, reset=True)，
                      不能传 50。否则核对本轮出价会误判成按错。

        流程：打开输入界面 → 拆数字逐键点 → 读本轮出价核对 → 按错用 C 清空
        重输 → 核对通过自动点回车收起键盘。**不点确认出价**。
        """
        # ★ 打开键盘的按钮灰了 → 根本没办法打开输入键盘，返回「无法输入」
        guard = self._guard("open_input", "键盘输入")
        if guard is not None:
            return {"ok": False, "input_available": False,
                    "final_price": str(final_price), "reset": bool(reset),
                    "confirmed": False, "verified": False, "dismissed": False,
                    "clicks": [], **guard,
                    "detail": "无法输入：打开输入键盘的按钮处于灰态，根本没办法打开输入键盘",
                    "note": "键盘只暴露这一个输入接口；灰态时不点任何键"}

        try:
            price = self.normalize_price(final_price)
        except ValueError as e:
            return {"ok": False, "rejected": True, "final_price": str(final_price),
                    "detail": f"出价格式不合法：{e}", "confirmed": False,
                    "verified": False, "dismissed": False, "clicks": []}
        clicks: list[dict] = []
        corrections: list[dict] = []

        # 强制「最终出价」语义：同一轮已有输入，改价必须 reset
        if self._entered_price is not None and not reset and price != self._entered_price:
            return {
                "ok": False, "rejected": True, "final_price": price,
                "previous_price": self._entered_price,
                "detail": ("同一轮已经输入过出价。接口要求传**最终出价**而不是叠加值："
                           f"要改成 {price} 请调 bid_price({price}, reset=True) 表示清零重新弄；"
                           "不带 reset 会被拒绝，避免核对时把旧值误判为按错"),
                "confirmed": False, "clicks": [],
            }
        if self._entered_price is not None and reset and price == self._entered_price:
            return {"ok": True, "unchanged": True, "final_price": price,
                    "detail": "最终出价与已输入值相同，无需重输",
                    "verified": True, "dismissed": False, "confirmed": False, "clicks": []}

        opened = self.open_input(wait=wait, timeout=timeout)
        if not opened["ok"] or opened.get("wait_timed_out"):
            return {"ok": False, "final_price": price, "reset": reset,
                    "opened": opened, "verified": False, "confirmed": False,
                    "clicks": clicks,
                    "detail": "输入界面没确认打开，为安全起见没点任何数字键；"
                              "可 wait=False 强制输入，或检查 ① 是否送进了键盘页"}
        clicks.append(opened["click"])

        # reset / 本轮已有值 → 先点 C 清零重新弄
        if reset and self._entered_price is not None:
            self._click_key("C", clicks, **extra)
            corrections.append({"action": "C", "why": "reset=True，清零重新弄"})

        keys = self.split_price(price)
        for k in keys:
            self._click_key(k, clicks, **extra)

        # ★ 核对：读本轮出价，按错就 C 清空重输（最多 max_retry 次）
        verified = False
        attempt = 0
        read_back = {}
        while attempt <= max_retry:
            v = self._verify(price)
            read_back = v["read"]
            if v["ok"]:
                verified = True
                break
            attempt += 1
            if attempt > max_retry:
                break
            corrections.append({"action": "C+重输", "why": f"第 {attempt} 次核对不一致："
                                                     f"目标 {price}，读到 {read_back.get('value')}"})
            self._click_key("C", clicks, **extra)
            for k in keys:
                self._click_key(k, clicks, **extra)

        # ★ 核对通过 → 自动点回车收起键盘（不是确认出价）
        dismissed = False
        if verified:
            r = self._click_key("enter", clicks, **extra)
            dismissed = r.ok
            self._keyboard_open = False
            self._entered_price = price

        return {
            "ok": verified, "final_price": price, "reset": reset,
            "opened": opened, "keys": keys,
            "clicks": clicks, "click_count": len(clicks),
            "verified": verified, "read_back": read_back,
            "corrections": corrections, "verify_attempts": attempt,
            "dismissed": dismissed,          # 自动点回车收起键盘
            "confirmed": False,              # ★ 没有点确认出价
            "detail": ("已核对本轮出价无误，并自动点回车收起键盘；"
                       "确认出价请判断程序单独调 confirm_bid()"
                       if verified else
                       "核对本轮出价失败：已按重试次数用 C 清空重输仍不一致，"
                       "没有点回车，也没有点确认出价；请检查 OCR 或 ① 是否送进新帧"),
            "note": "接口强制 final_price 为最终出价；同一轮改价必须 reset=True",
        }

    # ---------- ★ 单独确认出价 ----------
    def confirm_bid(self, **extra) -> dict:
        """★ 单独点「确认出价」（4.2.1 下方蓝框）。框架永远不会自动调它。
        按钮灰色 → 返回「按钮不可点」，不执行点击。"""
        guard = self._guard("confirm_bid", "确认出价点击")
        if guard is not None:
            return {"ok": False, "confirmed": False, **guard,
                    "click": None,
                    "detail": "按钮不可点（灰态）：确认出价没有执行",
                    "note": "判断程序单独调；bid_price() 只收键盘，不会触发"}
        r = self.fw.execute(Action("click", CONFIRM_BID_ID,
                                   extra={"confirm_bid": True, **extra}))
        return {"ok": r.ok, "confirmed": r.ok, "click": r.to_dict(),
                "clickable": True, "button_state": "enabled",
                "detail": "" if r.ok else r.detail,
                "note": "判断程序单独调；bid_price() 只收键盘，不会触发"}

    def state(self) -> dict:
        return {"entered_price": self._entered_price,
                "typed_digits": self._typed_digits,
                "keyboard_open": self._keyboard_open,
                "note": "同一轮改价要传最终出价 + reset=True"}

    def button_states(self) -> dict:
        """审计：会灰按钮的状态。丢弃的按钮不在此列。"""
        return button_states(self.fw)
