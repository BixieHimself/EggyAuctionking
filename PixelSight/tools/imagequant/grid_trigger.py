"""格子变化触发器 · 从完整玩法包 134 个 .luac 里挖出来的链路。

## 为什么不用每时每刻翻格子

四条上游路径最后**全部收口到同一个属性**：

```
PlayerDef.SetAttribute('collection_display', 表)
        ↓ get_diff_snapshot()
PlayerDefDiff  →  FireClient
        ↓ client_utils_player_def.apply_snapshot / _fire_listeners
client_py_bridge.reg_player_def_on_change → GameLogic.on_player_def_change
        ↓
CollectionGridPanel（zOrder 3500）按表重画整盘
```

出处：`server_game_ogc3_player.lua::_write_display`（L214-279, 156 指令）、
`server_utils_player_def.lua`（`collection_display` / `PlayerDefDiff` / `get_diff_snapshot`）、
`client_utils_player_def.lua`（`OnClientEvent` / `apply_snapshot` / `_fire_listeners`）、
`client_py_bridge.lua`（`reg_player_def_on_change` / `on_player_def_change`）。

**所以只要监听 `PlayerDefDiff` 里 `collection_display` 变了就够了**，
不必分别盯四个来源。四类上游是给你分类/记日志用的。

## 四类上游（和你列的一一对应）

| 来源 | 代码里的触发点 | 通知名 |
|---|---|---|
| 系统情报 | `BiddingStage.on_enter` → `get_global_effect_mgr().on_round_start` → `EffectSource.SYSTEM` → `run_effect` → `_flush_display`；`Event.ROUND_START` / `ROUND_SHOW_START` | `game_stage_change`、`inspect_notify`(轮初)、`effect_triggered` |
| 自选情报 | 客户端 `InformationSelect` → `handle_information_select` → `commit_information` → `run_effect(EffectSource.INTELLIGENCE)` | `information_notify`、`commit_information`、`effect_triggered` |
| 角色技能 | `CharEffectManager.bind_character` / `reveal_all` → `EffectSource.CHAR_SKILL` → `_flush_display` | `effect_triggered`、`character_changed`、`reveal_all` |
| 验宝 | 客户端 `Inspect(x,y)` → `handle_inspect` → `set_inspect_num` → `notify_py_all('inspect_notify')` → `_write_display` → `Event.INSPECT` → `play_char_anim('inspect')` | `inspect_notify`、`inspect_count`、`play_char_anim:inspect` |

`handle_inspect` 日志原文：
`[PlayerHandlers] handle_inspect: advanced user_id=%s level=%s range=%s x=%s y=%s target_uid=%s advanced=%s at_max=%s cost=%d remain=%s`

## 不改格子、别误触发（代码里逐个对过）

`information_refreshed`（只换三张卡面，`handle_information_refresh` 写的是
`cur_informations` / `refresh_information_left`）、`bidding_notify`、
`insurance_notify`、`show_emoji`、`show_quick_chat`、`toast_notify`、
`GameReady` / `AllReady` / `ClientReady` / `DefReqFull`。

## 时序

监听到触发 → 等 1~2 秒（默认 1.5s，让 `_write_display` 整盘重画稳定）
→ 滑动 + 拼接 + 识别 → 结果存进**本轮历史**（覆盖式，不追加）
→ 判断程序调 `fw.grid_last_query()` 拿最后一次查询结果。

**轮次边界**（`game_stage_change` 带 `cur_round` 变化 / 新一局 start）一到，
本轮历史立刻清空。旧结果有时效性，不跨轮保留。
"""
from __future__ import annotations

import re
from time import monotonic
from typing import Any, Callable

# ============ 从字节码里抄出来的事件名 → 触发器来源 ============
SOURCE_SYSTEM = "系统情报"
SOURCE_CARD = "自选情报"
SOURCE_SKILL = "角色技能"
SOURCE_INSPECT = "验宝"
SOURCE_SINK = "格子重推(统一收口)"
SOURCES = (SOURCE_SYSTEM, SOURCE_CARD, SOURCE_SKILL, SOURCE_INSPECT)

