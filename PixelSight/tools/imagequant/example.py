"""调用示例：不装 OCR 也能跑装载 / 抠框 / 三选一情报卡 / 导出清单。

跑法：
    python example.py 图片量化.ppt
"""
from __future__ import annotations

from hashlib import md5
from io import BytesIO
from os import path as ospath
from sys import argv
from numpy import array, float32, repeat, uint8

from PIL import Image

from imagequant import Framework, CallbackSink, apply_game_semantics, game_info


def default_archive():
    here = ospath.dirname(ospath.abspath(__file__))
    for cand in (argv[1] if len(argv) > 1 else None,
                 "图片量化.ppt",
                 ospath.join(here, "..", "sample"),
                 ospath.join(here, "sample")):
        if cand and ospath.exists(cand):
            return cand
    return "图片量化.ppt"


ARCHIVE = default_archive()


class DemoOCR:
    """演示用的假 OCR：按裁切内容给一段稳定文字，内容变了文字就变。

    真用时不用管它 —— Framework 默认内置 RapidOCR（延迟导入），
    装好 requirements.txt 之后 read/info_cards 就是真识别。
    """

    TEXTS = [
        "十品判读 | 随机显示10件藏品品质",
        "红品清点 | 显示所有红色品质藏品的总数量",
        "家居鉴报 | 显示所有家居日用藏品的品质和轮廓",
        "潮流轮廓 | 显示所有时尚潮流藏品的轮廓",
        "金品汇总 | 显示所有金色品质藏品的总价值",
        "绿品汇总 | 显示所有绿色品质藏品的总价值",
        "巨物品级 | 随机显示1个格子占用最多藏品的品质",
        "五绿线报 | 随机显示5件绿色品质藏品",
    ]

    def __init__(self):
        self._memo: dict[str, str] = {}

    def read(self, crop) -> str:
        key = md5(crop.tobytes()).hexdigest()
        if key not in self._memo:
            self._memo[key] = self.TEXTS[len(self._memo) % len(self.TEXTS)]
        return self._memo[key]


class BidPanelOCR:
    """出价面板演示专用：按裁图尺寸模拟 OCR，本轮出价跟着框架实际点的键走。

    这样 bid_price() 里「框架自己读一下本轮出价核对」能真跑通。
    """

    def __init__(self, hub):
        self.hub = hub

    def read(self, crop) -> str:
        w, h = crop.shape[1], crop.shape[0]
        if abs(w - 255) < 8 and abs(h - 143) < 8:          # 4.2.1 上方绿框
            val = self.hub._typed_digits or "0"
            return f"总财富：$1,303,780\n本轮出价 ${val}\n保险:$--"
        if abs(w - 245) < 8 and abs(h - 115) < 8:          # 4.1 碾压倍率区
            return "x2.0 当前碾压倍率"
        return ""


