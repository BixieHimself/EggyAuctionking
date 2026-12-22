"""轮次横幅遮挡校检器：触发器触发之后、滑动拼接识别之前再看一眼画面。

纯检测、不等待、不持状态、不 OCR。连续帧确认与计时冻结由
`GridTriggerHub.OcclusionGate` 负责，本模块只回答「这一帧有没有东西盖住格子」。

背景（录屏逐秒实证）：金格虚高的 8 个整秒全部落在贯穿全屏的金色「第 N 轮」
横幅上，横条压住白框第 2~5 行，把整盘判成 21 件金；把 overlay_rows 传进识别
后这 8 秒金 21→0。此前 `_intel_gate` 只认两个弹窗、视觉 monitor 的 any_hit
只认三个出发点，横幅谁都不拦。

判据（每一项都有实测或 assets 出处，没有拍新阈值）：
  LEFT_THRESHOLD 0.45   <- assets/gameplay/resources.json::overlay_match_threshold
  Y_RANGE (180,420)     <- resources.json::overlay_y_range（不收窄，保住入场帧 y=316）
  X_MAX_RATIO 0.20      <- 真横幅 x∈{0,2,6,15,17}、入场最多 250；卡片类假阳性
                            x≥341、纯卡片 x≥507，0.2W=256 有 251px 净空
  STRIPE_MIN 0.90       <- 真横幅条纹 0.9810~0.9962；非横幅最高 0.7736
  STRIPE_Y (240,290)    <- 真横幅条纹锚点恒为 (60,265)/(77,265)
  Canny(50,150)+TM_CCOEFF_NORMED 与 gameplay.round_overlay_rows() 逐行一致

组合是 AND 不是 OR：OR 会把 184.0s 结算过场（left 0.5246@(1,392) 贴边但
不是横幅）与入场帧放进误报，实测误报 4/167。稳定帧走「left 贴边 AND 条纹
高分贴边锚点」；入场帧（40.0s，横幅还在向右下漂）走「left 贴边 AND 条纹
在 left 右下邻域」，补上复核发现的那一秒 gold=21 漏检。194 条全量打分：
真横幅召回 11/11、其它 165 条负样本误报 0/165，正常帧误拦 0。

`轮次横幅_midleft/right` 只作可选诊断，不参与判定（midleft 进 OR 实测多 6 个
误报，right 在真横幅 139.0s 仅 0.5332）。「白框内网格线结构缺失」判据在
6 张合成格子图与 calib/items.jpg 上会误判，默认关、只写诊断字段、不进 blocked。
"""
from __future__ import annotations

from functools import lru_cache
from os import path as ospath
from typing import Any, Sequence

from numpy import asarray, ndarray

# 与 gameplay.round_overlay_rows 同款尺寸短路：标定图 / 白框裁图 / 合成图
# 都不是整帧，不参与横幅判定，三张标定图与六张合成图行为不变。
FULL_FRAME_MIN = (1000, 500)
LEFT_TEMPLATE_NAME = "轮次横幅_left.png"
STRIPE_TEMPLATE_NAME = "候选模板_横幅条纹_106s_240x80.png"
DIAG_TEMPLATES = ("轮次横幅_midleft.png", "轮次横幅_right.png")

LEFT_THRESHOLD = 0.45
Y_RANGE = (180, 420)
X_MAX_RATIO = 0.20
STRIPE_MIN = 0.90
STRIPE_X_MAX_RATIO = 0.20
STRIPE_Y_RANGE = (240, 290)
CANNY = (50, 150)

# 入场横幅（40.0s，left 0.5016@(250,316)、条纹 0.7118@(304,331)）用稳定
# 锚点会漏检，而那一秒恰好 gold=21。第二组判据只认「条纹锚点落在 left 锚点
# 右下邻域」，数值来自 194 条全量打分表的包围盒，不是另拍的阈值：
#   真横幅/入场帧条纹相对 left 的 (dx,dy) = (54,15) ~ (60,15)，
#   184.0s 结算反例 (961,58)、卡片类假阳性 sx≥507 全被排除。
# 全量实测：真横幅召回 11/11、其它 165 条负样本误报 0/165，且命中 40.0s。
ENTRY_STRIPE_MIN = 0.70
ENTRY_DX = (0, 120)
ENTRY_DY = (-20, 50)
ENTRY_STRIPE_X_MAX_RATIO = 0.35
ENTRY_STRIPE_Y = (200, 380)