EVENT_SOURCE: dict[str, str] = {
    # 系统情报 / 轮初事件
    "game_stage_change": SOURCE_SYSTEM,
    "on_game_stage_change": SOURCE_SYSTEM,
    "round_start": SOURCE_SYSTEM,
    "event.round_start": SOURCE_SYSTEM,
    "round_show_start": SOURCE_SYSTEM,
    "on_round_start": SOURCE_SYSTEM,
    "system": SOURCE_SYSTEM,
    "effectsource.system": SOURCE_SYSTEM,
    "draw_informations": SOURCE_SYSTEM,
    "_draw_informations": SOURCE_SYSTEM,
    "cur_informations": SOURCE_SYSTEM,
    "take_round_deal": SOURCE_SYSTEM,
    # 自选情报（选卡确认，不是刷新）
    "informationselect": SOURCE_CARD,
    "information_select": SOURCE_CARD,
    "commit_information": SOURCE_CARD,
    "information_notify": SOURCE_CARD,
    "intelligence": SOURCE_CARD,
    "effectsource.intelligence": SOURCE_CARD,
    "get_card_effects": SOURCE_CARD,
    "cur_informations_selected": SOURCE_CARD,
    # 角色技能
    "char_skill": SOURCE_SKILL,
    "effectsource.char_skill": SOURCE_SKILL,
    "bind_character": SOURCE_SKILL,
    "character_changed": SOURCE_SKILL,
    "reveal_all": SOURCE_SKILL,
    "get_skill_effects": SOURCE_SKILL,
    "add_effect": SOURCE_SKILL,
    # 验宝
    "inspect": SOURCE_INSPECT,
    "event.inspect": SOURCE_INSPECT,
    "inspect_notify": SOURCE_INSPECT,
    "inspect_count": SOURCE_INSPECT,
    "inspect_num": SOURCE_INSPECT,
    "play_char_anim:inspect": SOURCE_INSPECT,
    "action=inspect": SOURCE_INSPECT,
    # 统一收口：所有上游最后都写这个
    "collection_display": SOURCE_SINK,
    "playerdefdiff": SOURCE_SINK,
    "on_player_def_change": SOURCE_SINK,
    "worlddefdiff": SOURCE_SINK,
    "effect_triggered": SOURCE_SINK,
    "run_effect": SOURCE_SINK,
    "event.run_effect": SOURCE_SINK,
    "_write_display": SOURCE_SINK,
    "_flush_display": SOURCE_SINK,
    "reveal_collection": SOURCE_SINK,
    "effect_log": SOURCE_SINK,
}

# 明确不改格子的通知：收到直接忽略，避免无谓地滑来滑去
NON_TRIGGERS = frozenset({
    "informationrefresh", "information_refreshed", "informationrefresh_notify",
    "bidding_notify", "bidding", "insurance_notify", "guessbid",
    "show_emoji", "show_quick_chat", "toast_notify", "gameready",
    "gamereset", "allready", "clientready", "defreqfull", "defrepfull",
    "claimreward", "newbiestepcomplete", "newbieguideready", "gmcommand",
    "hex", "bid", "setinsurance", "sendemoji", "sendquickchat",
})

# 轮次边界：一到就清空本轮历史
ROUND_BOUNDARY = frozenset({
    "game_stage_change", "on_game_stage_change", "game_reset",
    "notify_game_reset", "game_ready", "notify_game_ready",
    "round_start", "event.round_start", "new_round", "start",
})

# 上面三张表原来是从字节码里手抄的。解包的 134 个 .luac 字符串常量
# 汇总里还有一批真实存在的 notify_/on_ 事件名，按代码语义补进来。
# 只有确实在解包里出现过的名字才生效，避免自己编事件名。
from .gameplay import official_event_names as _official_event_names

_REAL_EVENTS = {str(x).lower() for x in _official_event_names()}
_OFFICIAL_CLASSED = {
    SOURCE_SYSTEM: ("notify_game_stage_change", "on_game_stage_change",
                    "on_round_start", "on_round_show_start"),
    SOURCE_SINK: ("on_player_def_change", "on_world_def_change",
                  "on_data_change", "on_run_effect", "on_reveal_same_quality",
                  "on_notify_py", "notify_effect", "ROUND_START",
                  "ROUND_SHOW_START", "INSPECT"),
    # 结算 / 竞价 / 引导 / 通用包装：不改格子，收到别空翻
    None: ("notify_game_settle", "on_game_settle", "on_final_settlement",
           "notify_game_destroy", "on_game_destroy", "notify_game_restore",
           "on_game_restore", "notify_py", "notify_py_all",
           "on_english_hammer", "on_player_bid", "on_cmd_complete",
           "on_client_event", "on_enter", "on_leave", "on_guide_ready"),
}
_OFFICIAL_BOUNDARY = (
    "notify_game_reset", "on_game_reset", "notify_game_ready",
    "on_game_ready", "notify_game_all_ready", "on_game_all_ready",
    "notify_game_restore", "on_game_restore", "notify_game_stage_change",
    "on_game_stage_change", "notify_game_destroy", "on_game_destroy",
)
for _src, _names in _OFFICIAL_CLASSED.items():
    for _n in _names:
        _k = _n.lower()
        if _k not in _REAL_EVENTS:
            continue
        if _src is None:
            NON_TRIGGERS = NON_TRIGGERS | {_k}
        else:
            EVENT_SOURCE.setdefault(_k, _src)
