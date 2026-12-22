"""格子显示态识别：轮廓是轮廓、品质是品质，用官方贴图指纹分别判。

代码依据（完整解包 134 个 .luac 逐字节读到底）：

- `common_config.lua`：`DisplayType = HIDDEN/QUALITY/OUTLINE/QUALITY_OUTLINE/FULL`
  = 1..5；`Quality = WHITE/GREEN/BLUE/PURPLE/ORANGE/RED = 1..6`（只有 6 个，
  结算回灌里第 5 个叫 `gold`，就是「金」）。**「未知」不是第七品质**，
  是 `HIDDEN` 显示态 / `FULLY_UNKNOWN` 知识态。
- `server_game_ogc3_player.lua::_write_display`：一次下发整张
  `collection_display`，每件带 `row/col/w/h/quality/display_type/marked/
  display_slot`。`display_slot` 是生成时随机 (dr,dc)，**品质色/圆点只挂
  其中一格，轮廓才是整件 w×h 矩形**。所以不能按「同色连片」数占格。
- `server_game_player_handlers.lua` 模块顶层 pc 35-66：构造了 3 张
  `{from→to}` 推进表，按 `inspect_level` 分档，`can_advance_display`
  查表决定能不能再验。这就是「只有品质→补轮廓、只有轮廓→补品质」。
- 贴图来自 `解包品质与格子_原始帧.ppt` 的 27 张 PNG，指纹见
  `assets/grid_visual_fingerprints.json`，全部按 alpha>8 的实像素算，
  不是拍脑袋的 RGB。

对外只给语义名，判断程序不需要看内部字段。
"""
from __future__ import annotations

from functools import lru_cache

from numpy import (
    arctan2, asarray, cos, deg2rad, float32, minimum, ndarray, rad2deg, sin,
)
from PIL import Image

from .gameplay import (
    DISPLAY_NAMES, FULL, HIDDEN, INSPECT_TRANSITIONS, KNOWLEDGE_NAMES,
    LEGAL_CELL_COUNTS, MAX_INSPECT_LEVEL, OUTLINE, QUALITY,
    QUALITY_NAMES, QUALITY_OUTLINE, fingerprints, grid_bounds, hsv,
    official_png,
)
from .cfgtable import cfg_collections, cfg_legal_shapes, cfg_shiny_is_red_only

# 五级显示态 / 六品质 / 八知识态 / 验宝三档推进表 / 合法占格集合
# 全部来自玩法包还原资产（assets/gameplay/），本模块不再硬编码任何规则数值。


def inspect_transition(display_type: int, level: int = 1) -> dict:
    """验宝点一下之后会变成什么。level 由 `InspectUp` 效果抬，默认 1。

    返回 {from, to, name, advanced, at_max, level}；at_max=True 时
    服务端弹 `AUCTION_INSPECT_MAX`，这一格不该再点。
    """
    lv = min(MAX_INSPECT_LEVEL, max(1, int(level)))
    table = INSPECT_TRANSITIONS[lv]
    to = table.get(int(display_type))
    return {
        "from": int(display_type),
        "from_name": DISPLAY_NAMES.get(int(display_type), "?"),
        "to": to,
        "to_name": DISPLAY_NAMES.get(to, "AT_MAX") if to else "AT_MAX",
        "level": lv,
        "advanced": to is not None,
        "at_max": to is None,
        "gained": ("轮廓" if to == OUTLINE else
                   "品质" if to == QUALITY_OUTLINE and
                   display_type == OUTLINE else
                   "轮廓" if to == QUALITY_OUTLINE and
                   display_type == QUALITY else
                   "完整信息" if to == FULL else "无（已到顶）"),
    }


def inspect_gate(display_type: int, *, level: int = 1,
                 remain: int | None = None, used: int | None = None,
                 empty_cells_cost: bool = True) -> dict:
    """验宝点击前的动作闸门，不参与任何识别判据。

    解包里 `InspectUp`（effect 201401）会抬 `inspect_level`，所以
    `inspect_transition(dt, 1)` 在有外部状态时查的是错档。余额
    `inspect_num`、已用 `inspect_count` 由外部注入（纯视觉拿不到），
    没注入时行为与旧的 `inspect_transition(dt, 1)` 完全一致。

    来源：`server_game_player_handlers.lua::handle_inspect` 日志
    `empty-all ... cost=%d remain=%s`、`all-at-max ... at_max=%s`；
    `AiInspect` 停因 `stop reason=no_inspect_num`。
    """
    lv = min(MAX_INSPECT_LEVEL, max(1, int(level)))
    t = inspect_transition(int(display_type), lv)
    reason = "ok"
    allowed = True
    if t["at_max"]:
        allowed, reason = False, "at_max"
    elif remain is not None and int(remain) <= 0:
        allowed, reason = False, "no_remain"
    elif int(display_type) not in DISPLAY_NAMES:
        allowed, reason = False, "unknown"
    return {
        "allowed": allowed, "reason": reason, "level": lv,
        "next_display_type": t["to"], "next_name": t["to_name"],
        "at_max": t["at_max"], "advanced": t["advanced"],
        "remain": remain, "used": used,
        "remain_after": (int(remain) - 1
                         if allowed and remain is not None else remain),
        "empty_cells_cost": bool(empty_cells_cost),
        "note": ("点一次扣一次；解包日志显示空格也照扣（cost/remain），"
                 "纯视觉拿不到余额时 remain 为 None"),
    }


def knowledge_state(display_type: int) -> dict:
    """反推 `Knowledge`（情报卡筛候选用的 8 态）。"""
    k = {HIDDEN: 1, QUALITY: 2, OUTLINE: 3,
         QUALITY_OUTLINE: 7, FULL: 6}.get(int(display_type), 1)
    return {"id": k, "name": KNOWLEDGE_NAMES[k],
            "has_quality": int(display_type) in (QUALITY, QUALITY_OUTLINE, FULL),
            "has_outline": int(display_type) in (OUTLINE, QUALITY_OUTLINE, FULL)}


