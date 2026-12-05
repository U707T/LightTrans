package com.Lighttrans.app;

/**
 * 输出清洗测试：纯 JDK，不需要 Android SDK。
 * 跑法：./build.sh test
 *
 * 目标：模型多说的话必须被剥掉，但正常译文一个字都不能动。
 */
public final class TextCleanerTest {

    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) {
        // 1. 正常译文原样保留
        eq("纯译文不动", "今天天气很好。", "今天天气很好。");
        eq("多行译文不动", "第一段。\n第二段。", "第一段。\n第二段。");

        // 2. 开场白
        eq("好的+以下是翻译", "好的，以下是翻译：\n今天天气很好。", "今天天气很好。");
        eq("以下是译文", "以下是译文：\n今天天气很好。", "今天天气很好。");
        eq("纯客套行", "好的\n今天天气很好。", "今天天气很好。");
        eq("英文开场", "Here is the translation:\nIt is a nice day.", "It is a nice day.");

        // 3. 前缀标签
        eq("译文：前缀", "译文：今天天气很好。", "今天天气很好。");
        eq("Translation:", "Translation: It is a nice day.", "It is a nice day.");

        // 4. 代码块包裹
        eq("```包裹", "```\n今天天气很好。\n```", "今天天气很好。");
        eq("```zh包裹", "```zh\n今天天气很好。\n```", "今天天气很好。");

        // 5. 引号包裹
        eq("中文引号", "“今天天气很好。”", "今天天气很好。");
        eq("直角引号", "「今天天气很好。」", "今天天气很好。");

        // 6. 结尾说明（只有模型“多出来”的一行才删；原文末行本来就是“注：…”时要保留）
        eqs("结尾（注）", "今天天气很好。\n（注：原文为英文）", "It is a nice day.", "今天天气很好。");
        eqs("结尾希望", "今天天气很好。\n希望对你有帮助！", "It is a nice day.", "今天天气很好。");

        // 7. 思维链标签
        eq("think 标签", "<think>先想一下</think>今天天气很好。", "今天天气很好。");

        // 8. 流式（还没写完）时的部分清洗
        eqp("流式：开场白已换行", "好的，以下是翻译：\n今天", "今天");
        eqp("流式：正文不完整不动", "今天天气", "今天天气");
        eqp("流式：未闭合的 think", "<think>先想一下", "");
        eqp("流式：围栏先藏", "```\n今天", "今天");

        // 9. 行内前缀（"[Y]一译文：…" 这种）
        eq("行内译文前缀", "[Y]一译文：验证来源正确。", "验证来源正确。");
        eq("行内前缀带标点不处理", "他说：“译文：你好”", "他说：“译文：你好”");

        // 10. 按原文段落数判断“多出来的那一段是不是 AI 在说话”
        String srcOne = "I can verify the source is correct (it is) and that the build includes it.";
        String srcTwo = "First paragraph.\n\nSecond paragraph.";
        eqs("单段原文 + AI 尾巴",
                "验证来源正确，并且构建已包含该来源。\n\n我无法确认“来源正确”这一论断本身，请提供来源标识与构建记录。",
                srcOne,
                "验证来源正确，并且构建已包含该来源。");
        eqs("原文本身两段：不动",
                "第一段译文。\n\n第二段译文。",
                srcTwo,
                "第一段译文。\n\n第二段译文。");
        eqs("多出来的段落不像 AI：不动",
                "第一段译文。\n\n第二段译文。",
                srcOne,
                "第一段译文。\n\n第二段译文。");

        // 11. 第一段是“任务分析”并复述了原文（皮的常见形态）
        eqs("分析段在前 + 译文在后",
                "[T] — 待翻译内容仅为一句英文：\"Let me write a concise summary with the before/after.\"，需要将其翻译为中文，并保持书面语风格。\n\n让我撰写一份简洁的总结，包含修改前后的对比。",
                "Let me write a concise summary with the before/after.",
                "让我撰写一份简洁的总结，包含修改前后的对比。");
        eqs("分析段含标点差异也能认出",
                "需要翻译的原文是 Let me write a concise summary with the before/after 这句话，要求书面语。\n\n让我写一份简洁的总结，附上修改前后的对比。",
                "Let me write a concise summary with the before/after.",
                "让我写一份简洁的总结，附上修改前后的对比。");
        eqs("两段都是译文（没引用原文）不动",
                "第一段译文。\n\n第二段译文。",
                "Some single paragraph source text.",
                "第一段译文。\n\n第二段译文。");
        eqs("短原文（<8 字）不做引用判断",
                "Keep it short.\n\n保持简短。",
                "Keep it.",
                "Keep it short.\n\n保持简短。");

        // 11b. 弱口吻不单独判成分析：正常译文也可能以「如需我 / 请提供更多」开头
        eqs("译文以「如需我」开头不误删",
                "如需我帮忙，我可以继续核对。\n\n这是第二段译文。",
                srcOne,
                "如需我帮忙，我可以继续核对。\n\n这是第二段译文。");
        eqs("译文以「请提供更多」开头不误删",
                "请提供更多材料后我会继续。\n\n这是第二段译文。",
                srcOne,
                "请提供更多材料后我会继续。\n\n这是第二段译文。");
        eqs("提到原文的分析段仍然剔除",
                "如需我核查原文，请提供来源标识。\n\n这是译文。",
                srcOne,
                "这是译文。");

        // 12. 流式：分析段一写完就消失
        eqsp("流式：分析段被实时剔除",
                "[T] — 待翻译内容仅为一句英文：\"Let me write a concise summary with the before/after.\"，需要译为中文。\n\n让我",
                "Let me write a concise summary with the before/after.",
                "让我");

        // 13. 不能误伤
        eq("首行含冒号但是正常译文", "他说：\n今天天气很好。", "他说：\n今天天气很好。");
        eq("单行以注开头", "注：这里指的是天气。", "注：这里指的是天气。");
        eq("译文里本来就有引号", "他说“你好”。", "他说“你好”。");
        eq("空字符串", "", "");

        // 14. 首行/末行不能把正常译文当“开场白/结尾说明”删掉（v3.12 回归）
        eq("首行标题「以下是步骤：」不误删",
                "以下是步骤：\n先打开设置。", "以下是步骤：\n先打开设置。");
        eq("首行标题「Here are the steps:」不误删",
                "Here are the steps:\n1. Open settings.", "Here are the steps:\n1. Open settings.");
        eqs("末行「注：」是正常译文时不误删",
                "价格可能变动。\n注：价格可能变动。",
                "Prices may change.\nNote: prices may change.",
                "价格可能变动。\n注：价格可能变动。");
        eqs("末行「注：」是模型多出来的说明才删",
                "价格可能变动。\n注：原文为英文。",
                "Prices may change.",
                "价格可能变动。");

        System.out.println();
        System.out.println(failed == 0
                ? "全部通过：" + passed + " 项"
                : "失败 " + failed + " 项（通过 " + passed + " 项）");
        if (failed != 0) System.exit(1);
    }

    private static void eqsp(String name, String input, String source, String expect) {
        String got = TextCleaner.cleanPartial(input, source);
        if (expect.equals(got)) {
            passed++;
            System.out.println("  ok  " + name);
        } else {
            failed++;
            System.out.println("  FAIL " + name + "\n      得到 [" + got + "]\n      期望 [" + expect + "]");
        }
    }

    private static void eqs(String name, String input, String source, String expect) {
        String got = TextCleaner.clean(input, source);
        if (expect.equals(got)) {
            passed++;
            System.out.println("  ok  " + name);
        } else {
            failed++;
            System.out.println("  FAIL " + name + "\n      得到 [" + got + "]\n      期望 [" + expect + "]");
        }
    }

    private static void eqp(String name, String input, String expect) {
        String got = TextCleaner.cleanPartial(input);
        if (expect.equals(got)) {
            passed++;
            System.out.println("  ok  " + name);
        } else {
            failed++;
            System.out.println("  FAIL " + name + "\n      得到 [" + got + "]\n      期望 [" + expect + "]");
        }
    }

    private static void eq(String name, String input, String expect) {
        String got = TextCleaner.clean(input);
        if (expect.equals(got)) {
            passed++;
            System.out.println("  ok  " + name);
        } else {
            failed++;
            System.out.println("  FAIL " + name + "\n      得到 [" + got + "]\n      期望 [" + expect + "]");
        }
    }
}