for _n in _OFFICIAL_BOUNDARY:
    if _n.lower() in _REAL_EVENTS:
        ROUND_BOUNDARY = ROUND_BOUNDARY | {_n.lower()}


def classify_event(name: str) -> str | None:
    """把服务端通知名 / 属性名映射到触发器来源。"""
    if not name:
        return None
    key = str(name).strip().lower().replace("-", "_")
    if key in NON_TRIGGERS:
        return None
    if key in EVENT_SOURCE:
        return EVENT_SOURCE[key]
    # 允许带前缀的完全限定名，如 "NotifyPy.effect_triggered"
    short = key.split(".")[-1].split(":")[-1]
    if short in EVENT_SOURCE:
        return EVENT_SOURCE[short]
    if short in NON_TRIGGERS:
        return None
    # 带参数的日志串也认（如 "play_char_anim: user_id=1 action=inspect"）
    if "inspect" in key:
        return SOURCE_INSPECT
    if "char_skill" in key or "reveal_all" in key:
        return SOURCE_SKILL
    if "information_select" in key or "commit_information" in key:
        return SOURCE_CARD
    if "collection_display" in key or "effect_triggered" in key:
        return SOURCE_SINK
    return None


def is_round_boundary(name: str) -> bool:
    k = str(name or "").strip().lower().replace("-", "_")
    return k in ROUND_BOUNDARY or k.split(".")[-1] in ROUND_BOUNDARY


class OcclusionGate:
    """轮次横幅遮挡的「等消失」状态机：只数帧，不持时钟、不 sleep、不超时。

    触发器登记之后、真正滑动拼接之前，`GridTriggerHub` 用
    `grid_occlusion.probe_occlusion()` 再看一眼当前帧。命中横幅就冻结
    稳定计时（`_last_fire_ts` 不动，不重置也不重新计时），一直不查询；
    等贴边命中转 false 后连续 3 帧都干净才放行。

    CLEAR_FRAMES=3 的依据：退场不是淡出，是横幅 x 从 0→195→341→509
    漂走后被角色技能卡接管；实测「完全未贴边」最短连续 1 帧、最长 2 帧，
    取 3 覆盖全部观测。若改用「left≥0.45 且 y 在带内即仍在」的宽口径，
    接管后技能卡在 (529~587,349) 长期维持 0.49~0.67，计数会被永久归零。
    """

    CLEAR_FRAMES = 3

    def __init__(self):
        self.reset()

    def reset(self) -> None:
        self.seen = False
        self.clear_frames = 0
        self.last_probe: dict | None = None
        self.blocked = False

    def update(self, p: dict) -> bool:
        self.last_probe = p
        if p.get("blocked"):
            self.seen, self.clear_frames = True, 0
        elif self.seen:
            self.clear_frames += 1
            if self.clear_frames >= self.CLEAR_FRAMES:
                self.seen, self.clear_frames = False, 0
        self.blocked = self.seen
        return self.blocked

    def snapshot(self) -> dict:
        return {"blocked": self.blocked, "seen": self.seen,
                "clear_frames": self.clear_frames,
                "last_probe": self.last_probe}


