"""组件注册表：读压缩包 → 按命名规则建叠加关系 → 抠框 → 建组件表。

只做「装载和索引」，不做任何判断。
"""
from __future__ import annotations

from io import BytesIO
from json import dump
from os import PathLike, listdir
from os import path as ospath
from zipfile import ZipFile, is_zipfile
from typing import Any

from .colors import COLOR_KINDS, COLOR_NOTES
from .extractor import extract_boxes
from .labels import DROPPED_IDS, apply_semantic_labels, split_merged_components

# 最新「图片量化 pro.ppt」= 旧包在 3 与 5 之间插一页后的重编号版本，标注层整体改名
# 并放进 `图片量化/` 子目录。代码是按旧包写的，旧名散落在四类运行时口径里：
#   ① blob("旧.png") 取 PNG 字节抠框          ② registry.get("旧.png#颜色#序号")
#   ③ c.source_png == "旧.png" 精确比较        ④ visual_match 的 jpg 模板候选
# labels.PRO_ID_ALIASES 只在 apply_semantic_labels 里做「pro id → 旧语义 key」反查补名字，
# 不改写 _by_id 的键、不改写 source_png、不参与 blob 查找，所以 ①②③ 全漏。
# 这里把「文件名级」映射作为唯一事实源，由它统一派生其余三类，不再逐处打补丁。
PNG_FILE_ALIASES: dict[str, tuple[str, ...]] = {
    "3.png":        ("3.4.png",),
    "4.1.png":      ("6.1.png",),
    "4.2.1.png":    ("6.2.1.png",),
    "5.4.2.1.png":  ("6.5.2.1.png",),
    "6.png":        ("7.png",),
    "10.9.7.8.png": ("11.10.9.8.png",),
}
from .models import Box, Component, Kind
from .naming import is_image, is_jpg, is_png, jpg_label, jpg_number, png_targets


def _alias_ids(component_id: str) -> list[str]:
    """由文件名别名派生一个组件 id 的全部等价写法（含 #3b 这类拆分后缀）。

    双向：旧 id 与 pro id 互为别名，装载的是旧包还是 pro 包都能对上。
    """
    if "#" not in component_id:
        return []
    png, rest = component_id.split("#", 1)
    out = []
    for old, news in PNG_FILE_ALIASES.items():
        for new in news:
            if ospath.basename(png) == new:
                out.append(f"{old}#{rest}")
            elif ospath.basename(png) == old:
                out.append(f"{new}#{rest}")
    return out


