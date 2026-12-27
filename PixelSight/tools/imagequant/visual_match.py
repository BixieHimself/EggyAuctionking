"""图片匹配：自动侧的信号判定全靠这里，不唤醒 OCR。

模板从 sample 状态 jpg 按 PNG 彩色框裁出，比对的是边缘笔画特征，
不是逐像素 diff，所以录屏压缩、亮度漂移、底色变化都扛得住。

B「即将揭晓情报」按你的要求缩到文字极限边缘，把左上角会变的
黄圆 / $0 整个排除在框外。

「角色技能情报」按你给的模板走纯图片匹配，**不 OCR**：
  * `角色技能情报_空底板.png` —— 你给的那张 563×137 空底板态
  * `角色技能情报_右半.png`   —— 同一张切 x=300..563 的不变底板区
两张都是已经裁好的独立模板（放 assets/，不依赖素材包里的状态页），
整块空底板认空态、右半区跨技能文案认带文字态，两路 OR。
实测：整块 空态 1.000 / 带文字态 0.426 / 12 页负样本最高 0.078；
右半 空态 1.000 / 带文字态 0.542 / 12 页负样本最高 0.069。

实机标定（拼接视频 6321 帧）：
    其余模板正样本最高分 0.838~0.997，11 张状态 jpg 里负样本最高 0.082。
"""
from __future__ import annotations

from io import BytesIO
from pathlib import Path

from numpy import asarray, float32, ones, uint8
from PIL import Image

# name -> (来源图候选列表, 整帧框 [x1,y1,x2,y2])
# 来源图有两种：
#   ① 状态 jpg（1280×626）—— 按框从整帧裁出当模板，旧模板都走这条
#   ② 已裁好的独立模板（尺寸正好等于框宽高）—— 整张直接用，不再二次裁
# pro 包在 3 与 5 之间插了一页「4 角色技能情报」，后续页面编号 +1，
# 内容逐字节相同只是改了名，所以给多个候选，按顺序取包里存在的那张。
TEMPLATES = {
    "first_round":   (("0 轮次.jpg",),        [523, 229, 753, 369]),
    "intel_reveal":  (("3 系统即情报.jpg",),  [547, 75, 705, 102]),
    # pro 包把 7 号页改名为「7 历史出价页.jpg」（内容逐字节相同）；
    # 旧名保留给非 pro 包，pro 名补进候选，templates() 报的 source 才不会指向包里不存在的图。
    "round_end":     (("7 历史出价页.jpg", "7 即结算.jpg", "8 即结算.jpg"), [910, 267, 1069, 358]),
    "card_refresh":  (("5 自选情报.jpg",),    [1136, 78, 1200, 128]),
    "card_check":    (("5 自选情报.jpg",),    [1136, 167, 1200, 212]),
    # ★ 角色技能情报大绿框 3.4.png#green#1 = [358,249,921,386]
    # 用户给的空底板模板 + 右半不变区；纯模板匹配，不 OCR。
    "char_skill":       (("角色技能情报_空底板.png",), [358, 249, 921, 386]),
    "char_skill_band":  (("角色技能情报_右半.png",),   [658, 249, 921, 386]),
}

DEFAULT_THRESHOLD = 0.45
# 整块空底板对「带文字态」只有 0.426，卡在 0.45 下沿会漏判；
# 它自己的负样本最高仅 0.078，放到 0.40 仍分得很开。
TEMPLATE_THRESHOLDS = {
    "char_skill":      0.40,
    "char_skill_band": 0.45,
}


def _feature(crop):
    """边缘笔画特征。减均值后做归一化互相关，天然抗整体亮度漂移。

    cv2 只在第一次真正比对时才加载，import 主包 / 查组件都不碰它。
    """
    from cv2 import Canny, COLOR_RGB2GRAY, cvtColor, dilate
    gray = cvtColor(crop, COLOR_RGB2GRAY)
    edge = Canny(gray, 50, 150).astype(float32) / 255.0
    return dilate(edge, ones((3, 3), uint8)).astype(float32)


