"""玩法包还原资产的唯一运行时入口（core 层）。

框架不再把玩法规则硬编码在 Python 里：枚举、验宝转移表、合法占格、
官方贴图指纹全部从 `assets/gameplay/` 读，来源是完整解包的 134 个 .luac
及其还原产物。房间品质上限属服务端对局配置，识别侧不收口，未搬入。

对外还提供两个合并后的公共工具（原先在 grid_items / grid_display 各写一份）：
`hsv()` 与 `grid_bounds()`。
"""
from __future__ import annotations

import csv
import json
import re
from functools import lru_cache
from os import path as ospath
from typing import Any

from cv2 import COLOR_RGB2HSV, cvtColor
from numpy import asarray, float32, ndarray

_ASSETS = ospath.join(ospath.dirname(__file__), "assets")
_GAMEPLAY = ospath.join(_ASSETS, "gameplay")
_VISUAL = ospath.join(_ASSETS, "grid_visual")

_QUALITY_ZH = {
    "WHITE": "白", "GREEN": "绿", "BLUE": "蓝",
    "PURPLE": "紫", "ORANGE": "金", "RED": "红",
}


def _read(name: str) -> str:
    with open(ospath.join(_GAMEPLAY, name), encoding="utf-8") as f:
        return f.read()


@lru_cache(maxsize=1)
def enums() -> dict[str, dict[str, int]]:
    """从 `枚举与转移表_还原.md` 解析 `Name = {A=1, B=2}` 整表。"""
    text = _read("枚举与转移表_还原.md")
    out: dict[str, dict[str, int]] = {}
    for name, body in re.findall(r"^(\w+)\s*=\s*\{([^}]*)\}",
                                 text, re.M):
        vals = {k: int(v) for k, v in re.findall(r"(\w+)\s*=\s*(\d+)", body)}
        if vals:
            out[name] = vals
    return out


@lru_cache(maxsize=1)
def display_types() -> dict[str, int]:
    return enums()["DisplayType"]


@lru_cache(maxsize=1)
def display_names() -> dict[int, str]:
    return {v: k for k, v in display_types().items()}


@lru_cache(maxsize=1)
def quality_names() -> tuple[str, ...]:
    """6 个品质中文名，顺序按 common_config.lua 的 Quality 枚举值。"""
    q = enums()["Quality"]
    return tuple(_QUALITY_ZH[k] for k, _ in sorted(q.items(), key=lambda kv: kv[1]))


@lru_cache(maxsize=1)
def knowledge_names() -> dict[int, str]:
    return {v: k for k, v in enums()["Knowledge"].items()}


KNOWLEDGE_NAMES = knowledge_names()


# 对外七品质格式：未知是 HIDDEN 显示态，不是第七个品质
QUALITY_NAMES = quality_names()
QUALITIES = ("未知",) + QUALITY_NAMES

HIDDEN, QUALITY, OUTLINE, QUALITY_OUTLINE, FULL = (
    display_types()[k] for k in
    ("HIDDEN", "QUALITY", "OUTLINE", "QUALITY_OUTLINE", "FULL"))
DISPLAY_NAMES = display_names()


@lru_cache(maxsize=1)
def inspect_transitions() -> dict[int, dict[int, int]]:
    """验宝 `{from→to}` 三档，来自 player_handlers.lua 模块顶层 pc35-66。"""
    raw = json.load(open(ospath.join(_GAMEPLAY, "inspect_transitions.json"),
                         encoding="utf-8"))
    return {int(k): {int(a): b for a, b in v.items()} for k, v in raw.items()}


INSPECT_TRANSITIONS = inspect_transitions()
MAX_INSPECT_LEVEL = max(INSPECT_TRANSITIONS)


@lru_cache(maxsize=1)
def reveal_transition() -> dict[str, dict[str, str]]:
    """RevealTransition 二维表：新态 = 表[当前 display_type][reveal_type]。"""
    text = _read("枚举与转移表_还原.md")
    block = text.split("## RevealTransition", 1)[1].split("##", 1)[0]
    lines = [l for l in block.splitlines() if l.strip().startswith("|")]
    head = [c.strip() for c in lines[0].strip().strip("|").split("|")][1:]
    out: dict[str, dict[str, str]] = {}
    for line in lines[2:]:
        cells = [c.strip() for c in line.strip().strip("|").split("|")]
        if len(cells) >= 2:
            out[cells[0]] = dict(zip(head, cells[1:]))
    return out