# ============ 官方贴图指纹（core 统一加载） ============
_FPS = fingerprints()

_BG_KEYS = [next(n for n in _FPS if f"goods_bg_leveL{i}.png" in n) for i in range(1, 7)]
_DOT_KEYS = [next(n for n in _FPS if f"quilty_dot{i}.png" in n) for i in range(1, 7)]
_BIG_KEYS = [next(n for n in _FPS if f"quilty_bg{i}.png" in n) for i in range(1, 7)]
_BIG_KEYS.insert(0, "115_bidking_in_game_quilty_bg.png")

OUTLINE_LINE = _FPS["050_bidking_in_game_expose_line.png"]     # 1×180 灰 98
HIDDEN_STRIP = _FPS["032_bidking_in_game_bidking_unexposed.png"]  # 946×213 灰 109
UNDISCLOSED = _FPS["071_bidking_in_game_goods_undisclosed.png"]   # 90×90 金色稀疏图标
GRID_LINES = _FPS["067_bidking_in_game_goods_grid.png"]           # 896×446 网格线

# 房间品质上限属于服务端对局配置，识别侧不按房间收口，框架不持有这份数据。


def shine_rule() -> dict:
    """配置表 03312 确证的闪光规则，零调参。

    `shiny_rate > 0` 的 110 件与 `quality=6` 的 110 件集合完全相同，
    品质 1~5 全为 0。所以：前置五品报「闪光」必是误检；红品不闪是常态，
    不反过来据此判品质。这不是阈值，是配置表的集合相等。
    """
    c = cfg_collections()
    return {
        "red_only": cfg_shiny_is_red_only(),
        "shiny_quality": 6,
        "shiny_items": c["闪光件数"],
        "red_items": c["红品件数"],
        "non_red_shiny_items": 0,
        "source": "配置表 03312（691 件逐条 shiny_rate / quality）",
        "note": "q<=5 报闪必误检；q6 不闪是常态，不据此判品质",
    }


def validate_shine(quality: int | None, shine_detected: bool) -> dict:
    """外部若拿到闪光标记，用它否决前置五品的误报。

    纯视觉链路本身拿不到 shine，`shine_detected` 由外部通道注入；
    没注入时行为等价于不做任何改动，不改主分类结果。
    """
    q = int(quality or 0)
    invalid = bool(shine_detected) and q != 6 and cfg_shiny_is_red_only()
    return {
        "shine_detected": bool(shine_detected),
        "quality": q,
        "shine_invalid": invalid,
        "verdict": ("误检：前置五品配置表里没有闪光藏品" if invalid else
                    "正常" if shine_detected else "未注入闪光标记"),
        "source": "配置表 03312",
    }


def quality_fingerprints() -> list[dict]:
    """6 个品质的官方指纹：色罩 86×86 / 圆点 34×34 / 大卡 190×234。"""
    out = []
    for i in range(1, 7):
        bg, dot, big = _FPS[_BG_KEYS[i-1]], _FPS[_DOT_KEYS[i-1]], _FPS[_BIG_KEYS[i]]
        out.append({
            "quality": i, "name": QUALITY_NAMES[i-1],
            "bg_rgb": bg["mean_rgb"], "bg_hue": bg["dominant_hue_deg"],
            "bg_sat": bg["sat"], "bg_val": bg["val"],
            "dot_rgb": dot["mean_rgb"], "dot_hue": dot["dominant_hue_deg"],
            "big_rgb": big["mean_rgb"],
            "files": [_BG_KEYS[i-1], _DOT_KEYS[i-1], _BIG_KEYS[i]],
        })
    return out


_QFP = quality_fingerprints()


# ============ FULL 专属：件中心 24×30 大卡 ============
# 几何来自 grid_synth._CARD（116..121_bidking_in_game_quilty_bg*.png）：
# 只有 FULL 态、且 nr>=2 且 nc>=2 才在整件中心按 24×30 贴大卡，QO 不贴。
# 阈值 24.0 来自 r4/r5 probe_card 实测（seed 0..59, rows=11）：
# QO 差值 max 13.74、FULL 差值 min 38.94，取两者几何中点 ≈23.1 → 24。
CARD_W, CARD_H = 24, 30
CARD_THRESHOLD = 24.0
CARD_MIN_SIDE = 2          # 1×1 件无大卡落点，与 QO 像素同分布，保持 QO


def _big_card_fingerprints() -> list[dict]:
    """六品质官方大卡（`quilty_bg1..6`）指纹，只用于比对，不参与判品质。"""
    return [{"quality": q["quality"], "rgb": q["big_rgb"],
             "file": q["files"][2]} for q in _QFP]


_BIG_FP = _big_card_fingerprints()


