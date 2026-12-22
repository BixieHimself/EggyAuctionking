# -*- coding: utf-8 -*-
"""房间真值适配层（只读消费包内静态真值，不参与识别判定、不改框架）。

本模块只读取 ``02-识图代码/tools/imagequant/assets/gameplay/地图品质上限/``
下的 10 份单房 json、``索引.json`` 与 ``房间号对应名称.md``（随包静态参考数据），
把「房间号 -> 地图名 / 玩法 / 六档品质上限 / 品质权重 / 藏品总数区间」整理成
``brief(room_id)`` 的紧凑 dict，供 X5 桥接（read_map 工具、game_start 附带）调用。

硬约束：
- 只读：绝不写或改动 ``02-识图代码`` 与 ``imagequant`` 任何既存文件；
- 零第三方依赖：仅用 os / json / functools.lru_cache；
- 不抛异常：任何定位/解析失败都以 ``{"ok": False, "error": ...}`` 返回；
- 不猜不默认：``room_id=None`` 不回落 1001；999/1000 的三数组与中文名为
  None（上限由服务端开局下发，中文名与玩法留空）。
"""

import os
import json
from functools import lru_cache

# 品质展示顺序（白 -> 红），与 索引.json 的「品质顺序」一致
_QUALITY_ORDER = ["白", "绿", "蓝", "紫", "金", "红"]

# 目录名（真实资源目录）
_CAP_DIR_NAME = "地图品质上限"

# 数据目录候选（相对本文件所在目录）。第一条是仓库真实相对路径；
# 其余覆盖本文件被整体搬迁/打包后可能相对位置变化的情形。
_REL_CANDIDATES = (
    os.path.join("..", "..", "02-识图代码", "tools", "imagequant",
                 "assets", "gameplay", _CAP_DIR_NAME),
    os.path.join("..", "02-识图代码", "tools", "imagequant",
                 "assets", "gameplay", _CAP_DIR_NAME),
    os.path.join("..", "..", "..", "02-识图代码", "tools", "imagequant",
                 "assets", "gameplay", _CAP_DIR_NAME),
    os.path.join("02-识图代码", "tools", "imagequant",
                 "assets", "gameplay", _CAP_DIR_NAME),
)

# 999/1000 的统一说明（不造事实：中文名与玩法留空）
_NO_SERVER_TIER_NOTE = "上限由服务端开局下发，中文名与玩法留空"


def _cap_dir_from_imagequant():
    """优先用已安装的 imagequant 包定位 assets/gameplay/地图品质上限。

    返回目录绝对路径；import 失败或目录不存在时返回 None（不抛）。
    """
    try:
        import imagequant  # type: ignore
        base = os.path.dirname(os.path.abspath(imagequant.__file__))
    except Exception:
        return None
    cand = os.path.join(base, "assets", "gameplay", _CAP_DIR_NAME)
    if os.path.isdir(cand):
        return cand
    return None


def _cap_dir_from_relpath():
    """按 room_map.py 所在目录回退若干相对候选。返回绝对路径或 None。"""
    here = os.path.dirname(os.path.abspath(__file__))
    for rel in _REL_CANDIDATES:
        cand = os.path.normpath(os.path.join(here, rel))
        if os.path.isdir(cand):
            return cand
    return None


@lru_cache(maxsize=1)
def cap_dir():
    """数据目录定位：imagequant 包 > 相对候选 > None（不抛）。

    结果缓存，避免每次 brief 都重复探测文件系统。
    """
    d = _cap_dir_from_imagequant()
    if d:
        return d
    return _cap_dir_from_relpath()


def _read_text(path):
    """utf-8 读文本；失败返回 None。"""
    try:
        with open(path, encoding="utf-8") as f:
            return f.read()
    except Exception:
        return None


def _load_json(path):
    """utf-8 读 json；失败返回 None。"""
    txt = _read_text(path)
    if txt is None:
        return None
    try:
        return json.loads(txt)
    except Exception:
        return None