@lru_cache(maxsize=1)
def collection_sizes() -> tuple[tuple[int, int], ...]:
    """691 件藏品的 size=[w,h]，从还原 CSV 读，不硬编码。"""
    with open(ospath.join(_GAMEPLAY, "藏品表_还原.csv"), encoding="utf-8") as f:
        rows = list(csv.DictReader(f))
    out = []
    for r in rows:
        m = re.findall(r"\d+", r.get("size") or "")
        if len(m) >= 2:
            out.append((int(m[0]), int(m[1])))
    return tuple(out)


@lru_cache(maxsize=1)
def legal_cell_counts() -> frozenset[int]:
    """合法占格集合 = 全部藏品 w*h 的取值，现算而不是抄常量。"""
    return frozenset(w * h for w, h in collection_sizes())


LEGAL_CELL_COUNTS = legal_cell_counts()


@lru_cache(maxsize=1)
def fingerprints() -> dict[str, Any]:
    """27 张官方 PNG 按 alpha>8 实像素统计的 RGB/HSV 指纹。"""
    with open(ospath.join(_ASSETS, "grid_visual_fingerprints.json"),
              encoding="utf-8") as f:
        return json.load(f)


def official_png(name: str) -> str:
    """按文件名（或后缀）取官方贴图绝对路径。"""
    p = ospath.join(_VISUAL, name)
    if ospath.isfile(p):
        return p
    hits = [n for n in fingerprints() if n.endswith(name)]
    if not hits:
        raise FileNotFoundError(name)
    return ospath.join(_VISUAL, hits[0])


def overlay_template(name: str) -> str:
    """浮层模板（`0 轮次.jpg` 固定段，用户给的标注资源）。"""
    return ospath.join(_ASSETS, name)


@lru_cache(maxsize=1)
def _overlay_cfg() -> dict:
    with open(ospath.join(_GAMEPLAY, "resources.json"), encoding="utf-8") as f:
        return json.load(f)


def overlay_threshold() -> float:
    """模板匹配阈值，依据记在 assets/gameplay/resources.json。"""
    return float(_overlay_cfg()["overlay_match_threshold"])


def overlay_y_range() -> tuple[int, int]:
    """横幅在整帧里的合法 y 带，来自 `0 轮次.jpg` 官方标注图。"""
    return tuple(_overlay_cfg()["overlay_y_range"])


# ---------- 合并后的公共工具 ----------

def hsv(rgb: ndarray):
    """cv2 浮点色域：H 0~360、S/V 0~1。原先 grid_items 与 grid_display 各写一份。"""
    a = asarray(rgb).astype(float32) / 255.0
    o = cvtColor(a, COLOR_RGB2HSV)
    return o[:, :, 0], o[:, :, 1], o[:, :, 2]


def grid_bounds(h: int, w: int, rows: int, cols: int):
    """等分网格线。原先 grid_items._grid_bounds 与 grid_display 内联各一份。"""
    xs = [int(round(k * w / cols)) for k in range(cols + 1)]
    ys = [int(round(k * h / rows)) for k in range(rows + 1)]
    return xs, ys


