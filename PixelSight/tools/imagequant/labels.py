"""5.4.2.1.png 组件语义表。

来源：你给的那张**带文字说明的示意图**（只用来认框，不进包、不替换干净标注层）。
正式运行仍然读压缩包里那张**没有文字的干净 5.4.2.1.png**，说明图完全不参与。

★ 5 个绿框（你说的是 5 个，不是 4 个）★
干净标注层里「第几轮」小框 [385,5,480,46] 压在「价值大于」大框
[422,43,702,90] 的**左上角**，两块在 x=422~480,y=43~54 角对角叠着连成一片，
连通域会把它俩误并成一个 [385,5,702,90]。所以自动只抠出 4 个绿框。
这里按示意图把那个连通域**还原成 2 个独立组件**，最终 5 个绿框各自独立：
各自有 id / box / name，能单独 OCR、单独查询。

为不打乱已交付的组件 id：原 green#3 留给「第几轮」，拆出来的「价值大于」
用 green#3b 后缀，其余 id 全部不变（29 → 30 个组件）。
"""
from __future__ import annotations

from typing import TYPE_CHECKING

if TYPE_CHECKING:
    from .registry import Registry

# ---------- 相连连通域的还原规则 ----------
# key = 自动抠框合并出来的那个组件 id；value = 要还原成的独立框列表
SPLIT_RULES: dict[str, list[dict]] = {
    "5.4.2.1.png#green#3": [
        {"suffix": "3",  "name": "第几轮",   "box": [385, 5, 480, 46]},
        {"suffix": "3b", "name": "价值大于", "box": [422, 43, 702, 90]},
    ],
    # pro 包：同一张标注层改名为 6.5.2.1.png（内容逐字节相同）
    "6.5.2.1.png#green#3": [
        {"suffix": "3",  "name": "第几轮",   "box": [385, 5, 480, 46]},
        {"suffix": "3b", "name": "价值大于", "box": [422, 43, 702, 90]},
    ],
}

# ---------- 加载层丢弃的框 ----------
# png 标注层里仍然画着这些框，但框架读进来后直接不注册：
# 组件表里不存在，按名字调只会得到既有的「找不到对应组件」。
DROPPED_IDS = {
    "4.1.png#blue#1",   # 上轮出价：点一下把上轮出价覆盖到当前出价
    "6.1.png#blue#1",   # pro 包里同一张 4.1.png 改名，同一个框
}

# ---------- pro 包编号重排 ----------
# 「图片量化 pro.ppt」在 3 与 5 之间插了一页「4 角色技能情报.jpg」，
# 后续所有页面 +1，标注层跟着改名（内容逐字节相同，只有 3.png → 3.4.png
# 多画了一个绿框）。这里把新 id 映射回原语义 id，规则只写一份。
# 新旧包能同时装载，不用改任何调用方代码。
PRO_ID_ALIASES: dict[str, str] = {
    "3.4.png#green#0": "3.png#green#0",
    "6.1.png#blue#0": "4.1.png#blue#0",
    "6.1.png#red#2": "4.1.png#red#2",
    "6.2.1.png#blue#0": "4.2.1.png#blue#0",
    "6.2.1.png#green#1": "4.2.1.png#green#1",
    "6.5.2.1.png#blue#0": "5.4.2.1.png#blue#0",
    "6.5.2.1.png#blue#1": "5.4.2.1.png#blue#1",
    "6.5.2.1.png#green#2": "5.4.2.1.png#green#2",
    "6.5.2.1.png#green#3": "5.4.2.1.png#green#3",
    "6.5.2.1.png#green#3b": "5.4.2.1.png#green#3b",
    "6.5.2.1.png#green#4": "5.4.2.1.png#green#4",
    "6.5.2.1.png#green#5": "5.4.2.1.png#green#5",
    "6.5.2.1.png#red#6": "5.4.2.1.png#red#6",
    "6.5.2.1.png#white#7": "5.4.2.1.png#white#7",
    "7.png#green#0": "6.png#green#0",
    "7.png#green#1": "6.png#green#1",
    "7.png#red#2": "6.png#red#2",
    "11.10.9.8.png#green#2": "10.9.7.8.png#green#2",
    "11.10.9.8.png#blue#0": "10.9.7.8.png#blue#0",
    "11.10.9.8.png#blue#1": "10.9.7.8.png#blue#1",
}

