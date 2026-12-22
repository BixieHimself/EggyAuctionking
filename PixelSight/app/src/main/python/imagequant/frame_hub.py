"""实时帧接收。

你说：框架有一个地方可以实时收画面，外部程序自己把画面传进来，
不是图片文件，是游戏动态画面，一秒 60 帧，一秒要被传 60 多次。

所以这里只做三件事：收帧、统一成 RGB numpy、只留最新一帧。
不截图、不编解码策略、不堆积、不做任何判断。
"""
from __future__ import annotations

from io import BytesIO
from threading import Lock
from time import time
from numpy import asarray, ndarray, repeat, stack, uint8
from typing import Any

from PIL import Image


class FrameHub:
    def __init__(self, keep_history: int = 0):
        self._lock = Lock()
        self._latest: tuple[int, float, ndarray] | None = None
        self._seq = 0
        self.keep_history = keep_history

    @staticmethod
    def normalize(frame: Any) -> ndarray:
        """支持 numpy(HWC) / PIL.Image / 图片字节流。统一成 RGB uint8。"""
        if isinstance(frame, Image.Image):
            return asarray(frame.convert("RGB"))
        if isinstance(frame, (bytes, bytearray)):
            with Image.open(BytesIO(frame)) as im:
                return asarray(im.convert("RGB"))
        if isinstance(frame, BytesIO):
            with Image.open(frame) as im:
                return asarray(im.convert("RGB"))
        arr = asarray(frame)
        if arr.ndim == 2:
            arr = stack([arr] * 3, axis=-1)
        if arr.ndim != 3:
            raise ValueError(f"帧形状不对：{arr.shape}")
        if arr.shape[2] == 4:
            arr = arr[:, :, :3]
        elif arr.shape[2] == 1:
            arr = repeat(arr, 3, axis=2)
        elif arr.shape[2] != 3:
            raise ValueError(f"帧通道数不对：{arr.shape}")
        # 外部若给的是 BGR（cv2 常见），可自行转；这里按 RGB 存
        return arr.astype(uint8, copy=False)

    def push(self, frame: Any, ts: float | None = None) -> int:
        """外部程序每来一帧调一次，返回帧序号。60fps 下也只留最新帧。"""
        arr = self.normalize(frame)
        with self._lock:
            self._seq += 1
            self._latest = (self._seq, ts if ts is not None else time(), arr)
            return self._seq

    def latest(self) -> tuple[int, float, ndarray] | None:
        with self._lock:
            return self._latest

    def require(self) -> tuple[int, float, ndarray]:
        cur = self.latest()
        if cur is None:
            raise RuntimeError("还没有收到任何画面，外部程序要先 push_frame")
        return cur

    def clear(self) -> None:
        with self._lock:
            self._latest = None