def round_overlay_rows(frame: ndarray, white_box, rows: int) -> set[int]:
    """轮次横幅浮层 → 白框裁图里被盖住的行号。

    纯模板匹配，不 OCR、不用颜色占比。模板是 `0 轮次.jpg` 左侧固定段
    （金条纹 + 圆点，不含会变的「第 N 轮」数字）。整帧尺寸不符时直接
    返回空集（标定图是白框裁图，不参与此项）。
    """
    from cv2 import (Canny, COLOR_RGB2GRAY, TM_CCOEFF_NORMED,
                     cvtColor, matchTemplate, minMaxLoc)

    if frame.ndim != 3 or frame.shape[1] < 1000 or frame.shape[0] < 500:
        return set()
    tpl_path = overlay_template("轮次横幅_left.png")
    from PIL import Image
    tpl = asarray(Image.open(tpl_path).convert("RGB"))
    te = Canny(cvtColor(tpl, COLOR_RGB2GRAY), 50, 150)
    fe = Canny(cvtColor(frame, COLOR_RGB2GRAY), 50, 150)
    if fe.shape[0] < te.shape[0] or fe.shape[1] < te.shape[1]:
        return set()
    res = matchTemplate(fe, te, TM_CCOEFF_NORMED)
    score = float(res.max())
    if score < overlay_threshold():
        return set()
    _, _, _, max_loc = minMaxLoc(res)
    x, y = max_loc
    lo, hi = overlay_y_range()
    if not (lo <= y <= hi):
        return set()
    x1, y1, x2, y2 = white_box
    # 轮次横幅横贯整帧，左侧固定段只是模板。命中后用官方标注图里整条
    # 横幅带做掩码（含「第 N 轮」大字），不是只盖模板那一小块。
    top, bot = max(lo, y1), min(hi, y2)
    if bot <= top:
        return set()
    h = y2 - y1
    return {r for r in range(rows)
            if not (y1 + r * h / rows >= bot or y1 + (r + 1) * h / rows <= top)}


# ---------- 解包里其余可直接复用的资产 ----------

def _official_text() -> dict:
    with open(ospath.join(_GAMEPLAY, "官方文案.json"), encoding="utf-8") as f:
        return json.load(f)


@lru_cache(maxsize=1)
def official_text() -> dict:
    """134 个 .luac 的字符串常量：11 类别 / 情报卡名 / 事件名 / 脚本出处。"""
    return _official_text()


@lru_cache(maxsize=1)
def official_event_names() -> frozenset[str]:
    d = official_text()
    return frozenset(d["notify_events"] + d["event_constants"])


@lru_cache(maxsize=1)
def script_sources() -> dict[str, str]:
    """摘要编号 → 原始 lua 路径，规则出处的可追溯索引。"""
    return dict(official_text()["script_sources"])


@lru_cache(maxsize=1)
def collection_catalog() -> tuple[dict, ...]:
    """691 件藏品全字段，从还原 CSV 读，不只取 size。

    每件带 quality / w / h / cells / rooms / group_id / type / weight /
    price / icon / name。房间品质上限属服务端对局配置，框架不做收口。
    """
    with open(ospath.join(_GAMEPLAY, "藏品表_还原.csv"), encoding="utf-8") as f:
        rows = list(csv.DictReader(f))
    out = []
    for r in rows:
        m = re.findall(r"\d+", r.get("size") or "")
        if len(m) < 2:
            continue
        w, hh = int(m[0]), int(m[1])
        out.append({
            "id": r.get("id") or r.get("\ufeffid"),
            "name": r.get("name") or "",
            "quality": int(r.get("quality") or 0),
            "w": w, "h": hh, "cells": w * hh,
            "rooms": r.get("rooms") or "",
            "group_id": r.get("group_id") or "",
            "type": r.get("type") or "",
            "weight": r.get("weight") or "",
            "price": r.get("price") or "",
            "icon": r.get("icon") or "",
        })
    return tuple(out)


@lru_cache(maxsize=1)
def legal_shapes() -> frozenset[tuple[int, int]]:
    """真实存在的 (w,h) 形状，比「占格数集合」更严。"""
    return frozenset((d["w"], d["h"]) for d in collection_catalog())


@lru_cache(maxsize=1)
def template_catalog() -> dict:
    """27 张官方 PNG 逐像素实测：哪些能做像素模板，哪些只能出统计指纹。

    判定数值全部由 `assets/gameplay/官方贴图可用性.json` 现算生成，
    不在 Python 里抄。6 张半透明色罩与 6 张圆点明确 `template_usable=False`。
    """
    with open(ospath.join(_GAMEPLAY, "官方贴图可用性.json"),
              encoding="utf-8") as f:
        return json.load(f)["templates"]


@lru_cache(maxsize=1)
def template_capable() -> tuple[str, ...]:
    """可直接做像素模板的官方贴图文件名，按名字排序。"""
    return tuple(sorted(k for k, v in template_catalog().items()
                        if v["template_usable"]))


