"""框架对外交换的所有数据结构。

按你的说法，组件无非三类：
    OUTPUT 可输出组件 —— 把框里的情况（识别文本 / 裁切画面）交给判断程序
    INPUT  可输入组件 —— 可以往框里输入内容
    CLICK  点组件     —— 点框里任意位置即可

一个框可以同时属于多类（蓝框 = 既识别又点击）。
"""
from __future__ import annotations

from dataclasses import dataclass, field
from enum import Enum
from typing import Any


class Kind(str, Enum):
    OUTPUT = "OUTPUT"
    INPUT = "INPUT"
    CLICK = "CLICK"


@dataclass(frozen=True)
class Box:
    """框定范围，坐标为压缩包原图坐标系（本包内 1280x626），左上 (x1,y1) 右下 (x2,y2)。"""
    x1: int
    y1: int
    x2: int
    y2: int

    @property
    def w(self) -> int:
        return self.x2 - self.x1

    @property
    def h(self) -> int:
        return self.y2 - self.y1

    @property
    def center(self) -> tuple[int, int]:
        """点组件用：框里任意一点即可，默认取中心。"""
        return ((self.x1 + self.x2) // 2, (self.y1 + self.y2) // 2)

    def as_list(self) -> list[int]:
        return [self.x1, self.y1, self.x2, self.y2]

    def crop(self, frame):
        """frame: numpy 数组 HxWxC (RGB)。"""
        return frame[self.y1:self.y2, self.x1:self.x2]


@dataclass
class Component:
    id: str
    source_png: str
    color: str
    box: Box
    applies_to: list[int]                 # 这张 png 能叠加到哪些编号的 jpg 上
    kinds: list[str] = field(default_factory=list)
    labels: dict[str, str] = field(default_factory=dict)  # {jpg编号: 画面名}
    name: str = ""                                   # 语义名，如「地图名」「第几轮」
    note: str = ""

    def has(self, kind) -> bool:
        k = kind.value if isinstance(kind, Kind) else str(kind)
        return k in self.kinds

    def to_dict(self) -> dict:
        """对外视图：只有语义名和框，没有 id。id 只在框架内部做索引。"""
        return {
            "name": self.name or "未命名组件",
            "source_png": self.source_png,
            "color": self.color,
            "box": self.box.as_list(),
            "applies_to": self.applies_to,
            "kinds": self.kinds,
            "labels": self.labels,
            "note": self.note,
        }


@dataclass
class Observation:
    """判断程序「获得情况」的返回单位：某个输出组件在当前帧里的情况。"""
    component_id: str                      # 仅框架内部索引用，不出现在 to_dict()
    kinds: list[str]
    box: list[int]
    text: str | None = None
    error: str | None = None
    name: str = ""                         # 对外用语义名
    note: str | None = None                # 不转文字时告诉判断程序该走哪条路

    def to_dict(self) -> dict:
        return {
            "name": self.name or "未命名组件",
            "kinds": self.kinds,
            "box": self.box,
            "text": self.text,
            "error": self.error,
            "note": self.note,
        }


@dataclass
class Action:
    """判断程序「把结果传回去执行」的指令。"""
    type: str                              # "click" | "input"
    component_id: str                      # 仅框架内部索引用，不出现在 to_dict()
    text: str | None = None
    point: tuple[int, int] | None = None   # 框架按框算，外部不用填
    extra: dict = field(default_factory=dict)
    target: str = ""                       # 对外用语义名，如「本轮弃权」

    def to_dict(self) -> dict:
        return {
            "type": self.type,
            "target": self.target or "该组件",
            "text": self.text,
            "point": list(self.point) if self.point else None,
            "extra": self.extra,
        }


@dataclass
class ActionResult:
    ok: bool
    action: dict
    delivered: bool = False   # 是否真的送到了设备；没接 ActionSink 时为 False
    detail: str = ""
    clickable: bool | None = None     # 按钮可点状态；灰态被拒时为 False
    button_state: str | None = None   # enabled / disabled / unknown

    def to_dict(self) -> dict:
        return {
            "ok": self.ok,
            "action": self.action,
            "delivered": self.delivered,
            "detail": self.detail,
            "clickable": self.clickable,
            "button_state": self.button_state,
        }