def _ncc(a, b) -> float:
    a = a - a.mean()
    b = b - b.mean()
    denom = float((a * a).sum()) ** 0.5 * float((b * b).sum()) ** 0.5
    return float((a * b).sum() / denom) if denom > 1e-9 else 0.0


class VisualMatcher:
    def __init__(self, registry, *, threshold: float = DEFAULT_THRESHOLD):
        self.registry = registry
        self.threshold = threshold
        self._cache: dict = {}
        self.last_error: str | None = None

    def box(self, name: str) -> list[int]:
        return list(TEMPLATES[name][1])

    def templates(self) -> dict:
        return {k: {"source": v[0][0], "sources": list(v[0]),
                    "box": list(v[1])} for k, v in TEMPLATES.items()}

    def _source_blob(self, source: str) -> bytes | None:
        """先查素材包，再查框架自带 assets（独立模板放这儿）。"""
        blob = self.registry.blob(source)
        if blob is not None:
            return blob
        p = Path(__file__).parent / "assets" / source
        return p.read_bytes() if p.exists() else None

    def _template(self, name: str):
        if name in self._cache:
            return self._cache[name]
        sources, box = TEMPLATES[name]
        x1, y1, x2, y2 = box
        fw, fh = x2 - x1, y2 - y1
        for source in sources:
            blob = self._source_blob(source)
            if blob is None:
                continue
            with Image.open(BytesIO(blob)) as im:
                frame = asarray(im.convert("RGB"))
            # 尺寸正好等于框 = 已经裁好的独立模板，整张直接用；
            # 否则是 1280×626 状态整帧，按框裁出来。
            if frame.shape[0] == fh and frame.shape[1] == fw:
                crop = frame.copy()
            else:
                crop = frame[y1:y2, x1:x2].copy()
            feat = _feature(crop)
            self._cache[name] = (feat, box, crop.shape[:2])
            return self._cache[name]
        self.last_error = f"素材包 / assets 里都没有 {list(sources)}，{name} 模板不可用"
        return None

    def match(self, name: str, frame) -> dict:
        """同框比对。返回 matched / score / threshold，不调 OCR。"""
        threshold = TEMPLATE_THRESHOLDS.get(name, self.threshold)
        tpl = self._template(name)
        if tpl is None:
            return {"matched": False, "score": 0.0, "threshold": threshold,
                    "error": self.last_error}
        feat, box, (th, tw) = tpl
        x1, y1, x2, y2 = box
        try:
            live = frame[y1:y2, x1:x2]
            if live.shape[0] != th or live.shape[1] != tw:
                return {"matched": False, "score": 0.0, "threshold": threshold,
                        "error": f"帧尺寸对不上模板 {name}：{live.shape[:2]} vs {(th, tw)}"}
            score = _ncc(feat, _feature(live))
        except Exception as e:
            self.last_error = str(e)
            return {"matched": False, "score": 0.0, "threshold": threshold,
                    "error": str(e)}
        return {"matched": bool(score >= threshold),
                "score": round(score, 4), "threshold": threshold}

    def choice_visible(self, frame) -> dict:
        """三选一界面：上刷新弧 + 下对勾，两个都命中才算。"""
        a = self.match("card_refresh", frame)
        b = self.match("card_check", frame)
        return {"visible": bool(a["matched"] and b["matched"]),
                "refresh": a, "check": b}

    def char_skill_visible(self, frame) -> dict:
        """角色技能情报大绿框：纯图片匹配，不 OCR。

        两路 OR：
          * `char_skill`       —— 你给的空底板整块，认无技能文案的态
          * `char_skill_band`  —— 右半不变底板，跨技能名/描述变化
        两张模板都在 assets/，不依赖素材包里那一页状态 jpg。
        """
        whole = self.match("char_skill", frame)
        band = self.match("char_skill_band", frame)
        return {"visible": bool(whole["matched"] or band["matched"]),
                "whole": whole, "band": band}
