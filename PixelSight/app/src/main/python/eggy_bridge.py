# -*- coding: utf-8 -*-
"""正式包内嵌 Python 识图引擎入口（Chaquopy 进程内调用，不经过本地端口）。

Java 侧 AiPython 通过反射拿到本模块，调用：
  configure(archive_path)       设置素材包路径并预热框架
  call_tool(name, args_json)    执行识图类工具，返回 JSON 字符串
  push_frame_jpeg_b64(b64)     接收录屏服务送来的 base64 JPEG 帧，返回 JSON 字符串
  push_frame_jpeg(data)         兼容 bytes/base64 字符串的推帧入口
  poll_events(after_seq)        拉取被动事件（情报卡 / 对局起止 / 自动查询），返回 JSON 字符串
  poll_actions()                消费式取出框架动作队列（点击/输入指令），供 Java 落地成手势
  status()                      探活
"""
from __future__ import annotations

import json
import os
import threading
import traceback

import tools_server as _ts

_LOCK = threading.RLock()
# 逐帧模板匹配是持续通道（每帧都要跑），不能与工具调用/被动事件轮询共用一把锁：
# 匹配耗时接近或超过帧间隔时，_LOCK 几乎一直被帧持有，call_tool 与 poll_events
# 会长期拿不到锁 —— 表现为"框架在跑但 AI 永远调不动工具、被动事件永远推不出去"。
_FRAME_LOCK = threading.RLock()
_CONFIGURED = False


def _dumps(obj):
    return json.dumps(obj, ensure_ascii=False, default=str)


def _ensure_assets(archive_path):
    """保证 imagequant 包内的 assets 是真实文件。

    Chaquopy 的 extractPackages 通常已把整个包解压；但部分版本/构建下只有 .py
    落到真实文件系统，gameplay.py 等模块在 import 时就要 open('assets/gameplay/...')，
    会直接 FileNotFoundError 让框架起不来。素材包里带了全套 assets，这里补解压一次。
    """
    try:
        import imagequant
        base = os.path.dirname(os.path.abspath(imagequant.__file__))
        target = os.path.join(base, "assets")
        probe = os.path.join(target, "gameplay", "枚举与转移表_还原.md")
        if os.path.isfile(probe):
            return True
        import zipfile
        os.makedirs(target, exist_ok=True)
        with zipfile.ZipFile(str(archive_path)) as z:
            for n in z.namelist():
                if n.startswith("imagequant/assets/") and not n.endswith("/"):
                    out = os.path.join(target, n[len("imagequant/assets/"):])
                    os.makedirs(os.path.dirname(out), exist_ok=True)
                    with open(out, "wb") as f:
                        f.write(z.read(n))
        return os.path.isfile(probe)
    except Exception as exc:
        return "%s: %s" % (type(exc).__name__, exc)


def configure(archive_path=None):
    """初始化素材包路径。archive_path 由 Java 侧从 APK assets 复制到私有目录。"""
    global _CONFIGURED
    try:
        if archive_path:
            p = str(archive_path)
            if os.path.isfile(p):
                os.environ["IMAGEQUANT_ARCHIVE"] = p
                # 显式注入真实文件路径：tools_server._find_archive 不再靠 __file__
                # 去 listdir Chaquopy 的 AssetFinder 虚拟目录（那里会抛 FileNotFoundError）。
                _ts.IMAGEQUANT_ARCHIVE = p
        assets_ok = _ensure_assets(p) if (archive_path and os.path.isfile(str(archive_path))) else "no archive"
        with _LOCK:
            try:
                _ts._load_fw()
            except Exception as exc:
                return _dumps({"ok": False,
                               "error": "%s: %s" % (type(exc).__name__, exc),
                               "trace": traceback.format_exc()[-800:]})
        _CONFIGURED = True
        return _dumps({"ok": True, "archive": os.environ.get("IMAGEQUANT_ARCHIVE", ""),
                       "loaded": _ts._fw is not None, "error": _ts._fw_error,
                       "assets": assets_ok})
    except Exception as exc:
        return _dumps({"ok": False, "error": "%s: %s" % (type(exc).__name__, exc)})


def call_tool(name, args_json="{}"):
    try:
        try:
            args = json.loads(args_json or "{}")
        except Exception:
            args = {}
        if not isinstance(args, dict):
            args = {}
        with _LOCK:
            res = _ts._dispatch_tool(str(name), args)
        return _dumps(res)
    except Exception as exc:
        return _dumps({"ok": False, "tool": str(name),
                       "error": "%s: %s" % (type(exc).__name__, exc),
                       "trace": traceback.format_exc()[-600:]})


def push_frame_jpeg_b64(b64):
    """Java 侧以 base64 字符串传入 JPEG；避开 Chaquopy 对 byte[] 的转换差异。"""
    try:
        import base64 as _b64
        return push_frame_jpeg(_b64.b64decode(str(b64)))
    except Exception as exc:
        return _dumps({"ok": False, "error": "%s: %s" % (type(exc).__name__, exc)})


def push_frame_jpeg(data):
    try:
        from io import BytesIO
        from PIL import Image

        if isinstance(data, str):
            import base64 as _b64
            raw = _b64.b64decode(data)
        else:
            raw = bytes(data)
        if not raw:
            return '{"ok":false,"error":"empty frame"}'
        img = Image.open(BytesIO(raw)).convert("RGB")
        with _FRAME_LOCK:
            fw = _ts._load_fw()
            fw.push_frame(img)
            try:
                _ts._drive_intel_memory(fw)
            except Exception:
                pass
            try:
                _ts._drive_grid_query_cursor(fw)
            except Exception:
                pass
        return '{"ok":true}'
    except Exception as exc:
        return _dumps({"ok": False, "error": "%s: %s" % (type(exc).__name__, exc)})


def poll_events(after_seq=0):
    try:
        try:
            after = int(after_seq)
        except Exception:
            after = 0
        # _ts._poll_events 自带 _passive_lock，不必再拿 _LOCK/_FRAME_LOCK：
        # 被动事件必须能随时推给 AI，不能被逐帧匹配阻塞。
        res = _ts._poll_events(after)
        return _dumps(res)
    except Exception as exc:
        return _dumps({"ok": False, "error": "%s: %s" % (type(exc).__name__, exc)})


def poll_actions():
    """消费式取出 _ts._actions（Framework 的 ActionSink 落地队列），交给 Android 侧执行。

    Framework.execute() 只把 Action 递给 sink，不会自己点屏幕；预览桥时代这部分动作
    也只用于 /health 计数，正式包必须进程内取走并派发成无障碍手势，否则"点组件"是空的。
    """
    try:
        with _LOCK:
            rows = list(_ts._actions)
            del _ts._actions[:]
        return _dumps({"ok": True, "actions": rows})
    except Exception as exc:
        return _dumps({"ok": False, "error": "%s: %s" % (type(exc).__name__, exc)})


def status():
    try:
        with _LOCK:
            st = _ts._status()
        st["configured"] = _CONFIGURED
        return _dumps(st)
    except Exception as exc:
        return _dumps({"ok": False, "error": "%s: %s" % (type(exc).__name__, exc)})
