"""滚动截图拼接的匹配内核，逐字搬运自 GitHub 项目：

    xudaniel/scroll-screenshot-stitcher  (MIT, Copyright (c) 2026 Daniel Xu)
    https://github.com/xudaniel/scroll-screenshot-stitcher
    源文件 stitch_scroll.py，依赖 numpy / Pillow / opencv-python 均已在环境里。

搬运的函数（下面到 ``适配层`` 之前）一字未改，连同注释与 docstring：
    edge_map / row_descriptor / fft_normalized_cross_correlation /
    select_distinct_candidates / offset_similarity /
    remove_adjacent_duplicate_frames

它们解决的是我们之前自己写错的那件事：单条全宽行指纹会被一个技能弹窗
或整体亮度变化主导，拼出并不存在的 7 行 / 130 格。原项目的做法是
6 带边缘描述符 + 垂直高通 + MAD 归一化、FFT NCC 列全部候选、分离候选
取次优、全分辨率 NCC 精修，最后用 similarity 与 distinct_margin 两道阈值
fail-closed：置信度不够就拒绝，不猜位移。

唯一修改在文件末尾的「适配层」：原项目从文件路径读图并用 lru_cache，
这里改成 numpy RGB 数组输入；输出从 Join 换成「整格行数 + 置信度 +
是否接受」；并补一次反向匹配以支持往复滑动。LICENSE 原文见同目录
grid_stitch_vendor_LICENSE。
"""
from __future__ import annotations

from typing import Sequence

import cv2
import numpy as np
from PIL import Image


# ===== 以下为原仓库 stitch_scroll.py 逐字搬运，未作修改 =====

def edge_map(gray: np.ndarray) -> np.ndarray:
    blurred = cv2.GaussianBlur(gray, (3, 3), 0).astype(np.float32)
    x_gradient = cv2.Sobel(blurred, cv2.CV_32F, 1, 0, ksize=3)
    y_gradient = cv2.Sobel(blurred, cv2.CV_32F, 0, 1, ksize=3)
    return np.log1p(cv2.magnitude(x_gradient, y_gradient)).astype(np.float32)


def row_descriptor(gray_body: np.ndarray, bands: int = 6) -> np.ndarray:
    """Compact, translation-friendly per-row descriptor.

    The body is split into horizontal bands. Edge mean and RMS are recorded
    for each row in each band, retaining enough horizontal structure to
    distinguish repeated transaction rows while keeping FFT matching cheap.
    """
    height, width = gray_body.shape
    x0, x1 = round(width * 0.05), round(width * 0.95)
    features_image = edge_map(gray_body[:, x0:x1])

    boundaries = np.linspace(0, features_image.shape[1], bands + 1, dtype=int)
    channels = []
    for left, right in zip(boundaries[:-1], boundaries[1:]):
        block = features_image[:, left:right]
        channels.append(block.mean(axis=1))
        channels.append(np.sqrt((block * block).mean(axis=1) + 1e-6))

    descriptor = np.stack(channels, axis=1).astype(np.float32)

    # High-pass vertically so large white regions and slow background changes
    # do not dominate the correlation.
    descriptor -= cv2.GaussianBlur(descriptor, (1, 0), sigmaX=0, sigmaY=6)

    median = np.median(descriptor, axis=0, keepdims=True)
    mad = np.median(np.abs(descriptor - median), axis=0, keepdims=True)
    descriptor = (descriptor - median) / (1.4826 * mad + 1e-3)
    return np.clip(descriptor, -6, 6).astype(np.float32)


def fft_normalized_cross_correlation(
    first: np.ndarray,
    second: np.ndarray,
    *,
    min_overlap: int,
    max_overlap: int,
) -> tuple[np.ndarray, np.ndarray]:
    """Score every plausible downward scroll offset in O(F * H log H)."""
    first_height, channels = first.shape
    second_height = second.shape[0]

    min_overlap = max(2, min(min_overlap, first_height, second_height))
    max_overlap = max(min_overlap, min(max_overlap, first_height, second_height))

    minimum_lag = max(0, first_height - max_overlap)
    maximum_lag = first_height - min_overlap
    if maximum_lag < minimum_lag:
        raise ValueError("Invalid overlap range.")

    fft_size = 1 << ((first_height + second_height - 1).bit_length())
    numerator = np.zeros(first_height + second_height - 1, dtype=np.float64)

    for channel in range(channels):
        convolution = np.fft.irfft(
            np.fft.rfft(first[:, channel], fft_size)
            * np.fft.rfft(second[::-1, channel], fft_size),
            fft_size,
        )
        numerator += convolution[: first_height + second_height - 1]

    first_energy = (first * first).sum(axis=1, dtype=np.float64)
    second_energy = (second * second).sum(axis=1, dtype=np.float64)
    first_prefix = np.concatenate(([0.0], np.cumsum(first_energy)))
    second_prefix = np.concatenate(([0.0], np.cumsum(second_energy)))

    lags = np.arange(minimum_lag, maximum_lag + 1)
    overlap = np.minimum(first_height - lags, second_height)

    num = numerator[lags + second_height - 1]
    energy_a = first_prefix[lags + overlap] - first_prefix[lags]
    energy_b = second_prefix[overlap]
    scores = num / (np.sqrt(energy_a * energy_b) + 1e-12)
    return lags, scores


def select_distinct_candidates(
    lags: np.ndarray,
    scores: np.ndarray,
    *,
    count: int,
    separation: int,
) -> list[tuple[int, float]]:
    selected: list[tuple[int, float]] = []
    for index in np.argsort(scores)[::-1]:
        lag = int(lags[index])
        score = float(scores[index])
        if all(abs(lag - existing_lag) > separation for existing_lag, _ in selected):
            selected.append((lag, score))
            if len(selected) >= count:
                break
    return selected


