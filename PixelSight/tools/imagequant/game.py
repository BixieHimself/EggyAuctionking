"""蛋仔拍卖王 / 竞拍之王 玩法语义层（可选，不改任何既有接口）。

玩法来源（联网核过）：
- 蛋仔派对 S34 派对季限定「蛋仔拍卖王」，4 人盲拍博弈，玩法参考 Steam《竞拍之王 BidKing》
  （看个号明说「玩法参考竞拍之王，并由相关制作人担任顾问」），所以你说的「套皮」是对的。
- 官方入场须知：4 人同台、一个未知藏品箱、最多五轮出价、线索随轮次公开、落槌即成交当场开箱。
- 速胜倍率：第 1~4 轮领先第二名 2.0 / 1.6 / 1.4 / 1.2 倍即提前成交，第 5 轮价高者得。
- 情报：系统线索 / 情报卡三选一（青铜·白银·黄金）/ 主动验宝（每局 3 次，每格最多 2 次：
  第 1 次揭轮廓，第 2 次揭品质颜色）/ 拍卖师伙伴技能。
- 常规场分明拍（看得见对手报价）、暗拍（只看排名），另有喊价模式。

本模块只提供「玩法常识」和一键语义绑定，不替判断程序做决定。
"""
from __future__ import annotations

from typing import TYPE_CHECKING

from .cfgtable import cfg_stage_timings, cfg_timing

if TYPE_CHECKING:
    from .api import Framework

# ---------- 玩法常量 ----------
PLAYERS = 4
MAX_ROUNDS = 5
CRUSH_MULTIPLIERS = {1: 2.0, 2: 1.6, 3: 1.4, 4: 1.2}   # 第 5 轮：价高者得
APPRAISAL_CHANCES = 3          # 每局主动验宝次数
APPRAISAL_CLICKS_PER_CELL = 2  # 每格最多点 2 次：轮廓 → 品质颜色
from .gameplay import QUALITY_NAMES as _QN
QUALITIES = list(_QN)          # 6 品质，唯一来源是玩法包还原枚举
INFO_CARDS = ["青铜卡", "白银卡", "黄金卡"]
BID_MODES = ["明拍", "暗拍", "喊价模式"]

# ---------- 包里 jpg 对应到玩法阶段（按文件名，只给人看，不参与判断） ----------
# 「图片量化 pro.ppt」在 3 与 5 之间插了一页「4 角色技能情报.jpg」，
# 后续页面编号全部 +1（旧 4 提示详 → 新 6 提示详，旧 10 结算完 → 新 11）。
STAGE_MAP: dict[int, str] = {
    0: "轮次（第 X/5 轮）",
    1: "初始",
    2: "出价输入·数字键盘（本轮出价 / 确认出价）",
    3: "系统情报（系统提示）",
    4: "角色技能情报（【角色技能】弹窗，pro 新增）",
    5: "自选情报（情报卡三选一）",
    6: "提示详 / 固定加价 / 本轮弃权",
    7: "历史出价页",
    8: "即结算",
    9: "准备结算",
    10: "结算",
    11: "结算完（开箱、拍品价值、本轮收益、再来一局）",
}

# 旧「图片量化.ppt」11 张，4 及以后比 pro 少 1、且没有角色技能页
STAGE_MAP_LEGACY: dict[int, str] = {
    0: "轮次（第 X/5 轮）", 1: "初始",
    2: "出价输入·数字键盘", 3: "系统情报（系统提示）",
    4: "提示详 / 固定加价 / 本轮弃权", 5: "自选情报（情报卡三选一）",
    6: "历史出价页", 7: "即结算", 8: "准备结算", 9: "结算",
    10: "结算完",
}

# ---------- 语义标签 ----------
GRID_TAG = "藏品箱格子矩阵"     # 白框：80/130/160 格，验宝点格子，开箱后显示藏品
KEYPAD_TAG = "出价数字键盘"     # 红框：既能点，也能输入出价数字


def grid_components(fw: "Framework"):
    """白框 = 藏品箱格子矩阵。返回所有这类组件。"""
    return [c for c in fw.registry.all() if c.color == "white"]


def keypad_components(fw: "Framework", page: int = 2, source_png: str = "2.png"):
    """数字键盘红框：可输入组件候选（第 2 页『初始≌键盘』）。

    只认 ``2.png`` 自己的红框，不按 applies_to 泛取 —— 否则
    ``5.4.2.1.png#red#6``（左上角验宝按钮）因为也能叠加到第 2 页，会被误绑成输入组件。
    换包后文件名不一样，把 source_png 传进来即可。
    """
    return [
        c for c in fw.registry.query(page=page, color="red")
        if c.source_png == source_png
    ]


def apply_game_semantics(fw: "Framework", *, bind_keypad: bool = True) -> dict:
    """按玩法把语义补挂到组件上，不改接口、不删你原来的规则。

    - 白框：note 里写明「藏品箱格子矩阵」，仍是可输出组件（可识别格子里开出的藏品、
      也可由判断程序自己按格子点验宝）。
    - 数字键盘红框：补挂 INPUT，于是它同时是 CLICK + INPUT —— 这正对应你说的
      「输入部分可输入和点组件」。红框整体仍按你原话只映射 CLICK，
      这里只对键盘这一个组件补挂，别把「本轮弃权」那种红框也绑成输入。
    """
    changed: list[str] = []
    grids: list[str] = []

    for c in grid_components(fw):
        c.note = (
            f"{GRID_TAG}：拍卖屏轮廓，中间有很多格子（80/130/160 格）。"
            "验宝点格子：每局 3 次、每格最多 2 次，第 1 次揭轮廓、第 2 次揭品质颜色；"
            "开箱后格子里显示藏品。仍归可输出组件，框架不自己加格子识别规则。"
        )
        grids.append(c.name or "未命名组件")

    if bind_keypad:
        for c in keypad_components(fw):
            if "INPUT" not in c.kinds:
                c.kinds.append("INPUT")
                c.note = (
                    f"{c.note}；{KEYPAD_TAG}：本轮出价数字键盘，"
                    "点框里任意位置即可，也可往里输入出价数字 → CLICK + INPUT"
                )
                changed.append(c.name or "未命名组件")

    return {
        "grid_components": grids,
        "input_components_bound": changed,
        "note": "只是补语义，没有改任何接口；不对就说一声，撤掉即可",
    }


def game_info() -> dict:
    """把玩法常识原样交给外部判断程序，框架自己不用它做判断。"""
    return {
        "players": PLAYERS,
        "max_rounds": MAX_ROUNDS,
        "crush_multipliers": CRUSH_MULTIPLIERS,
        "round_5_rule": "价高者得，同价加拍",
        "appraisal": {
            "chances_per_game": APPRAISAL_CHANCES,
            "clicks_per_cell": APPRAISAL_CLICKS_PER_CELL,
            "steps": ["第1次点：揭轮廓", "第2次点：揭品质与颜色"],
        },
        "info_cards": INFO_CARDS,
        "qualities": QUALITIES,
        "bid_modes": BID_MODES,
        "stages": STAGE_MAP,
        "stages_legacy": STAGE_MAP_LEGACY,
        "stages_note": ("stages 按「图片量化 pro.ppt」编号（含 4 角色技能情报页）；"
                        "旧包用 stages_legacy"),
        "official_stage_timings": cfg_stage_timings(),
        "official_timing": cfg_timing(),
        "timing_source": ("配置表 03327（阶段跳转与时长）/ 03315（落槌与扫描）；"
                          "SETTLE_S 仍为 1.5，包内无官方对应值，不换"),
    }
