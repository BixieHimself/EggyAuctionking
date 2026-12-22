"""从透明 png 标注层里把彩色框抠成矩形区域。

连通域由 opencv 负责，不再保留 scipy / 退化外接框两套回退实现。
"""
from __future__ import annotations

from io import BytesIO
from os import PathLike
from typing import Any

from cv2 import MORPH_CLOSE, connectedComponentsWithStats, morphologyEx
from numpy import array, asarray, float32, int16, ndarray, ones, sqrt, uint8
from PIL import Image

from .colors import (
    ALPHA_MIN, CLOSE_KERNEL, MIN_AREA, MIN_H, MIN_W, PROTOTYPES, TOLERANCE,
)
from .models import Box


def _to_rgba(source: Any) -> ndarray:
    if isinstance(source, (bytes, bytearray)):
        im = Image.open(BytesIO(source))
    elif isinstance(source, (str, PathLike, BytesIO)):
        im = Image.open(source)
    elif isinstance(source, Image.Image):
        im = source
    else:
        im = Image.fromarray(asarray(source))
    return asarray(im.convert("RGBA"))


def _components(mask: ndarray) -> list[Box]:
    m = morphologyEx(
        mask.astype(uint8), MORPH_CLOSE,
        ones((CLOSE_KERNEL, CLOSE_KERNEL), uint8),
    )
    n, _lab, stats, _cent = connectedComponentsWithStats(m, 8)
    boxes = []
    for i in range(1, n):
        x, y, w, h, area = (int(v) for v in stats[i])
        if area >= MIN_AREA and w >= MIN_W and h >= MIN_H:
            boxes.append(Box(x, y, x + w, y + h))
    return boxes


def extract_boxes(source: Any) -> list[dict]:
    """返回 [{'color': str, 'box': Box}, ...]，按颜色、再按从上到下排序。"""
    rgba = _to_rgba(source)
    rgb = rgba[:, :, :3].astype(int16)
    alpha = rgba[:, :, 3]
    out: list[dict] = []
    for color, proto in PROTOTYPES.items():
        diff = rgb - array(proto, dtype=int16)
        dist = sqrt((diff.astype(float32) ** 2).sum(axis=2))
        mask = (dist < TOLERANCE) & (alpha > ALPHA_MIN)
        if not mask.any():
            continue
        for box in _components(mask):
            out.append({"color": color, "box": box})
    out.sort(key=lambda d: (d["color"], d["box"].y1, d["box"].x1))
    return out
