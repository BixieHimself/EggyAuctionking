"""对外层：接口只认语义名，返回值里不出现任何 id。

你说得对：框架内部的接口都按名字弄好了，外部程序只需要调接口，
没必要知道 `4.1.png#red#0` 这种内部句柄。id 全部降级为**框架内部索引**：

- 入参：`click("本轮弃权")` / `read("格数")` / `crop("拍卖屏格子矩阵")`
  只写语义名；框架内部 hub 之间仍可用内部句柄，外部看不到。
- 返回：所有 `to_dict()` 只给 `name` / `target` 等语义字段；
  这一层再兜底清掉任何残留的 id 键和 id 字符串。
- 交付的组件清单同样只有语义名、颜色、框、叠加页，没有 id 列。
"""
from __future__ import annotations

from functools import wraps
from re import compile as re_compile
from numpy import ndarray
from typing import TYPE_CHECKING


if TYPE_CHECKING:
    from .api import Framework

# 内部句柄形如 4.1.png#red#2 / 5.4.2.1.png#green#3b
ID_TOKEN = re_compile(r"\b[\w.]+\.png#(?:green|red|blue|white)#[\w.]+\b")
# 对外不该出现的键：id / component_id / *_component_id / *_ids
ID_KEY = re_compile(r"^(?:id|.*_id|.*_ids)$")

# 子按钮 / 派生值不对应顶层组件，直接用专用接口，不用通用 read/click
NAMED_API = {
    "本轮弃权": "give_up_bid()", "确认出价": "confirm_bid()",
    "打开出价输入": "open_bid_input()",
    "当前碾压倍率": "crush_ratio()", "总资产": "read_total_assets()",
    "本轮出价": "read_current_bid()",
    "卡1刷新": "info_decide(1, 'refresh')", "卡1确定": "info_decide(1, 'confirm')",
    "卡2刷新": "info_decide(2, 'refresh')", "卡2确定": "info_decide(2, 'confirm')",
    "卡3刷新": "info_decide(3, 'refresh')", "卡3确定": "info_decide(3, 'confirm')",
    "打开输入键盘": "bid_price() / open_bid_input()",
}

def resolve(fw: "Framework", target: str, page: int | str | None = None):
    """语义名 → 组件。框架内部若仍传内部句柄也兼容，但外部不必知道。

    不存在的名字走既有的「找不到对应组件」，没有专门的拦截分支。
    """
    cs = fw.registry.by_name(target, page)
    if cs:
        return cs[0]
    try:
        return fw.registry.get(target)          # 内部调用兜底
    except KeyError:
        if target in NAMED_API:
            raise ValueError(f"「{target}」请用专用接口 {NAMED_API[target]}")
        raise ValueError(
            "找不到对应组件（请用语义名调用，如「历史出价」「格数」「鉴宝」；"
            "子按钮请用专用接口）"
        )


def _names(fw: "Framework") -> dict[str, str]:
    return {c.id: (c.name or "该组件") for c in fw.registry.all()}


def scrub(obj, names: dict[str, str]):
    """递归清掉对外值里的 id 键与 id 字符串。

    只处理 dict / list / tuple / str；ndarray、dataclass 对象、int 等原样返回，
    避免把 crop() 的图像或 ActionResult 对象改坏（它们的 to_dict 已无 id）。
    """
    if isinstance(obj, ndarray) or obj is None or isinstance(obj, (int, float, bool)):
        return obj
    if isinstance(obj, str):
        return ID_TOKEN.sub(lambda m: names.get(m.group(0), "该组件"), obj)
    if isinstance(obj, dict):
        return {k: scrub(v, names) for k, v in obj.items() if not ID_KEY.match(k)}
    if isinstance(obj, list):
        return [scrub(v, names) for v in obj]
    if isinstance(obj, tuple):
        return tuple(scrub(v, names) for v in obj)
    return obj


def _wrap(fn):
    @wraps(fn)
    def inner(self, *args, **kwargs):
        result = fn(self, *args, **kwargs)
        try:
            names = _names(self)
        except Exception:
            return result
        return scrub(result, names)
    return inner


class PublicFrameworkMeta(type):
    """统一给 Framework 的所有对外方法套一层清洗，不改变返回类型。"""

    def __new__(mcls, name, bases, ns):
        for k, v in list(ns.items()):
            if k.startswith("_") or not callable(v):
                continue
            ns[k] = _wrap(v)
        return super().__new__(mcls, name, bases, ns)
