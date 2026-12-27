"""模板标注层的「独立内框」检测。

你说得对：之前用连通域抠框，把**线连到一起但中间有划分**的多个格子
并成了一个大框。放大看标注层，框线是彩色实心粗线、每个格子内部是空白，
所以改用「框内空白连通域」：取反标注像素，被线围住的每一块空白就是
一个独立格。实测：

    2.png               15 个独立格（4×4 键盘，回车占最后两行最后一列）
    4.1.png              5 个独立框（3 蓝按钮 + 1 红 + 1 蓝）
    4.2.1.png            2 个独立框（上绿 / 下蓝）
    5.png                9 个独立格（3 绿卡 + 6 红按钮）
    5.4.2.1.png / 6.png / 10.9.7.8.png / 0.png / 3.png  各 9/3/3/1/1
    合计 48 个真实独立框（之前被并成 30 个组件）

这一层只负责**把真实框量出来**，不改顶层 30 个组件和已交付的 id。
2.png 的按键、4.1.png 的按钮从此按真实框取中心点，不再 4×4 等分猜。
"""
from __future__ import annotations

from io import BytesIO
from typing import TYPE_CHECKING

from numpy import array, float32, ndarray, ones, sqrt, uint8
from PIL import Image

if TYPE_CHECKING:
    from .api import Framework

from .colors import PROTOTYPES
from .naming import png_targets

MIN_W, MIN_H, MIN_AREA = 25, 18, 400

# 2.png 键盘：4 行，最右一竖列 3 个按钮（退格 / C / 回车收起）
KEYPAD_LABELS = [
    ["0", "00", "0000", "back"],
    ["7", "8", "9", "C"],
    ["4", "5", "6", "enter"],
    ["1", "2", "3"],
]

# 4.1.png 面板：上 3 个蓝按钮 + 中间红 + 下 1 个蓝
PANEL_LABELS = [
    ["fold"],                       # 本轮弃权
    ["crush_ratio", "x2_ignored"],  # 当前碾压倍率 / 右边 x2.0
    ["open_input"],                 # 计算器：打开输入界面
    ["last_bid"],                   # 上轮出价
]

# 标注层里仍画着这两个框，但加载层直接丢弃，不进组件表、不列按钮
DROPPED_LABELS = {"x2_ignored", "last_bid"}


def inner_boxes(png_blob: bytes) -> list[list[int]]:
    """返回标注层里所有被框线围住的独立内框（原图坐标，左闭右开）。

    做法：所有不透明标注像素 = 线；闭运算接上断口；取反后找连通空白块；
    碰图像边界的是外部，剩下的每个矩形就是一个格子的内部。
    """
    # 延迟导入：只查常量 / 不抠内框时不拉起 cv2
    from cv2 import MORPH_CLOSE, connectedComponentsWithStats, morphologyEx

    a = array(Image.open(BytesIO(png_blob)).convert("RGBA"))
    mask = (a[:, :, 3] > 40).astype("uint8")
    mask = morphologyEx(mask, MORPH_CLOSE, ones((3, 3), uint8))
    inv = (1 - mask).astype("uint8")
    n, _lab, st, _ce = connectedComponentsWithStats(inv, 8)
    H, W = inv.shape
    out = []
    for i in range(1, n):
        x, y, w, h, area = (int(v) for v in st[i])
        if x == 0 or y == 0 or x + w >= W or y + h >= H:
            continue
        if w >= MIN_W and h >= MIN_H and area >= MIN_AREA:
            out.append([x, y, x + w, y + h])
    return sorted(out, key=lambda b: (b[1], b[0]))


def _dominant_color(rgba: ndarray, box: list[int]) -> str:
    """看框线附近像素，判断这个框是什么颜色。"""
    x1, y1, x2, y2 = box
    pad = 6
    patch = rgba[max(0, y1 - pad):y2 + pad, max(0, x1 - pad):x2 + pad]
    rgb = patch[:, :, :3].astype(float32)
    al = patch[:, :, 3]
    best, bestd = "?", 1e9
    for name, proto in PROTOTYPES.items():
        d = float(sqrt(((rgb - array(proto)) ** 2).sum(2))[al > 40].mean())
        if d < bestd:
            best, bestd = name, d
    return best


def _group_rows(boxes: list[list[int]], tol: int = 12) -> list[list[list[int]]]:
    """按**框顶 y1** 把框聚成行，行内按 x 排。

    必须按 y1 而不是 y 中心：回车键是跨两行的高框，用中心会把它挤到
    中间去，把 4 行拆成 5 行、标签全错位。
    """
    rows: list[list[list[int]]] = []
    for b in sorted(boxes, key=lambda z: (z[1], z[0])):
        if rows and abs(b[1] - sum(r[1] for r in rows[-1]) / len(rows[-1])) <= tol:
            rows[-1].append(b)
        else:
            rows.append([b])
    return [sorted(r, key=lambda z: z[0]) for r in rows]


