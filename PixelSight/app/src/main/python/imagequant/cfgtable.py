"""配置数据表（4441 张 JSON）还原真值的只读入口。

来源是用户补充的最后一个资源包。它和主资源 luac 解包是两套独立证据，
这里只把配置侧能确证的真值收进 `assets/gameplay/配置表真值.json`，运行时按需读。

按用户口径，下面几类一律不进框架：
  - 房间品质上限（服务端对局配置）
  - 01280 的无归属色值、03085 的 resolution、03229/03231 的库存阈值
  - UI 绝对坐标 / 点击热区 / 格子像素 / 本地化键→中文值对位
  - 图片本体、纹理像素、事件派发名、mode_id 绑定、AI 抽卡组

本模块不改主分类器、不拍阈值、不加 OCR，只提供查询。
"""
from __future__ import annotations

import json
from functools import lru_cache
from os import path as ospath
from typing import Any

_ASSET = ospath.join(
    ospath.dirname(__file__), "assets", "gameplay", "配置表真值.json"
)


@lru_cache(maxsize=1)
def cfg() -> dict[str, Any]:
    with open(_ASSET, encoding="utf-8") as f:
        return json.load(f)


def cfg_collections() -> dict[str, Any]:
    """03312：691 件藏品的分布真值（非逐件明细，逐件见主资源 CSV）。"""
    return cfg()["藏品"]


def cfg_legal_areas() -> frozenset[int]:
    """合法占格面积，12 种。用于形状否决，不用于推品质。"""
    return frozenset(int(k) for k in cfg_collections()["占格面积分布"])


def cfg_legal_shapes() -> frozenset[tuple[int, int]]:
    """19 种 w×h，含朝向：1×2 与 2×1 不同，不做旋转归一化。"""
    out = set()
    for k in cfg_collections()["形状w_x_h"]:
        w, h = k.split("x")
        out.add((int(w), int(h)))
    return frozenset(out)


def cfg_shiny_is_red_only() -> bool:
    """闪光只挂 quality=6，q≤5 报闪即误检；q6 不闪是常态。零调参。"""
    return bool(cfg_collections()["闪光只挂红品"])


def cfg_cards() -> list[dict[str, Any]]:
    """03318：84 张情报卡 id / name_cn / effects 明文（3028 缺号）。"""
    return list(cfg()["情报卡"]["记录"])


def cfg_card_by_id(card_id: int) -> dict[str, Any] | None:
    for c in cfg_cards():
        if c["id"] == card_id:
            return c
    return None


def cfg_bidking_paths() -> list[str]:
    """03315：52 条 gui2/bidking/ 资源路径，作为模板采购清单。"""
    return list(cfg()["资源路径"]["路径"])


def cfg_stage_timings() -> list[dict[str, Any]]:
    """03327：1→5→2→3→999、4→0，时长 60/45/4/10/0.5。"""
    return list(cfg()["阶段"]["状态机"])


def cfg_timing() -> dict[str, Any]:
    """03315 时序真值；scan_process_speed 单位包内无注释，值定稿、单位未定稿。"""
    return dict(cfg()["时序"])


def cfg_inspect_times(room_id: int) -> list[list[int]] | None:
    """03330：某房每轮验宝次数矩阵；17 房有行，1010–1017 无对应房间行。"""
    return cfg()["验宝"]["每房每轮"].get(str(room_id))


def cfg_avg_price(room_id: int) -> dict[str, Any] | None:
    """03331：均价与 must/random 格数、品质区间。"""
    return cfg()["验宝"]["均价与格数"]["房"].get(str(room_id))


def cfg_room_fields(room_id: int) -> dict[str, Any] | None:
    """03323 非上限字段。三个品质上限数组已剔除，不落运行时。"""
    for r in cfg()["房间非上限字段"]["记录"]:
        if r.get("id") == room_id:
            return r
    return None


def cfg_draw_rounds() -> list[dict[str, Any]]:
    """02857：偶数轮 add_draw_time、roll_cost 全 0。"""
    return list(cfg()["抽卡轮次"]["记录"])


def cfg_not_admitted() -> list[str]:
    """明确不进框架的项，供回归与文档核对。"""
    return list(cfg()["不进框架"])


def cfg_still_missing() -> list[str]:
    """本包结构性给不了、只能实机补的项。"""
    return list(cfg()["仍缺_实机才能补"])