# 仅 grid_structure_enabled=True 的诊断用，不进 blocked。
STRUCT_ROW_MIN = 60.0
STRUCT_COL_MAX = 220.0
STRUCT_EDGE_MAX = 0.04
DEFAULT_WHITE_BOX = (378, 90, 899, 531)  # Framework.list_components(color="white") 实测


def _cv2():
    """延迟加载，保持 `import imagequant` 不拉起 cv2。"""
    import cv2
    return cv2


@lru_cache(maxsize=4)
def _template_edges(name: str) -> ndarray | None:
    from .gameplay import overlay_template
    cv2 = _cv2()
    path = overlay_template(name)
    if not ospath.isfile(path):
        return None
    bgr = cv2.imread(path, cv2.IMREAD_COLOR)
    if bgr is None:
        return None
    rgb = bgr[:, :, ::-1]
    return cv2.Canny(cv2.cvtColor(rgb, cv2.COLOR_RGB2GRAY), *CANNY)


def _match(edges: ndarray, tpl: ndarray | None) -> tuple[float, int, int]:
    if tpl is None:
        return 0.0, -1, -1
    cv2 = _cv2()
    if edges.shape[0] < tpl.shape[0] or edges.shape[1] < tpl.shape[1]:
        return 0.0, -1, -1
    res = cv2.matchTemplate(edges, tpl, cv2.TM_CCOEFF_NORMED)
    _, score, _, loc = cv2.minMaxLoc(res)
    return float(score), int(loc[0]), int(loc[1])


def _as_rgb(frame) -> ndarray | None:
    if frame is None:
        return None
    arr = frame if isinstance(frame, ndarray) else asarray(frame)
    if arr.ndim == 2:
        cv2 = _cv2()
        return cv2.cvtColor(arr, cv2.COLOR_GRAY2RGB)
    if arr.ndim == 3 and arr.shape[2] == 4:
        return arr[:, :, :3]
    if arr.ndim == 3 and arr.shape[2] == 3:
        return arr
    return None


def _grid_structure(crop: ndarray) -> dict:
    cv2 = _cv2()
    e = cv2.Canny(cv2.cvtColor(crop, cv2.COLOR_RGB2GRAY), *CANNY)
    return {"row_peak": round(float(e.sum(1).max() / 255.0), 1),
            "col_peak": round(float(e.sum(0).max() / 255.0), 1),
            "edge_mean": round(float((e > 0).mean()), 4)}