def template_boxes(fw: "Framework") -> dict:
    """审计用：9 张 png 模板里**所有真实独立框**，按 png 分组返回。

    回应「我的所有 png 模板里面的组件都覆盖了吗」——这里是原始框数，
    不再是被连通域并过的大框。
    """
    out = {}
    for png in fw.registry.png_files:
        blob = fw.registry.blob(png)
        if blob is None:
            continue
        boxes = inner_boxes(blob)
        rgba = array(Image.open(BytesIO(blob)).convert("RGBA"))
        out[png] = {
            "targets": png_targets(png),
            "count": len(boxes),
            "boxes": [
                {"index": i, "box": b,
                 "center": [(b[0] + b[2]) // 2, (b[1] + b[3]) // 2],
                 "color": _dominant_color(rgba, b)}
                for i, b in enumerate(boxes)
            ],
        }
    # ★ 你说的核对值：不含 2.png 键盘那一大堆按键，剩下应该是 33 个
    # png_files 存的是包内完整路径；「图片量化 pro.ppt」把标注层放在
    # 「图片量化/」子目录下，键是 图片量化/2.png。按完整路径精确比 "2.png"
    # 会让 keypad_boxes 恒为 0、total_excluding_keypad 把 15 个键全算进去。
    # 与 registry._build / blob() 一致，一律按 basename 认。
    from os import path as _osp
    def _is_keypad(key: str) -> bool:
        return _osp.basename(key) == "2.png"
    keypad_keys_list = [v for k, v in out.items() if _is_keypad(k)]
    non_keypad = {k: v for k, v in out.items() if not _is_keypad(k)}
    kp_count = sum(v["count"] for v in keypad_keys_list)
    total = sum(v["count"] for v in out.values())
    return {
        "pngs": out,
        "total_boxes": total,
        "keypad_boxes": kp_count,                       # 2.png 的 15 个按键
        "total_excluding_keypad": total - kp_count,     # = 33
        "non_keypad_pngs": non_keypad,                  # 33 个框按 png 分组
        "note": ("独立内框数；48 = 2.png 键盘 15 键 + 其余 33 个。"
                 "顶层组件表仍保留 30 个已交付 id 作容器兼容"),
    }


def keypad_keys(fw: "Framework") -> dict:
    """2.png 的 15 个真实按键框（不再是 4×4 等分猜的）。"""
    blob = fw.registry.blob("2.png")
    if blob is None:
        raise RuntimeError("包里没有 2.png")
    boxes = inner_boxes(blob)
    rows = _group_rows(boxes)
    keys = []
    for r, row in enumerate(rows):
        labels = KEYPAD_LABELS[r] if r < len(KEYPAD_LABELS) else []
        for c, b in enumerate(row):
            label = labels[c] if c < len(labels) else f"unknown_r{r}c{c}"
            h = b[3] - b[1]
            item = {
                "label": label, "row": r, "col": c,
                "box": b, "center": [(b[0] + b[2]) // 2, (b[1] + b[3]) // 2],
            }
            if label == "enter":
                item["rowspan"] = 2          # 占倒数一行 + 最后一行
                item["meaning"] = "收起键盘（不是确认输入）"
            elif label == "back":
                item["meaning"] = "退格，删一位"
            elif label == "C":
                item["meaning"] = "一键清零"
            elif label == "0000":
                item["meaning"] = "快速输入 4 个 0"
            elif label == "00":
                item["meaning"] = "快速输入 2 个 0"
            keys.append(item)
    return {
        "name": "出价数字键盘",
        "count": len(keys), "keys": keys,
        "rows": len(rows),
        "note": "15 个独立按键框，来自标注层真实框线；键盘对外只暴露 bid_price() 一个输入接口",
    }


def panel_buttons(fw: "Framework") -> dict:
    """4.1.png 里真正使用的按钮框（标注层 5 个，丢弃 2 个后剩 3 个）。"""
    blob = fw.registry.blob("4.1.png")
    if blob is None:
        raise RuntimeError("包里没有 4.1.png")
    boxes = inner_boxes(blob)
    rows = _group_rows(boxes)
    btns = []
    for r, row in enumerate(rows):
        labels = PANEL_LABELS[r] if r < len(PANEL_LABELS) else []
        for c, b in enumerate(row):
            label = labels[c] if c < len(labels) else f"unknown_r{r}c{c}"
            if label in DROPPED_LABELS:
                continue
            btns.append({
                "label": label, "row": r, "col": c,
                "box": b, "center": [(b[0] + b[2]) // 2, (b[1] + b[3]) // 2],
                "name": {
                    "fold": "本轮弃权", "crush_ratio": "当前碾压倍率",
                    "open_input": "打开出价输入",
                }.get(label, label),
            })
    return {
        "count": len(btns), "buttons": btns,
        "note": "标注层 5 个框，右边 x2.0 与上轮出价在加载层丢弃，只列 3 个",
    }
