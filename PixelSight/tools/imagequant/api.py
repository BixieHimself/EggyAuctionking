"""Framework —— 对外的唯一入口。

框架本身并不有任何的脑子，只向判断程序提供接口：
    ① 外部程序实时把画面 push 进来（一秒 60 帧）
    ② 判断程序通过接口「获得情况」——可输出组件
    ③ 判断程序判断完，把结果「传回去执行」——点组件 / 可输入组件
"""
from __future__ import annotations

from io import BytesIO
from os import PathLike
from re import compile as re_compile
from time import sleep, time
from typing import Any

from numpy import abs as np_abs
from numpy import asarray, float32, ndarray
from PIL import Image

from .actions import ActionSink, NullSink
from .bid_input import BidInputHub
from .bids import BidTableHub
from .cards import CallbackChoiceSink, ChoiceNoticeHub, InfoCardHub
from .button_state import template_calibration
from .frame_hub import FrameHub
from .grid import GridView
from .grid_items import analyze_grid_items
from .gameplay import round_overlay_rows
from .grid_query import (
    GridQueryHistory, attach_unknown_outline, display_qualities,
    format_query_text, query_lines_from_qualities,
)
from .grid_trigger import GridTriggerHub, VisualTriggerMonitor, trigger_catalogue
from .grid_stitch import (CELL_H, GRID_LINE_MARGIN, _norm, closed_grid,
                          masked_shift, stitch_views)
from .intel_memory import IntelMemoryHub
from .keypad import template_boxes
from .models import Action, ActionResult, Kind, Observation
from .ocr import OCREngine, OCRScope
from .public import PublicFrameworkMeta, resolve
from .visual_match import VisualMatcher
from .registry import Registry
from .round_watch import (
    CallbackEventSink, EventSink, NullEventSink, RoundWatcher,
)
from .views import DetailViewHub


def _action_label(action: Action, c) -> str:
    """动作对外只给语义名，不暴露内部句柄。"""
    e = action.extra or {}
    for k in ("panel_button", "bid_key", "target", "name"):
        if e.get(k):
            return str(e[k])
    flags = {
        "confirm_bid": "确认出价", "open_bid_input": "打开出价输入",
        "close_bid_history": "关闭历史出价", "detail_toggle": "详情",
    }
    for k, v in flags.items():
        if e.get(k):
            return v
    return c.name or "该组件"