class Registry:
    def __init__(self, archive: str | PathLike | None = None):
        self.archive = str(archive) if archive else None
        self.jpg_files: dict[int, str] = {}     # 编号 -> 包内文件名
        self.png_files: list[str] = []
        self.components: list[Component] = []
        self._by_id: dict[str, Component] = {}
        self.size: tuple[int, int] | None = None
        self._blobs: dict[str, bytes] = {}

    # ---------- 装载 ----------
    def load(self, archive: str | PathLike | None = None) -> "Registry":
        path = str(archive or self.archive)
        if not path:
            raise ValueError("没给压缩包路径")
        self.archive = path
        if is_zipfile(path):
            with ZipFile(path) as z:
                names = [n for n in z.namelist() if not n.endswith("/")]
                blobs = {n: z.read(n) for n in names}
        elif ospath.isdir(path):
            names = sorted(listdir(path))
            blobs = {}
            for n in names:
                with open(ospath.join(path, n), "rb") as f:
                    blobs[n] = f.read()
        else:
            raise ValueError(f"不是压缩包也不是目录：{path}")

        for n in names:
            if not is_image(n):
                continue
            if is_jpg(n):
                no = jpg_number(n)
                if no is not None:
                    self.jpg_files[no] = n
            elif is_png(n):
                # imagequant/assets/ 下是官方贴图与识别模板，不是标注层。
                # 旧实现把所有 .png 一律收进 png_files 抠框，交付包里 41 张贴图
                # 会被误当成 9 张标注层，抠出一堆无名组件，还污染 template_boxes。
                norm = n.replace("\\", "/")
                if "/assets/" in norm or norm.startswith("assets/"):
                    continue
                self.png_files.append(n)

        self._build(blobs)
        return self

    def resolve_png(self, name: str) -> str:
        """旧包名 → 包内实际存在的 basename；包里本来就有旧名时原样返回。

        给按 source_png 精确比较的调用方用（如 bids.BidTableHub），
        避免它们各自维护一份 pro 编号表。
        """
        base = ospath.basename(str(name))
        present = {ospath.basename(k) for k in self._blobs}
        if base in present:
            return base
        for alias in PNG_FILE_ALIASES.get(base, ()):
            if alias in present:
                return alias
        return base

    def blob(self, name: str) -> bytes | None:
        """取包内文件。pro 包把素材放在 `图片量化/` 子目录里，
        这里按 basename 回退一次，旧包（平铺）行为完全不变。"""
        b = self._blobs.get(name)
        if b is not None:
            return b
        base = ospath.basename(str(name))
        if base in self._blobs:
            return self._blobs[base]
        hit = next((v for k, v in self._blobs.items()
                    if ospath.basename(k) == base), None)
        if hit is not None:
            return hit
        for alias in PNG_FILE_ALIASES.get(base, ()):
            hit = next((v for k, v in self._blobs.items()
                        if ospath.basename(k) == alias), None)
            if hit is not None:
                return hit
        return None

    def _build(self, blobs: dict[str, bytes]) -> None:
        self.components.clear()
        self._by_id.clear()
        self._blobs = blobs
        # 记录标注层画布尺寸（png 与 jpg 都是 1280x626 这类同尺寸）
        for n in self.png_files:
            try:
                from PIL import Image
                with Image.open(BytesIO(blobs[n])) as im:
                    self.size = im.size
                break
            except Exception:
                pass

        for png in self.png_files:
            # pro 包带 `图片量化/` 目录前缀；组件 id / source_png 一律用
            # basename，这样语义表、视觉模板、按键绑定这些按名字写的规则
            # 对平铺包和子目录包都生效。
            base = ospath.basename(png)
            targets = png_targets(png)
            labels = {str(t): jpg_label(self.jpg_files[t]) for t in targets if t in self.jpg_files}
            try:
                boxes = extract_boxes(blobs[png])
            except Exception as e:
                boxes = []
                print(f"[imagequant] 抠框失败 {png}: {e}")
            for i, item in enumerate(boxes):
                color = item["color"]
                if f"{base}#{color}#{i}" in DROPPED_IDS:
                    continue
                comp = Component(
                    id=f"{base}#{color}#{i}",
                    source_png=base,
                    color=color,
                    box=item["box"],
                    applies_to=targets,
                    kinds=list(COLOR_KINDS.get(color, ["OUTPUT"])),
                    labels=labels,
                    note=COLOR_NOTES.get(color, ""),
                )
                self.components.append(comp)
                self._by_id[comp.id] = comp

        # 角对角相连、被连通域误并的框 → 还原成多个独立组件（4 绿框 → 5 绿框）
        def make_component(comp, suffix: str, box: list[int], name: str) -> Component:
            new = Component(
                id=f"{comp.source_png}#{comp.color}#{suffix}",
                source_png=comp.source_png,
                color=comp.color,
                box=Box(*box),
                applies_to=list(comp.applies_to),
                kinds=list(comp.kinds),
                labels=dict(comp.labels),
                note=comp.note,
            )
            new.name = name
            return new

        self.components = split_merged_components(self.components, make_component)
        self._by_id = {c.id: c for c in self.components}

        # 补语义名（9 个框：5 绿 / 1 红 / 2 蓝 / 1 白）
        apply_semantic_labels(self)

        # 统一别名层：把旧包/pro 包两套 id 都注册到 _by_id，指向同一个 Component。
        # 只增 key，不动 self.components，所以 all()/query()/list_components() 不会重复。
        # 这样 api.execute(action.component_id)、button_state._boxes、
        # round_watch._read、public.resolve 里按旧包写的 id 常量一次性全部生效。
        for c in self.components:
            for alias in _alias_ids(c.id):
                self._by_id.setdefault(alias, c)

    # ---------- 查询 ----------
    def all(self) -> list[Component]:
        return list(self.components)

    def get(self, component_id: str) -> Component:
        if component_id not in self._by_id:
            raise KeyError(f"没有这个组件：{component_id}")
        return self._by_id[component_id]

    def query(
        self,
        page: int | str | None = None,
        kind: str | Kind | None = None,
        color: str | None = None,
    ) -> list[Component]:
        k = kind.value if isinstance(kind, Kind) else kind
        p = int(page) if page is not None else None
        return [
            c for c in self.components
            if (p is None or p in c.applies_to)
            and (k is None or c.has(k))
            and (color is None or c.color == color)
        ]

    def by_name(self, name: str, page: int | str | None = None) -> list[Component]:
        """按语义名查组件，如 by_name("第几轮") / by_name("格数")。
        不用记组件 id，直接对着示意图上的字找。"""
        p = int(page) if page is not None else None
        return [
            c for c in self.components
            if c.name == name and (p is None or p in c.applies_to)
        ]

    def bind_kind(self, component_id: str, kind: str | Kind) -> Component:
        """补挂组件类型用。可输入组件没绑定颜色时，靠这个接口补，框架不替你猜。"""
        c = self.get(component_id)
        k = kind.value if isinstance(kind, Kind) else str(kind).upper()
        if k not in c.kinds:
            c.kinds.append(k)
        return c

    # ---------- 导出 ----------
    def manifest(self) -> dict:
        return {
            "archive": self.archive,
            "canvas": list(self.size) if self.size else None,
            "pages": {str(k): v for k, v in sorted(self.jpg_files.items())},
            "layers": sorted(self.png_files),
            "component_count": len(self.components),
            "components": [c.to_dict() for c in self.components],
        }

    def export(self, path: str) -> str:
        with open(path, "w", encoding="utf-8") as f:
            dump(self.manifest(), f, ensure_ascii=False, indent=2)
        return path
