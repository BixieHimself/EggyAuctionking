"""按钮「彩色可点 / 灰色不可点」状态检测。

校准素材来自你给的「解包按钮_7张透明PNG」：同一套按钮底图，
6 张彩色 + 1 张纯灰（``167_bidking_lobby_begin_btn3.png``）。
你说过：游戏里所有灰色按钮都是拿 167 这张**按比例缩放**贴上去的，
所以判定只用「比例统计量」（饱和度占比 / 通道偏色），不依赖按钮绝对尺寸。

★ 你又单独给了「键盘按键底图」（``168_bidking_in_game_keypad_key.png``，
浅蓝圆角方块）。这张**不是按钮**，是 2.png 里 15 个按键各自贴的底图：
  · 键盘按键本身**不会灰**，所以 2.png 整块不列入会灰按钮、不检测不拦截；
    会灰的是「打开输入界面」那个计算器按钮（open_input），它灰了才返回「无法输入」。
  · 这张低饱和浅蓝底图单独存一份作参考，但**不混进按钮的彩色/灰态基准**，
    免得把按钮判据的阈值带偏。实测它离最近彩色基准 0.098、离灰态 0.828，
    正常态判可点，不会被误判成灰态。

判定方式（不再拍脑袋定阈值）：
  1. 从包内 assets/ 的 7 张干净素材各提一个颜色指纹 f = [sat, color_ratio, bias]
  2. 167 是灰态基准（f 全 0），其余 6 张是彩色基准
  3. 当前按钮裁图提同样的 f，分别算到灰态基准、最近彩色基准的归一化距离
  4. 离灰态近 → disabled（按钮不可点）；离彩色近 → enabled

行为：
  · 点击类接口撞上灰态 → 返回「按钮不可点」，不执行点击
  · 键盘唯一输入接口 bid_price()：打开输入界面的按钮灰了 → 返回「无法输入」，一个键都不点
  · 上轮出价、单独 x2.0 在加载层丢弃，不参与灰态判定

会灰的只有这几个；其余按钮（历史出价、验宝、详情、情报卡、关闭、结算蓝框…）
不会灰，不检测、不拦截。参考素材只用于校准，不进主模板包、不参与抠框。
"""
from __future__ import annotations

from os import listdir
from os import path as ospath
from typing import TYPE_CHECKING
from numpy import array, asarray, float32, ndarray, zeros
from numpy.linalg import norm
from PIL import Image

if TYPE_CHECKING:
    from .api import Framework

from .keypad import panel_buttons

SAT_PIXEL_THRESHOLD = 30
COLOR_RATIO_THRESHOLD = 0.20          # 素材缺失时的回退阈值
SAT_FALLBACK_THRESHOLD = 20.0

GRAY_TEMPLATE_NAME = "167_bidking_lobby_begin_btn3.png"
KEYCAP_TEMPLATE_NAME = "168_bidking_in_game_keypad_key.png"   # 键盘按键底图，不是按钮
ASSET_DIR = ospath.join(ospath.dirname(__file__), "assets")

# 特征归一化尺度（让 sat / bias / ratio 落在可比的量级）
_SAT_SCALE, _BIAS_SCALE = 150.0, 150.0

# 会灰的按钮（只有这些会出现灰色）
#   本轮弃权 / 当前碾压倍率 / 确认出价
#   打开出价输入（4.1 计算器按钮，灰态图里那个「灰色的键盘按钮」）
# ★ 2.png 的 15 个键盘按键本身不会灰，不在此列、不检测不拦截。
# ★ 单独的 x2.0、上轮出价在加载层丢弃，不在此列。
GRAYABLE = {
    "fold": "本轮弃权",
    "crush_ratio": "当前碾压倍率",
    "open_input": "打开出价输入",
    "confirm_bid": "确认出价",
}

_TEMPLATES: dict | None = None