class Framework(metaclass=PublicFrameworkMeta):
    def __init__(
        self,
        archive: str | PathLike | None = None,
        *,
        ocr: Any = None,
        sink: ActionSink | None = None,
    ):
        self.registry = Registry(archive)
        self.frames = FrameHub()
        # 高精度帧槽：只给 crop()/OCR 裁框用，不参与每帧模板匹配。
        # frames 里的帧归一到标注画布尺度（VisualMatcher 的模板是同尺度裁出来的）；
        # 标注图只提供框坐标，真正喂 OCR 的应是未压缩的采集原帧按框等比换算的裁块。
        self._hires = None
        self._hires_scale = (1.0, 1.0)
        self.ocr = ocr if ocr is not None else OCREngine()
        self.ocr_scope = OCRScope()          # OCR 默认 sleep，只记账不拦截
        self.visual = VisualMatcher(self.registry)
        self.sink = sink if sink is not None else NullSink()
        self.choice_notice = ChoiceNoticeHub(self)   # 与 start/end 分开的独立通道
        self.info_cards_hub = InfoCardHub(self)
        self.detail_hub = DetailViewHub(self)
        self.intel_memory = IntelMemoryHub(self)
        self.grid_hub = GridView(self)
        self.bid_hub = BidTableHub(self)
        self.bid_input_hub = BidInputHub(self)
        self.round_watcher = RoundWatcher(self)
        self.grid_trigger = GridTriggerHub(self)
        # 四个画面出发点（系统情报 / 角色技能 / 情报卡 / 验宝点击）
        # 挂 push_frame 每帧一直匹配，边沿触发进同一条自动链路。
        self.grid_visual_trigger = VisualTriggerMonitor(self)
        # 查询接口自己的「本轮最后一次结果」缓存；与触发器层互不干涉
        self.grid_query_history = GridQueryHistory()
        if archive:
            self.load(archive)

    # ============ ① 装载 / 配置 ============
    def load(self, archive: str | PathLike | None = None) -> "Framework":
        self.registry.load(archive)
        return self

    def push_hires(self, frame: Any) -> None:
        """外部每来一帧顺便送一份未压缩采集原帧（PIL / numpy / 字节流）。

        crop() 优先用它按框坐标等比裁，供 OCR 识字；模板匹配仍只认 frames 的
        归一帧。没有送高精度帧时 crop() 自动回退 frames，行为不变。
        """
        try:
            self._hires = self.frames.normalize(frame)
            canvas = self.registry.size
            if canvas and len(canvas) >= 2 and canvas[0] and canvas[1]:
                self._hires_scale = (self._hires.shape[1] / float(canvas[0]),
                                     self._hires.shape[0] / float(canvas[1]))
        except Exception:
            self._hires = None
            self._hires_scale = (1.0, 1.0)

    def set_ocr(self, backend) -> None:
        self.ocr = backend

    def set_action_sink(self, sink: ActionSink) -> None:
        self.sink = sink

    def _read_text(self, crop, *, scope: str = "direct", keep: bool = False) -> str:
        """框架里唯一的 OCR 入口。调一次醒一次，读完立刻睡。

        keep=True 用于结算段：OCR 醒着按框轮着服务，转完才由状态机 sleep()。
        这里不拦任何调用，只把「谁在什么时候要转文字」记清楚。
        """
        self.ocr_scope.set_scope(scope)
        try:
            return self.ocr_scope.read(self.ocr.read, crop, scope)
        finally:
            if not keep:
                self.ocr_scope.sleep()

    # ============ ② 收帧：外部程序送动态画面 ============
    def push_frame(self, frame: Any, ts: float | None = None) -> int:
        """每来一帧调一次。frame 支持 numpy / PIL.Image / 图片字节流。

        收帧后由会话状态机跑一次（0.png 起点 / 绿框结束 / 两蓝休眠唤醒），
        其余识别是否自动跑也由它决定。不阻塞、不抛错。
        对外接口自始至终全开着，休眠只管框架自己每帧自动做的事。
        """
        seq = self.frames.push(frame, ts)
        w = self.round_watcher
        if w.running and w.auto_tick:
            try:
                w.tick()
            except Exception as e:
                w.last_error = str(e)
        try:
            self.choice_notice.tick(self.frames.latest()[2])
        except Exception as e:
            self.choice_notice.last_error = str(e)
        # 三个视觉模板一直在匹配：匹配上只记状态，等它消失那一帧才登记；
        # 验宝点击成功即登记。登记后等满 1~2 秒自动滑动 + 拼接 + 识别，
        # 结果覆盖本轮历史。查询进行中由监测器自己跳过。
        try:
            self.grid_visual_trigger.tick(self.frames.latest()[2])
        except Exception as e:
            self.grid_visual_trigger.last_error = str(e)
        return seq

    def latest_frame(self) -> ndarray | None:
        cur = self.frames.latest()
        return cur[2] if cur else None

    # ============ ③ 判断程序「获得情况」：可输出组件 ============
    def list_components(
        self,
        page: int | str | None = None,
        kind: str | Kind | None = None,
        color: str | None = None,
    ) -> list[dict]:
        return [c.to_dict() for c in self.registry.query(page, kind, color)]

    def get_component(self, name: str) -> dict:
        """按语义名查组件，返回语义名 / 颜色 / 框 / 叠加页，没有 id。"""
        return resolve(self, name).to_dict()

    def components_by_name(self, name: str, page: int | str | None = None) -> list[dict]:
        """按语义名查组件，如 components_by_name("格数")。"""
        return [c.to_dict() for c in self.registry.by_name(name, page)]

    def read_by_name(self, name: str, page: int | str | None = None) -> list[Observation]:
        """按语义名直接 OCR，如 read_by_name("第几轮")、read_by_name("价值大于")。"""
        return [self.read(c.id) for c in self.registry.by_name(name, page)]

    def bind_kind(self, name: str, kind: str | Kind):
        """按语义名补挂组件类型（可输入组件没绑颜色时用），不替你猜。"""
        c = resolve(self, name)
        return self.registry.bind_kind(c.id, kind).to_dict()

    def crop_box(self, box, *, hires: bool = True) -> ndarray:
        """按画布坐标框裁帧。hires=True 用未压缩采集原帧按等比换算裁（供 OCR）；
        否则回退归一帧（供与标注同尺度的判据）。
        """
        b = box
        if hires and self._hires is not None:
            sx, sy = self._hires_scale
            x1, y1 = int(round(b.x1 * sx)), int(round(b.y1 * sy))
            x2, y2 = int(round(b.x2 * sx)), int(round(b.y2 * sy))
            return self._hires[y1:y2, x1:x2]
        _seq, _ts, frame = self.frames.require()
        return b.crop(frame)

    def crop(self, name: str) -> ndarray:
        """按语义名裁当前帧，交给判断程序自己看 / 自己处理。

        有高精度帧时按画布框 × 比例裁它（坐标偏差约 1px，不压缩）；
        否则回退归一帧。模板匹配的 VisualMatcher 不走这里。
        """
        return self.crop_box(resolve(self, name).box)

    def read(self, name: str) -> Observation:
        """按语义名读绿框 / 蓝框：裁下来跑 OCR，返回识别文本。

        白框是格子矩阵，不是文字组件：格子态在任何路径下都不进 OCR
        （显式 read、read_many、snapshot 都算）。只有白框确实是历史情报态
        时才按需唤醒一次；情报链路自己走 _read_white()，不经这里。
        """
        c = resolve(self, name)
        obs = Observation(c.id, c.kinds, c.box.as_list(), name=c.name or "未命名组件")
        if not c.has(Kind.OUTPUT):
            obs.error = "该组件不是可输出组件"
            return obs
        if c.color == "white":
            if self.intel_memory.probe_view() != "history":
                obs.text = ""
                obs.note = ("白框是格子矩阵，不走 OCR；品质统计用 read_grid_items()，"
                            "逐格用 crop_cell()/read_cell()，历史情报用 check_intel_now()")
                return obs
            scope = "intel_history"
        else:
            scope = "direct"
        try:
            obs.text = self._read_text(self.crop(c.id), scope=scope)
        except Exception as e:
            obs.error = str(e)
        return obs

    def read_many(
        self,
        names: list[str] | None = None,
        page: int | str | None = None,
    ) -> list[Observation]:
        """按语义名批量读；不给 names 就读当前页所有可输出组件。"""
        if names is None:
            names = [c.name or c.id for c in self.registry.query(page=page, kind=Kind.OUTPUT)]
        return [self.read(n) for n in names]

    def which_page(self, topk: int = 3) -> list[dict]:
        """辅助量：当前帧与哪张 jpg 画面最接近。只给相似度，不做判断。"""
        _seq, _ts, frame = self.frames.require()
        cur = asarray(Image.fromarray(frame).resize((64, 32))).astype(float32)
        scores = []
        for no, name in self.registry.jpg_files.items():
            blob = self.registry.blob(name)
            if blob is None:
                continue
            with Image.open(BytesIO(blob)) as im:
                ref = asarray(im.convert("RGB").resize((64, 32))).astype(float32)
            mse = float(((cur - ref) ** 2).mean())
            scores.append({"page": no, "name": name, "mse": round(mse, 2)})
        scores.sort(key=lambda d: d["mse"])
        return scores[:topk]

    def snapshot(self, page: int | str | None = None) -> dict:
        """一次性把「当前帧上所有可输出组件的情况」交给判断程序。"""
        seq, ts, frame = self.frames.require()
        return {
            "seq": seq,
            "ts": ts,
            "canvas": [int(frame.shape[1]), int(frame.shape[0])],
            "page_guess": self.which_page(1),
            "observations": [o.to_dict() for o in self.read_many(page=page)],
        }

    # ============ ③-b 三选一情报卡（5.png） ============
    def info_cards(self) -> dict:
        """一次性返回三张卡：每张的文字内容 + 这张卡还剩几次刷新次数。

        次数由框架记账（卡出现即每张 2 次），不从画面上的「2/2」读取。
        """
        return self.info_cards_hub.state()

    def info_decide(self, card: int, decision: str, *, wait: bool = True,
                    timeout: float = 2.0) -> dict:
        """判断程序给结果：刷新 / 确定 + 卡序号 1/2/3。

        刷新后文字会变，所以会**重新返回**：等 ① 送进刷新后的新卡面，
        三张卡全部重新 OCR，返回里直接带新文字 + 各自剩余次数。
        wait=False 退回异步（只给 text_pending）；timeout 秒没等到新帧会降级说明。
        实际点击不落地，交给 ActionSink（外面那个做实际点击的东西）。
        """
        return self.info_cards_hub.decide(card, decision, wait=wait, timeout=timeout)

    def info_refresh(self, card: int, *, wait: bool = True,
                     timeout: float = 2.0) -> dict:
        return self.info_cards_hub.refresh(card, wait=wait, timeout=timeout)

    def info_confirm(self, card: int) -> dict:
        return self.info_cards_hub.confirm(card)

    def begin_card_round(self) -> dict:
        """显式开一轮新卡组（三张卡各恢复 2 次）。不调也行，
        确定之后下一次 info_cards() 会自动当作新一组卡「出现」。"""
        return self.info_cards_hub.begin_round()

    # ============ ③-c 情报历史：整合成两个接口 ============
    def view_intel_history(self) -> dict:
        """★ 查看历史：读框架攒下来的累积记录，不触发任何点击、不改画面。

        系统情报过多时新条目会把旧的挤出画面，这份存档就是留给判断程序
        拿旧情报做判断的，省掉滑动回去翻。每条带序号/时间/帧号/文字/来源。
        """
        return self.intel_memory.view_history()

    def check_intel_now(self, *, timeout: float = 2.0) -> dict:
        """★ 现在立马查：现场抓当前这一屏最新的历史，返回给判断程序。

        框架自己判详情按钮是上角还是下角、确认白框内容：
          上角（白框还是格子）→ 点详情展开 → 读历史 → 点详情关回格子
          下角（历史已在白框）→ 不重复点开，直接读 → 点详情关回格子
        两条分支收尾都让白框恢复格子，不影响后续验宝点格。
        这一份也追加进累积存档。
        """
        return self.intel_memory.check_now(timeout=timeout)

    # ============ ③-c2 角色技能情报识别（图片量化 pro 新增） ============
    def read_character_skill(self, frame=None, *, ocr: bool = False) -> dict:
        """★ 识别「角色技能情报」弹窗：纯模板匹配，**不 OCR**。

        `图片量化 pro.ppt` 的 `3.4.png#green#1` 大绿框
        [358,249,921,386] 框住整张弹窗。你给的空底板模板 + 右半不变区
        两路 OR，技能名 / 描述换了也能认；不读文字、不解析文案。

        `ocr` 参数只为兼容旧调用保留，恒不生效：这个绿框不是文字组件，
        组件表里也不挂 OUTPUT，`read()` 不会把它送进 OCR。
        返回 matched / 两路模板分数 / 绿框坐标；框架只识别，
        不替判断程序决定要不要因此重查格子。
        """
        from .views import CHAR_SKILL_SIGNAL
        # 纯诊断接口：不 push_frame、不登记触发、不改任何历史。
        arr = frame if frame is not None else self.latest_frame()
        if arr is None:
            return {"ok": False, "matched": False,
                    "error": "还没有收到任何画面，外部程序要先 push_frame"}
        vis = self.visual.char_skill_visible(arr)
        cs = self.registry.by_name("角色技能情报")
        return {
            "ok": True,
            "matched": vis["visible"],
            "kind": "角色技能" if vis["visible"] else "",
            "signal": CHAR_SKILL_SIGNAL,
            "method": "template_only",
            "source": "assets/角色技能情报_空底板.png + 角色技能情报_右半.png",
            "box": cs[0].box.as_list() if cs else [358, 249, 921, 386],
            "visual": vis,
            "text": "", "ocr_used": False,
            "note": ("纯图片匹配，不 OCR；弹窗遮挡白框格子。判断程序拿到 "
                     "kind=角色技能 后自己决定是否等稳定再查一轮格子，"
                     "触发器链路会自动登记这一轮，框架不替你判断"),
        }

    def intel_popup_state(self, frame=None) -> dict:
        """一次判当前画面是哪种情报：系统情报 / 角色技能 / 自选情报卡 / 无。

        纯图片匹配，不唤醒 OCR；三个信号互不排斥，可能同时命中。
        诊断接口不 push_frame、不登记触发、不改历史。
        """
        arr = frame if frame is not None else self.latest_frame()
        if arr is None:
            return {"ok": False, "kinds": [], "primary": None,
                    "error": "还没有收到任何画面"}
        system = self.visual.match("intel_reveal", arr)
        skill = self.visual.char_skill_visible(arr)
        cards = self.visual.choice_visible(arr)
        kinds = []
        if system.get("matched"):
            kinds.append("系统情报")
        if skill.get("visible"):
            kinds.append("角色技能")
        if cards.get("visible"):
            kinds.append("自选情报")
        return {"ok": True, "kinds": kinds,
                "primary": kinds[0] if kinds else None,
                "signals": {"系统情报": system, "角色技能": skill,
                            "自选情报": cards},
                "note": "纯图片匹配；不 OCR、不点击、不替判断程序做决定"}

    def occlusion_state(self, frame=None) -> dict:
        """校检器只读诊断：这一帧有没有轮次横幅挡着白框。

        纯图片匹配、不 OCR、不 push_frame、不登记触发、不写历史。判断程序
        想看「为什么还不查询」就调这个；真正的等待由 grid_trigger 层的
        OcclusionGate 做，本接口只返回当前帧的探测结果。
        """
        arr = frame if frame is not None else self.latest_frame()
        if arr is None:
            return {"ok": False, "blocked": False,
                    "error": "还没有收到任何画面，外部程序要先 push_frame"}
        from .grid_occlusion import probe_occlusion
        p = probe_occlusion(arr)
        return {"ok": True, **p,
                "gate": self.grid_trigger.occlusion.snapshot(),
                "method": "template_only",
                "note": ("轮次横幅左侧贴边 + 条纹锚点双条件；命中时触发器会"
                         "等到横幅消失且连续 3 帧干净后才滑动拼接识别")}

    def _intel_gate(self, arr) -> dict:
        """格子查询/验宝前的统一门控：情报弹窗盖住白框时不能滑动拼接。

        旧包只认「即将揭晓情报」；现在补上角色技能大绿框的纯模板匹配。
        两张技能模板都在 assets/，不依赖素材包里那一页状态 jpg，
        所以旧包 / pro 包 / 不带状态页的包，门控行为一致。
        """
        system = self.visual.match("intel_reveal", arr)
        skill = self.visual.match("char_skill", arr)
        hit = bool(system.get("matched") or skill.get("matched"))
        names = []
        if system.get("matched"):
            names.append("「即将揭晓情报」")
        if skill.get("matched"):
            names.append("角色技能情报弹窗")
        return {
            "blocked": hit,
            "reason": (f"{'、'.join(names)}仍在，本轮不滑动拼接；等信号消失后再调"
                       if hit else ""),
            "score": round(max(float(system.get("score") or 0),
                               float(skill.get("score") or 0)), 4),
            "sources": names,
            "system": system, "char_skill": skill,
        }

    # ============ ③-d 白框自动切格（格子详内容） ============
    def grid_cells(self, *, rows: int | None = None,
                   cols: int | None = None) -> dict:
        """自动按网格线把白框切成 N×M 子格，返回每格编号/行列/框/中心点。
        实测 80 格 = 10 列 × 8 行。不改顶层组件表。"""
        return self.grid_hub.cells(rows=rows, cols=cols)

    def crop_cell(self, index: int) -> ndarray:
        return self.grid_hub.crop_cell(index)

    def read_cell(self, index: int) -> str:
        """第 index 格单独 OCR。框架只返回文字，不判断格子里是什么。"""
        return self.grid_hub.read_cell(index)

    def read_all_cells(self, *, rows: int | None = None,
                       cols: int | None = None) -> list[dict]:
        return self.grid_hub.read_all(rows=rows, cols=cols)

    def read_grid_items(self, frame, *, rows: int = 8,
                        cols: int = 10,
                        item_groups: list | None = None) -> dict:
        """★ 格子信息唯一入口：调一次就给完整地图的七品质统计。

        程序传**整帧**进来，框架按 5.4.2.1.png 白框自己裁出格子区域。
        为了拿到完整信息，框架会自动发滑动指令给 ③：先回顶、再逐屏滑到底，
        收帧拼接成一张长图，然后识别返回。判断程序不用自己滑、不用送多帧。

        滑不动 / 没接执行器 / 等不到新画面时，原样退回单屏口径：一屏照数，
        被画面边缘截断的物品标 incomplete 并带上贴哪条边。三张标定图的标准
        答案挂的就是这条单屏路径，不受自动滑动影响。

        **门控**：「即将揭晓情报」还在时白框可能正被情报历史态占用，不算格子；
        图片匹配命中就不发任何滑动、本轮只按单屏返回，等信号消失再调才拼。
        """
        arr = self.frames.normalize(frame)
        declared = self.read_grid_count(arr)
        whites = [c for c in self.registry.all() if c.color == "white"]
        if not whites:
            raise RuntimeError("包里没有白框（拍卖屏格子矩阵）")
        white_box = whites[0].box.as_list()
        overlay_rows = round_overlay_rows(arr, white_box, rows)
        crop = self._crop_white(arr)
        gate = self._intel_gate(arr)
        if gate["blocked"]:
            out = analyze_grid_items(crop, rows=rows, cols=cols,
                                     overlay_rows=overlay_rows)
            out["auto_swipe"] = False
            out["gate_blocked"] = True
            out["gate_score"] = gate["score"]
            out["gate_sources"] = gate["sources"]
            out["warnings"] = [
                f"{gate['reason']}（图片匹配 {gate['score']:.3f}）"]
            result = self._apply_declared(out, crop, None, declared, cols,
                                          overlay_rows=overlay_rows)
            return self._attach_query_format(result, crop, item_groups)
        out = self._auto_stitch_grid(crop, rows=rows, cols=cols,
                                     overlay_rows=overlay_rows)
        long_rgb = (getattr(self, "_last_grid_long", None)
                    if out.get("auto_swipe") else None)
        result, base = self._apply_declared(
            out, crop, long_rgb, declared, cols, return_image=True,
            overlay_rows=overlay_rows)
        return self._attach_query_format(result, base, item_groups)

    def _attach_query_format(self, out: dict, image,
                             item_groups: list | None = None) -> dict:
        """在 qualities 每个品质后面补「未知轮廓 N 个 + 坐标」，不改原值。"""
        try:
            return attach_unknown_outline(
                out, image, rows=out.get("rows"), cols=out.get("cols"),
                inspect_level=self.grid_trigger.inspect_level,
                item_groups=item_groups)
        except Exception as e:
            out["query_format_error"] = str(e)
            return out

    # ============ ②-b 格数：藏品箱格子总数的权威来源 ============
    _COUNT_RE = re_compile(r"(\d{2,4})\s*格?")

    # 逐屏收帧参数。判据来自搬运的 vendor 匹配内核的 fail-closed：
    # similarity>=0.82 且 distinct_margin>=0.01 才收帧，不是画面绝对差。
    # SVID 里技能弹窗帧 similarity 只有 0.649，直接拒绝；真实 1~5 行
    # 位移是 0.968~0.988。详见 grid_stitch_vendor.py。
    _SWIPE_STEP_ROWS = 4
    _SWIPE_WAIT_S = 0.12
    _SWIPE_STALL_LIMIT = 2
    _SWIPE_MAX_SCREENS = 20

    def read_grid_count(self, frame=None) -> dict:
        """★ 直接类型：读 5.4.2.1.png 里那个「格数」绿框。

        OCR 出来是「80格 / 130格 / 160格」这类藏品箱格子总数，不是
        rows×10 的拍脑袋值。调一次唤醒 OCR 一次、读完就睡；框里没字
        （全黑 / 过场 / 别的页面）就不唤醒、不编数，返回 ok=False。
        """
        base = {"ok": False, "cells": None, "text": "", "rows": None,
                "cols": 10, "source": "格数"}
        if frame is None:
            cur = self.frames.latest()
            arr = cur[2] if cur else None
        else:
            arr = self.frames.normalize(frame)
        if arr is None:
            return base
        cs = self.registry.by_name("格数")
        if not cs:
            return base
        x1, y1, x2, y2 = cs[0].box.as_list()
        if arr.shape[0] < y2 or arr.shape[1] < x2:
            return base
        crop = arr[y1:y2, x1:x2]
        if float(crop.std()) < 4.0:
            return base
        try:
            text = self._read_text(crop, scope="direct")
        except Exception as e:
            base["error"] = str(e)
            return base
        base["text"] = text or ""
        m = self._COUNT_RE.search(text or "")
        if not m:
            return base
        cells = int(m.group(1))
        if not (20 <= cells <= 2000):
            return base
        base["ok"] = True
        base["cells"] = cells
        base["rows"] = cells // 10
        base["warnings"] = [] if cells % 10 == 0 else [
            f"格数 {cells} 不能被 10 整除，行数按整除取整，列数口径可能不符"]
        return base

    def _apply_declared(self, out, arr, long_rgb, declared, cols, *,
                        return_image: bool = False,
                        overlay_rows: set[int] | None = None):
        """用 UI 声明的格数校正统计口径。

        格数是权威：拼接/单屏得到的长图裁到 declared_rows×46 高再统计，
        多出来的行（技能弹窗造成的伪位移、视口外的空白网格）直接丢掉，
        不足的行如实标 map_incomplete。declared 无效时一个统计字段都不动，
        三张标定图的标准答案因此保持原样。

        技能横幅这类浮层由搬运的 vendor 匹配内核按 confidence fail-closed
        拒绝，不再产生伪位移；裁图只负责把视口 8 行收进声明的地图行数。
        """
        cells = declared.get("cells") if declared else None
        if not declared or not declared.get("ok") or not cells:
            out["declared_cells"] = cells
            out["declared_rows"] = None
            out["grid_cells"] = out["rows"] * out["cols"]
            out["trimmed"] = False
            out["map_incomplete"] = False
            return (out, arr) if return_image else out
        drows = max(1, cells // cols)
        base = long_rgb if long_rgb is not None else _norm(arr)
        orig_rows = max(1, base.shape[0] // CELL_H)
        # 按 rows*46 硬裁会把最后一行的底边格线切掉，那一行不闭合，
        # 用户数出来就少 cols 个格子（6 行裁 276 实测只有 50 格）。
        # 多留 GRID_LINE_MARGIN 把第 drows+1 条横线收进来，再对齐回整格高。
        target_h = drows * CELL_H + GRID_LINE_MARGIN
        trimmed = base.shape[0] > target_h
        if trimmed:
            base = base[:target_h].copy()
        fit_h = drows * CELL_H
        if base.shape[0] > fit_h:
            base = asarray(Image.fromarray(base).resize(
                (base.shape[1], fit_h), Image.LANCZOS))
        incomplete = base.shape[0] < fit_h
        eff_rows = max(1, base.shape[0] // CELL_H)
        remapped = ({r for r in overlay_rows if r < eff_rows}
                    if overlay_rows else None)
        new = analyze_grid_items(base, rows=eff_rows, cols=cols,
                                 no_resize=True, overlay_rows=remapped)
        for k in ("screens", "swipes", "auto_swipe", "tops", "rewound",
                  "rewind_swipes", "swipe_actions", "rewind_actions", "note",
                  "gate_blocked", "gate_score", "official_assets"):
            if k in out:
                new[k] = out[k]
        warnings = list(out.get("warnings") or [])
        warnings += list(declared.get("warnings") or [])
        if trimmed:
            warnings.append(
                f"视口画了 {orig_rows} 行网格，UI 声明的地图只有 {drows} 行，"
                f"下面 {orig_rows - eff_rows} 行是视口外空白，已裁掉")
        if incomplete:
            warnings.append(
                f"只拼到 {eff_rows} 行，声明是 {drows} 行，地图还没滑到底")
        closed, closed_rows, closed_cols = closed_grid(base, cols)
        missing = cells - closed
        if missing > 0:
            warnings.append(
                f"实测只闭合 {closed} 格（{closed_rows} 行 × {closed_cols} 列），"
                f"比声明的 {cells} 格少 {missing} 格，拼接还没补全")
        new["warnings"] = warnings
        new["rows"] = eff_rows
        new["cols"] = cols
        new["declared_cells"] = cells
        new["declared_rows"] = drows
        new["grid_cells"] = eff_rows * cols
        new["closed_cells"] = closed
        new["closed_rows"] = closed_rows
        new["closed_cols"] = closed_cols
        new["missing_cells"] = missing
        new["trimmed"] = trimmed
        new["map_incomplete"] = bool(incomplete or missing > 0)
        return (new, base) if return_image else new

    def _crop_white(self, arr):
        """整帧按 png 白框裁出格子区域；已经是白框裁图就原样返回。"""
        whites = [c for c in self.registry.all() if c.color == "white"]
        if not whites:
            return arr
        box = whites[0].box
        if arr.shape[0] >= box.y2 and arr.shape[1] >= box.x2:
            return arr[box.y1:box.y2, box.x1:box.x2]
        return arr

    def _send_swipe(self, direction: str, step_rows: int = 4) -> bool:
        """框架主动发一条滑动指令给 ③，不走 execute 的组件 kinds 校验。

        direction="down" 手指向下滑=看上面的内容（回顶）；"up" 看下面的内容。
        外部执行器收到后滑动，并由 ① 持续 push_frame 把新画面送回来。
        """
        whites = [c for c in self.registry.all() if c.color == "white"]
        if whites:
            box = whites[0].box
            cx, cy = (box.x1 + box.x2) // 2, (box.y1 + box.y2) // 2
            dy = round(step_rows / 8 * (box.y2 - box.y1))
        else:
            cx, cy, dy = 640, 310, 220
        a = Action("swipe", "", target="拍卖屏格子矩阵", point=(cx, cy),
                   extra={"grid_swipe": True, "direction": direction,
                          "step_rows": step_rows, "dy_px": dy})
        try:
            return bool(self.sink.deliver(a))
        except Exception:
            return False

    def _await_frame(self, prev_seq, timeout: float):
        deadline = time() + timeout
        while time() < deadline:
            cur = self.frames.latest()
            if cur is not None and cur[0] != prev_seq:
                return cur
            sleep(0.005)
        return None

    def _auto_stitch_grid(self, arr, *, rows: int = 8, cols: int = 10,
                          overlay_rows: set[int] | None = None) -> dict:
        """唯一入口的内部实现：回顶 → 逐屏滑到底 → 拼接识别 → 倒着滑回去。

        判断程序只调 read_grid_items(frame) 一次。框架先发滑动回顶，再逐屏
        滑到底，每屏比对行指纹判是否真的移动了；连续两次没动就判到底。
        **拼接和识别的结果先记下来，再把刚才逐屏往下的滑动动作倒着做一遍**
        （逆序 + 反方向），让界面滑回顶部，这一遍的帧不参与拼接。
        没有接执行器、或发了滑动但等不到新画面，就原样退回旧的单屏口径，
        三张标定图的标准答案因此一条不动。
        """
        views = [arr]
        swipes = 0
        step = self._SWIPE_STEP_ROWS
        max_screens = self._SWIPE_MAX_SCREENS
        wait = self._SWIPE_WAIT_S
        stall_limit = self._SWIPE_STALL_LIMIT
        down_actions: list[str] = []      # 逐屏往下的动作，倒着做用

        def sweep(direction: str, log: list[str] | None = None) -> bool:
            nonlocal swipes
            stall = 0
            for _ in range(max_screens):
                prev = self.frames.latest()
                prev_seq = prev[0] if prev else None
                if not self._send_swipe(direction, step):
                    return False
                swipes += 1
                cur = self._await_frame(prev_seq, wait)
                if cur is None:
                    return False
                new = self._crop_white(cur[2])
                shift, similarity, accepted = masked_shift(views[-1], new)
                moved = (accepted and shift != 0)
                if moved:
                    views.append(new)
                    if log is not None:
                        log.append(direction)
                    stall = 0
                else:
                    stall += 1
                    if stall >= stall_limit:
                        break
            return True

        def rewind(actions: list[str]) -> tuple[int, list[str]]:
            """把动作序列倒着做一遍：逆序取，每条方向取反。"""
            opposite = {"up": "down", "down": "up"}
            done = 0
            warnings: list[str] = []
            for d in reversed(actions):
                prev = self.frames.latest()
                prev_seq = prev[0] if prev else None
                if not self._send_swipe(opposite[d], step):
                    warnings.append("回卷滑动指令没发出去")
                    break
                done += 1
                if self._await_frame(prev_seq, wait) is None:
                    warnings.append("回卷后没等到新画面")
            return done, warnings

        ok = sweep("down")
        if ok:
            ok = sweep("up", down_actions)
        if ok and len(views) > 1:
            r = stitch_views(views, step_rows=step)
            if r.rows <= rows:
                # 真机一次滑动未必正好是 4 行（这段视频实测 5 行 / 230px）。
                # 锁步长只是周期重复内容的消歧手段，不该把真实位移一票否决。
                r = stitch_views(views)
            if r.rows > rows:
                out = analyze_grid_items(r.long_rgb, rows=r.rows, cols=cols,
                                         no_resize=True,
                                         overlay_rows=overlay_rows)
                out["rows"] = r.rows
                out["cols"] = cols
                out["screens"] = r.used
                out["warnings"] = list(r.warnings)
                out["tops"] = list(r.tops)
                out["swipes"] = swipes
                out["auto_swipe"] = True
                out["note"] = ("按自动滑动拼接后的完整地图统计：框架自己发滑动、"
                               "收帧、拼长图、识别，再把滑动倒着做一遍回到顶部；"
                               "行数由帧间重叠推出，跨屏物品合并为一件，"
                               "不再标 incomplete。")
                self._last_grid_long = r.long_rgb
                rewound, rw = rewind(down_actions)
                out["rewind_swipes"] = rewound
                out["rewound"] = rewound == len(down_actions)
                out["swipe_actions"] = list(down_actions)
                out["rewind_actions"] = [{"up": "down", "down": "up"}[d]
                                         for d in reversed(down_actions)]
                out["warnings"].extend(rw)
                return out
        return analyze_grid_items(arr, rows=rows, cols=cols,
                                 overlay_rows=overlay_rows)

    def click_cell(self, index: int, **extra):
        """验宝点第 index 格：取该格中心，把点击指令交给 ③。"""
        return self.grid_hub.click_cell(index, **extra)

    # ============ ③-e 格子显示态：轮廓 / 品质分开读 ============
    def read_grid_display(self, frame=None, *, item_groups: list | None = None) -> dict:
        """★ 按官方五级显示态读整屏格子：轮廓是轮廓、品质是品质。

        和 `read_grid_items` 的旧「七品质连片」口径并存、互不影响。
        逐格返回 display_type / quality / has_quality / has_outline /
        knowledge / 验宝点一下会补什么（`inspect_next`）。
        行数取格数组件声明 / 10。
        """
        from .grid_display import analyze_grid_display
        if frame is not None:
            self.push_frame(frame)
        cur = self.frames.latest()
        if cur is None:
            return {"ok": False, "error": "还没有收到任何画面，外部程序要先 push_frame"}
        arr = cur[2]
        crop = self._crop_white(arr)
        declared = self.read_grid_count(arr)
        cells = declared.get("cells")
        declared_rows = (max(1, cells // 10) if cells else 8)
        # 当前帧白框只有 8 行视口；声明行数是完整地图，不拿来切当前屏。
        view_rows = min(8, declared_rows) if cells else 8
        out = analyze_grid_display(crop, rows=view_rows, cols=10,
                                   item_groups=item_groups)
        out.update({"ok": True, "declared_cells": cells,
                    "declared_rows": declared_rows,
                    "view_rows": view_rows,
                    "source": "五级显示态+官方贴图指纹"})
        # 同构的 qualities：品质字段后面直接跟「还有N个未知轮廓的X品质」+坐标
        out["qualities"] = display_qualities(out)
        oo = out["qualities"]["未知"].get("outline_only") or {}
        out["unknown_outline_total"] = sum(
            (v.get("unknown_outline") or {}).get("count", 0)
            for q, v in out["qualities"].items() if q != "未知")
        out["outline_only_count"] = oo.get("count", 0)
        out["outline_only_cells"] = oo.get("cells_total", 0)
        out["query_lines"] = query_lines_from_qualities(out["qualities"])
        out["query_text"] = format_query_text(out)
        out["coord_note"] = ("Y=横列1..10，X=竖行1..总行数；"
                             "与 fw.inspect_cell(Y, X) 同一口径")
        out["outline_coord_note"] = ("只有轮廓的藏品按整件 w×h 矩形展开，"
                                     "N 格返回 N 个坐标，4 格就 4 个")
        return out

    # ============ ③-e2 查询接口 / 触发器 / 本轮历史 ============
    def read_grid_query(self, frame=None, *, round_no: int | None = None,
                        remember: bool = True,
                        item_groups: list | None = None) -> dict:
        """★ 查一次：滑动 → 拼接 → 识别 → 返回老格式 + 坐标；并覆盖本轮历史。

        还是 `read_grid_items` 的「那种格式」（品质 → count/占格数），
        每个品质字段后面多了：
          * `known_outline` —— 品质+轮廓齐的件数/占格数（老格式原值）
          * `unknown_outline` —— 「还有N个未知轮廓的X品质」+ 每个的 Y/X 坐标
            （六个品质全覆盖；判断程序拿到坐标先判值不值得验宝，
             值就 `fw.inspect_cell(Y, X)` 补轮廓）
        未知栏另有 `outline_only` —— 只有轮廓、没有品质的藏品，写「未知」、
        带格数，**N 格就给 N 个坐标**（4 格返回 4 个）。

        结果只存「本轮最后一次」，上一次一律覆盖；`grid_last_query()`
        就是取这份。轮次号变了自动作废旧结果。
        """
        arr = frame if frame is not None else self.latest_frame()
        if arr is None:
            return {"ok": False, "error": "还没有收到任何画面"}
        out = self.read_grid_items(arr, item_groups=item_groups)
        out["query_text"] = format_query_text(out)
        out["round_no"] = round_no
        if remember:
            self.grid_query_history.store(out, round_no=round_no)
        return out

    def grid_query_new_round(self, round_no: int | None = None) -> dict:
        """★ 轮次边界：查询接口的本轮最后一次结果立刻作废。"""
        return self.grid_query_history.new_round(round_no)

    def grid_query_clear(self) -> dict:
        """清空查询接口缓存（不碰触发器层）。"""
        return self.grid_query_history.clear()

    def on_grid_event(self, name: str, *, payload=None,
                      round_no: int | None = None, ts: float | None = None) -> dict:
        """★ 把代码里的触发器事件喂进来（PlayerDefDiff / NotifyPy 原名）。

        认 `collection_display`、`effect_triggered`、`inspect_notify`、
        `information_notify`、`game_stage_change` 等；
        `information_refreshed` 这类只换卡面的会明确拒绝，不空翻格子。
        """
        return self.grid_trigger.on_remote_event(
            name, payload=payload, round_no=round_no, ts=ts)

    def grid_trigger_tick(self, *, now: float | None = None,
                          force: bool = False) -> dict:
        """每帧/每循环调一次：触发后等满 1~2 秒才滑动拼接识别，没到点不阻塞。"""
        return self.grid_trigger.tick(now=now, force=force)

    def grid_query_now(self, *, force: bool = False) -> dict:
        """不等稳定，立刻滑动拼接识别一次，结果覆盖本轮历史。"""
        return self.grid_trigger.query_now(force=force)

    def grid_new_round(self, round_no: int | None = None) -> dict:
        """★ 轮次边界：本轮历史立刻清空，旧一轮结果一条不留。"""
        return self.grid_trigger.new_round(round_no)

    def grid_last_query(self) -> dict:
        """★ 判断程序调这个：返回本轮最后一次「滑动+拼接+识别」的结果。

        优先取查询接口 `read_grid_query` 存的那份；它空了才回退到
        触发器层自己查过的那份（两边都只保留本轮最后一次）。
        """
        q = self.grid_query_history.last_query()
        if q.get("ok"):
            return q
        t = self.grid_trigger.last_query()
        return t if t.get("ok") else q

    def grid_trigger_state(self) -> dict:
        s = self.grid_trigger.state()
        s["visual_monitor"] = self.grid_visual_trigger.state()
        return s

    def grid_visual_trigger_state(self) -> dict:
        """四个画面出发点当前是否在匹配、边沿状态与触发日志条数。"""
        return self.grid_visual_trigger.state()

    def grid_trigger_catalogue(self) -> list[dict]:
        """四类触发器 + 统一收口，全部带 .luac 文件名与行号。"""
        return trigger_catalogue()

    # ============ ③-f 验宝：Y×X 坐标 → 滑动到达 → 点击 ============
    _INSPECT_VIEW_ROWS = 8
    _INSPECT_VIEW_COLS = 10
    _INSPECT_MAX_SWIPES = 8

    def _grid_scroll_top(self, white) -> int | None:
        """右侧滚动条滑块顶 y（归一化 445×368 视口）。

        三段无干扰录屏实测：顶位 4~132、中位 105~234、底位 230~358。
        没有亮线（地图不足一屏 / 无滚动条）返回 None。
        """
        v = _norm(white)
        strip = v[:, 435:445].mean(2)
        ys = [y for y in range(v.shape[0]) if float(strip[y].max()) > 150]
        return min(ys) if ys else None

    def inspect_cell(self, Y: int, X: int, *, frame=None,
                     rewind: bool = True) -> dict:
        """★ 验宝：传 Y×X 坐标，框架自动滑动到目标格并点击。

        坐标口径：**Y = 横向列 1..10，X = 竖向行 1..总行数**，都是 1-based。
        总行数 = 格数组件声明 / 10（60格→6行、80格→8行、110格→11行）。
        对应解包代码里的 `Inspect(x,y)` / `NewbieCmdInspect(row,col)`：
        col=Y（横）、row=X（竖），数值顺序是「列在前、行在后」。

        框架负责：校验 → 门控（「即将揭晓情报」还在就不动）→ 回顶 →
        需要时逐屏下滑把目标行送进 8 行视口 → 点该格中心 →
        把下滑动作倒着做一遍回顶（rewind=False 可关）。
        判断程序不用自己滑、不用算像素、不用管界面停在哪一屏。

        没接执行器时仍会在当前屏点击；滑动等不到新画面则按已滑到底推断
        视口顶行，并在 warnings 里写明是推断值，不静默假装精确。
        """
        out = {"ok": False, "Y": Y, "X": X, "col": Y, "row": X,
               "clicked": False, "swipes": 0, "warnings": []}
        # 外部通道注入的服务端运行时状态（纯视觉时为空，行为与旧版一致）。
        # `inspect_num` 是剩余验宝次数，点空格也照扣（handle_inspect 日志
        # `empty-all ... cost=%d remain=%s`）；没余额就不发任何动作。
        rt = self.grid_trigger.runtime
        out["inspect_level"] = self.grid_trigger.inspect_level
        if rt.get("inspect_num") is not None:
            out["inspect_num"] = rt["inspect_num"]
            if int(rt["inspect_num"]) <= 0:
                out["inspect_gate"] = {"allowed": False,
                                       "reason": "no_remain"}
                out["error"] = "验宝余额为 0，本轮不点击"
                return out
        if frame is not None:
            self.push_frame(frame)
        cur = self.frames.latest()
        if cur is None:
            out["error"] = "还没有收到任何画面，外部程序要先 push_frame"
            return out
        arr = cur[2]

        gate = self._intel_gate(arr)
        if gate["blocked"]:
            out["gate_blocked"] = True
            out["gate_score"] = gate["score"]
            out["gate_sources"] = gate["sources"]
            out["warnings"].append(f"{gate['reason']}，本轮不滑动不点击")
            return out

        declared = self.read_grid_count(arr)
        cells = declared.get("cells")
        total_rows = (max(1, cells // self._INSPECT_VIEW_COLS)
                      if cells else self._INSPECT_VIEW_ROWS)
        out["cells"] = cells
        out["total_rows"] = total_rows
        if not isinstance(Y, int) or not isinstance(X, int):
            out["error"] = "Y / X 必须是整数（1-based）"
            return out
        if not (1 <= Y <= self._INSPECT_VIEW_COLS):
            out["error"] = f"Y={Y} 越界，横向固定 {self._INSPECT_VIEW_COLS} 列"
            return out
        if not (1 <= X <= total_rows):
            out["error"] = f"X={X} 越界，本局共 {total_rows} 行（{cells}格）"
            return out
        whites = [c for c in self.registry.all() if c.color == "white"]
        if not whites:
            out["error"] = "包里没有白框（拍卖屏格子矩阵）"
            return out
        white = whites[0]
        wait = self._SWIPE_WAIT_S
        step = self._SWIPE_STEP_ROWS

        def now_white():
            c = self.frames.latest()
            return self._crop_white(c[2]) if c else None

        def swipe(direction: str) -> bool:
            seq = self.frames.latest()[0]
            if not self._send_swipe(direction, step):
                out["warnings"].append(f"{direction} 滑动指令没发出去")
                return False
            return self._await_frame(seq, wait) is not None

        # 回顶：滑块不在顶就往回滑，最多 _INSPECT_MAX_SWIPES 次
        for _ in range(self._INSPECT_MAX_SWIPES):
            w = now_white()
            if w is None:
                break
            t = self._grid_scroll_top(w)
            if t is None or t < 60:
                break
            if not swipe("down"):
                break

        # 逐屏下滑，直到目标行落进 8 行视口
        view_top = 1
        max_top = max(1, total_rows - self._INSPECT_VIEW_ROWS + 1)
        down_actions: list[str] = []
        prev_w = now_white()
        while (X > view_top + self._INSPECT_VIEW_ROWS - 1
               and len(down_actions) < self._INSPECT_MAX_SWIPES):
            seq = self.frames.latest()[0]
            if not self._send_swipe("up", step):
                out["warnings"].append("下滑指令没发出去")
                break
            new = self._await_frame(seq, wait)
            if new is None:
                out["warnings"].append("下滑后没等到新画面，按已滑到底推断")
                view_top = max_top
                down_actions.append("up")
                break
            nw = self._crop_white(new[2])
            shift, sim, accepted = masked_shift(prev_w, nw)
            if accepted and shift > 0:
                view_top += shift
            else:
                view_top = max_top
                out["warnings"].append(
                    f"位移未确认（similarity={sim:.3f}），按已滑到底推断视口顶行")
            view_top = max(1, min(view_top, max_top))
            down_actions.append("up")
            prev_w = nw
            if view_top >= max_top:
                break
        out["view_top"] = view_top
        out["swipes"] = len(down_actions)
        out["max_top"] = max_top

        view_row = X - view_top + 1
        if not (1 <= view_row <= self._INSPECT_VIEW_ROWS):
            out["error"] = f"目标行 X={X} 没落进视口（顶行 {view_top}）"
            return out
        out["view_row"] = view_row

        x1, y1, x2, y2 = white.box.as_list()
        px = int(x1 + (Y - 0.5) * (x2 - x1) / self._INSPECT_VIEW_COLS)
        py = int(y1 + (view_row - 0.5) * (y2 - y1) / self._INSPECT_VIEW_ROWS)
        action = Action(
            "click", white.id, point=(px, py),
            extra={"grid_inspect": True, "Y": Y, "X": X,
                   "col": Y, "row": X, "view_top": view_top,
                   "view_row": view_row, "index": (view_row - 1)
                   * self._INSPECT_VIEW_COLS + Y})
        try:
            out["delivered"] = bool(self.sink.deliver(action))
        except Exception as e:
            out["error"] = f"点击动作落地失败：{e}"
            return out
        out["point"] = (px, py)
        out["action"] = action.to_dict()
        out["clicked"] = True

        if rewind and down_actions:
            for _ in reversed(down_actions):
                swipe("down")
            out["rewound"] = True
            out["rewind_swipes"] = len(down_actions)
        else:
            out["rewound"] = False
            out["rewind_swipes"] = 0
        # 验宝是第四个出发点：程序传入 Y×X → 框架点击成功 → 格子要变了。
        # 登记后走同一条自动链路（等稳定 → 滑动拼接识别 → 覆盖本轮历史）。
        try:
            out["trigger"] = self.grid_visual_trigger.notify_inspect(
                Y, X, detail={"point": out["point"], "view_top": view_top,
                              "view_row": view_row, "swipes": out["swipes"]})
        except Exception as e:
            out["trigger_error"] = str(e)
        out["ok"] = True
        return out

    # ============ ③-e 第 6 页：历史出价表结构化解析 ============
    def bid_history(self, *, rows: int | None = None,
                    cols: int | None = None) -> dict:
        """点开历史出价页后，一次返回结构化整张表。

        按表格线切成 5 行 × 6 列，逐格 OCR，返回：
        title / rounds / players / cells / bids / by_player / raw_text。
        框架只切格+OCR+组装，不判断谁出价高、不决定跟不跟价。
        """
        return self.bid_hub.parse(rows=rows, cols=cols)

    def crop_bid_cell(self, row: int, col: int) -> ndarray:
        """历史出价表第 row 行第 col 列的裁图（0=表头/玩家名列）。"""
        return self.bid_hub.crop_cell(row, col)

    def read_bid_cell(self, row: int, col: int) -> dict:
        """单个出价格 OCR，返回 text / value / status（已出价 / 未出价 / 无法解析）。"""
        return self.bid_hub.read_cell(row, col)

    def close_bid_history(self):
        """点右上角 X 关闭历史出价页，指令交给 ③。"""
        return self.bid_hub.close()

    def open_bid_history(self, *, timeout: float = 2.0,
                         rows: int | None = None,
                         cols: int | None = None,
                         auto_close: bool = True) -> dict:
        """★ 请求历史出价：点「历史出价」→ 表格变文字/结构化返回 → **自动点 X 关闭**。

        一条接口搞定，自动关闭不影响后续。返回里带 text（表格文字）、
        cells/bids/by_player（结构化）、closed、close_click。
        auto_close=False 可只点开不关（判断程序自己调 close_bid_history()）。
        """
        return self.bid_hub.request(timeout=timeout, rows=rows, cols=cols,
                                    auto_close=auto_close)

    def request_bid_history(self, *, timeout: float = 2.0,
                            rows: int | None = None,
                            cols: int | None = None,
                            auto_close: bool = True) -> dict:
        """open_bid_history() 的同义名，按你「请求历史出价」的说法留的。"""
        return self.open_bid_history(timeout=timeout, rows=rows, cols=cols,
                                     auto_close=auto_close)

    # ============ ③-f 出价输入（按模板真实独立框重做） ============
    def template_boxes(self) -> dict:
        """审计：9 张 png 模板里**所有真实独立框**（共 48 个），按 png 分组。

        之前用连通域把「线连一起但中间有划分」的格子并成了大框，
        这里给的是按框内空白还原后的原始框数。
        """
        return template_boxes(self)

    def bid_keyboard(self) -> dict:
        """2.png 的 15 个真实独立按键框（含 0000/00/C/退格/回车收起）。"""
        return self.bid_input_hub.keyboard()

    def panel_buttons(self) -> dict:
        """4.1.png 里真正使用的按钮框（标注层 5 个，丢弃 2 个后剩 3 个）。"""
        return self.bid_input_hub.buttons()

    def read_total_assets(self) -> dict:
        """★ 查总资产（4.2.1.png 上方绿框第一行）。保险行没框，忽略。"""
        return self.bid_input_hub.read_total_assets()

    def read_current_bid(self) -> dict:
        """★ 查本轮出价（4.2.1.png 上方绿框）。bid_price() 核对就靠它。"""
        return self.bid_input_hub.read_current_bid()

    def crush_ratio(self, *, click: bool = False, **extra) -> dict:
        """★ x2.0 当前碾压倍率：一个接口给文字信息 + 是否点。
        click=True 顺带点一下；右边那个 x2.0 不暴露、忽略。"""
        return self.bid_input_hub.crush_ratio(click=click, **extra)

    def give_up_bid(self, **extra):
        """★ 本轮弃权：单个接口，点 4.1 左上按钮，交给 ③。"""
        return self.bid_input_hub.give_up_bid(**extra)

    def open_bid_input(self, *, wait: bool = True, timeout: float = 2.0) -> dict:
        """点 4.1.png 红框（计算器）打开出价输入界面，等 ① 送进键盘页。"""
        return self.bid_input_hub.open_input(wait=wait, timeout=timeout)

    def bid_price(self, final_price, *, reset: bool = False,
                  wait: bool = True, timeout: float = 2.0,
                  max_retry: int = 2, **extra) -> dict:
        """★ 键盘**唯一**输入接口。

        `final_price` 必须是**最终出价**，不是慢慢叠加的增量。
        同一轮第二次改价（如 100→150）必须传 150 且带 `reset=True`
        表示「清零重新弄」；传 50 或不带 reset 会被拒绝，避免核对误判。

        框架：打开输入界面 → 拆数字决定点哪些键 → **自己读本轮出价核对**
        → 按错点 C 清空重输 → 核对通过**自动点回车收起键盘**。
        **不会自动点确认出价**，确认出价要单独调 confirm_bid()。
        """
        return self.bid_input_hub.bid_price(
            final_price, reset=reset, wait=wait, timeout=timeout,
            max_retry=max_retry, **extra)

    def confirm_bid(self, **extra) -> dict:
        """★ 单独点「确认出价」（4.2.1.png 下方蓝框）。框架永远不会自动调它。"""
        return self.bid_input_hub.confirm_bid(**extra)

    def bid_input_state(self) -> dict:
        """本轮已输入的最终出价 / 键盘是否收起（内部记账，调试用）。"""
        return self.bid_input_hub.state()

    def button_states(self) -> dict:
        """★ 一次查全部会灰按钮当前是彩色可点还是灰态不可点。

        只有：本轮弃权 / 当前碾压倍率 / 打开出价输入 / 确认出价 会灰；
        其余按钮不会灰，不检测不拦截。
        """
        return self.bid_input_hub.button_states()

    def button_template_calibration(self) -> dict:
        """灰态判据的标定摘要：7 张干净按钮素材各自的指纹（167 = 灰态底图）。

        判定用「离灰态底图近 / 离彩色底图近」的模板距离；指纹全是比例统计量，
        按钮被游戏按比例缩放也不影响。
        """
        return template_calibration()

    # ============ ③-g 反向接口：结算流程 watcher（框架主动推事件） ============
    def set_event_sink(self, sink: EventSink) -> None:
        """★ 反向接口注册：框架主动向判断程序推事件（如「开新的一局了」）。
        传 EventSink / CallbackEventSink / NullEventSink。"""
        self.round_watcher.set_sink(sink)

    def on_game_event(self, fn) -> None:
        """set_event_sink 的省事版：直接给一个回调 fn(event_dict)。"""
        self.round_watcher.set_sink(CallbackEventSink(fn))

    def start_round_watcher(self, *, auto_tick: bool = True) -> dict:
        """确保整局会话在跑：0.png 匹配第1轮 → 字消失推 start →
        绿框匹配结束推 end → 两蓝结算 → 点再来一局回卷到 0.png。
        反向只推 start / end 两个事件。"""
        self.round_watcher.start(auto_tick=auto_tick)
        return self.round_watcher.state_dict()

    def mark_session_started(self, *, source: str = "ai_first_call") -> dict:
        """宽松开局：判断程序第一次调框架工具后标记已开局，一直维持到结算/再来一局。

        不以 0.png 第1轮模板命中为唯一门槛；模板路径仍保留、并行生效，谁先到算谁。
        对外接口自始至终开放，这里只改每帧自动识别的休眠总闸。
        """
        return self.round_watcher.mark_started(source=source)

    def stop_round_watcher(self) -> dict:
        self.round_watcher.stop()
        return self.round_watcher.state_dict()

    def reset_round_watcher(self) -> dict:
        """手动回到起点：只留 0.png 醒着，其余全休眠。"""
        self.round_watcher.reset()
        return self.round_watcher.state_dict()

    def tick_round_watcher(self, *, force: bool = False) -> dict:
        """手动驱动一帧检测（auto_tick=False 时用；force=True 跳过节流）。"""
        return self.round_watcher.tick(force=force)

    def round_watcher_state(self) -> dict:
        """当前休眠/唤醒状态、各信号文字、最近事件。"""
        return self.round_watcher.state_dict()

    def round_events(self, *, limit: int = 20) -> list[dict]:
        """反向事件日志（只有 start / end），没设 sink 也能查。"""
        return self.round_watcher.events[-limit:]

    # ============ ③-h 三选一：单独一条反向通道，与 start/end 分开 ============
    def set_choice_sink(self, sink) -> None:
        """三选一通道注册：框架只推「有三选一自选情报了」这一件事。"""
        self.choice_notice.set_sink(sink)

    def on_choice_event(self, fn) -> None:
        """省事版：给一个回调 fn(event_dict)。判断程序收到后自己调查看接口。"""
        self.choice_notice.set_sink(CallbackChoiceSink(fn))

    def choice_events(self, *, limit: int = 20) -> list[dict]:
        """三选一通知日志，没设 sink 也能查。"""
        return self.choice_notice.events[-limit:]

    # ============ ④ 判断程序「把结果传回去执行」：点组件 / 可输入组件 ============
    def execute(self, action: Action | dict) -> ActionResult:
        """内部执行通道：判断程序一般直接调命名接口，不必自己拼动作。"""
        if isinstance(action, dict):
            action = Action(**action)
        try:
            c = self.registry.get(action.component_id)
        except KeyError as e:
            return ActionResult(False, action.to_dict(), detail=str(e))
        action.target = _action_label(action, c)

        need = Kind.CLICK if action.type == "click" else Kind.INPUT
        if not c.has(need):
            hint = "用 bind_kind() 补挂 INPUT" if need is Kind.INPUT else ""
            return ActionResult(
                False, action.to_dict(),
                detail=f"组件「{c.name}」不是 {need.value} 组件（当前 kinds={c.kinds}）{hint}",
            )
        if action.point is None:
            action.point = c.box.center
        try:
            delivered = bool(self.sink.deliver(action))
        except Exception as e:
            return ActionResult(False, action.to_dict(), detail=f"动作落地失败：{e}")
        return ActionResult(True, action.to_dict(), delivered=delivered)

    def click(self, name: str, **extra) -> ActionResult:
        """按语义名点框里任意位置即可，框架取框中心。如 click("本轮弃权")。"""
        c = resolve(self, name)
        return self.execute(Action("click", c.id, extra=extra))

    def input_text(self, name: str, text: str, **extra) -> ActionResult:
        """按语义名往可输入组件里输入内容。如 input_text("出价数字键盘", "556554")。"""
        c = resolve(self, name)
        return self.execute(Action("input", c.id, text=text, extra=extra))

    def execute_many(self, actions: list[Action | dict]) -> list[ActionResult]:
        """内部批量通道，动作里的目标用语义名或内部句柄都认。"""
        return [self.execute(a) for a in actions]

    # ============ ⑤ 自检 / 导出 ============
    def describe(self) -> str:
        m = self.registry.manifest()
        lines = [
            f"压缩包：{m['archive']}",
            f"画布：{m['canvas']}  画面 jpg：{len(m['pages'])} 张  标注 png：{len(m['layers'])} 张",
            f"组件：{m['component_count']} 个",
            "",
        ]
        for c in self.registry.all():
            pages = ",".join(str(p) for p in c.applies_to)
            lines.append(
                f"{c.name or '未命名组件':<28} {c.color:<6} box={c.box.as_list()!s:<24} "
                f"页=[{pages}] kinds={','.join(c.kinds)}"
            )
        return "\n".join(lines)

    def export_manifest(self, path: str) -> str:
        return self.registry.export(path)