@lru_cache(maxsize=1)
def room_name_map():
    """解析 房间号对应名称.md 的 tab 三列 -> {房间号int: (中文名, 玩法)}。

    表头为「房间号 / 中文名 / 啥玩法」，10 行、格式稳定。
    1006 的第三列原文为「显示价格与排名，最贵档」，逐字保留在 mode。
    解析失败返回空 dict（调用方以 json 内的名称键兜底，不编造）。
    """
    d = cap_dir()
    if not d:
        return {}
    txt = _read_text(os.path.join(d, "房间号对应名称.md"))
    if not txt:
        return {}
    out = {}
    for line in txt.splitlines():
        line = line.strip()
        if not line or line.startswith("#"):
            continue
        parts = [p.strip() for p in line.split("\t")]
        if len(parts) < 3:
            continue
        try:
            rid = int(parts[0])
        except (TypeError, ValueError):
            continue  # 跳过表头「房间号」等非数字行
        name_zh = parts[1] or None
        mode = parts[2] or None
        out[rid] = (name_zh, mode)
    return out


@lru_cache(maxsize=1)
def room_caps():
    """加载 10 份单房 json -> {房间号int: 原始记录dict}。

    只取「房间ID」为整数的记录；解析异常的文件跳过（不抛）。
    """
    d = cap_dir()
    if not d:
        return {}
    out = {}
    try:
        names = sorted(os.listdir(d))
    except Exception:
        return {}
    for fn in names:
        if not fn.endswith(".json") or fn == "索引.json":
            continue
        if "_" not in fn:  # 单房文件形如 1001_bidking_*.json
            continue
        rec = _load_json(os.path.join(d, fn))
        if not isinstance(rec, dict):
            continue
        rid = rec.get("房间ID")
        try:
            rid = int(rid)
        except (TypeError, ValueError):
            continue
        out[rid] = rec
    return out


def _order_map(rec, key):
    """把 json 内的 白→红 dict 按 _QUALITY_ORDER 重排为新 dict。

    缺失档位补 0（数值型）或跳过（非数值），不臆造档位名。
    """
    raw = rec.get(key)
    if not isinstance(raw, dict):
        return None
    out = {}
    for q in _QUALITY_ORDER:
        if q in raw:
            out[q] = raw[q]
    return out or None


def _sum_range(rec):
    """藏品总数区间：原样返回 [下限, 上限]（真值），非 list 则返回 None。"""
    v = rec.get("藏品总数区间")
    if isinstance(v, (list, tuple)) and len(v) >= 2:
        try:
            return [int(v[0]), int(v[1])]
        except (TypeError, ValueError):
            return None
    return None


def known_room_ids():
    """真值表内的房间号升序列表（999/1000/1001-1008），供上层校验。"""
    ids = sorted(set(room_caps().keys()) | set(room_name_map().keys()))
    return ids


_OCR_STRIP = " \t\r\n\u3000:：,，.。、;；!！?？\"'「」『』（）()[]【】-—_/\\|"


def _norm_ocr(text):
    """归一化 OCR 文本：去空白与常见标点，保留中文名主体。"""
    if text is None:
        return ""
    s = str(text)
    for ch in _OCR_STRIP:
        s = s.replace(ch, "")
    return s.strip()


def match_name(text):
    """OCR 出的「地图名」活文字 -> 房间真值 brief。

    自动侧状态判定走死的模板；这里只服务活的文字：左上绿框「地图名」每局
    会变（如「占星高塔」），由 Framework.read_by_name("地图名") 读出后查本表
    得房间号与品质上限。只认 1001-1008 的中文名，999/1000 中文名留空不参与。
    多义/未命中一律 {"ok": False, ...}，绝不猜房间号、不默认 1001。
    """
    norm = _norm_ocr(text)
    if not norm:
        return {"ok": False, "error": "OCR 地图名为空", "ocr_text": str(text or "")}
    hits = []
    for rid, (name_zh, _mode) in room_name_map().items():
        if not name_zh or rid not in room_caps():
            continue
        if _norm_ocr(name_zh) in norm:
            hits.append((rid, name_zh))
    if not hits:
        return {"ok": False, "error": "OCR 地图名未匹配到房间表",
                "ocr_text": str(text)}
    if len(hits) > 1:
        return {"ok": False, "error": "OCR 地图名多义命中，需人工确认",
                "candidates": [h[0] for h in hits], "ocr_text": str(text)}
    rid, name_zh = hits[0]
    out = brief(rid)
    if isinstance(out, dict) and out.get("ok") is True:
        out = dict(out)
        out["matched_name"] = name_zh
        out["ocr_text"] = str(text)
    return out