class TableDemoOCR:
    """第 6 页演示专用：按调用顺序模拟表格 OCR 返回，验证结构化组装。

    真用时不需要，RapidOCR 会直接读出「第1/5轮」「凸荔」「8,500」「--」。
    """

    H = ["第1/5轮", "第2/5轮", "第3/5轮", "第4/5轮", "第5/5轮"]
    P = ["凸荔", "常说冷", "来福不是谁", "应山我最衰13"]
    B = [["--", "8,500", "--", "--", "--"],
         ["--", "6,500", "9,000", "--", "--"],
         ["--", "--", "7,500", "12,000", "--"],
         ["--", "--", "--", "11,000", "20,000"]]

    def __init__(self):
        self._memo: dict[str, str] = {}
        self._i = 0

    def read(self, crop) -> str:
        key = md5(crop.tobytes()).hexdigest()
        if key not in self._memo:
            i, self._i = self._i, self._i + 1
            if i < 5:
                v = self.H[i]
            elif i < 9:
                v = self.P[i - 5]
            elif i < 29:
                v = self.B[(i - 9) // 5][(i - 9) % 5]
            elif i == 29:
                v = "第1/5轮 第2/5轮 … （整表 OCR 兜底）"
            else:
                v = "历史出价"
            self._memo[key] = v
        return self._memo[key]


def main() -> None:
    fw = Framework(ARCHIVE, ocr=DemoOCR())

    # ① 传画面的东西：这里拿包里 jpg 假装实时帧
    blob = fw.registry.blob(fw.registry.jpg_files[5])
    base = array(Image.open(BytesIO(blob)).convert("RGB")) if blob else None
    page6_blob = fw.registry.blob(fw.registry.jpg_files[6])

    # ③ 做实际点击的东西：收到「刷新」指令后，模拟游戏换掉那张卡，
    #    再由 ① 把新画面 push 进来 —— 用来演示「刷新后文字变了，重新返回」。
    fw.info_cards()  # 先建好三张卡，拿到各自的框
    card_boxes = {c.index: c.box for c in fw.info_cards_hub.cards}

    white_box = [c.box.as_list() for c in fw.registry.all() if c.color == "white"][0]
    toggle_hits = [0]

    page2_blob = fw.registry.blob(fw.registry.jpg_files[2])

    def on_click(act):
        if act.extra.get("open_bid_history") and page6_blob is not None:
            fw.push_frame(page6_blob)                 # 打开历史出价页
        elif act.extra.get("open_bid_input") and page2_blob is not None:
            fw.push_frame(page2_blob)                 # 打开数字键盘页
        elif base is not None:
            new = None
            if act.extra.get("decision") == "refresh":
                idx = int(act.extra.get("card", 0))
                x1, y1, x2, y2 = card_boxes[idx]
                new = base.copy()
                new[y1:y2, x1:x2] = (40 + idx * 30, 120, 200)   # 换掉卡面
            elif act.extra.get("detail_toggle"):
                toggle_hits[0] += 1
                new = base.copy()
                if toggle_hits[0] % 2 == 1:                      # 切成情报历史记录
                    x1, y1, x2, y2 = white_box
                    new[y1:y2, x1:x2] = (60, 60, 90)
                # 偶数次：恢复原画面 = 切回格子
            elif act.extra.get("close_bid_history"):
                new = base.copy()                                # 关闭 → 回到第 5 页
            if new is not None:
                fw.push_frame(new)
        clicks.append(act.to_dict())

    clicks: list[dict] = []
    fw.set_action_sink(CallbackSink(on_click))
    if base is not None:
        fw.push_frame(base)

    # —— 可选：按「蛋仔拍卖王 / 竞拍之王」玩法补语义（不改接口）——
    print("玩法常量：", {k: v for k, v in game_info().items() if k in ("players", "max_rounds", "crush_multipliers")})
    print("语义绑定：", apply_game_semantics(fw))

    # —— 装载后的组件表 ——
    print(fw.describe())
    fw.export_manifest("组件清单_示例.json")

    # —— 按三类查组件 ——
    print("\n总组件数：", len(fw.list_components()))
    print("可输出组件：", len(fw.list_components(kind="OUTPUT")))
    print("点组件：    ", len(fw.list_components(kind="CLICK")))
    print("可输入组件：", len(fw.list_components(kind="INPUT")))

    # —— 5.4.2.1.png：5 个独立绿框（相连的两个已拆开）——
    five = [c for c in fw.list_components(color="green")
            if c["source_png"] == "5.4.2.1.png"]
    print("\n5.4.2.1.png 绿框（应为 5 个，各自独立）：")
    for c in five:
        print(f"  {c['color']:<6} {c['name']:<26} box={c['box']}")
    print("按名字查「格数」:", [c["name"] for c in fw.components_by_name("格数")])

    if base is not None:
        print("\n帧序号：", fw.frames.latest()[0], " 画面尺寸：", fw.latest_frame().shape)
        print("画面像哪一页：", fw.which_page(2))
        print("snapshot 结构：", list(fw.snapshot(page=5).keys()))
        print("\n5 个绿框各自单独 OCR（DemoOCR 假数据，只看结构）：")
        for n in ["地图名", "第几轮", "价值大于", "格数", "剩余时"]:
            for o in fw.read_by_name(n, page=5):
                print(f"  {n}: {o.text!r} box={o.box}")

    # ===== 情报历史：整合成两个接口 + 白框格子详内容 =====
    print("\n===== 情报历史（查看历史 / 现在立马查）=====")
    grid = fw.grid_cells()
    print(f"自动切格: {grid['rows']} 行 × {grid['cols']} 列 = {grid['count']} 格")
    print("第 1 格:", grid["cells"][0])
    print("第 1 格 OCR:", repr(fw.read_cell(1)), " 裁图形状:", fw.crop_cell(1).shape)
    print("点第 37 格（取该格中心）:", fw.click_cell(37).to_dict()["action"]["point"])

    print("\n--- 现在立马查：框架自己判详情上角下角，读完关回格子 ---")
    r = fw.check_intel_now(timeout=1.0)
    print("按钮状态:", r["view_before"], " 识别文字:", repr(r["text"]))
    print("本屏历史:", repr(r["text"]))
    print("详情点击次数:", r["detail_click_count"],
          " 白框恢复格子:", r["restored_to_grid"])
    print("已存入框架:", r["saved"], " 序号:", r.get("record_index"))

    print("\n--- 查看历史：只查框架，不碰画面 ---")
    h = fw.view_intel_history()
    print("累积记录:", h["count"], "条")
    for rec in h["records"]:
        print(f"  #{rec['index']} [{rec['source']}] {rec['text']!r}")

    # ② 判断的东西来调用：三选一情报卡，一次返回三张
    print("\n===== 三选一情报卡（下面文字是 DemoOCR 假数据，仅演示返回结构）=====")
    state = fw.info_cards()
    print("轮次:", state["round"], " 全局剩余刷新:", state["global_refresh_left"],
          " 每张初始:", state["refresh_per_card"])
    for c in state["cards"]:
        print(f"  卡{c['index']}: {c['text']!r} 剩余刷新={c['refresh_left']} "
              f"[刷新={c['refresh_button']} / 确定={c['confirm_button']}]")

    # ② 判断完给结果：刷新 / 确定 + 1/2/3；实际点击交给 ③
    print("\n--- 判断程序：刷新第 2 张（文字会变，重新返回）---")
    r = fw.info_decide(2, "refresh", timeout=1.0)
    print("ok=", r["ok"], "剩余刷新=", r["refresh_left"])
    print("旧文字:", r["old_text"])
    print("新文字:", r["text"])
    print("文字变了=", r["text_changed"], " 已重新返回=", r["refreshed_text_returned"],
          " pending=", r["text_pending"])
    print("交给 ③ 的点击:", r["click"]["action"]["target"], r["click"]["action"]["point"])
    print("三张卡重新返回:")
    for c in r["cards"]:
        print(f"  卡{c['index']}: {c['text']!r} 剩余={c['refresh_left']} pending={c['text_pending']}")

    # 没接真实执行器时不会卡死（超时降级）
    print("\n--- 没送新帧时：超时降级（演示，0.2s）---")
    fw_probe = Framework(ARCHIVE, ocr=DemoOCR())
    if base is not None:
        fw_probe.push_frame(base)
    t = fw_probe.info_refresh(1, timeout=0.2)
    print("超时=", t["wait_timed_out"], " pending=", t["text_pending"], "detail=", t["detail"])

    print("\n--- 再刷第 2 张（用满 2 次）---")
    print("剩余:", fw.info_refresh(2, timeout=1.0)["refresh_left"])
    print("--- 第三次刷（应被拒）---")
    print(fw.info_refresh(2)["detail"])

    print("\n--- 判断程序：确定第 3 张 ---")
    r4 = fw.info_confirm(3)
    print("ok=", r4["ok"], "本轮结束=", not r4["round_active"],
          "点击=", r4["click"]["action"]["target"])
    print("外部执行器共收到点击指令:", len(clicks))

    print("\n--- 下一组卡出现（自动重新按每张 2 次记账）---")
    print("三张卡次数:", [c["refresh_left"] for c in fw.info_cards()["cards"]])

    # ===== 第 6 页：请求历史出价 → 表格变文字返回 → 自动关闭 =====
    print("\n===== 请求历史出价（一条接口：点开 + 文字/结构化 + 自动关闭）=====")
    fw.set_ocr(TableDemoOCR())               # 演示专用：按表格位置模拟 OCR
    if page6_blob is not None:
        # 先在第 6 页帧上演示「纯解析 + 单格接口」（不点、不关）
        fw.push_frame(page6_blob)
        pure = fw.bid_history()           # 先整表解析，演示 OCR 建立好各格映射
        print("整表 OCR 兜底:", repr(pure["raw_text"]))
        print("单格 read_bid_cell(2, 3):", fw.read_bid_cell(2, 3))
        print("crop_bid_cell(1, 1) 形状:", fw.crop_bid_cell(1, 1).shape)

        # 回到第 5 页，再演示「请求历史出价 → 文字返回 → 自动关闭」
        # （演示专用 OCR 按调用顺序模拟，换一个干净实例避免序号错位）
        fw.set_ocr(TableDemoOCR())
        fw.push_frame(base)
        h = fw.open_bid_history(timeout=1.0)
        print("打开:", h["opened"], " 自动关闭:", h["closed"],
              " 回到原页:", h["returned_to_previous_page"])
        print("表格文字:\n", h["text"])
        print("标题:", h["title"], " 表格:",
              h["rows"], "行 ×", h["cols"], "列 =", h["cell_count"], "格")
        print("轮次:", h["rounds"])
        print("玩家:", h["players"])
        print("结构化出价:", len(h["bids"]), "条（by_player 示例）:")
        for p, rounds in list(h["by_player"].items())[:2]:
            print(f"  {p}: " + ", ".join(
                f"{rnd}={b['text']}({b['status']})" for rnd, b in rounds.items()))
        print("交给 ③ 的关闭点击:", h["close_click"]["action"]["target"])

    # ===== 模板独立框审计：之前把连一起的格子并成大框，这次还原 =====
    print("\n===== 模板真实独立框（不是并起来的大框）=====")
    tb = fw.template_boxes()
    print("9 张 png 共", tb["total_boxes"], "个独立框：")
    for png, v in sorted(tb["pngs"].items()):
        print(f"  {png:<18} {v['count']:>2} 个")
    kb = fw.bid_keyboard()
    print("2.png 键盘:", kb["count"], "个独立按键框：",
          [k["label"] for k in kb["keys"]])
    print("4.1.png 面板:", [b["label"] for b in fw.panel_buttons()["buttons"]])

    # ===== 出价输入：4.2.1 上/下、4.1 按钮、2.png 唯一输入接口 =====
    print("\n===== 出价输入（4.2.1 上下 / 4.1 按钮 / 2.png 键盘）=====")
    fw.set_ocr(BidPanelOCR(fw.bid_input_hub))
    print("总资产:", fw.read_total_assets()["text"], "→", fw.read_total_assets()["value"])
    print("本轮出价:", fw.read_current_bid()["text"], "→", fw.read_current_bid()["value"])
    print("当前碾压倍率:", fw.crush_ratio()["text"], " 可点=", fw.crush_ratio()["clickable"])

    print("\n--- 第一次：最终出价 100 ---")
    p1 = fw.bid_price(100, timeout=1.0)
    print("ok=", p1["ok"], " 键=", p1["keys"], " 核对=", p1["verified"],
          " 自动收起键盘=", p1["dismissed"], " 自动确认=", p1["confirmed"])

    print("\n--- 同一轮想加 50，但传了 50 且没带 reset（应被拒绝）---")
    bad = fw.bid_price(50, timeout=1.0)
    print("被拒=", bad.get("rejected"), "detail=", bad["detail"])

    print("\n--- 正确做法：传最终出价 150 + reset=True（清零重新弄）---")
    p2 = fw.bid_price(150, reset=True, timeout=1.0)
    print("ok=", p2["ok"], " 键=", p2["keys"], " 修正=", len(p2["corrections"]),
          " 核对=", p2["verified"], " 自动收起=", p2["dismissed"])
    print("★ 自动确认了吗（应为 False）:", p2["confirmed"])
    print("最后一次点击是不是回车收起:",
          p2["clicks"][-1]["action"]["extra"].get("bid_key"))

    conf = fw.confirm_bid()
    print("★ 判断程序单独调 confirm_bid(): ok=", conf["confirmed"],
          " 点", conf["click"]["action"]["target"])
    print("本轮弃权（单个接口）:", fw.give_up_bid().ok)

    # ===== 按钮灰态：彩色可点 / 灰色不可点 =====
    # 演示用：把右侧面板去饱和，模拟「按钮变灰」那一帧（不依赖任何外部图片）
    print("\n===== 按钮灰态（彩色可点 / 灰色不可点）=====")
    panel = base[80:590, 940:1220].astype(float32)
    gray_panel = repeat(panel.mean(2, keepdims=True), 3, axis=2).astype(uint8)
    gray_frame = base.copy()
    gray_frame[80:590, 940:1220] = gray_panel
    fw.push_frame(gray_frame)
    st = fw.button_states()
    print("整片灰态:", st["panel_grayed"], " 会灰的按钮:", st["grayable"])
    cal = fw.button_template_calibration()
    print("灰态判据标定:", cal["asset_count"], "张素材，灰态底图 =", cal["gray_template"])
    print("键盘按键底图:", cal["keycap_template"], "→",
          cal["keycap"]["state"], "（离彩色", cal["keycap"]["color_distance"],
          "/ 离灰态", cal["keycap"]["gray_distance"], "，不进基准、不会误判）")
    print("会灰按钮:", list(fw.button_states()["grayable"]), "（2.png 键盘按键不在内）")
    print("素材指纹（比例统计量，按钮缩放不影响）:",
          [(f["file"][:6], f["feature"]) for f in cal["files"]][:3], "...")
    print("本轮弃权点击:", fw.give_up_bid().to_dict()["detail"])
    print("确认出价:", fw.confirm_bid()["detail"])
    print("打开输入键盘:", fw.open_bid_input(wait=False)["detail"])
    print("键盘输入:", fw.bid_price(100, wait=False)["detail"])
    print("不会灰的按钮照样可点: 历史出价 =", fw.click("历史出价").ok)

    # ===== 反向接口：整局会话状态机，只推 start / end =====
    print("\n===== 反向接口：整局会话状态机 =====")
    fw4 = Framework(ARCHIVE, ocr=DemoOCR())
    pushed = []
    fw4.on_game_event(lambda e: pushed.append(e))

    class SessionDemoOCR:
        def __init__(self):
            self.zero = ""; self.green = ""; self.mid = ""; self.right = ""
        def read(self, crop):
            w, h = crop.shape[1], crop.shape[0]
            if abs(w - 232) < 3 and abs(h - 141) < 3: return self.zero
            if abs(w - 161) < 3 and abs(h - 92) < 3: return self.green
            if abs(w - 234) < 3 and abs(h - 79) < 3: return self.mid
            if abs(w - 244) < 3 and abs(h - 71) < 3: return self.right
            return ""

    fw4.set_ocr(SessionDemoOCR())
    fw4.set_action_sink(CallbackSink(lambda a: None))
    fw4.start_round_watcher(auto_tick=False)
    # 0.png 与结算绿框走图片匹配，要用对应状态的 jpg 帧驱动；
    # OCR 只在开局确认和两个蓝框时才被唤醒。
    p0 = fw4.registry.blob(fw4.registry.jpg_files[0])
    p1 = fw4.registry.blob(fw4.registry.jpg_files[1])
    p7 = fw4.registry.blob(fw4.registry.jpg_files[7])
    steps = [
        ("0.png 出现第1轮",       p0, {"zero": "第1/5轮"}),
        ("0.png 字消失①",         p1, {"zero": ""}),
        ("0.png 字消失② → start", p1, {"zero": ""}),
        ("绿框结束 → end",        p7, {}),
        ("中间蓝前往鉴定",        p7, {"mid": "前往鉴定"}),
        ("右蓝加速鉴定",          p7, {"right": "加速鉴定"}),
        ("右蓝再来一局 → 回卷",   p7, {"right": "再来 一局"}),
    ]
    for label, frame_blob, fields in steps:
        for k, v in fields.items():
            setattr(fw4.ocr, k, v)
        fw4.push_frame(frame_blob)
        t = fw4.tick_round_watcher(force=True)
        st = fw4.round_watcher_state()
        print(f"  {label:<22} state={t['state']:<20} 识别醒={st['recognition_awake']} "
              f"两蓝醒={st['blue_awake']} OCR={st['ocr']['scope']} "
              f"自动点击={len(t.get('clicks', []))}")
    print("★ 反向接口推给判断程序的事件:")
    for e in pushed:
        print("  ", e["event"], "|", e["message"])
    print("点完后两蓝重新休眠:", fw4.round_watcher_state()["blue_awake"] is False)

    # 框架不会瞎猜：纯输出组件照样拒
    greens = [c for c in fw.list_components(kind="OUTPUT") if "INPUT" not in c["kinds"]]
    if greens:
        print("\n往纯输出组件输入（应被拒）：", fw.input_text(greens[0]["name"], "123").to_dict())

    # 补挂后的键盘红框：既能点，也能输入出价数字
    pads = fw.list_components(kind="INPUT")
    if pads:
        print("输入出价：", fw.input_text(pads[0]["name"], "556554").to_dict())
        print("点键盘：  ", fw.click(pads[0]["name"]).to_dict())


if __name__ == "__main__":
    main()
