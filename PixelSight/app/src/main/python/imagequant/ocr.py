"""内置 OCR 后端：RapidOCR（ONNXRuntime），延迟 / 条件导入。

绿框 / 蓝框的「识别」走这里。onnxruntime 这类重依赖只在第一次 read()
时才加载，import 主包、抠框、查组件都不碰它；没装 rapidocr 时不影响
装载，只有真正调 read() 才给明确提示。外部塞进来的 backend 仍按 .read() 用。

OCR 默认全局关闭：自动侧的信号判定全走 visual_match 图片匹配，
只有真的要把画面上的字变成文字时才由 Framework._read_text 唤醒一次，
读完立刻睡。OCRScope 只记账当前服务哪个框，不拦截任何调用。
"""
from __future__ import annotations

from numpy import asarray, ndarray


class OCRScope:
    """OCR 唤醒状态。scope 是当前服务对象（持久），由状态机显式设置。

    sleep / zero / mid_blue / right_blue / white_history / cards / direct
    """

    def __init__(self):
        self.scope = "sleep"
        self.last_read_scope: str | None = None
        self.wake_count = 0
        self.read_count = 0

    def set_scope(self, scope: str) -> None:
        # 从 sleep 变成服务对象才算一次「唤醒」；结算段换个蓝框服务不算重新唤醒
        if self.scope == "sleep" and scope != "sleep":
            self.wake_count += 1
        self.scope = scope

    def read(self, fn, crop, scope: str):
        self.last_read_scope = scope
        self.read_count += 1
        return fn(crop)

    def sleep(self) -> None:
        self.scope = "sleep"

    def state(self) -> dict:
        return {
            "scope": self.scope,
            "last_read_scope": self.last_read_scope,
            "wake_count": self.wake_count,
            "read_count": self.read_count,
            "note": "OCR 默认关闭；图片匹配没成功不唤醒，转完文字立刻睡",
        }


class OCREngine:
    def __init__(self, lang: str = "ch", **kwargs):
        self.lang = lang
        self.kwargs = dict(kwargs)
        self._ocr = None

    def _ensure(self):
        if self._ocr is not None:
            return self._ocr
        try:
            from rapidocr_onnxruntime import RapidOCR
        except ImportError as e:
            raise RuntimeError(
                "需要 RapidOCR：pip install rapidocr-onnxruntime"
            ) from e
        self._ocr = RapidOCR()
        return self._ocr

    def read(self, crop_rgb: ndarray) -> str:
        """传进来的是组件框裁下来的 RGB 画面，返回拼好的识别文本。"""
        if crop_rgb.size == 0:
            return ""
        ocr = self._ensure()
        if hasattr(ocr, "read"):                       # 外部注入的 backend
            return ocr.read(crop_rgb)
        result, _elapse = ocr(asarray(crop_rgb))
        lines: list[str] = []
        for item in (result or []):
            if isinstance(item, (list, tuple)) and len(item) >= 2 and item[1]:
                lines.append(str(item[1]))
        return "\n".join(lines).strip()

    def set_backend(self, backend) -> None:
        """想换成别的 OCR 引擎，直接塞一个带 .read(ndarray)->str 的对象进来。"""
        self._ocr = backend