def offset_similarity(
    first: np.ndarray,
    second: np.ndarray,
    scroll: int,
    min_overlap: int,
) -> float:
    if scroll < 0 or scroll >= first.shape[0]:
        return -1.0
    overlap = min(first.shape[0] - scroll, second.shape[0])
    if overlap < min_overlap:
        return -1.0
    first_region = first[scroll : scroll + overlap]
    second_region = second[:overlap]
    return float(
        cv2.matchTemplate(first_region, second_region, cv2.TM_CCOEFF_NORMED)[0, 0]
    )


def remove_adjacent_duplicate_frames(
    paths: Sequence,
    body_previews: Sequence[np.ndarray],
    *,
    ncc_threshold: float = 0.9995,
    mae_threshold: float = 0.5,
) -> tuple[list[int], list[dict]]:
    keep = [0]
    removed: list[dict] = []

    for index in range(1, len(paths)):
        first = body_previews[keep[-1]]
        second = body_previews[index]
        height = min(first.shape[0], second.shape[0])
        width = min(first.shape[1], second.shape[1])
        first = first[:height, :width].astype(np.float32)
        second = second[:height, :width].astype(np.float32)

        ncc = float(cv2.matchTemplate(first, second, cv2.TM_CCOEFF_NORMED)[0, 0])
        mae = float(np.abs(first - second).mean())

        if ncc >= ncc_threshold and mae <= mae_threshold:
            removed.append(
                {
                    "path": str(paths[index]),
                    "duplicate_of": str(paths[keep[-1]]),
                    "ncc": ncc,
                    "mae": mae,
                }
            )
        else:
            keep.append(index)

    return keep, removed


# ===== 适配层：这部分是为本项目写的，原仓库没有 =====

MIN_SIMILARITY = 0.82       # 原仓库 --min-similarity 默认值
MIN_MARGIN = 0.01           # 原仓库 --min-margin 默认值
MIN_OVERLAP = 92            # 2 个整格行，原仓库 80px 上调到 2×46
MAX_OVERLAP_RATIO = 0.98    # 原仓库默认
TOP_CANDIDATES = 10         # 原仓库默认
REFINEMENT_RADIUS = 8       # 原仓库默认
CANDIDATE_SEPARATION = 8    # 原仓库 separation=max(2, round(8*preview_scale))
BANDS = 6                   # 原仓库 row_descriptor 默认


def _gray(rgb: np.ndarray) -> np.ndarray:
    return np.asarray(Image.fromarray(np.asarray(rgb).astype(np.uint8))
                      .convert("L"))


def _one_way(first_rgb: np.ndarray, second_rgb: np.ndarray,
             cell_h: int) -> tuple[float, float, int]:
    """原项目 match_pair 的判定核心，输入换成数组，返回 (similarity, margin, px)。"""
    ga, gb = _gray(first_rgb), _gray(second_rgb)
    da = row_descriptor(ga, bands=BANDS)
    db = row_descriptor(gb, bands=BANDS)
    max_overlap = round(min(da.shape[0], db.shape[0]) * MAX_OVERLAP_RATIO)
    lags, scores = fft_normalized_cross_correlation(
        da, db, min_overlap=MIN_OVERLAP, max_overlap=max_overlap)
    coarse = select_distinct_candidates(
        lags, scores, count=TOP_CANDIDATES, separation=CANDIDATE_SEPARATION)
    if not coarse:
        return -1.0, 0.0, 0

    w = ga.shape[1]
    x0, x1 = round(w * 0.05), round(w * 0.95)
    ea, eb = edge_map(ga[:, x0:x1]), edge_map(gb[:, x0:x1])

    tested: list[tuple[float, int]] = []
    for lag, _ in coarse:
        base = int(lag)
        start = max(0, base - REFINEMENT_RADIUS)
        stop = min(ea.shape[0] - MIN_OVERLAP, base + REFINEMENT_RADIUS)
        for scroll in range(start, stop + 1):
            tested.append(
                (offset_similarity(ea, eb, scroll, MIN_OVERLAP), scroll))
    if not tested:
        return -1.0, 0.0, 0
    tested.sort(reverse=True)
    similarity, scroll = tested[0]
    distinct_separation = max(12, REFINEMENT_RADIUS * 2)
    second_best = next(
        (score for score, candidate in tested[1:]
         if abs(candidate - scroll) > distinct_separation),
        0.0,
    )
    return float(similarity), float(similarity - second_best), int(scroll)


def match_shift(first_rgb: np.ndarray, second_rgb: np.ndarray,
                cell_h: int = 46) -> tuple[int, float, float, bool]:
    """两帧之间的滚动位移，量化到整格行。

    返回 (rows, similarity, margin, accepted)。正数是 second 相对 first
    向下滚；往复滑动时正向不成立就反过来再算一次，位移取负。
    accepted=False 即原项目的 fail-closed：低置信度或歧义就拒绝，不猜。
    """
    sim, margin, px = _one_way(first_rgb, second_rgb, cell_h)
    sign = 1
    if sim < MIN_SIMILARITY or margin < MIN_MARGIN or px <= 0:
        back_sim, back_margin, back_px = _one_way(
            second_rgb, first_rgb, cell_h)
        if back_sim > sim:
            sim, margin, px, sign = back_sim, back_margin, back_px, -1
    accepted = bool(sim >= MIN_SIMILARITY and margin >= MIN_MARGIN and px > 0)
    rows = sign * int(round(px / cell_h)) if accepted else 0
    return rows, float(sim), float(margin), accepted