# ---------- 从 7 张干净素材标定颜色基准 ----------
def _feature(rgb: ndarray, visible: ndarray | None = None) -> ndarray:
    """提按钮的颜色指纹，只用比例统计量 → 按钮被缩放也不影响。"""
    if visible is not None:
        px = rgb[visible]
    else:
        px = rgb.reshape(-1, 3)
    sat = (px.max(1) - px.min(1)).astype(float32)
    ch = px.mean(0).astype(float32)
    return array([
        float(sat.mean()) / _SAT_SCALE,
        float((sat > SAT_PIXEL_THRESHOLD).mean()),
        (float(ch.max()) - float(ch.min())) / _BIAS_SCALE,
    ], dtype=float32)


def load_templates() -> dict:
    """懒加载并缓存：7 张素材 → 1 个灰态基准 + 6 个彩色基准。

    包里没有 assets 时返回 ok=False，判定自动回退到固定阈值，不崩。
    """
    global _TEMPLATES
    if _TEMPLATES is not None:
        return _TEMPLATES
    gray, color, names, keycap = None, [], [], None
    try:
        for fn in sorted(listdir(ASSET_DIR)):
            if not fn.lower().endswith(".png"):
                continue
            a = asarray(Image.open(ospath.join(ASSET_DIR, fn)).convert("RGBA"))
            rgb = a[:, :, :3].astype(float32)
            vis = a[:, :, 3] > 40
            f = _feature(rgb, vis)
            item = {"file": fn, "feature": [round(float(x), 4) for x in f]}
            if fn == KEYCAP_TEMPLATE_NAME:
                # ★ 键盘按键底图：只作参考，不进按钮的彩色/灰态基准
                item["role"] = "keycap（键盘按键底图，不是按钮，不参与判定）"
                keycap = f
            elif fn == GRAY_TEMPLATE_NAME:
                item["role"] = "灰态基准"
                gray = f
            else:
                item["role"] = "彩色可点基准"
                color.append(f)
            names.append(item)
        ok = gray is not None and len(color) > 0
    except Exception as e:
        _TEMPLATES = {"ok": False, "detail": str(e), "gray": None,
                      "color": [], "files": [], "keycap": None}
        return _TEMPLATES

    keycap_check = None
    if ok and keycap is not None:
        d_gray = float(norm(keycap - gray))
        d_color = float(norm(asarray(color, float32) - keycap, axis=1).min())
        keycap_check = {
            "file": KEYCAP_TEMPLATE_NAME,
            "feature": [round(float(x), 4) for x in keycap],
            "gray_distance": round(d_gray, 4),
            "color_distance": round(d_color, 4),
            "state": "enabled" if d_color < d_gray else "disabled",
            "note": ("键盘按键正常态：离彩色基准近、离灰态远，不会被误判成灰态；"
                     "键盘按键本身不会灰，2.png 整块不检测不拦截"),
        }

    _TEMPLATES = {
        "ok": bool(ok), "gray": gray if ok else None,
        "color": asarray(color, dtype=float32) if ok else zeros((0, 3), float32),
        "files": names, "keycap": keycap_check,
        "gray_template": GRAY_TEMPLATE_NAME,
        "note": ("灰态 = 167 底图按比例缩放；6 张彩色素材作可点基准；"
                 "168 键盘按键底图只作参考、不进基准。"
                 "指纹只用比例统计量，按钮大小不影响判定"),
    }
    return _TEMPLATES


def template_calibration() -> dict:
    """给判断程序看的标定摘要（7 张按钮素材 + 1 张键盘按键底图）。

    `keycap` 段单独给键盘按键底图的指纹与判定：它是按键不是按钮，
    不参与按钮灰态基准；正常态判可点，不会被误判成灰态。
    """
    t = load_templates()
    return {
        "ok": t["ok"], "gray_template": GRAY_TEMPLATE_NAME,
        "asset_count": len(t["files"]), "files": t["files"],
        "keycap": t.get("keycap"),
        "keycap_template": KEYCAP_TEMPLATE_NAME,
        "note": t["note"],
        "detail": "" if t["ok"] else t.get("detail", ""),
    }