# ---------- 每个独立组件的语义（id -> 名字 / 说明） ----------
# 5 个绿框 + 1 红 + 2 蓝 + 1 白 = 9 个框
SEMANTIC: dict[str, dict] = {
    # —— 0.png：开场轮次大字 ——
    "0.png#green#0": {
        "name": "轮次大字",
        "note": "0 轮次页中央大字「第1轮」。绿框只做识别（可输出组件），"
                "用 read() / read_by_name(\"轮次大字\") / snapshot() 拿文字；"
                "没给它加专用流程接口，因为没说它要触发什么。",
    },
    # —— 5.png：三选一情报卡（7 个框全由 info_cards / info_decide 管）——
    "5.png#green#0": {
        "name": "三张情报卡",
        "note": "竖着框住三张情报卡的绿框。info_cards() 把它按三段切、逐段 OCR，"
                "一次返回三张卡文字 + 各自剩余刷新次数。",
    },
    "5.png#red#1": {"name": "卡1刷新", "note": "第 1 张卡上面的循环箭头（刷新）。info_decide(1,\"refresh\")。"},
    "5.png#red#2": {"name": "卡1确定", "note": "第 1 张卡下面的对勾（确定）。info_decide(1,\"confirm\")。"},
    "5.png#red#3": {"name": "卡2刷新", "note": "第 2 张卡刷新。info_decide(2,\"refresh\")。"},
    "5.png#red#4": {"name": "卡2确定", "note": "第 2 张卡确定。info_decide(2,\"confirm\")。"},
    "5.png#red#5": {"name": "卡3刷新", "note": "第 3 张卡刷新。info_decide(3,\"refresh\")。"},
    "5.png#red#6": {"name": "卡3确定", "note": "第 3 张卡确定。info_decide(3,\"confirm\")。"},
    # —— 3.png：情报揭晓信号 ——
    "3.png#green#0": {
        "name": "系统情报",
        "note": "绿框里是大字「即将揭晓情报」。判断程序读到这个文字后自己决定点「详情」"
                "看情报历史记录；框架只返回文字，不替它做判断。"
                "常量见 views.INTEL_REVEAL_SIGNAL。",
    },
    # —— 3.4.png：pro 包新增的第二个绿框 = 角色技能情报弹窗 ——
    # 旧 3.png 只有「即将揭晓情报」一个小绿框；pro 把它改名 3.4.png
    # （3 系统即情报 / 4 角色技能情报 两页共用），并多画一个大绿框
    # [358,249,921,386]，正好框住 4 页的「【角色技能】…」弹窗。
    "3.4.png#green#1": {
        "name": "角色技能情报",
        "note": "★ pro 包新增：大绿框 [358,249,921,386] 框住整张角色技能情报弹窗。"
                "**不是文字组件、不挂 OUTPUT、不 OCR**：识别只走 "
                "read_character_skill() / intel_popup_state() 的纯模板匹配，"
                "用 assets/ 里空底板整块 + 右半不变区两路 OR，跨技能名通用。"
                "这个框只是用来定位裁图与记语义；read() 对它一律拒绝。"
                "常量 CHAR_SKILL_SIGNAL 只作来源标记，不参与判定。",
    },
    # —— 6.png：历史出价页（点「历史出价」红框后打开）——
    "6.png#green#0": {
        "name": "历史出价标题",
        "note": "小绿框：大字「历史出价」。可输出组件，OCR 返回。",
    },
    "6.png#green#1": {
        "name": "历史出价表",
        "note": "大绿框：整张历史出价表。表头 第1/5轮~第5/5轮，4 个玩家 × 5 轮出价"
                "（未出价显示 --）。别整块 read() 成一坨，用 bid_history() 切格结构化返回。",
    },
    "6.png#red#2": {
        "name": "关闭历史出价",
        "note": "右上红框：X 关闭按钮，点组件。close_bid_history() 交给 ③ 执行。",
    },
    # —— 出价输入：4.1.png / 2.png / 4.2.1.png ——
    "4.1.png#red#2": {
        "name": "打开出价输入",
        "note": "红框里的计算器图标按钮：点开出价数字输入界面（2.png 键盘）。"
                "bid_price() 会先点它，再把价格变成逐字点击键盘；框架不会自动点确认出价。",
    },
    "4.1.png#blue#0": {
        "name": "出价面板按钮区",
        "note": "标注层里其实是 3 个**独立蓝框**（线连一起曾被误并成一个）："
                "本轮弃权（give_up_bid）、x2.0 当前碾压倍率（crush_ratio）、"
                "右边 x2.0（只把当前出价乘 2）。"
                "右边 x2.0 与下方那个上轮出价框在加载层直接丢弃，用不上了。",
    },
    "4.2.1.png#blue#0": {
        "name": "确认出价",
        "note": "4.2.1 下方蓝框（2 和 4.1 共用）：黄色「确认出价」。"
                "★ 框架永远不会自动点它，要判断程序单独调 confirm_bid()。",
    },
    "4.2.1.png#green#1": {
        "name": "总资产与本轮出价",
        "note": "4.2.1 上方绿框（2 和 4.1 共用，避免重复画）："
                "read_total_assets() 查总资产、read_current_bid() 查本轮出价。"
                "「保险」那行没框，不算，忽略。bid_price() 核对就靠这个框。",
    },
    "2.png#red#0": {
        "name": "出价数字键盘",
        "note": "标注层里是 **15 个独立红框**（线连一起曾被误并成一个大框）："
                "0/00/0000/退格, 7/8/9/C, 4/5/6, 1/2/3, 回车占最后两行最后一列。"
                "0000=一次输4个0，C=一键清零，退格=删一位，回车=**收起键盘**（不是确认输入）。"
                "★ 键盘对外只暴露 bid_price() 一个输入接口，内部按键不暴露。",
    },
    # —— 结算流程：10.9.7.8.png（反向 watcher） ——
    "10.9.7.8.png#green#2": {
        "name": "结算信号",
        "note": "绿框：7 页大字「结束」。平时**一直检测**，匹配到「结束」就唤醒两个蓝框；"
                "见 start_round_watcher() / round_watcher_state()。",
    },
    "10.9.7.8.png#blue#0": {
        "name": "中间结算按钮",
        "note": "中间蓝框：8 页「前往鉴定」。平时休眠，被绿框唤醒后检测到「前往鉴定」"
                "就自动点击，同时唤醒右边蓝框。",
    },
    "10.9.7.8.png#blue#1": {
        "name": "右边结算按钮",
        "note": "右边蓝框：9 页「加速鉴定」/ 10 页「再来一局」。"
                "检测到这两个文字都会自动点击；点完「再来一局」会通过**反向接口**"
                "向判断程序推 new_round 事件（开新的一局了）。",
    },
    # —— 5 个绿框：都是「需要识别」的可输出组件 ——
    "5.4.2.1.png#green#4": {
        "name": "地图名",
        "note": "左上绿框：拍卖场地名，原图显示「占星高塔」。OCR 输出。",
    },
    "5.4.2.1.png#green#3": {
        "name": "第几轮",
        "note": "上方小绿框：原图「第2/5轮」+ 进度条。它与「价值大于」大框左上角相连，"
                "已从合并连通域里单独还原，单独 OCR。",
    },
    "5.4.2.1.png#green#3b": {
        "name": "价值大于",
        "note": "中部大绿框：原图「藏品价值大于 $0」，预估最低价线索。从第几轮框右下角"
                "相接的合并连通域里拆出，单独 OCR。",
    },
    "5.4.2.1.png#green#2": {
        "name": "剩余时",
        "note": "右上绿框：原图右上角倒计时数字「42」，本轮出价剩余秒数。你示意图手写「剩余时」。",
    },
    "5.4.2.1.png#green#5": {
        "name": "格数",
        "note": "原图「80格」（也有 130格/160格），藏品箱格子总数，估价输入。",
    },
    # —— 其余框 ——
    "5.4.2.1.png#red#6": {
        "name": "历史出价",
        "note": "左上红框：原图按钮写「历史出价」（你示意图里写「历史记录」），点组件，点开看历史出价页。",
    },
    "5.4.2.1.png#blue#0": {
        "name": "鉴宝",
        "note": "右上蓝框：鉴宝/验宝模式按钮，既识别又点击（OUTPUT + CLICK）。",
    },
    "5.4.2.1.png#blue#1": {
        "name": "详情",
        "note": "右下蓝框：详情按钮，既识别又点击（OUTPUT + CLICK）。"
                "点一下把中间白框从格子矩阵切成情报历史记录，再点一下切回格子；"
                "用 toggle_detail() 切换并把文字返回给判断程序。",
    },
    "5.4.2.1.png#white#7": {
        "name": "拍卖屏格子矩阵",
        "note": "中间白框：拍卖屏轮廓，里面很多格子；验宝点格子、开箱后显示藏品。"
                "默认显示格子（grid），点「详情」可切成情报历史记录（history）。"
                "格子详内容用 grid_cells() 自动切格逐格读/点，框架不判断格子里是什么。",
    },
}