def brief(room_id=None):
    """返回房间紧凑真值 dict；任何异常都以 {"ok": False, ...} 返回，不抛。

    - room_id 为 None：{"ok": False, "error": "未指定房间号"}（不猜、不默认 1001）
    - 999 / 1000：quality_cap / quality_weight / sum_range 为 None，
      name_zh / mode 为 None，note 为「上限由服务端开局下发，中文名与玩法留空」
    - 1001-1008：命中真值，返回完整紧凑字段
    - 未知房间号：{"ok": False, "error": "房间号 ... 不在真值表内"}
    - 数据目录缺失 / 解析异常：{"ok": False, "error": ...}
    """
    # 数据目录不可用：优先判定，避免把「数据缺失」误报成「未知房间号」
    if not cap_dir():
        return {"ok": False, "error": "房间真值数据不可用"}

    if room_id is None:
        return {"ok": False, "error": "未指定房间号"}

    # 归一化房间号：接受 int 或可被 int 化的字符串
    try:
        rid = int(room_id)
    except (TypeError, ValueError):
        return {"ok": False, "error": "房间号 %s 不在真值表内" % (room_id,)}

    caps = room_caps()
    if rid not in caps:
        # 名称表里有、但单房 json 缺失也算不在真值表内（真值以单房 json 为准）
        return {"ok": False,
                "error": "房间号 %s 不在真值表内" % (room_id,)}

    rec = caps[rid]
    name_zh, mode = room_name_map().get(rid, (None, None))

    # 999 / 1000：三数组为空，中文名与玩法留空（不造事实）
    if rid in (999, 1000):
        return {
            "ok": True,
            "room_id": rid,
            "name_zh": None,
            "mode": None,
            "quality_cap": None,
            "quality_weight": None,
            "sum_range": None,
            "collection_type_num": rec.get("藏品种类数"),
            "quality": rec.get("房间档位"),
            "cost": rec.get("进入费用"),
            "starting_price": rec.get("起拍价"),
            "room_round": rec.get("轮数"),
            "player_num": rec.get("玩家数"),
            "inspect_num": rec.get("每轮验宝次数"),
            "note": _NO_SERVER_TIER_NOTE,
        }

    # 1001-1008：排位正式地图，配置即真值
    note = rec.get("备注")
    if rid == 1006:
        # 1006 的 mode 原文保留「显示价格与排名，最贵档」；在此明确裁定：
        # 该后缀属玩法备注（最贵档），mode 逐字保留，note 同时留档便于检索。
        if mode and "最贵档" in mode:
            note = note or "玩法列原文含「最贵档」，已逐字保留在 mode"

    return {
        "ok": True,
        "room_id": rid,
        "name_zh": name_zh,
        "mode": mode,
        "quality_cap": _order_map(rec, "品质上限"),
        "quality_weight": _order_map(rec, "品质权重"),
        "sum_range": _sum_range(rec),
        "collection_type_num": rec.get("藏品种类数"),
        "quality": rec.get("房间档位"),
        "cost": rec.get("进入费用"),
        "starting_price": rec.get("起拍价"),
        "room_round": rec.get("轮数"),
        "player_num": rec.get("玩家数"),
        "inspect_num": rec.get("每轮验宝次数"),
        "note": note,
    }
