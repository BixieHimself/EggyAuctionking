"""imagequant —— 图片量化标注包的接口框架。

对外就三类东西：
    可输出组件（获得情况） / 可输入组件 / 点组件

★ 外部程序只按**语义名**调接口，不需要、也不会看到任何内部句柄。
组件在框架内部另有索引，不出现在接口入参、返回值和导出的清单里。

典型用法：
    from imagequant import Framework
    fw = Framework("图片量化.ppt")
    fw.push_frame(frame)              # 外部程序 60fps 送画面
    state = fw.snapshot()             # 判断程序获得情况
    fw.confirm_bid()                  # 判断完把结果传回去执行

导入策略：主包用 PEP 562 模块级惰性属性。`import imagequant` 不拉起
cv2 / transitions / OCR 这些重依赖；只有真正取某个名字时才加载它所在的
那一个子模块，取到后缓存进 globals()，后续不再触发。
"""
from __future__ import annotations

from importlib import import_module
from typing import TYPE_CHECKING

if TYPE_CHECKING:                       # 运行时不执行，只给类型检查器看
    from .api import Framework

# 每个名字归哪个子模块。只在此处登记一次，__all__ 由它推导。
_EXPORTS: dict[str, tuple[str, ...]] = {
    ".models": (
        "Action", "ActionResult", "Box", "Component", "Kind", "Observation",
    ),
    ".actions": ("ActionSink", "CallbackSink", "NullSink"),
    ".frame_hub": ("FrameHub",),
    ".ocr": ("OCREngine",),
    ".registry": ("Registry",),
    ".api": ("Framework",),
    ".naming": ("png_targets", "jpg_number"),
    ".game": (
        "apply_game_semantics", "game_info", "grid_components", "keypad_components",
    ),
    ".cards": ("InfoCard", "InfoCardHub", "CARD_COUNT", "REFRESH_PER_CARD"),
    ".grid": ("GridView", "detect_grid"),
    ".cfgtable": (
        "cfg", "cfg_collections", "cfg_legal_areas", "cfg_legal_shapes",
        "cfg_shiny_is_red_only", "cfg_cards", "cfg_card_by_id",
        "cfg_bidking_paths", "cfg_stage_timings", "cfg_timing",
        "cfg_inspect_times", "cfg_avg_price", "cfg_room_fields",
        "cfg_draw_rounds", "cfg_not_admitted", "cfg_still_missing",
    ),
    ".grid_query": (
        "GridQueryHistory", "attach_unknown_outline", "display_qualities",
        "query_lines_from_qualities", "format_query_text",
    ),
    ".grid_display": (
        "HIDDEN", "QUALITY", "OUTLINE", "QUALITY_OUTLINE", "FULL",
        "DISPLAY_NAMES", "QUALITY_NAMES", "INSPECT_TRANSITIONS",
        "LEGAL_CELL_COUNTS",
        "inspect_transition", "knowledge_state", "quality_fingerprints",
        "classify_quality", "detect_outline", "detect_hidden",
        "classify_cell", "analyze_grid_display",
    ),
    ".views": ("DetailViewHub", "INTEL_REVEAL_SIGNAL", "CHAR_SKILL_SIGNAL"),
    ".grid_trigger": (
        "GridTriggerHub", "VisualTriggerMonitor", "trigger_catalogue",
        "classify_event", "is_round_boundary",
        "SOURCE_SYSTEM", "SOURCE_CARD", "SOURCE_SKILL", "SOURCE_INSPECT",
    ),
    ".intel_memory": ("IntelMemoryHub",),
    ".bids": ("BidTableHub", "detect_table_lines", "NO_BID_MARKS"),
    ".bid_input": ("BidInputHub",),
    ".keypad": (
        "inner_boxes", "template_boxes", "keypad_keys", "panel_buttons",
        "KEYPAD_LABELS", "PANEL_LABELS",
    ),
    ".button_state": (
        "detect_button_state", "button_states", "button_state",
        "load_templates", "template_calibration",
        "GRAYABLE", "COLOR_RATIO_THRESHOLD",
        "GRAY_TEMPLATE_NAME", "KEYCAP_TEMPLATE_NAME",
    ),
    ".round_watch": (
        "EventSink", "NullEventSink", "CallbackEventSink", "RoundWatcher", "SIGNALS",
        "END_SIGNAL", "GO_APPRAISAL", "SPEED_APPRAISAL", "PLAY_AGAIN",
        "EV_START", "EV_END", "REVERSE_EVENTS",
    ),
}

__all__ = [name for names in _EXPORTS.values() for name in names]


def __getattr__(name: str):
    for module, names in _EXPORTS.items():
        if name in names:
            value = getattr(import_module(module, __name__), name)
            globals()[name] = value          # 缓存，只加载一次
            return value
    raise AttributeError(f"imagequant 没有导出 {name!r}")


def __dir__() -> list[str]:
    return sorted(__all__)