class GridTriggerHub:
    """触发器 → 等稳定 → 滑动拼接识别 → 只存本轮最后一次结果。

    框架本身是纯视觉的：拿不到服务端 `NotifyPy`。所以给三条接入：
      * `on_remote_event(name)` —— 权威通道。外面能接
        `PlayerDefDiff` / `NotifyPy` / `on_player_def_change` 的那一层，
        把事件名直接喂进来（名字就用上面表里的代码原名）。
      * `VisualTriggerMonitor` —— 四个画面出发点，挂 push_frame 每帧一直
        匹配（系统情报小绿框 / 角色技能大绿框 / 情报卡刷新+对勾），
        外加 `inspect_cell` 点击成功后的显式通知。三个视觉模板等到匹配
        消失才登记，验宝点击成功即登记，都不 OCR。
      * `fire(source)` —— 判断程序自己判出变化后手动报一个来源。
    三条都进同一套时序与历史，不并列三套链路。
    """

    SETTLE_S = 1.5          # 用户说的「等上一两秒」
    COALESCE_S = 0.8        # `_accumulate_reveal` 会把串联效果合并成一次重推
    MAX_PENDING = 32        # 防止长时间无帧时触发记录无限涨

    def __init__(self, framework=None, *, query_fn: Callable | None = None,
                 settle_s: float | None = None, clock=monotonic):
        self.fw = framework
        self._query_fn = query_fn
        self.settle_s = float(settle_s if settle_s is not None else self.SETTLE_S)
        self._clock = clock
        self._in_query = False

        self.round_no: int | None = None
        self._pending: list[dict] = []
        self._last_fire_ts: float | None = None
        self._round_history: dict | None = None    # ★ 只存本轮，覆盖式
        self.events: list[dict] = []              # 触发日志（调试用，不跨轮保证）
        self.last_error: str | None = None
        # 外部通道注入的服务端运行时状态，纯视觉运行时恒为空。
        # 这些值解包里都有（inspect_num / inspect_count / inspect_level /
        # inspect_range / collection_rows / stage），但纯视觉拿不到，
        # 所以只在外部喂进来时才生效，默认行为与旧版逐字节一致。
        self.runtime: dict = {}
        self.stage: str | None = None
        # 遮挡校检器：只在有 pending / 门已 seen / force 时跑匹配，常态零开销。
        # 置 None 可关闭（旧单测用），默认开启。`_occ_last_frame` 保证同一帧
        # 只更新一次门，避免 tick 与 query_now 对同帧各计一次 clear_frames。
        self.occlusion = OcclusionGate()
        self._occ_last_token = None       # ("seq", n) / ("obj", id)，判新帧
        self._occ_last_probe: dict | None = None
        self._occ_error: str | None = None

    # ---------- 外部运行时状态 ----------
    RUNTIME_KEYS = ("inspect_num", "inspect_count", "inspect_level",
                    "inspect_range", "collection_rows")

    def set_runtime(self, **kw) -> dict:
        """外部通道注入服务端运行时状态；未知键忽略，不报错。"""
        changed = {}
        for k, v in kw.items():
            if k in self.RUNTIME_KEYS and v is not None:
                self.runtime[k] = v
                changed[k] = v
        if "stage" in kw:
            self.set_stage(kw["stage"])
        return {"ok": True, "changed": changed, "state": dict(self.runtime)}

    def set_stage(self, stage: str | int | None) -> dict:
        """STAGE_ID 单向闸门：只允许外部注入，纯视觉时恒开。

        `common_config.lua::STAGE_ID`：BIDDING=2 / BIDDING_SHOW=3 开闸，
        其余（含 SETTLEMENT=4）关闸。关闸时只登记事件、不发起查询。
        绝不拿它主动判结算页——那需要猜，属于新造判据。
        """
        from .gameplay import enums
        stages = enums().get("STAGE_ID", {})
        name = None
        if stage is not None:
            if isinstance(stage, int):
                name = next((k for k, v in stages.items() if v == stage), None)
            else:
                key = str(stage).strip().upper()
                name = key if key in stages else None
        self.stage = name
        return {"stage": name, "gate_closed": self.gate_closed}

    @property
    def gate_closed(self) -> bool:
        if self.stage is None:
            return False
        return self.stage not in ("BIDDING", "BIDDING_SHOW")

    @property
    def inspect_level(self) -> int:
        """真实验宝档位；没注入时仍是 1（旧行为）。"""
        try:
            return max(1, int(self.runtime.get("inspect_level", 1)))
        except (TypeError, ValueError):
            return 1

    # ---------- 轮次 ----------
    def new_round(self, round_no: int | None = None) -> dict:
        """轮次边界：本轮历史立刻作废，旧结果一条不留。"""
        self.round_no = round_no if round_no is not None else (
            (self.round_no or 0) + 1)
        self._round_history = None
        self._pending = []
        self._last_fire_ts = None
        self.events = []
        self.runtime = {}          # 余额/档位每局重置，等外部重新注入
        self.occlusion.reset()     # 上一轮的「横幅还在」不能带进新轮卡死
        self._occ_last_token = None
        self._occ_last_probe = None
        self._occ_error = None
        return {"ok": True, "round_no": self.round_no,
                "history_cleared": True,
                "note": "旧一轮的格子结果有时效性，已丢弃"}

    # ---------- 触发 ----------
    def fire(self, source: str, *, event: str | None = None,
             detail: Any = None, ts: float | None = None) -> dict:
        """登记一次「格子马上要变」。同一窗口内多次触发合并成一次查询。"""
        if source not in SOURCES and source != SOURCE_SINK:
            return {"ok": False, "triggered": False,
                    "reason": f"未知来源 {source!r}，只认 {SOURCES}"}
        now = float(ts if ts is not None else self._clock())
        ev = {"source": source, "event": event or source,
              "detail": detail, "ts": now, "round_no": self.round_no}
        if (self._last_fire_ts is not None
                and now - self._last_fire_ts < self.COALESCE_S):
            self._pending.append(ev)
            self.events.append(ev)
            return {"ok": True, "triggered": True, "coalesced": True,
                    "pending": len(self._pending),
                    "note": "与上一触发合并，等同一轮稳定后只查一次"}
        # 新窗口：上一批触发还没查过，不能冲掉 —— 追加进来，
        # 只把「等稳定」的计时起点顺延到这一次，最后仍只查一次。
        self._pending.append(ev)
        if len(self._pending) > self.MAX_PENDING:
            self._pending = self._pending[-self.MAX_PENDING:]
        self._last_fire_ts = now
        self.events.append(ev)
        return {"ok": True, "triggered": True, "coalesced": False,
                "pending": len(self._pending), "settle_s": self.settle_s,
                "note": (f"串联触发已并入同一轮（共 {len(self._pending)} 个来源），"
                         f"等 {self.settle_s}s 整盘重画稳定后滑动拼接识别一次")}

    def on_remote_event(self, name: str, *, payload: Any = None,
                        round_no: int | None = None,
                        ts: float | None = None) -> dict:
        """★ 权威入口：把 `PlayerDefDiff` / `NotifyPy` 的事件名喂进来。"""
        src = classify_event(name)
        if is_round_boundary(name) or round_no is not None and round_no != self.round_no:
            self.new_round(round_no)
        # 轮次边界之后再收状态，免得刚注入的余额被 new_round 清掉
        if isinstance(payload, dict):
            self.set_runtime(**{k: payload[k] for k in
                                (*self.RUNTIME_KEYS, "stage")
                                if k in payload})
        if src is None:
            return {"ok": False, "triggered": False, "event": name,
                    "reason": "非格子触发器（不改 collection_display）",
                    "state": dict(self.runtime), "stage": self.stage}
        fired = self.fire(src, event=name, detail=payload, ts=ts)
        fired["state"] = dict(self.runtime)
        fired["stage"] = self.stage
        return fired

    # ---------- 到点查询 ----------
    def _occlusion_hold(self, *, force: bool = False) -> bool:
        """触发器触发之后、滑动之前再校检一次：屏上还有东西盖着格子就不查。

        三条入口共用这一份状态：视觉 monitor→hub.tick、事件通道→hub.tick、
        `grid_query_now(force=True)`→hub.query_now。`ready_to_query` 保持纯
        时间判断，遮挡闸门放在 tick/query_now 里，不新建第二套等待。
        """
        if self.occlusion is None or self.fw is None:
            return False
        if not (self._pending or self.occlusion.seen or force):
            return False   # 空闲帧不跑模板匹配，常态零开销
        frame = self.fw.latest_frame()
        if frame is None:
            # 纯时序用例 / 外部 query_fn 场景根本没有画面可校检，保持旧版
            # 放行语义（query_fn 自己会处理「还没有收到任何画面」）。
            # 校检器只在有整帧时才工作，避免把既有触发器时序测试全拦死。
            self._occ_error = "no_frame"
            return False
        # 用 FrameHub 的帧序号判新帧，不用 ndarray 对象 identity：真实
        # latest_frame() 返回的是缓存的同一对象，只 push 一次却反复 tick 时
        # 按对象判定会让 clear_frames 永远不推进（复核实测会卡死）。
        fh = getattr(self.fw, "frames", None)
        cur = fh.latest() if fh is not None else None
        token = ("seq", cur[0]) if cur is not None else ("obj", id(frame))
        # 每次都重新探测，不缓存上帧结果：FrameHub 可能把同一 ndarray 原地
        # 复用，缓存 blocked=True 的旧结果会让干净帧永远清不掉（复核实测）。
        # 模板边缘有 lru_cache，单帧重探测约 0.06ms，常态不触发。
        try:
            from .grid_occlusion import probe_occlusion
            p = probe_occlusion(frame)
        except Exception as e:
            self._occ_error = f"遮挡校检失败: {e}"
            self.last_error = self._occ_error
            self._occ_last_token = None
            return True                   # fail-closed：不拿无法校检的帧去拼图
        if any(r.startswith("template_missing") for r in p.get("reasons", [])):
            self._occ_error = "遮挡模板缺失，校检器暂不放行（资产随包交付）"
            self.last_error = self._occ_error
            self._occ_last_token = None
            return True                   # 同上，资产坏了要报错而不是静默放行
        self._occ_last_token = token
        self._occ_last_probe = p
        self._occ_error = None
        # 每次调用都推进计数：同帧反复 tick 也会走完 3 次确认，低帧率/回放
        # 暂停不会死锁；真实每帧一次 tick 时仍等价于「连续 3 帧干净」。
        return self.occlusion.update(p)

    def ready_to_query(self, now: float | None = None) -> bool:
        if not self._pending or self._last_fire_ts is None or self._in_query:
            return False
        t = float(now if now is not None else self._clock())
        return t - self._last_fire_ts >= self.settle_s

    def _default_query(self):
        if self.fw is None:
            return {"ok": False, "error": "没有绑定 Framework，也没给 query_fn"}
        frame = self.fw.latest_frame()
        if frame is None:
            return {"ok": False, "error": "还没有收到任何画面"}
        # 走查询接口：滑动 → 拼接 → 识别 → 老格式 + 坐标，
        # 同时写进 GridQueryHistory，grid_last_query() 就能取到这一份。
        return self.fw.read_grid_query(frame)

    def query_now(self, *, force: bool = False) -> dict:
        """立刻做一次「滑动 → 拼接 → 识别」，结果覆盖本轮历史。

        force 跳的是 1.5s 稳定等待，不是「可以拿被大字盖住的白框去拼图」：
        横幅帧实测会把整盘判成 21 件金并覆盖本轮历史，所以 force 同样拦。
        """
        if self._in_query:
            return {"ok": False, "error": "上一次查询还没结束"}
        # 判定与执行之间又飘进横幅的竞态复检；与 tick 共用同帧缓存。
        if self._occlusion_hold(force=True):
            return {"ok": False, "queried": False,
                    "occlusion_blocked": True,
                    "pending": len(self._pending),
                    "occlusion": self.occlusion.snapshot(),
                    "detail": "轮次横幅仍在遮挡白框，等它消失后再滑动拼接"}
        self._in_query = True
        try:
            fn = self._query_fn or self._default_query
            res = fn()
        except Exception as e:
            self.last_error = str(e)
            res = {"ok": False, "error": str(e)}
        finally:
            self._in_query = False
        trig = list(self._pending)
        stored = {
            "ok": bool(res.get("ok", True)),
            "round_no": self.round_no,
            "triggers": trig,
            "source": trig[-1]["source"] if trig else "手动查询",
            "query_ts": self._clock(),
            "result": res,
            "note": "本轮最后一次查询；滑动+拼接+识别的结果，旧一轮不保留",
        }
        self._round_history = stored
        self._pending = []
        self._last_fire_ts = None
        return stored

    def tick(self, *, now: float | None = None, force: bool = False) -> dict:
        """每帧/每循环调一次；到点才真正滑。没到点不阻塞、不发滑动。"""
        if self.gate_closed and not force:
            # 外部注入了非竞价阶段：只登记事件，不滑动不识别。
            return {"ok": False, "queried": False,
                    "pending": len(self._pending),
                    "stage": self.stage, "gate_closed": True,
                    "detail": "阶段闸门关闭，本轮不发起格子查询"}
        # 优先级：_in_query → gate_closed(非 force) → 遮挡未清 → settle 未满 → 查询。
        # 遮挡期间冻结 _last_fire_ts：不重置、不重新计时，横幅消失后直接按
        # 原触发时刻比 1.5s，通常已满足就立刻查，不凭空多等一段没信息的时间。
        if self._occlusion_hold(force=force):
            return {"ok": False, "queried": False,
                    "occlusion_blocked": True,
                    "pending": len(self._pending),
                    "occlusion": self.occlusion.snapshot(),
                    "detail": "当前屏幕仍被轮次横幅挡着，等消失后再滑动拼接"}
        if force or self.ready_to_query(now):
            return self.query_now()
        return {"ok": False, "queried": False,
                "occlusion_blocked": False,
                "pending": len(self._pending),
                "wait_left_s": (round(self.settle_s - (
                    (now if now is not None else self._clock())
                    - self._last_fire_ts), 3)
                    if self._last_fire_ts else None)}

    # ---------- 对外只读 ----------
    def last_query(self) -> dict:
        """★ 判断程序调这个：拿本轮最后一次查询的结果。"""
        if self._round_history is None:
            return {"ok": False, "result": None, "round_no": self.round_no,
                    "reason": "本轮还没有查询过格子（旧一轮结果已作废）"}
        return dict(self._round_history)

    def state(self) -> dict:
        return {
            "round_no": self.round_no,
            "settle_s": self.settle_s,
            "pending_triggers": len(self._pending),
            "has_history": self._round_history is not None,
            "event_log_len": len(self.events),
            "last_error": self.last_error,
            "stage": self.stage,
            "gate_closed": self.gate_closed,
            "runtime": dict(self.runtime),
            "sources": list(SOURCES),
            "unified_sink": "PlayerDefDiff.collection_display",
            "non_triggers": sorted(NON_TRIGGERS)[:8],
            "occlusion_blocked": (self.occlusion.blocked
                                  if self.occlusion else False),
            "occlusion": (self.occlusion.snapshot()
                          if self.occlusion else None),
            "occlusion_error": self._occ_error,
        }