def official_template(name: str) -> str:
    """取一张可做像素模板的官方贴图绝对路径；不可用的直接拒绝。"""
    cat = template_catalog()
    hit = next((k for k in cat if k == name or k.endswith(name)), None)
    if hit is None or not cat[hit]["template_usable"]:
        raise ValueError(f"{name} 不是可做模板的官方贴图")
    return official_png(hit)


# ---------- 第三/四轮深挖的只读资产 ----------

@lru_cache(maxsize=1)
def information_index() -> dict:
    """84 张情报卡的定稿索引，以配置表 03318 明文为准。

    主资源字节码还原曾判「48 条确证 + 36 条字段错位」，是后半段按
    icon 去重造成的错读。补充包 `03318` 原文 84 条 `name_cn` 全为非空
    中文，`effects` 与 `icon` 各自独立、无串位，3028 为真实缺号。
    字节码里的空表与旧结论保留在 `bytecode_history`，框架不按
    `id*100+1` 推断 effect 映射。
    """
    with open(ospath.join(_GAMEPLAY, "情报卡索引.json"),
              encoding="utf-8") as f:
        return json.load(f)


def card_index_by_name(name: str) -> dict | None:
    """按卡名查定稿索引（84 条全量）；未命中一律返回 None。

    纯只读，不改写 OCR 原文、不驱动点击或分类。
    """
    if not name:
        return None
    for cid, rec in information_index()["verified"].items():
        if rec["name_cn"] == name:
            return {"id": int(cid), **rec}
    return None


@lru_cache(maxsize=1)
def official_constants() -> dict:
    """解包常量的出处记录：面板层级 / 阶段时长 / 4 个验宝 effect。

    纯文档用途。`SETTLE_S` 在解包里没有官方对应值，保持 1.5s。
    """
    with open(ospath.join(_GAMEPLAY, "官方常量出处.json"),
              encoding="utf-8") as f:
        return json.load(f)


@lru_cache(maxsize=1)
def room_priors() -> dict:
    """房间表前段 5 列的自洽先验；品质上限列已排除，后段错位列不读。"""
    with open(ospath.join(_GAMEPLAY, "房间先验.json"),
              encoding="utf-8") as f:
        return json.load(f)


def check_room_priors(room_id: int | str, *,
                      round_no: int | None = None,
                      detected_count: int | None = None) -> dict:
    """房间先验软校验：只产诊断字段，不改任何识别结果，默认不接主链路。

    `bid_round_num` 给轮次上界，`collection_sum_nums` 给格数区间。
    输入缺失或房间未知时只返回 warnings，不抛异常。
    """
    rooms = room_priors()["rooms"]
    r = rooms.get(str(room_id))
    if r is None:
        return {"ok": False, "warnings": [f"未知房间 {room_id}"]}
    warns = []
    rounds = [x for x in r["bid_round_num"] if x > 0]
    round_in_range = None
    if round_no is not None and rounds:
        round_in_range = round_no <= max(rounds)
        if not round_in_range:
            warns.append(f"轮次 {round_no} 超过房间上界 {max(rounds)}")
    bounds = r["collection_sum_nums"]
    count_matches = None
    if detected_count is not None and bounds:
        count_matches = min(bounds) <= detected_count <= max(bounds)
        if not count_matches:
            warns.append(f"格数 {detected_count} 不在 {bounds} 区间")
    return {"ok": True, "room_id": str(room_id),
            "round_in_range": round_in_range,
            "count_matches": count_matches,
            "bid_round_max": max(rounds) if rounds else None,
            "collection_sum_bounds": bounds or None,
            "warnings": tuple(warns),
            "note": "只读诊断，默认关闭；不是识别判据"}


@lru_cache(maxsize=1)
def quality_hues() -> tuple[float, ...]:
    """官方 6 张品质罩的实测主色相，顺序按 Quality 枚举 1..6。"""
    fps = fingerprints()
    return tuple(
        float(fps[next(n for n in fps if f"goods_bg_leveL{i}.png" in n)]
              ["dominant_hue_deg"])
        for i in range(1, 7))
