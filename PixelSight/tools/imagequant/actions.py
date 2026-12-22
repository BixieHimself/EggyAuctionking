"""动作落地层。

框架本身没有任何脑子：判断程序通过接口获得情况 → 判断 → 再把结果传回来执行。
框架只负责把结果变成一条明确的指令（点框里哪个点 / 往哪个框打什么字），
然后交给 ActionSink。设备/窗口落地由外部注入，框架不替你决定接到哪里。
"""
from __future__ import annotations

from .models import Action


class ActionSink:
    def deliver(self, action: Action) -> bool:
        raise NotImplementedError


class NullSink(ActionSink):
    """默认实现：只回执，不落到任何设备。方便外部程序先把链路调通。"""

    def deliver(self, action: Action) -> bool:
        return False


class CallbackSink(ActionSink):
    """最省事的适配器：外部给一个函数，指令直接交给它。"""

    def __init__(self, fn):
        self.fn = fn

    def deliver(self, action: Action) -> bool:
        self.fn(action)
        return True