def detect_button_state(crop) -> dict:
    """看一块按钮裁图是彩色可点还是灰态不可点。

    优先用 7 张素材算「离灰态底图近 / 离彩色底图近」；素材不可用则回退阈值。
    返回 {"state","clickable","color_ratio","sat_mean","gray_distance",
          "color_distance","nearest_template","method","detail"}。
    """
    if crop is None or getattr(crop, "size", 0) == 0:
        return {"state": "unknown", "clickable": None, "color_ratio": None,
                "sat_mean": None, "method": "none",
                "detail": "没有按钮画面，无法判断可点状态"}
    a = asarray(crop).astype(float32)
    sat = a.max(2) - a.min(2)
    color_ratio = float((sat > SAT_PIXEL_THRESHOLD).mean())
    sat_mean = float(sat.mean())
    f = _feature(a)

    t = load_templates()
    if t["ok"]:
        d_gray = float(norm(f - t["gray"]))
        d_color = float(norm(t["color"] - f, axis=1).min())
        enabled = d_color < d_gray
        nearest = (GRAY_TEMPLATE_NAME if not enabled else "彩色素材")
        method = "模板距离（7 张干净素材标定）"
        extra = {"gray_distance": round(d_gray, 4),
                 "color_distance": round(d_color, 4),
                 "nearest_template": nearest}
    else:
        enabled = color_ratio >= COLOR_RATIO_THRESHOLD or sat_mean >= SAT_FALLBACK_THRESHOLD
        method = "固定阈值回退（assets 不可用）"
        extra = {"gray_distance": None, "color_distance": None,
                 "nearest_template": None}

    return {
        "state": "enabled" if enabled else "disabled",
        "clickable": enabled,
        "color_ratio": round(color_ratio, 3),
        "sat_mean": round(sat_mean, 1),
        "method": method,
        "detail": "彩色可点" if enabled else "灰态，按钮不可点",
        **extra,
    }


def _boxes(fw: "Framework") -> dict[str, list[int]]:
    """会灰的按钮的真实框（4.1 用独立内框，4.2.1 / 2.png 用组件框）。"""
    out = {b["label"]: b["box"] for b in panel_buttons(fw)["buttons"]}
    # 2.png 键盘整块不再取框：键盘按键本身不会灰，不检测不拦截。
    # 会灰的是「打开输入界面」那个计算器按钮（open_input，已在 4.1 面板框里）。
    try:
        out["confirm_bid"] = fw.registry.get("4.2.1.png#blue#0").box.as_list()
    except KeyError:
        pass
    return out


def button_states(fw: "Framework") -> dict:
    """★ 审计：一次查全部会灰按钮的当前状态。

    `panel_grayed` = 可点按钮整体是否处于灰态。
    """
    try:
        _seq, _ts, frame = fw.frames.require()
    except Exception as e:
        return {"ok": False, "detail": f"没有当前帧：{e}",
                "buttons": {}, "panel_grayed": None}
    boxes = _boxes(fw)
    btns = {}
    for label, name in GRAYABLE.items():
        box = boxes.get(label)
        if box is None:
            continue
        x1, y1, x2, y2 = box
        st = detect_button_state(frame[y1:y2, x1:x2])
        btns[label] = {"name": name, "box": box, **st}
    grayed = bool(btns) and all(b["state"] == "disabled" for b in btns.values())
    cal = template_calibration()
    return {
        "ok": True,
        "buttons": btns,
        "panel_grayed": grayed,
        "grayable": list(GRAYABLE),
        "calibration": {"asset_count": cal["asset_count"],
                        "gray_template": cal["gray_template"], "ok": cal["ok"],
                        "keycap_template": cal["keycap_template"],
                        "keycap_state": (cal["keycap"] or {}).get("state")},
        "note": "只有这些按钮会灰；其余按钮不会灰，不检测不拦截",
    }


def button_state(fw: "Framework", label: str) -> dict:
    """查单个会灰按钮的状态。"""
    states = button_states(fw)
    if not states.get("ok"):
        return {"ok": False, "detail": states["detail"], "state": "unknown",
                "clickable": None}
    b = states["buttons"].get(label)
    if b is None:
        return {"ok": False, "state": "unknown", "clickable": None,
                "detail": f"没有这个会灰按钮：{label!r}"}
    return {"ok": True, "label": label, **b,
            "panel_grayed": states["panel_grayed"]}