def card_signal(rgb: ndarray, xs: list[int], ys: list[int],
                r0: int, c0: int, nr: int, nc: int) -> dict:
    """件中心 24×30 大卡区与该件角格纯色罩的灰度差。

    返回 {diff, quality_match, has_card, reason}。中心与角部几何完全照
    grid_synth.py 的大卡落点；参照取件左上/右上两个角格的 16×16 内区
    （只有色罩、无大卡、无线条），所以 QO 的差值恒在个位数到十几。
    """
    if nr < CARD_MIN_SIDE or nc < CARD_MIN_SIDE:
        return {"diff": 0.0, "quality_match": None, "has_card": False,
                "reason": "1x1_no_card_landing"}
    a = asarray(rgb).astype(float32)
    x0, y0 = xs[c0], ys[r0]
    x1, y1 = xs[c0 + nc], ys[r0 + nr]
    cx, cy = (x0 + x1) // 2, (y0 + y1) // 2
    card = a[cy - CARD_H // 2:cy + CARD_H // 2,
             cx - CARD_W // 2:cx + CARD_W // 2]
    corner = asarray([
        a[y0 + 10:y0 + 26, x0 + 10:x0 + 26].mean(),
        a[y0 + 10:y0 + 26, x1 - 26:x1 - 10].mean()], dtype=float32)
    if card.size == 0:
        return {"diff": 0.0, "quality_match": None, "has_card": False,
                "reason": "out_of_frame"}
    diff = float(abs(float(card.mean()) - float(corner.mean())))
    # 大卡颜色与「该品质官方大卡指纹」的方向一致性（只做辅证，不放宽阈值）
    px = card.reshape(-1, 3).mean(0)
    px = px / (px.max() + 1e-6)
    best, bd = None, 1e9
    for fp in _BIG_FP:
        ref = asarray(fp["rgb"], dtype=float32)
        ref = ref / (ref.max() + 1e-6)
        d = float(1 - (px * ref).sum() /
                  ((px * px).sum() ** .5 * (ref * ref).sum() ** .5 + 1e-6))
        if d < bd:
            bd, best = d, fp["quality"]
    return {"diff": round(diff, 2), "quality_match": best,
            "match_cost": round(bd, 4),
            "has_card": diff > CARD_THRESHOLD,
            "reason": "card" if diff > CARD_THRESHOLD else "no_card"}


# ============ 单格判别 ============
def classify_quality(cell_rgb: ndarray) -> dict:
    """按官方 6 个色罩指纹判品质。返回 {quality, name, confidence, hue}。

    色罩是半透明叠加，亮度会随底板变，所以**只比色相 + 色度方向**，
    不比绝对 RGB。判不出来（HIDDEN / 纯轮廓）返回 quality=None。
    """
    h, s, v = hsv(cell_rgb)
    # 官方色罩是半透明叠加的（白色罩实测 sat≈0.28，叠到灰底后掉到 ~0.20），
    # 门槛必须低于原始贴图的饱和度，否则白色永远判不出来。
    colored = (s > 0.14) & (v > 0.12)
    if colored.mean() < 0.04:
        return {"quality": None, "name": "", "confidence": 0.0,
                "hue": None, "colored_ratio": float(colored.mean())}
    ang = deg2rad(h[colored])
    hm = (rad2deg(arctan2(sin(ang).mean(), cos(ang).mean())) + 360) % 360
    vv = float(v[colored].mean())
    # 与每个官方罩的圆周色相距离；金/红在低饱和暗画面里容易混，
    # 用「色度方向余弦」再校一次（RGB 去掉亮度后比夹角）
    px = asarray(cell_rgb).astype(float32)[colored].mean(0)
    px = px / (px.max() + 1e-6)
    best, bd = None, 1e9
    for q in _QFP:
        d = abs(((hm - q["bg_hue"] + 180) % 360) - 180)
        ref = asarray(q["bg_rgb"], dtype=float32)
        ref = ref / (ref.max() + 1e-6)
        cosd = float((px * ref).sum() / ((px * px).sum() ** .5 *
                                         (ref * ref).sum() ** .5 + 1e-6))
        score = d + (1 - cosd) * 90
        if score < bd:
            bd, best = score, q
    conf = max(0.0, min(1.0, 1 - bd / 120))
    return {"quality": best["quality"] if conf >= 0.35 else None,
            "name": best["name"] if conf >= 0.35 else "",
            "confidence": round(conf, 3), "hue": round(float(hm), 1),
            "colored_ratio": round(float(colored.mean()), 3),
            "val": round(vv, 3)}


OUTLINE_THRESHOLD = 0.30   # detect_outline 原阈值，件级聚合沿用，不抬高
HIDDEN_SCORE_THRESHOLD = 0.55  # detect_hidden 原阈值，只用于孤立格否决


def detect_outline(cell_rgb: ndarray) -> dict:
    """检测整件矩形轮廓：`expose_line` 是 1×180、RGB(98,98,98) 的细灰线。

    只看格子四边的 3px 条带：连续、低饱和、灰度落在 98±55 的像素占比。
    这是「整件 w×h 矩形」的边，不是格线（格线是 goods_grid 的深色）。
    四边取最大分，公式与阈值 0.30 均为轮1 原样，不按边框方向切件。
    """
    a = asarray(cell_rgb).astype(float32)
    inner = a[3:-3, 3:-3].mean() if a.ndim == 3 and \
        min(a.shape[:2]) > 8 else (float(a.mean()) if a.size else 0.0)
    if a.ndim != 3 or min(a.shape[:2]) < 8:
        return {"has_outline": False, "score": 0.0,
                "inner_gray": round(float(inner), 1),
                "line_rgb": OUTLINE_LINE["mean_rgb"]}
    h, w = a.shape[:2]
    bands = (a[:3, :, :], a[-3:, :, :], a[:, :3, :], a[:, -3:, :])
    target = float(asarray(OUTLINE_LINE["mean_rgb"]).mean())
    scores = []
    for b in bands:
        g = b.mean(2)
        dist = abs(g - target)
        neutral = (b.max(2) - b.min(2)) < 45
        hit = ((dist < 55) & neutral).mean()
        line = (dist < 55).mean(0 if b.shape[0] <= 3 else 1)
        contrast = min(1.0, abs(float(g.mean()) - float(inner)) / 12)
        scores.append(float(hit * (0.5 + 0.5 * (line > 0.5).mean()) * contrast))
    score = max(scores)
    return {"has_outline": score >= OUTLINE_THRESHOLD, "score": round(score, 3),
            "inner_gray": round(float(inner), 1),
            "line_rgb": OUTLINE_LINE["mean_rgb"]}


@lru_cache(maxsize=1)
def hidden_references() -> tuple[float, float]:
    """HIDDEN 底板的两种灰，都从官方贴图现算，不写死数值。

    - 原始：`unexposed` 946×213 实测 RGB 109
    - 叠板后：主包 `goods_grid` 896×446 实测 92.5% 面积是纯黑 α153，
      按自身 alpha 叠到 109 灰上 = 109 × (1 − 153/255) ≈ 43.6。
      真实标定图 items.jpg 灰度中位 42.7、empty.jpg 大面积 4~20，
      与叠后值一致。此前只认 109，真实画面里的 43 灰底板全被判成 FULL。
    """
    raw = sum(HIDDEN_STRIP["mean_rgb"]) / 3
    grid = asarray(Image.open(
        official_png("067_bidking_in_game_goods_grid.png")
    ).convert("RGBA"))
    nz = grid[:, :, 3][grid[:, :, 3] > 0]
    k = float(asarray(nz).mean() / 255.0) if nz.size else 0.0
    return float(raw), float(raw * (1 - k))


def detect_hidden(cell_rgb: ndarray) -> dict:
    """HIDDEN 未揭示底板：灰色低饱和，兼容原始底板与叠蒙版后的底板。

    容差沿用原来的 55，只对「离哪个参考更近」取最小距离，不引入新阈值。
    """
    a = asarray(cell_rgb).astype(float32)
    if a.ndim != 3 or a.size == 0:
        return {"hidden": False, "score": 0.0}
    g = a.mean(2)
    neutral = (a.max(2) - a.min(2)) < 30
    r0, r1 = hidden_references()
    near = (minimum(abs(g - r0), abs(g - r1)) < 55) & neutral
    score = float(near.mean())
    return {"hidden": score > 0.55, "score": round(score, 3),
            "strip_rgb": HIDDEN_STRIP["mean_rgb"],
            "references_gray": [round(r0, 1), round(r1, 1)]}


def _compose_display(has_q: bool, has_o: bool, hidden: bool) -> int:
    """品质位与轮廓位各自独立，最后合成；绝不靠「啥都不像」兜底成 FULL。

    FULL 只能由件级贴图证据（下一轮在 `items` 上做）升级，单格层
    永远停在 QUALITY_OUTLINE。两路皆假且不是底板时留 QUALITY_OUTLINE
    是「未决但绝不误报 FULL」的保守形态：at_max 与 QO 一致，不会诱导
    对已到顶的件重复点击。
    """
    if has_q and has_o:
        return QUALITY_OUTLINE
    if has_q:
        return QUALITY
    if has_o:
        return OUTLINE
    return HIDDEN if hidden else QUALITY_OUTLINE


def _cell_result(q: dict, o: dict, hi: dict, has_q: bool, has_o: bool,
                 hidden: bool) -> dict:
    dt = _compose_display(has_q, has_o, hidden)
    k = knowledge_state(dt)
    t = inspect_transition(dt, 1)
    return {
        "display_type": dt, "display_name": DISPLAY_NAMES[dt],
        "quality": q["quality"], "quality_name": q["name"],
        "quality_confidence": q.get("confidence", 0.0), "hue": q.get("hue"),
        "has_quality": has_q, "has_outline": has_o,
        "outline_score": o["score"], "hidden_score": hi["score"],
        "knowledge": k["name"],
        "inspect_next": t["to_name"], "inspect_gained": t["gained"],
        "at_max": t["at_max"],
    }


def classify_cell(cell_rgb: ndarray) -> dict:
    """一格 → 显示态 + 品质 + 知识态。轮廓和品质分开判，再合成。

    单格层只采集证据：品质走 `classify_quality`、轮廓走 `detect_outline`，
    互不否决；hidden 只在两路皆假时生效。整屏的件级轮廓回填与
    display_slot 几何过滤在 `analyze_grid_display` 里做。
    """
    q = classify_quality(cell_rgb)
    o = detect_outline(cell_rgb)
    hi = detect_hidden(cell_rgb)
    return _cell_result(q, o, hi, q["quality"] is not None, o["has_outline"],
                        bool(hi["hidden"]))


def _component_groups(raw: list[dict]) -> list[dict]:
    """纯视觉近似件：4 邻域连通域取最小外接矩形，不额外切分。

    轮1 稳定口径：有品质色或轮廓证据的格做 4 邻域连片，连通域外接矩形
    即近似件。粘连件会被并成一块（查询层 outline_only 多给坐标的已知
    局限），但绝不切碎真件——按边框方向切分曾把 OUTLINE 从 0.97 打到
    0.63，已整体撤销。纯 QUALITY 件只有 slot 一格挂色，非 slot 格与
    底板逐像素同色、纯视觉不可观测，不造判据去猜。

    不读任何真值；服务端下发 w/h/display_slot 时走 `item_groups` 注入，
    后续合成逻辑完全复用。
    """
    by_pos = {(int(c["X"]) - 1, int(c["Y"]) - 1): c for c in raw}
    # 件边界只由轮廓证据的 4 邻域连通域决定。QUALITY 态的裸 slot（有色罩、
    # 无件级轮廓）若也参与连片，会把贴着的若干 OUTLINE/QO 件粘成一个大
    # 矩形，整屏被回填成 QO（OUTLINE 直接塌到 0.05）。所以裸 slot 单独成
    # 1 格件；已有轮廓连通域包住的 slot 仍归该件，不额外切分轮廓件。
    # 件边界按「品质色」分组，而不是按轮廓证据分组：QO/FULL 件整件铺
    # 同品质色罩，同一件必然同品质；OUTLINE 件无色，走轮廓证据连片。
    # 原来把「所有有轮廓证据的格」一起连通，会把不同品质的相邻件并成
    # 一个大外接矩形，中心挪到空底板上，24×30 大卡永远取不到（FULL
    # recall 恒 0）。按品质分组后，大卡落点与件的整件矩形中心对齐。
    q_by = {p: int(c["quality"]) for p, c in by_pos.items()
            if c["has_quality"] and c["quality"]}
    o_seeds = {p for p, c in by_pos.items()
               if c["has_outline"] and p not in q_by}
    q_only = {p for p, c in by_pos.items()
              if c["has_quality"] and not c["has_outline"]}

    def _near_outline(p: tuple[int, int]) -> bool:
        r, c = p
        return any(q in o_seeds for q in
                   ((r + 1, c), (r - 1, c), (r, c + 1), (r, c - 1)))

    # 每组是「同品质色连通域」或「纯轮廓连通域」，各自取外接矩形。
    pools: list[set[tuple[int, int]]] = []
    for q in sorted(set(q_by.values())):
        pools.append({p for p, qq in q_by.items() if qq == q})
    if o_seeds:
        pools.append(set(o_seeds))
    pools.append({p for p in q_only if not _near_outline(p)})

    groups: list[dict] = []
    for pool in pools:
        seen: set[tuple[int, int]] = set()
        for s in sorted(pool):
            if s in seen:
                continue
            stack, comp = [s], []
            seen.add(s)
            while stack:
                r, c = p = stack.pop()
                comp.append(p)
                for q in ((r + 1, c), (r - 1, c), (r, c + 1), (r, c - 1)):
                    if q in pool and q not in seen:
                        seen.add(q)
                        stack.append(q)
            r0, r1 = min(r for r, _ in comp), max(r for r, _ in comp)
            c0, c1 = min(c for _, c in comp), max(c for _, c in comp)
            nr, nc = r1 - r0 + 1, c1 - c0 + 1
            rect_cells = [(r, c) for r in range(r0, r1 + 1)
                          for c in range(c0, c1 + 1)]
            groups.append({
                "cells": rect_cells,
                "core": sorted(comp),      # 真正带品质色/轮廓证据的成员
                "rect": [nr, nc], "source": "visual_component",
            })
    return groups


@lru_cache(maxsize=1)
def _legal_shapes() -> tuple[tuple[int, int], ...]:
    """配置表 03312 的合法 w×h（含朝向），只用于切块不用于判态。"""
    try:
        return tuple(tuple(s) for s in cfg_legal_shapes())
    except Exception:
        return tuple((n, 1) for n in sorted(LEGAL_CELL_COUNTS))


# ============ A1：连通域内部官方 expose_line 切分（混合模式） ============
# 件边界只由像素几何决定，card_signal 不参与选边界。
# 常数出处见 .refactor/analysis/方案_主脑v1.md 与
# _synth_eval/r11_plan/a1_split/结论.md、a2_fingerprint/fingerprints.json。
LINE_RGB = int(round(sum(OUTLINE_LINE["mean_rgb"]) / 3))  # 官方 050，实测 98
LINE_TOL = 6            # 线像素恰为 98；A2 实测沿用 ±55 会让伪缝误报 24%
LINE_INSET = 3          # grid_synth.py:203  x0+3 / y0+3
LINE_THICK = 2          # grid_synth.py:204  thickness=2
SEAM_FRAC_MIN = 0.5     # 真缝 p50=1.0 / 伪缝 p90=0.053，0.3~0.99 五档同结果


def _gray_mask(a):
    return abs(asarray(a).astype("int16") - LINE_RGB).max(axis=2) <= LINE_TOL


def _detect_seams(gray, xs, ys, core):
    """只在 core 外接矩形内部的相邻格之间取缝。"""
    r0, r1 = min(r for r, _ in core), max(r for r, _ in core)
    c0, c1 = min(c for _, c in core), max(c for _, c in core)
    v, h = set(), set()
    for r in range(r0, r1 + 1):
        for c in range(c0, c1):
            if (r, c) in core and (r, c + 1) in core:
                x = xs[c + 1] - LINE_INSET
                strip = gray[ys[r] + 4:ys[r + 1] - 4, x - LINE_THICK:x]
                if strip.size and float(strip.mean()) >= SEAM_FRAC_MIN:
                    v.add((r, c))
    for r in range(r0, r1):
        for c in range(c0, c1 + 1):
            if (r, c) in core and (r + 1, c) in core:
                y = ys[r + 1] - LINE_INSET
                strip = gray[y - LINE_THICK:y, xs[c] + 4:xs[c + 1] - 4]
                if strip.size and float(strip.mean()) >= SEAM_FRAC_MIN:
                    h.add((r, c))
    return v, h


def _tiles_from_seams(core, v, h):
    """缝即断开后的 4 连通块，块集之并恒等于 core。"""
    seen, tiles = set(), []
    for s in sorted(core):
        if s in seen:
            continue
        stack, tile = [s], []
        seen.add(s)
        while stack:
            r, c = p = stack.pop()
            tile.append(p)
            for q in ((r + 1, c), (r - 1, c), (r, c + 1), (r, c - 1)):
                if q not in core or q in seen:
                    continue
                if q == (r + 1, c) and (r, c) in h:
                    continue
                if q == (r - 1, c) and (r - 1, c) in h:
                    continue
                if q == (r, c + 1) and (r, c) in v:
                    continue
                if q == (r, c - 1) and (r, c - 1) in v:
                    continue
                seen.add(q)
                stack.append(q)
        tiles.append(set(tile))
    return tiles


def _tile_rect(tile):
    r0, r1 = min(r for r, _ in tile), max(r for r, _ in tile)
    c0, c1 = min(c for _, c in tile), max(c for _, c in tile)
    rect = {(r, c) for r in range(r0, r1 + 1) for c in range(c0, c1 + 1)}
    if rect != tile:
        return None
    return (r0, c0, r1 - r0 + 1, c1 - c0 + 1)


def _split_component(gray, xs, ys, core):
    """成功返回 (子件列表, decision)；失败返回 (None, decision)。
    闸门顺序不可调换：无缝 → 矩形 → 03312 合法形状 → 面积守恒。
    """
    v, h = _detect_seams(gray, xs, ys, core)
    if not v and not h:
        return None, "bbox_fallback"
    tiles = _tiles_from_seams(core, v, h)
    rects = [_tile_rect(t) for t in tiles]
    if any(x is None for x in rects):
        return None, "reject_non_rect_tile"
    legal = _legal_shapes()
    if not all((nr, nc) in legal for _, _, nr, nc in rects):
        return None, "reject_illegal_shape"
    if sum(nr * nc for _, _, nr, nc in rects) != len(core):
        return None, "reject_area"
    out = []
    for r0, c0, nr, nc in sorted(rects):
        cells = [(r, c) for r in range(r0, r0 + nr)
                 for c in range(c0, c0 + nc)]
        out.append({"cells": cells, "core": list(cells), "slot": None,
                    "source": "visual_lines"})
    return out, "split"


def _hybrid_groups(a, raw, xs, ys):
    """只替换切分成功的连通域，其余原样回退（含显式 core）。
    回退组带原 core 而非把 cells 当 core 兜底，空底板格才不会被
    件级回填顶成 QUALITY_OUTLINE（HIDDEN 0.43 事故的成因）。
    """
    base = _component_groups(raw)
    gray = _gray_mask(a)
    by_pos = {(int(c["X"]) - 1, int(c["Y"]) - 1): c for c in raw}
    groups, stats = [], {"components": len(base), "split": 0,
                         "fallback": 0, "rejected": 0}
    for g in base:
        core = {tuple(p) for p in g["core"]}
        out, decision = _split_component(gray, xs, ys, core)
        if out is None:
            q = [p for p in core if by_pos.get(p, {}).get("has_quality")]
            groups.append({"cells": g["cells"], "core": g["core"],
                           "slot": q[0] if len(q) == 1 else None,
                           "source": "visual_component"})
            stats["fallback"] += 1
            if decision.startswith("reject"):
                stats["rejected"] += 1
        else:
            groups.extend(out)
            stats["split"] += 1
    return groups, stats


def analyze_grid_display(rgb: ndarray, rows: int = 8, cols: int = 10,
                         item_groups: list[dict] | None = None, *,
                         enable_l1: bool = False,
                         l1_inset: int = 2, l1_corner: int = 6,
                         l1_ring_band: int | None = None) -> dict:
    """整屏格子 → 逐格显示态 + 件级 `items`；四态同盘共存。

    判据顺序（只升不降，品质/轮廓两路互不否决）：
      1. 单格采集 quality / outline / hidden 证据（阈值 0.30 不动）；
      2. 按件聚合轮廓：件内任一格 `outline_score>=0.30` → 整件 has_outline=True，
         单格 True 永不被件级降回 False；
      3. display_slot 几何过滤：slot 单格不得凭自身色罩边缘把「无件级轮廓
         证据」的 QUALITY 件升成 QO；
      4. hidden 否决只作用于「两路皆假且件级无轮廓证据」的孤立格；
      5. 最后合成。FULL 不在本层产生，留给下一轮在 `items` 上判贴图。

    `item_groups` 可注入服务端下发的件信息（每项含 cells:[(r,c)] 零基、
    可选 slot:(r,c)），不注入时用连通域/合法形状近似，全程不读真值。
    """
    a = asarray(rgb)
    if a.ndim == 2:
        from numpy import stack
        a = stack([a] * 3, -1)
    h, w = a.shape[:2]
    xs, ys = grid_bounds(h, w, rows, cols)
    # L1 证据旁路：默认关闭时零 import、零新调用、零新键。开启后只采集
    # 无量纲统计形态（只引形态不引对方 12×10 原值），不参与任何判态。
    grid_l1 = None
    if enable_l1:
        from . import grid_l1 as _l1
        grid_l1 = _l1
    raw: list[dict] = []
    l1_by_pos: dict[tuple[int, int], dict] = {}
    for i in range(rows):
        for j in range(cols):
            crop = a[ys[i]+2:ys[i+1]-2, xs[j]+2:xs[j+1]-2]
            c = classify_cell(crop)
            c.update({"row": i + 1, "col": j + 1,
                      "Y": j + 1, "X": i + 1,
                      "box": [xs[j], ys[i], xs[j+1], ys[i+1]]})
            if grid_l1 is not None:
                l1_by_pos[(c["X"], c["Y"])] = grid_l1.l1_cell_evidence(
                    crop, inset=l1_inset, corner=l1_corner,
                    ring_band=l1_ring_band)
            raw.append(c)

    if item_groups:
        groups = item_groups
        split_stats = None
    else:
        # 混合模式：只把「内部官方灰线切分成功」的连通域换成 visual_lines
        # 子件，其余连同原 core 原样回退。card_signal 对边界零投票权。
        groups, split_stats = _hybrid_groups(a, raw, xs, ys)
    by_pos = {(int(c["X"]) - 1, int(c["Y"]) - 1): c for c in raw}
    cell_group: dict[tuple[int, int], tuple[int, ...]] = {}
    item_o: dict[tuple[int, ...], bool] = {}
    items: list[dict] = []
    geo_rejected = 0
    for g in groups:
        gcells = [(int(r), int(c)) for r, c in g["cells"]]
        key = tuple(gcells[0])
        present = [by_pos[p] for p in gcells if p in by_pos]
        scores = [c["outline_score"] for c in present]
        has_o = bool(scores) and max(scores) >= OUTLINE_THRESHOLD
        item_o[key] = has_o
        for p in gcells:
            cell_group[p] = key
        qcells = [p for p in gcells if p in by_pos and by_pos[p]["has_quality"]]
        # 服务端给了 display_slot 就直接用；纯视觉时「件内唯一有品质色的格」
        # 即 slot（QUALITY 态只有这一格挂色罩+圆点）
        slot = g.get("slot")
        if slot is None:
            slot = qcells[0] if len(qcells) == 1 else None
        r0, r1 = min(r for r, _ in gcells), max(r for r, _ in gcells)
        c0, c1 = min(c for _, c in gcells), max(c for _, c in gcells)
        nr, nc = r1 - r0 + 1, c1 - c0 + 1
        core = set(g.get("core") or gcells)
        # 大卡落点按件的整件 w×h 矩形中心算，与 grid_synth.py 第 195-198
        # 行 `_paste(_CARD[q], (x0+x1)//2-12, (y0+y1)//2-15, 24, 30)`
        # 逐像素一致。官方只在 nr>=2 且 nc>=2 的 FULL 件上画这张大卡，
        # 所以取「整件矩形中心」才是唯一正确的几何基准；用 slot 连通域
        # 会把中心挪到邻格，实测 FULL 件 card_diff 中位只有 20.5、一半
        # 根本过不了阈值。60 张实测：QO 最大 11.7 / FULL 最小 41.7，
        # 阈值 24 完全可分，不需要额外的「几何可信」闸门。
        geo = (r0, c0, nr, nc)
        card = card_signal(a, xs, ys, *geo)
        # ---- A3 几何可信闸门：不新增 card_signal 调用，不参与选边界 ----
        # 整体错位 / 合并越界 / 空 core 的注入组一律不升 FULL，只留 QO。
        # 判据复用既有常量：03312 合法形状、CARD_MIN_SIDE、面积守恒、core⊆cells。
        in_frame = (r0 >= 0 and c0 >= 0 and r1 < rows and c1 < cols)
        area_ok = (nr * nc == len(gcells)
                   and len(set(gcells)) == len(gcells))
        core_ok = bool(core) and core.issubset(set(gcells))
        geo_ok = in_frame and area_ok and core_ok
        if not geo_ok and card["has_card"]:
            card = {**card, "diff": 0.0, "has_card": False,
                    "reason": "geometry_untrusted"}
            geo_rejected += 1
        items.append({
            "cells": [{"Y": c + 1, "X": r + 1} for r, c in gcells],
            "core": sorted(core),
            "rect": [nr, nc],
            "box": [xs[c0], ys[r0], xs[c1 + 1], ys[r1 + 1]],
            "source": g.get("source", "server"),
            # 与 items["cells"] / raw 的 X=行+1、Y=列+1 同口径；
            # 之前写成 (c+1, r+1) 反了，slot_of 用 (X,Y) 比对永远命中
            # 不到（注入通道 is_slot 命中率 0）。
            "slot": ([int(slot[0]) + 1, int(slot[1]) + 1] if slot is not None else None),
            "has_outline": has_o,
            "has_quality": bool(qcells),
            "quality": (by_pos[qcells[0]]["quality"] if len(qcells) == 1 else
                        next((by_pos[p]["quality"] for p in qcells
                              if by_pos[p]["quality"]), None)),
            "all_cells_quality": bool(present) and all(c["has_quality"] for c in present),
            "full_cover": bool(present) and all(c["has_quality"] for c in present) and has_o,
            "suspected_qo": False,
            "card_diff": card["diff"],
            "card_quality_match": card["quality_match"],
            "has_card": card["has_card"],
            "card_reason": card["reason"],
            "display_type": None, "display_name": None,
        })

    for c in raw:   # classify_cell 的单格结果本身不带坐标，这里补上
        c.setdefault("X", c.get("col", 0))
        c.setdefault("Y", c.get("row", 0))
    item_of_cell: dict[tuple[int, int], int] = {}
    for idx, it in enumerate(items):
        for d in it["cells"]:
            item_of_cell[(d["X"], d["Y"])] = idx
    slot_of = {tuple(it["slot"]): idx for idx, it in enumerate(items)
               if it["slot"] is not None}

    # 件级统一显示态（只升不降）：
    #   有品质+有轮廓 → 先判 QO，再在 QO 件上查中心 24×30 大卡 → 有则 FULL；
    #   只有品质 → QUALITY（整件回填，含非 slot 不可观测格）；
    #   只有轮廓 → OUTLINE；否则 HIDDEN。
    # FULL 只从已判 QO 的件升级，1×1 件无大卡落点，保留 QO，不造判据硬判。
    for idx, it in enumerate(items):
        if it["has_quality"] and it["has_outline"]:
            it["suspected_qo"] = True
            nr, nc = it["rect"]
            # 并块兜底：纯视觉 4 邻域可能把相邻件并成一个大矩形（如 5×6），
            # 那种矩形不是配置表 03312 的合法藏品形状，大卡落点也是错的，
            # 不许据它把整块格升 FULL，否则会误升邻件的 QO/OUTLINE 格。
            legal = (nr, nc) in _legal_shapes()
            if (it["has_card"] and legal and
                    nr >= CARD_MIN_SIDE and nc >= CARD_MIN_SIDE):
                dt = FULL
            else:
                dt = QUALITY_OUTLINE
        elif it["has_quality"]:
            dt = QUALITY
        elif it["has_outline"]:
            dt = OUTLINE
        else:
            dt = HIDDEN
        it["display_type"] = dt
        it["display_name"] = DISPLAY_NAMES[dt]
        it["at_max"] = dt in (QUALITY_OUTLINE, FULL)
        it["inspect_next"] = inspect_transition(dt, 1)["to_name"]
        it["quality"] = it["quality"] if it["has_quality"] else None

    cells: list[dict] = []
    qcount, dcount = [0] * 6, {DISPLAY_NAMES[k]: 0 for k in DISPLAY_NAMES}
    for c in raw:
        pos = (int(c["X"]) - 1, int(c["Y"]) - 1)
        gk = cell_group.get(pos)
        idx = item_of_cell.get((c["X"], c["Y"]))
        item_has_o = item_o.get(gk, False) if gk is not None else False
        is_slot = (c["X"], c["Y"]) in slot_of
        in_core = idx is not None and pos in set(items[idx]["core"])
        # 件级轮廓只升给真正有轮廓证据的连通域成员（+该件 slot），
        # 外接矩形里的空底板格保持 HIDDEN，不跨件扩散。
        item_o_eff = item_has_o and (in_core or is_slot)
        has_q = bool(c["has_quality"])
        has_o = bool(c["has_outline"])
        # 件级轮廓只升不降（限 core 内格）
        if item_o_eff and not has_o:
            has_o = True
        # display_slot 单格：无件级轮廓证据时，不许凭自身色罩边缘升 QO
        if is_slot and not item_o_eff and has_o:
            has_o = False
        # hidden 否决只打孤立格，不碰有件级轮廓证据的格
        hidden = bool(c["hidden_score"] > HIDDEN_SCORE_THRESHOLD)
        if hidden and not has_q and not has_o and not item_o_eff:
            has_o = False
        out_c = _cell_result(
            {"quality": c["quality"], "name": c["quality_name"],
             "confidence": c["quality_confidence"]},
            {"score": c["outline_score"]},
            {"hidden": hidden, "score": c["hidden_score"]},
            has_q, has_o, hidden)
        # 件级回填，保证 cells / items / 下游 query 同一口径：
        #   QUALITY 件整件（含非 slot 不可观测格）统一为 QUALITY；
        #   FULL / QO / OUTLINE 件整件统一为件级态（FULL 由大卡证据升级）；
        #   无件归属的孤立格保持逐格合成结果。
        # 外接矩形里被并进来的纯空底板格（不在 core、不是 slot）保持逐格
        # 判据：它们本来就是 HIDDEN，若也走件级回填会因 `_compose_display`
        # 的「两路皆假」兜底被顶成 QUALITY_OUTLINE，实测把 HIDDEN recall
        # 从 0.96 打到 0.43。件级回填只作用于真正有证据的格。
        if idx is not None and (in_core or is_slot):
            item_dt = items[idx]["display_type"]
            iq = items[idx]["quality"]
            qname = QUALITY_NAMES[iq - 1] if iq else ""
            if item_dt == QUALITY:
                has_q, has_o = True, False
            elif item_dt in (QUALITY_OUTLINE, FULL):
                # 粘连件（纯视觉 4 邻域并块）里，只有本件真正带品质证据的
                # 格（slot 或自身检出色罩）才升 QO/FULL；同块里的纯轮廓格
                # 保持 OUTLINE。这是只升不降：没有任何格被降级，且避免
                # 邻件品质把纯 OUTLINE 件整片顶成 QO（曾把 OUTLINE 打到 0.09）。
                own_q = bool(c["has_quality"]) or is_slot
                if own_q and (in_core or is_slot):
                    has_q, has_o = True, True
                elif in_core:
                    has_q, has_o = False, True
                else:
                    has_q, has_o = False, bool(c["has_outline"])
            elif item_dt == OUTLINE:
                # OUTLINE 件只做件级 only-upgrade，不整件强回填：纯视觉
                # 分组可能把相邻 OUTLINE 件并进邻件，强填会把邻格改态。
                has_q, has_o = bool(c["has_quality"]), bool(item_o_eff or c["has_outline"])
            else:
                has_q, has_o = bool(c["has_quality"]), bool(c["has_outline"])
            out_c = _cell_result(
                {"quality": iq if item_dt != OUTLINE else None,
                 "name": qname if item_dt != OUTLINE else "",
                 "confidence": c["quality_confidence"], "hue": c["hue"]},
                {"score": c["outline_score"]},
                {"hidden": hidden, "score": c["hidden_score"]},
                has_q, has_o, False)
            # FULL 只能由件级大卡证据产生；`_compose_display` 的两路合成
            # 最高只到 QUALITY_OUTLINE，不覆盖的话 cells 里永远没有 FULL，
            # 下游 read_grid_display / display_qualities 也就拿不到。
            if item_dt == FULL:
                ft = inspect_transition(FULL, 1)
                out_c.update({
                    "display_type": FULL, "display_name": DISPLAY_NAMES[FULL],
                    "has_quality": True, "has_outline": True,
                    "at_max": ft["at_max"], "inspect_next": ft["to_name"],
                    "inspect_gained": ft["gained"],
                    "knowledge": knowledge_state(FULL)["name"],
                })
        out_c.update({"item_has_outline": item_has_o, "is_display_slot": is_slot,
                      "item_id": idx,
                      "item_display_type": items[idx]["display_type"] if idx is not None else None,
                      "item_card_diff": items[idx]["card_diff"] if idx is not None else 0.0,
                      "row": c["row"], "col": c["col"],
                      "Y": c["Y"], "X": c["X"], "box": c["box"]})
        if grid_l1 is not None:
            out_c["l1"] = l1_by_pos.get((c["X"], c["Y"]), {})
        cells.append(out_c)
        if out_c["quality"]:
            qcount[out_c["quality"] - 1] += 1
        dcount[out_c["display_name"]] += 1

    out = {
        "rows": rows, "cols": cols, "cells": cells, "items": items,
        "quality_counts": dict(zip(QUALITY_NAMES, qcount)),
        "display_counts": dcount,
        "hidden_cells": dcount["HIDDEN"],
        "full_items": sum(1 for it in items if it["display_type"] == FULL),
        "legal_cell_counts": sorted(LEGAL_CELL_COUNTS),
        "shine_rule": shine_rule(),
        "item_source": "server" if item_groups else "visual_component",
        "split_stats": split_stats,
        "geometry_rejected": geo_rejected,
        "card_threshold": CARD_THRESHOLD,
        "note": ("品质色/圆点只挂 display_slot 一格，轮廓才是整件 w×h 矩形；"
                 "件级轮廓只升不降，slot 单格不得自证轮廓；"
                 "件=连通域内部官方 expose_line 灰线切分（仅成功者替换，其余回退）；"
                 "card_signal 只在定好的候选中心取一次，不参与选边界；"
                 "几何不可信不升 FULL；HIDDEN 是显示态不是第七品质；"
                 "FULL = 已判 QO 的件且中心 24×30 大卡差值>24（1×1 无落点保留 QO）；"
                 "闪光只挂 red（配置表 03312）"),
    }
    if grid_l1 is not None:
        out["l1_evidence"] = grid_l1.l1_grid_evidence(a, xs, ys)
    return out