def split_merged_components(components: list, make_component) -> list:
    """把角对角相连、被连通域误并的组件还原成多个独立组件。

    components: 已抠出的 Component 列表
    make_component(comp, suffix, box) -> Component：按原组件复制一个新组件
    返回处理后的新列表（原列表不动）。
    """
    out = []
    for comp in components:
        rule = SPLIT_RULES.get(comp.id)
        if not rule:
            out.append(comp)
            continue
        for item in rule:
            out.append(make_component(comp, item["suffix"], item["box"], item["name"]))
    return out


def apply_semantic_labels(registry: "Registry") -> list[str]:
    """给组件补 name / note。只补语义，不动 box、不动 id、不动 kinds。

    先按组件自己的 id 查语义表；查不到再按 PRO_ID_ALIASES 映射到
    旧编号查一次 —— pro 包把标注层改名后，语义规则仍然只写一份。
    """
    touched = []
    for c in registry.all():
        meta = SEMANTIC.get(c.id)
        if meta is None and c.id in PRO_ID_ALIASES:
            meta = SEMANTIC.get(PRO_ID_ALIASES[c.id])
        if meta is None:
            continue
        c.name = meta.get("name", "")
        extra = meta.get("note", "")
        if extra:
            c.note = f"{c.note}｜{extra}" if c.note else extra
        # 角色技能情报大绿框按你要求只做模板匹配：剥掉 OUTPUT，
        # read() / read_many() / snapshot() 都不会把它送进 OCR。
        if c.id == "3.4.png#green#1" and "OUTPUT" in c.kinds:
            c.kinds.remove("OUTPUT")
        touched.append(c.id)
    return touched
