"""颜色 → 组件类型映射。

下面四条按你的原话记，没听懂的地方不改、不脑补：
    绿线框的范围 = 需要识别（识别采用 OCR）        → 可输出组件
    红框 = 点击的时候只要点这个红色框里面就可以     → 点组件
    蓝框 = 既识别又点击                            → 可输出组件 + 点组件
    白框 = 拍卖屏的轮廓，拍卖屏出现在白框里面，
           中间有很多格子                          → 藏品箱格子矩阵（80/130/160 格），
                                                    仍按可输出组件；验宝点格子、
                                                    开箱后格子显藏品，框架不自己加规则

可输入组件不绑死颜色：从「2 初始≌键盘.jpg」看，数字键盘就在红框里，
一个组件同时是 CLICK + INPUT（对应你说的「输入部分可输入和点组件」）。
红框整体仍按你原话只映射 CLICK，具体哪个红框能输入，用
Framework.bind_kind(id, "INPUT") 或 apply_game_semantics(fw) 补挂，框架不替你猜。
"""
from __future__ import annotations

# 框线主色（从你包里的 png 取的实际像素值）
PROTOTYPES: dict[str, tuple[int, int, int]] = {
    "green": (158, 217, 0),
    "blue": (68, 206, 246),
    "red": (220, 48, 35),
    "white": (255, 255, 255),
}

COLOR_KINDS: dict[str, list[str]] = {
    "green": ["OUTPUT"],
    "red": ["CLICK"],
    "blue": ["OUTPUT", "CLICK"],
    "white": ["OUTPUT"],
}

COLOR_NOTES: dict[str, str] = {
    "green": "绿线框的范围就是需要识别，识别采用 OCR",
    "red": "点击的时候只要点这个红色框里面就可以",
    "blue": "既识别又点击",
    "white": "拍卖屏的轮廓，拍卖屏出现在白框里面，中间有很多格子 = 藏品箱格子矩阵（80/130/160格）。仍按可输出组件（输出整块区域），验宝点格子/开箱显藏品由判断程序决定，框架没自己加规则",
}

# 抠框参数，画面换了颜色/线宽就调这里
TOLERANCE = 45        # 与主色的欧氏距离阈值，覆盖抗锯齿
ALPHA_MIN = 40        # 只认不透明的标注像素
CLOSE_KERNEL = 3      # 闭运算，把断掉的框线接上
MIN_AREA = 120
MIN_W = 25
MIN_H = 15
