# -*- coding: utf-8 -*-
"""正式包内嵌 Python 识图引擎入口（Chaquopy 进程内调用，不经过本地端口）。

Java 侧 AiPython 通过反射拿到本模块，调用：
  configure(archive_path, py_root, files_dir, user_id)
                                设置素材包路径并预热框架（路径一律由 Java Context 给，
                                不假设任何 /data/user/<编号> 或 /data/data 前缀）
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
_OCR_BACKEND = None


def _dumps(obj):
    return json.dumps(obj, ensure_ascii=False, default=str)


def _ensure_assets(archive_path, py_root=None):
    """保证 pyroot/imagequant/assets 全套资产落盘；返回结构化诊断。

    框架模块一律按 `dirname(__file__)/assets` 读资源，而 finder 已把 __file__
    钉到 pyroot，所以这里只认 pyroot 这一个真值源，不再靠 import imagequant
    猜路径，也不再往 Chaquopy 的 AssetFinder 虚拟目录里写。
    """
    diag = {"ok": False, "assets": "", "count": 0}
    if not (py_root and os.path.isdir(str(py_root))):
        diag["error"] = "no pyroot"
        return diag
    target = os.path.join(os.path.abspath(str(py_root)), "imagequant", "assets")
    diag["assets"] = target
    probe = os.path.join(target, "gameplay", "枚举与转移表_还原.md")
    try:
        if not os.path.isfile(probe) and archive_path and os.path.isfile(str(archive_path)):
            import zipfile
            os.makedirs(target, exist_ok=True)
            with zipfile.ZipFile(str(archive_path)) as z:
                for n in z.namelist():
                    if n.startswith("imagequant/assets/") and not n.endswith("/"):
                        out = os.path.join(target, n[len("imagequant/assets/"):])
                        os.makedirs(os.path.dirname(out), exist_ok=True)
                        with open(out, "wb") as f:
                            f.write(z.read(n))
        diag["count"] = sum(len(fs) for _, _, fs in os.walk(target))
        diag["ok"] = os.path.isfile(probe)
        if not diag["ok"]:
            diag["error"] = "probe missing: " + probe
    except Exception as exc:
        diag["error"] = "%s: %s" % (type(exc).__name__, exc)
    return diag


class _JavaOcrBackend:
    """OCREngine.set_backend 用的 .read(ndarray)->str 适配器。

    框架 _read_text 给的是组件框裁下来的 RGB ndarray；这里编码成 PNG base64 交给
    Java 侧 ML Kit 中文识别。用 base64 字符串而不是 byte[]，避开 Chaquopy 对
    Java 数组的转换差异（与 push_frame_jpeg_b64 同一口径）。
    """

    def read(self, crop_rgb):
        if crop_rgb is None or getattr(crop_rgb, "size", 0) == 0:
            return ""
        import base64 as _b64
        import io
        from PIL import Image
        from com.pixelsight.ai import AiNativeOcr
        buf = io.BytesIO()
        Image.fromarray(crop_rgb).save(buf, format="PNG")
        payload = _b64.b64encode(buf.getvalue()).decode("ascii")
        return str(AiNativeOcr.readBase64(payload))


def install_ocr():
    """把 OCR 本体挂到框架。返回后端名或错误串，不抛异常拖垮 configure。"""
    global _OCR_BACKEND
    try:
        if _ts._fw is None:
            return "framework not loaded"
        if _OCR_BACKEND is None:
            _OCR_BACKEND = _JavaOcrBackend()
        _ts._fw.ocr.set_backend(_OCR_BACKEND)
        return "mlkit-text-recognition-chinese"
    except Exception as exc:
        return "%s: %s" % (type(exc).__name__, exc)


def _ensure_py_root(archive_path, py_root=None, files_dir=None):
    """保证存在一个真实文件系统目录，其下有 imagequant/ 全套 .py 与 assets/。

    Java 侧 ensurePyRoot() 在部分厂商/分身文件系统上会 rename/复制失败并返回 null，
    此时 configure 只剩单参、imagequant 落回 Chaquopy AssetFinder 的虚拟路径，
    所有 `dirname(__file__)/assets/...` 读取全部失效（"资产缺失/模板不可用"）。
    archive_path 本身就是私有目录里的真实 zip，Python 侧完全能自己解压兜底，
    不再把这件事的唯一成败压在 Java 那一侧。
    files_dir 由 Java 侧 Context.getFilesDir() 显式传入（官方口径：绝不硬编码
    /data/data 或 /data/user/0，系统按当前 userId 自动映射）；只有它没给到时才
    退回 dirname(archive_path) 这个次选推导。
    """
    import zipfile
    import shutil
    diag = {"pyroot": "", "origin": "", "files": 0, "base_source": ""}

    def usable(root):
        root = os.path.abspath(str(root))
        if not os.path.isfile(os.path.join(root, "imagequant", "__init__.py")):
            return False
        return os.path.isfile(os.path.join(root, "imagequant", "assets",
                                          "gameplay", "枚举与转移表_还原.md"))

    if py_root and usable(py_root):
        root = os.path.abspath(str(py_root))
        diag.update(pyroot=root, origin="java",
                    files=sum(len(fs) for _, _, fs in os.walk(
                        os.path.join(root, "imagequant"))))
        return root, diag
    if py_root:
        diag["origin"] = "java_unusable"
    else:
        diag["origin"] = "java_null"

    if not (archive_path and os.path.isfile(str(archive_path))):
        diag["error"] = "no archive to extract"
        return None, diag

    if files_dir and os.path.isdir(str(files_dir)):
        base = os.path.abspath(str(files_dir))
        diag["base_source"] = "context_files_dir"
    else:
        base = os.path.dirname(os.path.abspath(str(archive_path)))
        diag["base_source"] = "archive_dirname_fallback"
    diag["base"] = base
    root = os.path.join(base, "python_real_root")
    tmp = os.path.join(base, "python_real_root.tmp")
    try:
        if os.path.isdir(tmp):
            shutil.rmtree(tmp, ignore_errors=True)
        os.makedirs(tmp, exist_ok=True)
        with zipfile.ZipFile(str(archive_path)) as z:
            for n in z.namelist():
                if not n.startswith("imagequant/") or n.endswith("/"):
                    continue
                out = os.path.abspath(os.path.join(tmp, n))
                if not out.startswith(os.path.abspath(tmp) + os.sep):
                    continue                      # zip-slip
                os.makedirs(os.path.dirname(out), exist_ok=True)
                with open(out, "wb") as f:
                    f.write(z.read(n))
        check = os.path.join(tmp, "imagequant", "__init__.py")
        if not os.path.isfile(check):
            diag["error"] = "zip has no imagequant/__init__.py"
            return None, diag
        if os.path.isdir(root):
            shutil.rmtree(root, ignore_errors=True)
        try:
            os.rename(tmp, root)
        except OSError:
            shutil.copytree(tmp, root)
            shutil.rmtree(tmp, ignore_errors=True)
        if not usable(root):
            diag["error"] = "extracted pyroot assets incomplete"
            return None, diag
        diag.update(pyroot=root, origin="python_self_extract",
                    files=sum(len(fs) for _, _, fs in os.walk(
                        os.path.join(root, "imagequant"))))
        return root, diag
    except Exception as exc:
        diag["error"] = "%s: %s" % (type(exc).__name__, exc)
        return None, diag


def _install_real_package_finder(py_root):
    """把 imagequant.* 的加载钉到真实文件目录，绕开 Chaquopy AssetFinder 的虚拟层。

    extractPackages 在多用户/分身或某些构建下会让 Chaquopy 的 AssetFinder.__init__
    去 open() 一个并未落盘的 .py（FileNotFoundError: .../AssetFinder/tools/java/android/
    importer.py），整个 `import imagequant` 挂掉、框架永远起不来。Java 侧现在把素材包
    里的 imagequant/ 完整解压到私有目录，这里用 meta_path 前置 finder 让包与所有子模块
    都走真实文件：__file__ 真实，cfgtable/gameplay 顶层 open('assets/...') 才能读到。
    """
    import importlib.machinery
    import importlib.util
    import sys
    root = os.path.abspath(str(py_root))
    pkg = os.path.join(root, "imagequant")
    init = os.path.join(pkg, "__init__.py")
    if not os.path.isfile(init):
        return False

    class _RealPackageFinder:
        def find_spec(self, fullname, path=None, target=None):
            if fullname == "imagequant":
                return importlib.util.spec_from_file_location(
                    fullname, init, submodule_search_locations=[pkg])
            if fullname.startswith("imagequant."):
                return importlib.machinery.PathFinder.find_spec(
                    fullname, path if path else [pkg])
            return None

    for f in list(sys.meta_path):
        if type(f).__name__ == "_RealPackageFinder":
            sys.meta_path.remove(f)
    sys.meta_path.insert(0, _RealPackageFinder())
    sys.modules.pop("imagequant", None)
    for name in [n for n in sys.modules if n.startswith("imagequant.")]:
        sys.modules.pop(name, None)
    import imagequant  # noqa: F401  由上面的 finder 从真实目录装载
    return True


def configure(archive_path=None, py_root=None, files_dir=None, user_id=None):
    """初始化素材包路径。所有路径都由 Java 侧 Context API 显式给出，不写死用户编号。

    archive_path  Java 从 APK assets 复制到 getFilesDir() 的素材包绝对路径
    py_root       Java 解压出来的真实 python 包根目录（其下应有 imagequant/__init__.py）
    files_dir     Context.getFilesDir()，系统按当前 userId 自动映射的私有目录
    user_id       当前运行用户 ID（仅作诊断展示，不参与任何路径拼接）
    """
    global _CONFIGURED
    try:
        loader = ""
        root_diag = {}
        try:
            root, root_diag = _ensure_py_root(archive_path, py_root, files_dir)
        except Exception as exc:
            root, root_diag = None, {"error": "%s: %s" % (type(exc).__name__, exc)}
        if files_dir:
            os.environ["IMAGEQUANT_FILES_DIR"] = os.path.abspath(str(files_dir))
        if user_id is not None:
            os.environ["IMAGEQUANT_USER_ID"] = str(user_id)
        root_diag["user_id"] = str(user_id) if user_id is not None else "n/a"
        if root:
            os.environ["IMAGEQUANT_PY_ROOT"] = root
            os.environ["IMAGEQUANT_ASSETS"] = os.path.join(root, "imagequant", "assets")
            try:
                if _install_real_package_finder(root):
                    loader = "real_files:" + root
                else:
                    loader = "real_files_missing_init"
            except Exception as exc:
                loader = "real_files_failed: %s: %s" % (type(exc).__name__, exc)
        else:
            loader = "pyroot_failed:" + str(root_diag.get("error", "unknown"))
        if archive_path:
            p = str(archive_path)
            if os.path.isfile(p):
                os.environ["IMAGEQUANT_ARCHIVE"] = p
                # 显式注入真实文件路径：tools_server._find_archive 不再靠 __file__
                # 去 listdir Chaquopy 的 AssetFinder 虚拟目录（那里会抛 FileNotFoundError）。
                _ts.IMAGEQUANT_ARCHIVE = p
        else:
            p = ""
        assets_ok = _ensure_assets(p, root) if root else {"ok": False,
                                                          "error": "no pyroot"}
        with _LOCK:
            try:
                _ts._load_fw()
            except Exception as exc:
                return _dumps({"ok": False,
                               "error": "%s: %s | loader=%s" % (
                                   type(exc).__name__, exc, loader or "none"),
                               "trace": traceback.format_exc()[-800:],
                               "loader": loader, "pyroot": root_diag,
                               "files_dir": os.environ.get("IMAGEQUANT_FILES_DIR", ""),
                               "user_id": str(user_id) if user_id is not None else "n/a",
                               "assets": assets_ok})
        # 框架装载成功后挂上 OCR 本体，read / read_map 裁框识字才不是空喊
        ocr = install_ocr()
        # 装载诊断：Framework 的语义工具全部按「标注层 PNG 里的绿框/红框」建组件并按
        # labels.SEMANTIC 补语义名。素材包若只带官方贴图、不带标注层，registry 会从贴图里
        # 抠出几个无名框，read/click/bid_price 等全部报「找不到对应组件」「包里没有 4.1.png」。
        # 这里如实给出语义组件数，让上层能一眼看出框架是"装上了"还是"有可用语义"。
        semantic = 0
        try:
            if _ts._fw is not None:
                semantic = sum(1 for c in _ts._fw.registry.all() if getattr(c, "name", ""))
        except Exception:
            pass
        canvas = None
        try:
            if _ts._fw is not None and _ts._fw.registry.size:
                canvas = [int(v) for v in _ts._fw.registry.size]
        except Exception:
            pass
        _CONFIGURED = True
        return _dumps({"ok": True, "archive": os.environ.get("IMAGEQUANT_ARCHIVE", ""),
                       "loaded": _ts._fw is not None, "error": _ts._fw_error,
                       "assets": assets_ok, "ocr": ocr, "loader": loader,
                       "pyroot": root_diag,
                       "files_dir": os.environ.get("IMAGEQUANT_FILES_DIR", ""),
                       "user_id": str(user_id) if user_id is not None else "n/a",
                       "canvas": canvas, "semantic_components": semantic})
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
            # 组件框 / 视觉模板 / 动作坐标全是标注包画布坐标系（1280x626）；
            # 镜像帧是屏幕物理像素。喂帧前归一到画布，否则 VisualMatcher 用绝对框
            # 裁到的是屏幕上位置完全不对的一块，逐帧模板匹配静默全不命中，
            # RoundWatcher / 触发器 / 被动事件整条自动链路都起不来。
            # 归一之前先留一份未压缩采集原帧，供框架 crop()/OCR 裁框使用；
            # 归一化帧只服务于与标注同尺度的逐帧模板匹配。
            fw.push_hires(img)
            try:
                canvas = fw.registry.size
                if canvas and len(canvas) >= 2:
                    cw, ch = int(canvas[0]), int(canvas[1])
                    if cw > 0 and ch > 0 and img.size != (cw, ch):
                        resampling = getattr(Image, "Resampling", Image)
                        img = img.resize((cw, ch), resampling.BILINEAR)
            except Exception:
                pass
            fw.push_frame(img)
            try:
                _ts._drive_intel_memory(fw)
            except Exception:
                pass
            try:
                _ts._drive_grid_query_cursor(fw)
            except Exception:
                pass
            try:
                _ts._drive_char_skill(fw)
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
        st["ocr"] = "mlkit-text-recognition-chinese" if _OCR_BACKEND is not None else None
        return _dumps(st)
    except Exception as exc:
        return _dumps({"ok": False, "error": "%s: %s" % (type(exc).__name__, exc)})