class VisualTriggerMonitor:
    """★ 四个画面「出发点」→ 自动链路。挂在 push_frame 上，每帧一直匹配。

    你说的四个出发点，全部纯图片匹配、不 OCR、不点击：

    | 出发点 | 判据 | 来源 |
    |---|---|---|
    | 系统情报 | `intel_reveal`：3.4.png 小绿框「即将揭晓情报」，本来一直在匹配 | SOURCE_SYSTEM |
    | 角色技能 | `char_skill_visible`：大绿框空底板 + 右半不变区双模板 OR | SOURCE_SKILL |
    | 自选情报卡 | `choice_visible`：刷新弧 + 对勾，一直用的那对匹配 | SOURCE_CARD |
    | 验宝 | `notify_inspect()`：程序传 Y×X → `inspect_cell` 点击成功 → 登记 | SOURCE_INSPECT |

    三个视觉模板走消失沿：模板匹配上的那一帧只记「正在匹配」，不登记、
    不滑动、不识别；等这份匹配从有到无的那一帧才 `fire()` 登记来源。
    登记之后若屏上还有别的模板盖着白框，就先不发查询，等整屏干净、
    hub 的稳定时间也满了再滑动 + 拼接 + 识别，不设超时放行。验宝不跟着
    等，点击成功即登记。结果覆盖本轮历史。

    查询期间（hub._in_query）整层跳过，自动滑动收回的新帧不会再触发一次，
    避免自己触发自己。
    """

    SIGNALS = (
        ("系统情报", "intel_reveal", SOURCE_SYSTEM),
        ("角色技能", "char_skill", SOURCE_SKILL),
        ("自选情报卡", "card", SOURCE_CARD),
    )

    def __init__(self, framework):
        self.fw = framework
        # True 表示模板正匹配着，等它消失；False 表示空闲
        self._seen = {key: False for _n, key, _s in self.SIGNALS}
        # 匹配期间的峰值分数，随消失那一次一起记进事件里
        self._peak_score = {key: 0.0 for _n, key, _s in self.SIGNALS}
        self.events: list[dict] = []
        self.last_error: str | None = None

    def reset(self) -> None:
        """轮次边界 / 画面断流时清待消失状态，避免恢复后凭空补一次触发。"""
        self._seen = {key: False for _n, key, _s in self.SIGNALS}
        self._peak_score = {key: 0.0 for _n, key, _s in self.SIGNALS}

    @staticmethod
    def _hit(key: str, d: dict) -> bool:
        if key == "intel_reveal":
            return bool(d.get("matched"))
        return bool(d.get("visible"))

    @staticmethod
    def _score(key: str, d: dict) -> float:
        if key == "char_skill":
            return round(max(float(d["whole"].get("score") or 0),
                             float(d["band"].get("score") or 0)), 4)
        if key == "card":
            return round(max(float(d["refresh"].get("score") or 0),
                             float(d["check"].get("score") or 0)), 4)
        return round(float(d.get("score") or 0), 4)

    def _probe(self, frame) -> dict:
        v = self.fw.visual
        return {
            "intel_reveal": v.match("intel_reveal", frame),
            "char_skill": v.char_skill_visible(frame),
            "card": v.choice_visible(frame),
        }

    def tick(self, frame=None) -> dict:
        """每帧一次：等模板消失 → 登记触发 → 到点自动跑链路。"""
        hub = self.fw.grid_trigger
        if hub._in_query:
            return {"ran": False, "detail": "查询进行中，视觉触发本帧跳过"}
        if frame is None:
            frame = self.fw.latest_frame()
        if frame is None:
            return {"ran": False, "detail": "还没有收到任何画面"}
        try:
            probes = self._probe(frame)
        except Exception as e:
            self.last_error = str(e)
            return {"ran": False, "detail": str(e)}

        hits = {key: self._hit(key, probes[key]) for _n, key, _s in self.SIGNALS}
        any_hit = any(hits.values())
        fired = []
        for name, key, source in self.SIGNALS:
            d = probes[key]
            score = self._score(key, d)
            if hits[key]:
                self._seen[key] = True
                self._peak_score[key] = max(self._peak_score[key], score)
                continue
            if not self._seen[key]:
                continue
            self._seen[key] = False
            peak = self._peak_score[key]
            self._peak_score[key] = 0.0
            fire = hub.fire(source, event=f"visual.{key}.gone",
                            detail={"signal": name, "peak_score": peak,
                                    "gone_score": score, "probe": d})
            fired.append({"source": source, "signal": name,
                          "score": peak, "fire": fire})

        if fired:
            self.events.extend(fired)
            if len(self.events) > 100:
                self.events = self.events[-100:]

        # 这份信号的触发点已经落在它自己消失之后。屏上若还有别的模板
        # 盖着白框，连 hub.tick 都不调，不滑也不识别，也不超时放行。
        if any_hit:
            return {"ran": True, "fired": fired,
                    "signals": {name: hits[key] for name, key, _s in self.SIGNALS},
                    "pending_disappear": [k for k, v in self._seen.items() if v],
                    "queried": False,
                    "detail": "仍有模板在匹配，等消失后再滑动拼接",
                    "pending": hub.state()["pending_triggers"]}

        try:
            queried = hub.tick()
        except Exception as e:
            self.last_error = str(e)
            queried = {"ok": False, "queried": False, "error": str(e)}

        return {"ran": True, "fired": fired,
                "signals": {name: hits[key] for name, key, _s in self.SIGNALS},
                "pending_disappear": [k for k, v in self._seen.items() if v],
                "queried": bool(queried.get("ok") or queried.get("queried")),
                "pending": hub.state()["pending_triggers"]}

    def notify_inspect(self, Y: int, X: int, *, detail: dict | None = None) -> dict:
        """验宝：程序传入 Y×X，框架点击成功之后登记一次「格子要变了」。"""
        info = {"Y": Y, "X": X, "signal": "inspect_cell 点击成功"}
        if detail:
            info.update(detail)
        fire = self.fw.grid_trigger.fire(
            SOURCE_INSPECT, event="visual.inspect_click", detail=info)
        ev = {"source": SOURCE_INSPECT, "signal": "验宝", "fire": fire,
              "detail": info}
        self.events.append(ev)
        return fire

    def state(self) -> dict:
        return {"seen": dict(self._seen), "event_log_len": len(self.events),
                "last_error": self.last_error,
                "signals": [{"name": n, "key": k, "source": s}
                            for n, k, s in self.SIGNALS],
                "note": ("三个视觉模板各自消失才登记，屏上还有模板就不滑动；"
                         "验宝点击成功即触发；纯图片匹配，不 OCR")}


