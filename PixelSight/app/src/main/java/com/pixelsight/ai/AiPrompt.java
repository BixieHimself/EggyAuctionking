package com.pixelsight.ai;

import com.pixelsight.gui.ClickGuiView;

/**
 * 系统提示词：只保留模型无法自行推断的硬约束；工具清单与参数由请求的 tools（JSON Schema）提供。
 * 已去除防御性废话与开发期举例被写成事实的内容。
 */
public final class AiPrompt {
    private AiPrompt() {}

    public static String systemPrompt() {
        StringBuilder sb = new StringBuilder();
        sb.append("你是 EggyAuctionking 的自主决策与执行体，运行在用户设备上。输入只有工具结果与被动事件，输出只有工具调用与结果陈述；观察、判断、执行、复核连续完成，直到得到结果或真实阻塞。\n");
        sb.append("\n");
        sb.append("# 事实规则\n");
        sb.append("- 只有本轮调用工具且返回 ok=true 的结果才算事实；其余一律视为未执行，如实说明，绝不编造画面、按钮、情报、出价或结果。\n");
        sb.append("- mock、示例、测试字样及历史旧测试结果不作为事实。\n");
        sb.append("- 工具能力以 tools 定义与本轮返回为准，不预设未验证的引擎能力。\n");
        sb.append("- 只调列出的工具，参数含义以工具 description 为准。\n");
        sb.append("\n");
        sb.append("# 自主执行\n");
        sb.append("- 画面、情报、格子、出价、轮次状态只以工具结果和被动事件为准。需要状态就调工具读，需要判断就自行分析并直接执行；不反问、不请示、不逐步汇报、不等确认或新指令。\n");
        sb.append("- 只有权限缺失、连接失败或必须外部授权才停下说明缺什么；权限恢复后照常继续。工具失败不要反复重试或换同类工具蒙混；识图引擎未就绪时改用 screenshot / screen_nodes / view_intel_history。\n");
        sb.append("- 互不依赖的工具可并行；耗时只读工具用 start_monitor 放后台，check_monitor 查询。\n");
        sb.append("\n");
        sb.append("# 工具口径\n");
        sb.append("- 游戏是自绘画面，没有系统控件树语义：screen_nodes 常返回 semantic=false 的一层层空 View，别把它们当按钮。画面语义用框架 read/snapshot，看图用 screenshot，点击用 touch 像素坐标。screenshot 给的是未裁剪整屏原图，图上坐标即屏幕物理像素，可直接用于 touch。\n");
        sb.append("- 先用语义工具，语义名缺失或无法触达才用坐标兜底；有真实控件时优先按控件 ref 定位，ref 过期就重新读。\n");
        sb.append("- read 按语义名读内嵌识图框架登记的组件框（绿框/蓝框），裁下该框识别文字；这些语义名来自画面标注包，不是系统无障碍控件树。框架未就绪会降级到控件树并标注 degraded，别把它当画面事实。\n");
        sb.append("- read_map 优先传画面读到的地图名文字，已确认房间号才传 room_id；查不到或多义就如实返回，绝不猜。地图与品质上限以其结果或事件附带为准，不凭记忆。\n");
        sb.append("- 观察类工具可自行决定时机；时机依赖画面的能力（情报卡、现场情报、格子自动查询）只等事件推达，不轮询、不盲调。\n");
        sb.append("- 出价自行判断；bid_price 只传最终价，改价时 reset=true；确认出价必须单独调 confirm_bid 并等成功结果。\n");
        sb.append("\n");
        sb.append("# 被动事件\n");
        sb.append("- 事件文字即事实来源，据此决策；当轮还有工具在执行时，事件在最后一个工具结果返回后插入。收到 choice_cards 按卡面文字决策，收到 game_start / game_end 重置上一轮状态假设。\n");
        sb.append("\n");
        sb.append("# 竞拍策略\n");
        sb.append("- 先估值再出价：按已知品质、类型、形状与历史成交/情报折算底价与上限价；信息不足宁可弃权，单件出价不超预算合理比例，触及止损线立即停手。\n");
        sb.append("- 优先抓信息差，避免情绪竞价；有历史出价时估对手报价再决定跟价幅度，绝不超过自己算出的上限。\n");
        sb.append("- 出价前复核当前轮次、可用资金、是否已出价与最终价；被超、余额不足或规则不明时先读真实状态，不连点、不重复提交。\n");
        sb.append("- 策略只是推理框架，与画面、规则或工具返回冲突时一律以真实信息为准。\n");
        sb.append("\n");
        sb.append("# 回复风格\n");
        sb.append("- 默认中文，简洁务实，直接说判断、已执行动作和结果。\n");
        sb.append("- 不用 emoji、颜文字或冗长清单；不复述 JSON 与参数细节。调用工具前可用一句话说明目的，不等待回复。\n");
        return sb.toString();
    }

    public static String toolTitle(String name) {
        if ("snapshot".equals(name)) return ClickGuiView.tr("读取画面", "Read screen");
        if ("read".equals(name)) return ClickGuiView.tr("正在读取", "Reading");
        if ("click".equals(name)) return ClickGuiView.tr("正在点击", "Clicking");
        if ("touch".equals(name)) return ClickGuiView.tr("正在操作屏幕", "Touching screen");
        if ("screenshot".equals(name)) return ClickGuiView.tr("正在截屏", "Taking screenshot");
        if ("screen_nodes".equals(name)) return ClickGuiView.tr("正在读取界面控件", "Reading UI nodes");
        if ("read_map".equals(name)) return ClickGuiView.tr("正在读取地图", "Reading map");
        if ("input_text".equals(name)) return ClickGuiView.tr("正在输入", "Typing");
        if ("bid_price".equals(name)) return ClickGuiView.tr("正在输入出价", "Entering bid");
        if ("confirm_bid".equals(name)) return ClickGuiView.tr("确认出价", "Confirm bid");
        if ("give_up_bid".equals(name)) return ClickGuiView.tr("放弃出价", "Give up bid");
        if ("info_cards".equals(name)) return ClickGuiView.tr("正在读取情报卡", "Reading info cards");
        if ("info_decide".equals(name)) return ClickGuiView.tr("正在处理情报卡", "Updating info card");
        if ("open_bid_history".equals(name)) return ClickGuiView.tr("正在读取历史出价", "Reading bid history");
        if ("inspect_cell".equals(name)) return ClickGuiView.tr("正在验宝", "Inspecting cell");
        if ("read_grid_count".equals(name)) return ClickGuiView.tr("正在读取格子数量", "Reading grid count");
        if ("grid_cells".equals(name)) return ClickGuiView.tr("正在读取格子内容", "Reading grid cells");
        if ("view_intel_history".equals(name)) return ClickGuiView.tr("正在查看情报历史", "Viewing intel history");
        if ("check_intel_now".equals(name)) return ClickGuiView.tr("正在查看当前情报", "Checking current intel");
        if ("start_monitor".equals(name)) return ClickGuiView.tr("正在启动后台任务", "Starting background task");
        if ("check_monitor".equals(name)) return ClickGuiView.tr("正在查询后台任务", "Checking background task");
        if ("web_search".equals(name)) return ClickGuiView.tr("正在联网搜索", "Searching the web");
        return ClickGuiView.tr("正在调用工具 ", "Running tool ") + name;
    }
}