def probe_occlusion(frame, *, white_box: Sequence[int] | None = None,
                    grid_structure_enabled: bool = False,
                    diagnostics: bool = False) -> dict:
    """这一帧是否被轮次横幅盖住白框。无等待、无状态、无副作用。

    返回 ``{"blocked", "reasons": [...], "probes": {...}}``。
    模板缺失属于安装损坏，返回 ``template_missing`` 原因且不拦（不静默拦死），
    由 Hub 记进 ``last_error``；随包交付的资产由回归测试锁住存在。
    """
    probes: dict[str, Any] = {"size": None, "left": None, "stripe": None,
                              "midleft": None, "right": None}
    rgb = _as_rgb(frame)
    if rgb is None:
        return {"blocked": False, "reasons": ["no_frame"], "probes": probes}
    h, w = rgb.shape[:2]
    probes["size"] = [int(w), int(h)]
    if w < FULL_FRAME_MIN[0] or h < FULL_FRAME_MIN[1]:
        return {"blocked": False, "reasons": ["not_full_frame"],
                "probes": probes}

    left_tpl = _template_edges(LEFT_TEMPLATE_NAME)
    stripe_tpl = _template_edges(STRIPE_TEMPLATE_NAME)
    if left_tpl is None or stripe_tpl is None:
        missing = [n for n, t in ((LEFT_TEMPLATE_NAME, left_tpl),
                                  (STRIPE_TEMPLATE_NAME, stripe_tpl)) if t is None]
        return {"blocked": False,
                "reasons": ["template_missing:" + ",".join(missing)],
                "probes": probes}

    cv2 = _cv2()
    edges = cv2.Canny(cv2.cvtColor(rgb, cv2.COLOR_RGB2GRAY), *CANNY)

    ls, lx, ly = _match(edges, left_tpl)
    left_hit = (ls >= LEFT_THRESHOLD and 0 <= lx <= X_MAX_RATIO * w
                and Y_RANGE[0] <= ly <= Y_RANGE[1])
    probes["left"] = {"score": round(ls, 4), "x": lx, "y": ly,
                      "edge_hit": bool(left_hit)}

    ss, sx, sy = _match(edges, stripe_tpl)
    stable = (ss >= STRIPE_MIN and 0 <= sx <= STRIPE_X_MAX_RATIO * w
              and STRIPE_Y_RANGE[0] <= sy <= STRIPE_Y_RANGE[1])
    # 入场帧：横幅整体还在向右下漂，条纹锚点没落到稳定位置，必须同时
    # 满足 left 贴边命中 + 条纹在 left 右下邻域，避免单靠条纹分误报。
    entry = (left_hit and ss >= ENTRY_STRIPE_MIN
             and 0 <= sx <= ENTRY_STRIPE_X_MAX_RATIO * w
             and ENTRY_STRIPE_Y[0] <= sy <= ENTRY_STRIPE_Y[1]
             and ENTRY_DX[0] <= sx - lx <= ENTRY_DX[1]
             and ENTRY_DY[0] <= sy - ly <= ENTRY_DY[1])
    stripe_hit = bool(stable or entry)
    probes["stripe"] = {"score": round(ss, 4), "x": sx, "y": sy,
                        "anchor_hit": stripe_hit,
                        "mode": ("stable" if stable else
                                 "entry" if entry else "none")}

    if diagnostics:
        for name in DIAG_TEMPLATES:
            s, _x, _y = _match(edges, _template_edges(name))
            probes[name.split("_")[1].split(".")[0]] = round(s, 4)

    reasons: list[str] = []
    blocked = bool(left_hit and stripe_hit)
    if blocked:
        reasons.append("round_banner_" + probes["stripe"]["mode"])
    elif left_hit and not stripe_hit:
        reasons.append("left_edge_only_stripe_reject")
    elif stripe_hit and not left_hit:
        reasons.append("stripe_only_left_reject")

    if grid_structure_enabled:
        x1, y1, x2, y2 = white_box or DEFAULT_WHITE_BOX
        crop = rgb[max(0, y1):min(h, y2), max(0, x1):min(w, x2)]
        if crop.size:
            gs = _grid_structure(crop)
            gs["missing"] = bool(gs["row_peak"] < STRUCT_ROW_MIN
                                 or gs["col_peak"] > STRUCT_COL_MAX
                                 or gs["edge_mean"] > STRUCT_EDGE_MAX)
            probes["grid_structure"] = gs
            if gs["missing"]:
                reasons.append("grid_structure_missing_diagnostic_only")

    return {"blocked": blocked, "reasons": reasons, "probes": probes}


__all__ = ["probe_occlusion", "LEFT_THRESHOLD", "Y_RANGE", "X_MAX_RATIO",
           "STRIPE_MIN", "STRIPE_Y_RANGE", "FULL_FRAME_MIN", "DEFAULT_WHITE_BOX",
           "ENTRY_STRIPE_MIN", "ENTRY_DX", "ENTRY_DY",
           "ENTRY_STRIPE_X_MAX_RATIO", "ENTRY_STRIPE_Y"]
