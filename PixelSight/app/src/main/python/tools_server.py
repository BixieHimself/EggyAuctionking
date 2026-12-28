#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""EggyAuctionking AI 工具桥接服务：127.0.0.1:8012

功能：
  GET  /health                 探活与 imagequant 加载状态
  POST /tool                   {name, arguments} -> 固定工具集（imagequant 接口）
  POST /web_search             {query, provider?} -> OpenCode 服务端 provider 联网搜索
  POST /monitor/check          {task_id} -> 后台任务状态
  POST /frame                  {image_base64|path} -> 向 imagequant 推一帧画面
  POST /events/poll            {after: <上次 seq>} -> 被动输入事件（三选一情报卡出现）

AI 通过安卓端 AiTools.java 调用这里；工具名与系统提示词中的固定列表一一对应。
"""
from __future__ import annotations

import base64
import io
import json
import os
import re
import sys
import threading
import time
import traceback
import urllib.error
import urllib.parse
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
TOOLS_DIR = os.path.join(ROOT, "tools")
UPLOADS_DIR = os.path.join(ROOT, "uploads")
PORT = int(os.environ.get("TOOLS_PORT", "8012"))
BIND = os.environ.get("BIND", "127.0.0.1")

if TOOLS_DIR not in sys.path:
    sys.path.insert(0, TOOLS_DIR)

_fw = None
_fw_lock = threading.RLock()
_fw_error = None
_actions = []
_monitors = {}
_monitor_seq = 0
_monitor_lock = threading.Lock()

# ---- 被动输入（情报卡事件）----
# choice_cards 边沿触发后由 _on_choice_event 组装事件正文追加到这里。
# 只在本进程内增长，保留最近 _PASSIVE_MAX 条；seq 单调递增，供客户端 after 游标轮询。
_passive_events = []
_passive_seq = 0
_char_skill_seen = False
_passive_lock = threading.Lock()
_PASSIVE_MAX = 100
_passive_error = None
_passive_last_ts = 0.0
# 进程启动标识：桥接每次启动生成一次、进程内稳定不变。
# Java 端发现 epoch 变化即重置 after 游标，避免 seq 归零后事件被静默跳过。
_PASSIVE_EPOCH = str(time.time_ns())
# 工具层胶水游标：
#  - intel 用 records[-1]["index"]（框架 _next_index 单调递增，clear() 清局不重置），
#    不再用 len(records)，否则「再来一局」清空后长度回落会整局丢事件；
#  - grid 用 grid_last_query()["query_ts"]，该字段存在两个写入源、两种时钟口径
#    （GridQueryHistory 为墙钟 epoch 秒，GridTriggerHub 为 monotonic 秒），
#    因此只做「与上次不同」的判等，不做大小比较、不做单调过滤。
_last_intel_index = None
_last_grid_query_ts = None

# ---- 任意触摸（touch 工具 + /actions/poll、/actions/ack）----
# 与 _actions（框架 sink 记录，只给 /health 计数）分离：touch 产生的动作进 _touch_queue，
# 由 Android 无障碍端 POST /actions/poll 取走执行，再 POST /actions/ack 回执结果。
_touch_queue = []            # 待执行动作 dict 列表，取走即删（消费）
_touch_acks = {}             # action_id -> bool(ok)，回执结果，带上限裁剪
_touch_seq = 0               # 动作 id 自增序号，id = "a<seq>"
_touch_lock = threading.Lock()
_touch_waiters = {}          # action_id -> threading.Event，_call_tool 阻塞等 ack 用
_TOUCH_MAX = 64              # 队列上限，超限裁剪最旧（避免无界增长）
_TOUCH_ACK_MAX = 128         # 回执表上限，超限裁剪最旧
_TOUCH_TIMEOUT_S = 5.0       # 阻塞等回执上限秒数
_SPEED_MS = {"fast": 150, "normal": 300, "slow": 600}

# ---- 屏幕控件树（screen_nodes 工具 + /screen/nodes/poll、/screen/nodes/result）----
# 反向通道：桥接把节点查询请求入 _nodes_requests，Android 无障碍端 POST /screen/nodes/poll
# 取走执行（getRootInActiveWindow 遍历），再 POST /screen/nodes/result 回传节点；
# 桥接用 per-request Event 阻塞等待，与 touch 的 Event+ack 同构。
_nodes_requests = []        # 待执行节点查询请求 dict 列表，取走即删（消费式）
_nodes_waiters = {}         # request_id -> threading.Event，_do_screen_nodes 阻塞等结果用
_nodes_results = {}         # request_id -> dict，回传结果，带上限裁剪
_nodes_seq = 0              # 请求 id 自增序号，id = "n<seq>"
_nodes_lock = threading.Lock()
_node_registry = {"ts": 0.0, "nodes": {}}   # ref(int) -> node dict，TTL 内可用于 touch 取点
_NODES_TIMEOUT_S = 3.0      # 阻塞等节点回传上限秒数
_NODE_TTL_S = 30.0          # 注册表有效期：模型看图再决策常 >10s，上调到 30s
_NODES_MAX = 120            # 注册表单次收录节点上限（与 max_nodes 硬上限同口径）
_NODES_RESULT_MAX = 32      # 结果表上限，超限裁剪最旧


# 正式包由 eggy_bridge.configure 显式注入真实素材包路径（Java 已从 APK assets 复制到 filesDir）。
# 绝不能再按 __file__ 推导 ROOT/TOOLS_DIR 去 listdir：Chaquopy 的 AssetFinder 是虚拟
# 文件系统，os.path.isdir 与 os.listdir 行为不一致，会在 .../chaquopy/AssetFinder/tools
# 抛 FileNotFoundError，导致 _load_fw 直接失败、整个内嵌框架起不来。
IMAGEQUANT_ARCHIVE = None


def _find_archive():
    env = os.environ.get("IMAGEQUANT_ARCHIVE", "").strip()
    if env and os.path.isfile(env):
        return env
    if IMAGEQUANT_ARCHIVE and os.path.isfile(IMAGEQUANT_ARCHIVE):
        return IMAGEQUANT_ARCHIVE
    # 仅预览桥兼容：目录必须真实可列，任何 OSError 直接跳过，不让装载链断在这。
    cands = []
    for d in (UPLOADS_DIR, TOOLS_DIR):
        try:
            if not os.path.isdir(d):
                continue
            for name in os.listdir(d):
                low = name.lower()
                if "imagequant_正式" in name:
                    continue
                if low.endswith((".ppt", ".pptx", ".zip")) or "图片量化" in name:
                    p = os.path.join(d, name)
                    if os.path.isfile(p) and os.path.getsize(p) > 0:
                        cands.append(p)
        except OSError:
            continue
    return cands[0] if cands else None


def _load_fw():
    global _fw, _fw_error
    if _fw is not None:
        return _fw
    with _fw_lock:
        if _fw is not None:
            return _fw
        try:
            from imagequant import Framework, CallbackSink, apply_game_semantics
            archive = _find_archive()
            if not archive:
                raise RuntimeError("未找到图片量化标注包（请把 图片量化.ppt 上传到 uploads 或放到 tools/）")
            fw = Framework(archive)
            try:
                apply_game_semantics(fw)
            except Exception:
                pass
            try:
                fw.set_action_sink(CallbackSink(lambda act: _actions.append(act.to_dict() if hasattr(act, "to_dict") else str(act))))
            except Exception:
                pass
            # 被动输入通道：三选一情报卡出现时由框架 tick 边沿触发回调。
            try:
                fw.on_choice_event(_on_choice_event)
            except Exception as exc:
                # 挂载失败不影响推帧主链路，记进 _passive_error 供探活查看
                _remember_passive_error("挂载 on_choice_event 失败", exc)
            # 被动输入通道：开局/结算（RoundWatcher 边沿）由框架 tick 触发回调。
            try:
                fw.on_game_event(_on_game_event)
            except Exception as exc:
                _remember_passive_error("挂载 on_game_event 失败", exc)
            # RoundWatcher 需显式启动；auto_tick=True 时 push_frame 内部已带 tick，
            # 这里不额外驱动，避免重复 tick 破坏时机。
            try:
                fw.start_round_watcher(auto_tick=True)
            except Exception as exc:
                _remember_passive_error("启动 start_round_watcher 失败", exc)
            _fw = fw
            _fw_error = None
            return _fw
        except Exception as exc:
            # 带上抛出点的文件与行号：以前只有 "FileNotFoundError: 某目录"，
            # 真机上根本看不出是哪一步，只能靠猜。
            frames = traceback.format_exc().strip().splitlines()
            where = next((f.strip() for f in reversed(frames) if f.strip().startswith("File ")), "")
            _fw_error = f"{type(exc).__name__}: {exc}" + (f" | {where}" if where else "")
            raise RuntimeError("imagequant 尚未就绪：" + _fw_error)


# ---- 被动输入：事件正文组装与队列 ----

def _remember_passive_error(where, exc):
    """记录被动通道自身异常；不影响 /frame 推帧主链路。"""
    global _passive_error
    try:
        _passive_error = f"{where}: {type(exc).__name__}: {exc}"
    except Exception:
        pass


def _cards_brief(fw):
    """调 fw.info_cards() 取三张卡文字与各自剩余刷新次数。

    info_cards() 抛错时返回降级说明，不抛给回调，保证事件不丢。
    """
    try:
        st = fw.info_cards() if fw is not None else None
    except Exception as exc:
        _remember_passive_error("info_cards() 读取失败", exc)
        return {"available": False, "note": "卡文字暂不可用", "cards": []}
    if not isinstance(st, dict):
        return {"available": False, "note": "卡文字暂不可用", "cards": []}
    cards = []
    raw_cards = st.get("cards")
    if isinstance(raw_cards, list):
        for c in raw_cards:
            if not isinstance(c, dict):
                continue
            text = c.get("text")
            cards.append({
                "index": c.get("index"),
                "text": (str(text) if text else ""),
                "refresh_left": c.get("refresh_left"),
            })
    return {
        "available": True,
        "round": st.get("round"),
        "active": st.get("active"),
        "cards": cards,
        "global_refresh_left": st.get("global_refresh_left"),
        "refresh_per_card": st.get("refresh_per_card"),
    }


# ---- 当前地图（read_map 工具 + game_start 事件附带）----
# 与 _PASSIVE_EPOCH 分离：_room_epoch 是局内“换图”版本号（每次写入自增），
# 桥接进程重启则 _current_room 自然失效（不跨进程持久化，重启即空缓存）。
_current_room = None        # dict: {"room_id": int|None, "source": str|None, "ts": float, "epoch": int}
_room_epoch = 0             # 房间缓存单调递增版本号
_room_lock = threading.Lock()

try:                        # 房间真值适配层（X4 新增 room_map.py）；缺失/导入失败时按无真值表处理
    from room_map import brief as _room_map_brief
    from room_map import match_name as _room_map_match_name
except Exception:           # pragma: no cover - 降级：brief 不可用，read_map 只报缓存/不可用
    _room_map_brief = None
    _room_map_match_name = None


def _ocr_map_text():
    """开局边沿按需唤醒一次 OCR，读左上绿框「地图名」这类活的会变的文字。

    死的信号判定仍走 visual_match 图片匹配（0.png 起点 / 结束 / 遮挡 / 卡面出现），
    那条链路纯模板零 OCR；这里只在真要把画面上的字变成文字时读一次，读完由
    OCRScope 自行 sleep。不在每帧调用、不改框架、不引入新识别路径。
    OCR 后端未就绪或读不到字时返回空列表，由调用方按无结果处理。
    """
    try:
        fw = _load_fw()
        obs = fw.read_by_name("地图名", page=5) or []
        out = []
        for o in obs:
            t = getattr(o, "text", None)
            if isinstance(t, str) and t.strip():
                out.append(t.strip())
        return out
    except Exception:
        return []


def _sync_room_from_ocr():
    """OCR 地图名 -> 房间真值表 -> 写当前地图缓存。返回 brief 或 None。

    与 read_map 的“主动指定”并列：开局时由画面自动识别，跨局缓存可被本局 OCR 覆盖。
    """
    global _current_room, _room_epoch
    if _room_map_match_name is None:
        return None
    for text in _ocr_map_text():
        try:
            b = _room_map_match_name(text)
        except Exception:
            continue
        if isinstance(b, dict) and b.get("ok") is True and b.get("room_id") is not None:
            with _room_lock:
                _room_epoch += 1
                ep = _room_epoch
                _current_room = {"room_id": b["room_id"], "source": "ocr",
                                 "ts": time.time(), "epoch": ep}
            return b
    return None


def _room_brief(room_id=None):
    """返回房间 brief dict；缓存空 / 查表失败一律返回 None。

    room_id 为 None 时读当前缓存（_current_room 的 room_id），缓存为空则返回 None。
    """
    try:
        from_cache = room_id is None
        if from_cache:
            if not isinstance(_current_room, dict):
                return None
            room_id = _current_room.get("room_id")
        if room_id is None:
            return None
        if _room_map_brief is None:
            return None
        b = _room_map_brief(room_id)
        if not isinstance(b, dict) or b.get("ok") is not True:
            return None
        # 事件附带（读缓存）时标注来源：ocr=本局左上绿框文字识别，tool=read_map 主动指定；
        # 跨局缓存未清时 AI 可据此判断是否需要更正，不把上一局地图冒充本局识别结果。
        if from_cache and isinstance(_current_room, dict):
            out = dict(b)
            out["source"] = _current_room.get("source") or "cache"
            out["room_epoch"] = _current_room.get("epoch")
            out["room_ts"] = _current_room.get("ts")
            return out
        return b
    except Exception:
        return None


def _map_brief_for_ai(brief, source, epoch, ocr_text=None):
    """read_map 对 AI 的唯一出口：地图名 + 匹配成功的房间品质上限说明。

    brief 来自 room_map.brief()/match_name()，本身已带 name_zh、mode、quality_cap、
    quality_weight、sum_range 等配置真值。这里只补来源与 OCR 原始文字，
    不改写、不臆造任何字段。
    """
    out = dict(brief)
    out["source"] = source
    out["room_epoch"] = epoch
    if ocr_text:
        out["map_name_text"] = ocr_text
    return out


def _read_map_by_ocr():
    """框架把「地图名」绿框单独喂 OCR -> 文字匹配房间真值表 -> 写缓存 -> 返回 brief。

    AI 调 read_map 时不需要先看图、不需要传 name 或 room_id：裁框识字、查表、
    写当前地图缓存都在框架内部完成，AI 只拿到地图名与该房间的品质上限说明。
    与开局边沿的 _sync_room_from_ocr 共用同一套 OCR 与真值表，不引入新识别路径。
    """
    global _current_room, _room_epoch
    if _room_map_match_name is None:
        return {"ok": False, "error": "房间真值数据不可用"}
    texts = _ocr_map_text()
    if not texts:
        return {"ok": False, "error": "「地图名」绿框未识别出文字"}
    mismatches = []
    for text in texts:
        try:
            b = _room_map_match_name(text)
        except Exception as exc:
            mismatches.append(f"{type(exc).__name__}: {exc}")
            continue
        if isinstance(b, dict) and b.get("ok") is True and b.get("room_id") is not None:
            with _room_lock:
                _room_epoch += 1
                ep = _room_epoch
                _current_room = {"room_id": b["room_id"], "source": "ocr",
                                 "ts": time.time(), "epoch": ep}
            return _map_brief_for_ai(b, "ocr", ep, text)
        if isinstance(b, dict) and b.get("error"):
            mismatches.append(str(b["error"]))
    return {"ok": False,
            "error": "地图名未匹配到房间真值表",
            "ocr_text": " / ".join(texts),
            "detail": " / ".join(mismatches) if mismatches else None}


def _do_read_map(args):
    """read_map 工具：框架读「地图名」绿框 OCR 后匹配房间真值表，返回地图名与品质上限。

    - 空参（常态）：走 _read_map_by_ocr，AI 不需要先 screenshot、不需要传 name/room_id。
      本局 OCR 未命中时回落当前地图缓存，缓存也没有则如实返回失败。
    - 传 room_id：仍保留显式直查真值表的能力（已确认房间号时）。
    不抛异常。
    """
    global _current_room, _room_epoch
    try:
        a = args if isinstance(args, dict) else {}
        rid = a.get("room_id")
        if rid is not None and str(rid).strip() != "":
            try:
                rid_i = int(rid)
            except (TypeError, ValueError):
                return {"ok": False, "error": "room_id 必须为整数"}
            b = _room_brief(rid_i) if _room_map_brief is not None else None
            if b is None:
                if _room_map_brief is None:
                    return {"ok": False, "error": "房间真值数据不可用"}
                try:
                    return _room_map_brief(rid_i)
                except Exception as exc:
                    return {"ok": False, "error": f"{type(exc).__name__}: {exc}"}
            with _room_lock:
                _room_epoch += 1
                ep = _room_epoch
                _current_room = {"room_id": b.get("room_id"), "source": "tool",
                                 "ts": time.time(), "epoch": ep}
            return _map_brief_for_ai(b, "tool", ep)

        # 空参：框架自己裁「地图名」绿框喂 OCR，再按 OCR 文字匹配房间真值表。
        ocr = _read_map_by_ocr()
        if ocr.get("ok") is True:
            return ocr

        # 本局 OCR 未命中：回落当前地图缓存（开局边沿已识别过就是本局真值）。
        with _room_lock:
            cur = dict(_current_room) if isinstance(_current_room, dict) else None
        if cur and cur.get("room_id") is not None:
            b = _room_brief(cur.get("room_id"))
            if b is not None:
                return _map_brief_for_ai(b, cur.get("source") or "cache",
                                        cur.get("epoch"))
        return {"ok": False,
                "error": "当前地图未识别",
                "detail": ocr.get("error"),
                "ocr_text": ocr.get("ocr_text")}
    except Exception as exc:
        return {"ok": False, "error": f"{type(exc).__name__}: {exc}"}


def _emit_passive(event_type, message, **extra):
    """统一被动事件入队：seq 自增、裁剪到最近 _PASSIVE_MAX 条。

    返回组装好的事件体；异常只记 _passive_error，不向上抛，避免打断推帧主链路。
    """
    global _passive_seq, _passive_last_ts
    try:
        ts = extra.pop("ts", None)
        if not isinstance(ts, (int, float)):
            ts = time.time()
        with _passive_lock:
            _passive_seq += 1
            seq = _passive_seq
            body = {"seq": seq, "event": event_type, "message": message, "ts": ts,
                    "epoch": _PASSIVE_EPOCH}
            for k, v in extra.items():
                if v is not None:
                    body[k] = v
            _passive_events.append(body)
            if len(_passive_events) > _PASSIVE_MAX:
                del _passive_events[:-_PASSIVE_MAX]
            _passive_last_ts = ts
        return body
    except Exception as exc:
        _remember_passive_error(f"_emit_passive({event_type}) 失败", exc)
        return None


def _on_choice_event(event):
    """框架 choice_cards 事件回调：组装中性事件正文并入队。

    任何异常都被吞掉并记进 _passive_error，绝不向上抛，避免打断 push_frame 的 tick。
    v1 协议字段（cards/cards_available/cards_note/frame_seq/refresh_score/check_score 等）全保留。
    """
    ev = event if isinstance(event, dict) else {}
    try:
        brief = _cards_brief(_fw)
        body = _emit_passive(
            ev.get("event") or "choice_cards",
            ev.get("message") or "有三选一自选情报了",
            ts=ev.get("ts"),
            frame_seq=ev.get("seq"),
            refresh_score=ev.get("refresh_score"),
            check_score=ev.get("check_score"),
            cards=brief.get("cards", []),
            cards_available=bool(brief.get("available")),
        )
        if body is not None and not brief.get("available"):
            body["cards_note"] = brief.get("note") or "卡文字暂不可用"
        for key in ("round", "active", "global_refresh_left", "refresh_per_card"):
            val = brief.get(key)
            if body is not None and val is not None:
                body[key] = val
        return body
    except Exception as exc:
        _remember_passive_error("_on_choice_event 处理失败", exc)
        # 兜底：即便卡文字组装整体失败，也要给客户端留一条只有 message/seq 的事件
        return _emit_passive(
            "choice_cards",
            "有三选一自选情报了",
            cards=[],
            cards_available=False,
            cards_note="卡文字暂不可用",
        )


def _on_game_event(ev):
    """框架 RoundWatcher 事件回调：start/end 转中性正文推入队列。"""
    e = ev if isinstance(ev, dict) else {}
    raw = str(e.get("event") or "")
    if raw == "start":
        etype, message = "game_start", "新的一局已开始"
        _sync_room_from_ocr()   # 开局边沿按需唤醒一次 OCR 读活文字「地图名」，再查真值表
    elif raw == "end":
        etype, message = "game_end", "本局已结束，进入结算"
    else:
        etype, message = (raw or "game_event"), str(e.get("message") or "对局状态发生变化")
    return _emit_passive(
        etype,
        message,
        ts=e.get("ts"),
        state=e.get("state"),
        source_png=e.get("source_png"),
        round_ts=e.get("ts"),
        room=_room_brief() if raw == "start" else None,
        started_by=e.get("started_by"),
    )


def _poll_events(after):
    """返回 seq 大于 after 的事件，附 latest 游标。"""
    try:
        after_i = int(after)
    except Exception:
        after_i = 0
    if after_i < 0:
        after_i = 0
    with _passive_lock:
        rows = [e for e in _passive_events if int(e.get("seq", 0)) > after_i]
        latest = _passive_seq
    return {"ok": True, "events": rows, "latest": latest, "epoch": _PASSIVE_EPOCH}


def _status():
    with _passive_lock:
        pcount = len(_passive_events)
        plast = _passive_seq
    out = {
        "ok": True,
        "port": PORT,
        "imagequant_loaded": _fw is not None,
        "archive": _find_archive(),
        "error": _fw_error,
        "pending_actions": len(_actions),
        "passive_events": pcount,
        "passive_latest_seq": plast,
        "passive_error": _passive_error,
        "passive_epoch": _PASSIVE_EPOCH,
        "grid_query_ts": _last_grid_query_ts,
        "intel_record_total": len(_intel_records_snapshot()),
        "intel_index": _last_intel_index,
        "pending_touch_actions": len(_touch_queue),
        "pending_node_requests": len(_nodes_requests),
        "node_registry_size": len(_node_registry.get("nodes", {})),
    }
    return out


# ---- screenshot / touch 两工具实现（追加，不动既有 16 支）----

def _do_screenshot(args):
    """读最新帧 → PIL 编码 JPEG → base64 回传。零新依赖（PIL/numpy/base64/io 已在用或 stdlib）。

    无帧或异常时返回 {"ok": False, "error": ...}，不外抛，避免 _dispatch_tool
    把它包成「工具调用失败」；外层仍是 ok:true 的工具调用结果。
    """
    try:
        cur = _load_fw().frames.latest()   # (seq, ts, RGB ndarray) | None
        if not cur:
            return {"ok": False, "error": "当前没有可用帧"}
        seq, _ts, arr = cur
        if arr is None or getattr(arr, "size", 0) == 0:
            return {"ok": False, "error": "当前没有可用帧"}
        from PIL import Image
        buf = io.BytesIO()
        Image.fromarray(arr).save(buf, format="JPEG", quality=80)
        b64 = base64.b64encode(buf.getvalue()).decode("ascii")
        h = int(arr.shape[0])
        w = int(arr.shape[1]) if arr.ndim >= 2 else 0
        return {"ok": True, "image_base64": b64, "mime": "image/jpeg",
                "frame_seq": int(seq), "width": w, "height": h,
                "note": "当前屏快照"}
    except Exception as exc:
        return {"ok": False, "error": f"{type(exc).__name__}: {exc}"}


def _enqueue_touch(body):
    """入队一个动作 dict，返回动作 id。超 _TOUCH_MAX 裁剪最旧。"""
    global _touch_seq
    with _touch_lock:
        _touch_seq += 1
        aid = "a%d" % _touch_seq
        body["id"] = aid
        _touch_queue.append(body)
        if len(_touch_queue) > _TOUCH_MAX:
            del _touch_queue[:len(_touch_queue) - _TOUCH_MAX]
        _touch_waiters[aid] = threading.Event()
    return aid


def _poll_touches():
    """消费队列：取出并清空全部待执行动作（取走即删）。"""
    with _touch_lock:
        rows = list(_touch_queue)
        del _touch_queue[:]
    return rows


def _ack_touch(aid, ok):
    """写回执并唤醒阻塞等待方。回执表超 _TOUCH_ACK_MAX 裁剪最旧。"""
    aid = str(aid)
    with _touch_lock:
        _touch_acks[aid] = bool(ok)
        if len(_touch_acks) > _TOUCH_ACK_MAX:
            for k in list(_touch_acks.keys())[:len(_touch_acks) - _TOUCH_ACK_MAX]:
                _touch_acks.pop(k, None)
        ev = _touch_waiters.pop(aid, None)
    if ev is not None:
        ev.set()


def _do_touch(args):
    """校验参数 → 组装动作入队 → 阻塞等 /actions/ack 回执（≤5s，Event 不忙等）。

    ref 解析（additive）：A 点 ref1 优先查 _node_registry（TTL 内）取 center，否则 x1/y1；
    B 点（仅 swipe）ref2 优先取 center，否则 x2/y2；允许 A 像素 + B 组件混用。
    ref 未命中/过期/缺 center → ok:false，不入队、不伪造完成。
    """
    action = str(args.get("action", "")).strip()
    if action not in ("tap", "swipe", "long_press"):
        return {"ok": False, "error": "action 必须是 tap|swipe|long_press"}
    # A 点：ref1 优先，否则像素 x1/y1
    ref1 = args.get("ref1")
    if ref1 is not None and str(ref1).strip() != "":
        pt = _node_center(ref1)
        if pt is None:
            return {"ok": False,
                    "error": "ref1/ref2 对应控件不存在或已过期，请重新 screen_nodes"}
        x1, y1 = pt
    else:
        try:
            x1 = float(args.get("x1"))
            y1 = float(args.get("y1"))
        except (TypeError, ValueError):
            return {"ok": False, "error": "x1/y1 必须为数值"}
    x2 = y2 = None
    if action == "swipe":
        # B 点：ref2 优先，否则像素 x2/y2（允许与 A 点混用）
        ref2 = args.get("ref2")
        if ref2 is not None and str(ref2).strip() != "":
            pt = _node_center(ref2)
            if pt is None:
                return {"ok": False,
                        "error": "ref1/ref2 对应控件不存在或已过期，请重新 screen_nodes"}
            x2, y2 = pt
        else:
            try:
                x2 = float(args.get("x2"))
                y2 = float(args.get("y2"))
            except (TypeError, ValueError):
                return {"ok": False, "error": "swipe 需提供数值 x2/y2"}
    # 时长：显式 duration_ms 优先；swipe 未给时长但给了 speed 则映射；再退回默认值
    if "duration_ms" in args and args.get("duration_ms") not in (None, ""):
        try:
            duration_ms = int(args.get("duration_ms"))
        except (TypeError, ValueError):
            return {"ok": False, "error": "duration_ms 必须为整数"}
    else:
        speed = args.get("speed")
        if action == "swipe" and speed in _SPEED_MS:
            duration_ms = _SPEED_MS[speed]
        else:
            duration_ms = {"tap": 16, "swipe": 300, "long_press": 600}[action]
    body = {"action": action, "x1": x1, "y1": y1,
            "x2": x2, "y2": y2, "duration_ms": duration_ms}
    aid = _enqueue_touch(body)
    ev = None
    with _touch_lock:
        ev = _touch_waiters.get(aid)
    ok = False
    if ev is not None:
        ok = ev.wait(_TOUCH_TIMEOUT_S)   # 阻塞等待唤醒或超时，不忙等
    if ok:
        with _touch_lock:
            ack = _touch_acks.get(aid)
        if ack is True:
            return {"ok": True, "action_id": aid, "executed": True,
                    "action": action, "duration_ms": duration_ms}
    return {"ok": False, "error": "触摸执行超时或无障碍未连接"}


# ---- screen_nodes：读屏控件树（消费式请求队列 + per-request Event + 注册表）----

def _node_center(ref):
    """ref → (x, y)：查注册表（TTL 内）取控件中心点；未命中/过期/缺 center 返回 None。"""
    if ref is None:
        return None
    try:
        key = int(ref)
    except (TypeError, ValueError):
        return None
    with _nodes_lock:
        ts = _node_registry.get("ts", 0.0)
        node = _node_registry.get("nodes", {}).get(key)
    if not node or (time.time() - float(ts or 0.0)) > _NODE_TTL_S:
        return None
    c = node.get("center")
    if not isinstance(c, (list, tuple)) or len(c) < 2:
        return None
    try:
        return (float(c[0]), float(c[1]))
    except (TypeError, ValueError):
        return None


def _do_screen_nodes(args):
    """入队一次节点查询 → 阻塞等 Android 无障碍回传（≤3s）→ 刷新注册表并返回节点。

    超时/无结果返回 {"ok": False, "error": ...}，不外抛（外层仍是 ok:true 的工具调用结果）。
    """
    global _nodes_seq
    try:
        max_nodes = int(args.get("max_nodes", 60))
    except (TypeError, ValueError):
        max_nodes = 60
    if max_nodes < 1:
        max_nodes = 1
    if max_nodes > _NODES_MAX:
        max_nodes = _NODES_MAX
    with _nodes_lock:
        _nodes_seq += 1
        rid = "n%d" % _nodes_seq
        if len(_nodes_requests) >= 32:
            del _nodes_requests[:len(_nodes_requests) - 31]
        _nodes_requests.append({"id": rid, "max_nodes": max_nodes})
        ev = threading.Event()
        _nodes_waiters[rid] = ev
    try:
        ev.wait(_NODES_TIMEOUT_S)   # 阻塞等待唤醒或超时，不忙等
        with _nodes_lock:
            res = _nodes_results.pop(rid, None)
        if not res or res.get("ok") is not True or not isinstance(res.get("nodes"), list):
            return {"ok": False, "error": "读取当前屏幕超时或无障碍未连接"}
        nodes = []
        reg = {}
        for n in res["nodes"][:_NODES_MAX]:
            if not isinstance(n, dict) or "ref" not in n:
                continue
            try:
                ref = int(n.get("ref"))
            except (TypeError, ValueError):
                continue
            item = {"ref": ref}
            for k in ("center", "bounds", "type", "text", "clickable"):
                if k in n:
                    item[k] = n.get(k)
            nodes.append(item)
            reg[ref] = item
        with _nodes_lock:
            _node_registry["ts"] = time.time()
            _node_registry["nodes"] = reg
        return {"ok": True, "node_count": len(nodes), "nodes": nodes,
                "ref_hint": "可用 ref1/ref2 传给 touch 取控件中心点"}
    except Exception as exc:
        return {"ok": False, "error": f"{type(exc).__name__}: {exc}"}
    finally:
        with _nodes_lock:
            _nodes_waiters.pop(rid, None)
            _nodes_results.pop(rid, None)


def _poll_node_requests():
    """消费式：取出并清空全部待执行节点查询请求（取走即删）。"""
    with _nodes_lock:
        rows = list(_nodes_requests)
        del _nodes_requests[:]
    return {"ok": True, "requests": rows}


def _submit_node_result(body):
    """Android 回传 {id, ok, nodes}：写结果 + 唤醒 _do_screen_nodes 的阻塞等待。"""
    rid = str((body or {}).get("id", ""))
    ok = bool((body or {}).get("ok", False))
    nodes = (body or {}).get("nodes")
    if ok and isinstance(nodes, list):
        res = {"ok": True, "nodes": nodes}
    else:
        res = {"ok": False, "nodes": []}
    with _nodes_lock:
        _nodes_results[rid] = res
        if len(_nodes_results) > _NODES_RESULT_MAX:
            for k in list(_nodes_results.keys())[:len(_nodes_results) - _NODES_RESULT_MAX]:
                _nodes_results.pop(k, None)
        ev = _nodes_waiters.get(rid)
    if ev is not None:
        ev.set()
    return {"ok": True}


def _call_tool(name, args):
    args = args if isinstance(args, dict) else {}
    fw = _load_fw()
    # 宽松开局：AI 第一次调用框架相关工具即标记「已开局」，不再死等 0.png 第1轮
    # 模板命中并确认字消失。标记幂等，之后一直维持到结算；再来一局回卷后可再标。
    # touch / screen_nodes 是无障碍手势与控件树，不承载框架识别，不算开局。
    if name not in ("touch", "screen_nodes"):
        try:
            fw.mark_session_started(source=name)
        except Exception as exc:
            _remember_passive_error("mark_session_started 失败", exc)
    if name == "snapshot":
        page = args.get("page")
        return fw.snapshot(page=page) if page not in (None, "") else fw.snapshot()
    if name == "read":
        return fw.read(str(args.get("name", "")))
    if name == "click":
        return fw.click(str(args.get("name", "")))
    if name == "input_text":
        return fw.input_text(str(args.get("name", "")), str(args.get("text", "")))
    if name == "bid_price":
        price = args.get("price", 0)
        try:
            price = int(price)
        except Exception:
            pass
        return fw.bid_price(price, reset=bool(args.get("reset", False)))
    if name == "confirm_bid":
        return fw.confirm_bid()
    if name == "give_up_bid":
        return fw.give_up_bid()
    if name == "info_cards":
        return fw.info_cards()
    if name == "info_decide":
        return fw.info_decide(int(args.get("card", 1)), str(args.get("decision", "confirm")))
    if name == "open_bid_history":
        return fw.open_bid_history()
    if name == "inspect_cell":
        return fw.inspect_cell(int(args.get("y", 0)), int(args.get("x", 0)))
    if name == "read_grid_count":
        return fw.read_grid_count()
    if name == "grid_cells":
        return fw.grid_cells()
    if name == "view_intel_history":
        return fw.view_intel_history()
    if name == "check_intel_now":
        return fw.check_intel_now()
    if name == "screenshot":
        return _do_screenshot(args)
    if name == "touch":
        return _do_touch(args)
    if name == "screen_nodes":
        return _do_screen_nodes(args)
    if name == "read_map":
        return _do_read_map(args)
    if name == "framework_state":
        return _do_framework_state(args)
    raise ValueError("未知工具或该工具不能直接执行：" + str(name))


def _run_monitor_task(task_id, tool, args):
    try:
        res = _call_tool(tool, args)
        entry = {"status": "done", "result": res, "updated": time.time()}
    except Exception as exc:
        entry = {"status": "error", "error": f"{type(exc).__name__}: {exc}", "updated": time.time()}
    with _monitor_lock:
        m = _monitors.get(task_id)
        if m is not None:
            m.update(entry)


def _start_monitor(args):
    global _monitor_seq
    tool_name = str(args.get("tool", "")).strip()
    if not tool_name or tool_name in ("start_monitor", "check_monitor", "web_search"):
        raise ValueError("start_monitor 需要可后台执行的工具名")
    sub_args = args.get("args")
    if isinstance(sub_args, str):
        try:
            sub_args = json.loads(sub_args)
        except Exception:
            sub_args = {}
    if not isinstance(sub_args, dict):
        sub_args = {}
    with _monitor_lock:
        _monitor_seq += 1
        task_id = f"mon_{int(time.time() * 1000)}_{_monitor_seq}"
        _monitors[task_id] = {"status": "running", "tool": tool_name, "args": sub_args,
                              "note": args.get("note", ""), "created": time.time(), "updated": time.time()}
    t = threading.Thread(target=_run_monitor_task, args=(task_id, tool_name, sub_args), daemon=True)
    t.start()
    return {"ok": True, "status": "running", "task_id": task_id, "tool": tool_name, "note": args.get("note", "")}


def _check_monitor(args):
    task_id = str(args.get("task_id", "")).strip()
    with _monitor_lock:
        m = _monitors.get(task_id)
        if m is None:
            return {"ok": False, "status": "error", "error": "未找到后台任务：" + task_id}
        out = {"ok": True, "task_id": task_id}
        out.update(m)
        return out


# ---- 联网搜索：移植 Eslamasabry/opencode-mobile-next 的 WebSearch 适配 ----
# 协议：GET /api/websearch/provider 发现 provider；POST /api/websearch {query, providerID}。
# 客户端只负责 provider 选择、响应边界校验和固定错误分类，不抓网页、不内置自写爬虫。
_WS_CONTROL_RE = re.compile(r"[\x00-\x1f\x7f]")
_WS_MAX_QUERY = 1000
_WS_MAX_RESULTS = 100
_WS_DISPLAY_RESULTS = 8
_WS_CONTENT_LIMIT = 1200


def _ws_service_candidates():
    """返回本机 OpenCode 服务的 (base, password) 候选；密码只留在内存，不记录也不输出。"""
    env_base = os.environ.get("OPENCODE_SERVER_URL", "").strip().rstrip("/")
    env_pw = os.environ.get("OPENCODE_SERVER_PASSWORD", "")
    state_dir = os.environ.get("XDG_STATE_HOME") or os.path.expanduser("~/.local/state")
    svc = {}
    try:
        with open(os.path.join(state_dir, "opencode", "service.json"), "r", encoding="utf-8") as f:
            svc = json.load(f)
    except Exception:
        svc = {}
    svc_base = str(svc.get("url") or "").strip().rstrip("/")
    svc_pw = str(svc.get("password") or "")
    candidates = []
    for base in (env_base, "http://127.0.0.1:4098", svc_base):
        if base and base not in candidates:
            candidates.append(base)
    pairs = []
    seen = set()
    for base in candidates:
        for pw in (env_pw, svc_pw):
            if not pw:
                continue
            key = (base, pw)
            if key not in seen:
                seen.add(key)
                pairs.append(key)
    return pairs


def _ws_http(base, password, method, path, payload=None, timeout=15):
    data = None
    if payload is not None:
        data = json.dumps(payload, ensure_ascii=False).encode("utf-8")
    token = base64.b64encode(("opencode:" + password).encode("utf-8")).decode("ascii")
    req = urllib.request.Request(base + path, data=data, method=method, headers={
        "Authorization": "Basic " + token,
        "Accept": "application/json",
        "Content-Type": "application/json",
        "User-Agent": "EggyAuctionking-Tools/2.0",
    })
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            code = resp.getcode()
            raw = resp.read()
    except urllib.error.HTTPError as exc:
        try:
            exc.read()
        except Exception:
            pass
        return exc.code, None
    except Exception:
        return None, None
    if not (200 <= code < 300):
        return code, None
    try:
        return code, json.loads(raw.decode("utf-8"))
    except Exception:
        return code, "malformed"


def _ws_providers(root):
    if not isinstance(root, dict):
        return None
    data = root.get("data")
    if not isinstance(data, list) or len(data) > 100:
        return None
    out = []
    seen = set()
    for item in data:
        if not isinstance(item, dict):
            return None
        pid, name = item.get("id"), item.get("name")
        if not isinstance(pid, str) or not isinstance(name, str):
            return None
        if not pid.strip() or len(pid) > 200 or not name.strip() or len(name) > 200:
            return None
        if pid in seen or _WS_CONTROL_RE.search(pid + name):
            return None
        seen.add(pid)
        out.append({"id": pid, "name": name})
    return out


def _ws_discover():
    last_code = None
    for base, pw in _ws_service_candidates():
        code, root = _ws_http(base, pw, "GET", "/api/websearch/provider", timeout=2.5)
        last_code = code
        if code == 200:
            providers = _ws_providers(root)
            if providers is not None:
                return base, pw, providers, None
    return None, None, None, ("auth" if last_code in (401, 403) else "unavailable")


def _ws_location_ok(root):
    loc = root.get("location") if isinstance(root, dict) else None
    if not isinstance(loc, dict):
        return False
    directory = loc.get("directory")
    return isinstance(directory, str) and bool(directory)


def _ws_optional_text(value):
    if value is None:
        return True, None
    if isinstance(value, str):
        return True, value
    return False, None


def _ws_valid_url(url):
    if not isinstance(url, str) or len(url) > 8192 or _WS_CONTROL_RE.search(url):
        return False
    try:
        parsed = urllib.parse.urlsplit(url)
        host = parsed.hostname
    except Exception:
        return False
    if parsed.scheme not in ("http", "https") or not host:
        return False
    return parsed.username is None and parsed.password is None


def _ws_parse_response(root, provider_id):
    if not _ws_location_ok(root):
        return None
    data = root.get("data")
    if not isinstance(data, dict) or data.get("providerID") != provider_id:
        return None
    rows = data.get("results")
    if not isinstance(rows, list) or len(rows) > _WS_MAX_RESULTS:
        return None
    results = []
    for item in rows:
        if not isinstance(item, dict):
            return None
        url = item.get("url")
        if not _ws_valid_url(url):
            return None
        ok, title = _ws_optional_text(item.get("title"))
        if not ok:
            return None
        ok, content = _ws_optional_text(item.get("content"))
        if not ok:
            return None
        if len(title or "") > 10000 or len(content or "") > 100000:
            return None
        tm = item.get("time")
        if not isinstance(tm, dict):
            return None
        published = tm.get("published")
        if published is not None:
            if isinstance(published, bool) or not isinstance(published, (int, float)):
                return None
            if published != published or published in (float("inf"), float("-inf")):
                return None
        row = {
            "title": title if title and title.strip() else url,
            "url": url,
            "content": content or "",
        }
        if published is not None:
            row["published"] = published
        results.append(row)
    return results


def _web_search(args):
    if not isinstance(args, dict):
        args = {}
    # AiTools 走 /web_search 时发送 {"name":"web_search","arguments":{"query":...}}；
    # 兼容直接 {"query":...} 和 {"args":{...}}。
    if isinstance(args.get("arguments"), dict):
        args = args["arguments"]
    elif isinstance(args.get("args"), dict) and not args.get("query"):
        args = args["args"]
    query = str(args.get("query", "") or "").strip()
    if not query or len(query) > _WS_MAX_QUERY:
        return {"ok": False, "error": "请输入 1–1000 个字符的搜索关键词"}

    base, pw, providers, err = _ws_discover()
    if base is None:
        if err == "auth":
            return {"ok": False, "error": "联网搜索连接认证失败，请检查 OpenCode 服务连接"}
        return {"ok": False, "error": "联网搜索不可用：未发现 OpenCode2 服务或服务端未配置搜索 provider"}
    if not providers:
        return {"ok": False, "error": "联网搜索不可用：服务端尚未配置任何搜索 provider"}

    wanted = str(args.get("provider") or args.get("providerID") or "").strip()
    chosen = None
    if wanted:
        for provider in providers:
            if provider["id"] == wanted or provider["name"].lower() == wanted.lower():
                chosen = provider
                break
        if chosen is None:
            available = "、".join(p["id"] for p in providers)
            return {"ok": False, "error": "未知搜索 provider：" + wanted + "；可用：" + available}
    else:
        for provider in providers:
            if provider["id"] == "exa":
                chosen = provider
                break
        if chosen is None:
            chosen = providers[0]

    code, root = _ws_http(
        base, pw, "POST", "/api/websearch",
        {"query": query, "providerID": chosen["id"]}, timeout=18,
    )
    if code is None:
        return {"ok": False, "error": "联网搜索请求超时或无法连接"}
    if code in (401, 403):
        return {"ok": False, "error": "联网搜索连接认证失败，请检查 OpenCode 服务连接"}
    if code in (404, 503):
        # 预览桥路径本身没有配置搜索 provider；正式包走 Android 原生 DuckDuckGo 实现
        # （AiNativeTools.webSearch）。保留这个降级出口，只把开发期"暂不可用"的
        # 含糊说法改成能定位分派路径的实话。
        return {"ok": False, "error": "预览桥未配置搜索 provider；正式包请使用原生联网搜索实现"}
    if not (200 <= code < 300):
        return {"ok": False, "error": "联网搜索请求失败（HTTP " + str(code) + "）"}
    results = _ws_parse_response(root, chosen["id"])
    if results is None:
        return {"ok": False, "error": "联网搜索返回了无法解析的数据"}

    out = []
    for row in results[:_WS_DISPLAY_RESULTS]:
        item = {
            "title": row["title"][:300],
            "url": row["url"],
            "content": row["content"][:_WS_CONTENT_LIMIT],
        }
        if "published" in row:
            item["published"] = row["published"]
        out.append(item)
    return {
        "ok": True,
        "query": query,
        "provider": chosen["id"],
        "provider_name": chosen["name"],
        "source": chosen["name"],
        "results": out,
    }


def _brief_grid_result(result, limit=600):
    """把 grid_last_query 的 result 压成短摘要，避免整包塞进事件。"""
    if isinstance(result, dict):
        keys = ("ok", "round_no", "count", "cells", "grid", "error", "note")
        brief = {}
        for k in keys:
            if k not in result:
                continue
            v = result[k]
            if v in (None, "", {}):
                continue
            if isinstance(v, (dict, list)):
                s = json.dumps(v, ensure_ascii=False, default=str)
                brief[k] = s[:200] + ("…" if len(s) > 200 else "")
            else:
                brief[k] = v
        if not brief:
            brief = {"keys": list(result)[:8]}
    elif isinstance(result, list):
        brief = {"count": len(result)}
    elif result is None:
        brief = {}
    else:
        brief = {"value": result}
    try:
        s = json.dumps(brief, ensure_ascii=False, default=str)
    except Exception:
        s = str(brief)
    return s[:limit] + ("…（已截断）" if len(s) > limit else "")


def _intel_records_snapshot(fw=None):
    """安全取 intel_memory.records（永远返回 list，异常不外抛）。"""
    try:
        f = fw if fw is not None else _fw
        mem = getattr(f, "intel_memory", None)
        rows = getattr(mem, "records", None) if mem is not None else None
        return list(rows) if isinstance(rows, list) else []
    except Exception:
        return []


def _record_index(rec, fallback=0):
    """取记录真实 index：index → record_index → 传入的回退值。"""
    if isinstance(rec, dict):
        for key in ("index", "record_index"):
            val = rec.get(key)
            if isinstance(val, int):
                return val
    return fallback


def _drive_intel_memory(fw):
    """框架 push_frame 未驱动 intel_memory.tick()，这里补上；index 变化且有新记录才推事件。

    游标用 records[-1]["index"]（框架 _next_index 单调递增，clear() 清局不重置），
    不用 len(records)：清局后长度回落会让「长度变大」判据长期为假而整局丢事件。
    """
    global _last_intel_index
    mem = getattr(fw, "intel_memory", None)
    if mem is None:
        return
    try:
        before_rows = _intel_records_snapshot(fw)
        before_idx = _record_index(before_rows[-1]) if before_rows else None
        first = _last_intel_index is None
        if first:
            # 首次只建游标：进程启动前已有的历史记录不是本轮新事件
            _last_intel_index = before_idx if before_idx is not None else len(before_rows)
            mem.tick()
            return
        mem.tick()
        after_rows = _intel_records_snapshot(fw)
        if not after_rows:
            # 清局（round_watch「再来一局」调 clear()）：records 清空，游标不动，
            # 因 index 单调，后续重新增长仍能被 index 变化检出
            return
        cur_idx = _record_index(after_rows[-1], fallback=len(after_rows))
        if cur_idx != _last_intel_index:
            _last_intel_index = cur_idx
            last = after_rows[-1] if isinstance(after_rows[-1], dict) else {}
            text = last.get("text")
            _emit_passive(
                "intel_revealed",
                "新情报已揭晓并记入累积历史",
                text=(str(text) if text else ""),
                record_index=cur_idx,
                record_total=len(after_rows),
            )
    except Exception as exc:
        _remember_passive_error("intel_memory.tick() 驱动失败", exc)


def _drive_grid_query_cursor(fw):
    """格子自动查询已完成的结果由 grid_last_query 暴露；query_ts 与上次不同即推事件。

    不调 grid_trigger_tick / grid_query_now，不重跑任何查询，不碰 SETTLE_S 时机。
    query_ts 存在两种时钟口径（GridQueryHistory 墙钟 epoch 秒、GridTriggerHub
    monotonic 秒），故只做判等、不做大小比较：首次见到任何 ts 只建游标不推事件，
    之后 ts 变化（含墙钟→monotonic 的来源切换）都推事件，避免永久吞事件。
    """
    global _last_grid_query_ts
    try:
        q = fw.grid_last_query() if fw is not None else None
    except Exception as exc:
        _remember_passive_error("grid_last_query() 读取失败", exc)
        return
    if not isinstance(q, dict):
        return
    ts = q.get("query_ts")
    if not isinstance(ts, (int, float)):
        return
    if _last_grid_query_ts is None:
        # 首次见到任何 query_ts：无论是历史结果还是新结果，一律只建游标
        _last_grid_query_ts = ts
        return
    if ts == _last_grid_query_ts:
        return
    _last_grid_query_ts = ts
    try:
        _emit_passive(
            "grid_queried",
            "格子自动查询已完成，结果已覆盖本轮历史",
            round_no=q.get("round_no"),
            ok=bool(q.get("ok")),
            source=q.get("source"),
            query_ts=ts,
            result_summary=_brief_grid_result(q.get("result")),
            triggers=q.get("triggers") if isinstance(q.get("triggers"), list) else [],
        )
    except Exception as exc:
        _remember_passive_error("grid_queried 事件组装失败", exc)


def _drive_char_skill(fw):
    """角色技能情报弹窗：出现/消失边沿推被动事件。

    框架为这页写了 read_character_skill / intel_popup_state / _intel_gate /
    VisualTriggerMonitor 的 char_skill 信号，还有两张模板和 3.4.png#green#1 绿框，
    但产出只进内部状态与门控，既不进 _call_tool 分派、也不推事件——
    AI 完全看不到那张「角色卡」图片的意义。这里按出现沿/消失沿补上通道。
    """
    global _char_skill_seen
    try:
        vis = fw.visual.char_skill_visible(fw.latest_frame())
    except Exception as exc:
        _remember_passive_error("char_skill 探测失败", exc)
        return
    visible = bool(vis.get("visible"))
    if visible == _char_skill_seen:
        return
    _char_skill_seen = visible
    cs = fw.registry.by_name("角色技能情报")
    box = cs[0].box.as_list() if cs else [358, 249, 921, 386]
    _emit_passive(
        "char_skill",
        "角色技能情报弹窗已出现" if visible else "角色技能情报弹窗已消失",
        visible=visible,
        box=box,
        signal="【角色技能】",
        whole_score=(vis.get("whole") or {}).get("score"),
        band_score=(vis.get("band") or {}).get("score"),
    )


def _push_frame(args):
    try:
        from PIL import Image
        data = args.get("image_base64")
        if data:
            if "," in data[:80] and data.strip().startswith("data:"):
                data = data.split(",", 1)[1]
            raw = base64.b64decode(data)
            img = Image.open(io.BytesIO(raw)).convert("RGB")
        elif args.get("path") and os.path.isfile(args["path"]):
            img = Image.open(args["path"]).convert("RGB")
        else:
            return {"ok": False, "error": "缺少 image_base64 或 path"}
        fw = _load_fw()
        fw.push_frame(img)
        # ---- 工具层被动源胶水：任何异常只记 _passive_error，不得让 /frame 失败 ----
        _drive_intel_memory(fw)
        _drive_grid_query_cursor(fw)
        _drive_char_skill(fw)
        return {"ok": True, "pushed": True}
    except Exception as exc:
        return {"ok": False, "error": f"{type(exc).__name__}: {exc}"}


def _normalize_result(res):
    """把 _call_tool 的任意返回统一成 dict。

    click / input_text / give_up_bid 等走 Framework.execute()，返回的是
    ActionResult dataclass；_dumps(default=str) 会把它变成 "ActionResult(ok=False, ...)"
    字符串，且 _dispatch_tool 对非 dict 一律判 ok=True —— 底层伪造执行成功、
    AI 拿到的还是不可读的 Python repr。这次从分派层统一收口。
    """
    if isinstance(res, dict):
        return res
    if res is None:
        return {"ok": True, "result": None}
    to_dict = getattr(res, "to_dict", None)
    if callable(to_dict):
        try:
            d = to_dict()
            if isinstance(d, dict):
                return d
        except Exception:
            pass
    import dataclasses
    if dataclasses.is_dataclass(res):
        try:
            return dataclasses.asdict(res)
        except Exception:
            pass
    ok = getattr(res, "ok", None)
    return {"ok": bool(ok) if isinstance(ok, bool) else True, "result": str(res)}


def _do_framework_state(args):
    """框架内部状态的唯一 AI 入口（只读）。

    框架写了大量"每帧匹配出来的状态"，但此前没有一个工具能读到：
    read_character_skill / intel_popup_state / occlusion_state / grid_visual_trigger_state /
    grid_trigger_state / round_watcher_state / button_states / template_boxes /
    bid_keyboard / panel_buttons / bid_input_state 全都不在 _call_tool 分派里，
    也不推任何被动事件。AI 只能调 read/snapshot 看 OCR 文字，等于用不了框架。
    这里只做只读汇总，不 push_frame、不登记触发、不改历史。
    """
    fw = _load_fw()
    section = str(args.get("section") or "all").strip()
    out = {"ok": True, "section": section, "states": {}}

    def put(key, fn):
        try:
            v = fn()
            out["states"][key] = v
        except Exception as exc:
            out["states"][key] = {"ok": False, "error": f"{type(exc).__name__}: {exc}"}

    probes = {
        "character_skill": lambda: fw.read_character_skill(),
        "intel_popup": lambda: fw.intel_popup_state(),
        "occlusion": lambda: fw.occlusion_state(),
        "visual_trigger": lambda: fw.grid_visual_trigger_state(),
        "grid_trigger": lambda: fw.grid_trigger_state(),
        "round_watcher": lambda: fw.round_watcher_state(),
        "button_states": lambda: __import__("imagequant.button_state", fromlist=["button_states"]).button_states(fw),
        "template_boxes": lambda: fw.template_boxes(),
        "bid_keyboard": lambda: fw.bid_keyboard(),
        "panel_buttons": lambda: fw.panel_buttons(),
        "bid_input_state": lambda: fw.bid_input_state(),
        "grid_last_query": lambda: fw.grid_last_query(),
        "manifest": lambda: fw.registry.manifest(),
    }
    if section != "all":
        if section not in probes:
            return {"ok": False, "error": "未知状态段：" + section,
                    "available": sorted(probes)}
        put(section, probes[section])
    else:
        for k, fn in probes.items():
            put(k, fn)
    return out


def _dispatch_tool(name, args):
    if name == "start_monitor":
        return _start_monitor(args)
    if name == "check_monitor":
        return _check_monitor(args)
    if name == "web_search":
        return _web_search(args)
    try:
        res = _normalize_result(_call_tool(name, args))
        # 根 ok 必须反映内层结果的真实成败。以前无条件 {"ok": True, "result": res}，
        # 而 Framework / _do_screenshot / _do_touch 等会返回 {"ok": False, "error": ...}，
        # 外层 ok=True 就把内层失败盖住了——这是底层代码伪造工具执行成功，不是模型的问题。
        # HTTP /tool、monitor、任何不解包的调用方都只看根 ok，所以从这一层就如实透传。
        ok = bool(res.get("ok", True))
        out = {"ok": ok, "tool": name, "result": res}
        if not ok and res.get("error"):
            out["error"] = str(res["error"])
        return out
    except Exception as exc:
        return {"ok": False, "tool": name, "error": f"{type(exc).__name__}: {exc}"}


class Handler(BaseHTTPRequestHandler):
    server_version = "EggyTools/1.0"

    def log_message(self, fmt, *a):
        sys.stderr.write("[tools] " + (fmt % a) + "\n")

    def _send(self, obj, code=200):
        body = json.dumps(obj, ensure_ascii=False, default=str).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        try:
            self.wfile.write(body)
        except Exception:
            pass

    def _body(self):
        try:
            n = int(self.headers.get("Content-Length", "0") or "0")
        except Exception:
            n = 0
        if n <= 0:
            return {}
        raw = self.rfile.read(min(n, 32 * 1024 * 1024))
        try:
            obj = json.loads(raw.decode("utf-8"))
            return obj if isinstance(obj, dict) else {}
        except Exception:
            return {}

    def do_GET(self):
        if self.path.startswith("/health"):
            self._send(_status())
        else:
            self._send({"ok": False, "error": "not found"}, 404)

    def do_POST(self):
        body = self._body()
        try:
            if self.path.startswith("/tool"):
                name = str(body.get("name", "")).strip()
                args = body.get("arguments", body.get("args", {}))
                if not name:
                    self._send({"ok": False, "error": "缺少工具名"}, 400)
                    return
                self._send(_dispatch_tool(name, args))
            elif self.path.startswith("/web_search"):
                self._send(_web_search(body))
            elif self.path.startswith("/monitor/check"):
                self._send(_check_monitor(body))
            elif self.path.startswith("/frame"):
                self._send(_push_frame(body))
            elif self.path.startswith("/events/poll"):
                self._send(_poll_events(body.get("after", 0)))
            elif self.path.startswith("/actions/poll"):
                # 消费式：取走并清空待执行触摸动作
                self._send({"ok": True, "actions": _poll_touches()})
            elif self.path.startswith("/actions/ack"):
                # {id, ok}：写回执并唤醒 _do_touch 的阻塞等待
                _ack_touch(body.get("id", ""), body.get("ok", False))
                self._send({"ok": True})
            elif self.path.startswith("/screen/nodes/poll"):
                # 消费式：Android 无障碍端取走并清空待执行节点查询请求
                self._send(_poll_node_requests())
            elif self.path.startswith("/screen/nodes/result"):
                # {id, ok, nodes}：写结果并唤醒 _do_screen_nodes 的阻塞等待
                self._send(_submit_node_result(body))
            else:
                self._send({"ok": False, "error": "not found"}, 404)
        except Exception as exc:
            self._send({"ok": False, "error": f"{type(exc).__name__}: {exc}", "trace": traceback.format_exc()[-400:]}, 500)


def main():
    _status()
    srv = ThreadingHTTPServer((BIND, PORT), Handler)
    print(f"EggyAuctionking tools bridge: http://{BIND}:{PORT}", flush=True)
    srv.serve_forever()


if __name__ == "__main__":
    main()