def trigger_catalogue() -> list[dict]:
    """给判断程序/文档看的触发器清单，全部带代码出处。"""
    return [
        {"source": SOURCE_SYSTEM,
         "events": ["game_stage_change", "Event.ROUND_START",
                    "Event.ROUND_SHOW_START", "on_round_start",
                    "EffectSource.SYSTEM", "_draw_informations",
                    "inspect_notify(轮初发次数)"],
         "code": ["server_game_stage_stages_bidding_stage.lua::on_enter (L907-1053)",
                  "server_effect_global_effect_manager.lua::on_round_start (L60-175)",
                  "server_game_stage_stage_manager.lua::_change_stage (L131-178)"]},
        {"source": SOURCE_CARD,
         "events": ["InformationSelect", "commit_information",
                    "information_notify", "EffectSource.INTELLIGENCE",
                    "effect_triggered"],
         "code": ["client_ui_action_bridge.lua::information_select (L60-65)",
                  "server_game_player_handlers.lua::commit_information (L199-222)",
                  "server_effect_effect_manager.lua::_flush_display (L267-282)"]},
        {"source": SOURCE_SKILL,
         "events": ["EffectSource.CHAR_SKILL", "bind_character",
                    "reveal_all", "character_changed", "effect_triggered"],
         "code": ["server_effect_char_effect_manager.lua::bind_character (L50-75)",
                  "server_effect_char_effect_manager.lua::reveal_all (L108-133)",
                  "server_effect_effect_manager.lua::_push_effect (L357-381)"]},
        {"source": SOURCE_INSPECT,
         "events": ["Inspect", "inspect_notify", "Event.INSPECT",
                    "play_char_anim('inspect')", "inspect_count",
                    "_write_display"],
         "code": ["client_ui_action_bridge.lua::inspect (L82-87)",
                  "server_game_player_handlers.lua::handle_inspect (L500-688)",
                  "server_game_ogc3_player.lua::_write_display (L214-279)"]},
        {"source": SOURCE_SINK,
         "events": ["PlayerDefDiff", "collection_display",
                    "on_player_def_change", "effect_triggered"],
         "code": ["server_utils_player_def.lua (collection_display / PlayerDefDiff)",
                  "client_utils_player_def.lua (OnClientEvent / _fire_listeners)",
                  "client_py_bridge.lua (reg_player_def_on_change)"],
         "note": "四条上游的唯一收口；只监听这一个就不会漏、也不会空翻"},
    ]
