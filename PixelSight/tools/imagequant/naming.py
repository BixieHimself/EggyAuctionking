"""命名规则：png 的文件名决定它能叠加到哪些 jpg 上。

你给的两条：
    0.png        -> 叠加到 0.jpg
    1234.png     -> 分别叠加到 1.jpg / 2.jpg / 3.jpg / 4.jpg
包里实际用的是点分写法，你确认过：
    4.1.png      -> 可以叠加到 4.jpg，也可以叠加到 1.jpg
    10.9.7.8.png -> 10 / 9 / 7 / 8

所以规则是：点分开的每一段都是一个 jpg 编号（支持 10 这种多位数）；
没有点、且整串是数字时，按你最早的例子逐位拆。
jpg 的编号取文件名开头的数字，例如「10 结算完.jpg」→ 10。
"""
from __future__ import annotations

from os import path as ospath
from re import compile as re_compile, findall, sub

_JPG_NO = re_compile(r"^(\d+)")
_IMG_EXT = {".jpg", ".jpeg", ".png", ".bmp", ".webp"}


def is_image(name: str) -> bool:
    return ospath.splitext(name)[1].lower() in _IMG_EXT


def jpg_number(filename: str) -> int | None:
    m = _JPG_NO.match(ospath.basename(filename))
    return int(m.group(1)) if m else None


def jpg_label(filename: str) -> str:
    """去掉开头编号和扩展名，留下中文画面名，只用于给人看。"""
    stem = ospath.splitext(ospath.basename(filename))[0]
    return sub(r"^\d+\s*", "", stem).strip()


def is_jpg(name: str) -> bool:
    return ospath.splitext(name)[1].lower() in {".jpg", ".jpeg"}


def is_png(name: str) -> bool:
    return ospath.splitext(name)[1].lower() == ".png"


def png_targets(filename: str) -> list[int]:
    """返回这张 png 可以叠加到的 jpg 编号列表。"""
    stem = ospath.splitext(ospath.basename(filename))[0]
    parts = stem.split(".")
    if len(parts) > 1 and all(p.isdigit() for p in parts):
        return [int(p) for p in parts]
    if stem.isdigit():
        return [int(ch) for ch in stem]
    return [int(x) for x in findall(r"\d+", stem)]
