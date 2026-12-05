package com.Lighttrans.app;

/**
 * 服务商响应规则测试：纯 JDK，不需要 Android SDK。
 * 跑法：./build.sh test
 */
public final class NetRulesTest {

    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) {
        // 截断识别：三种协议的结束原因
        check("OpenAI length", NetRules.isTruncated("length"), true);
        check("Anthropic max_tokens", NetRules.isTruncated("max_tokens"), true);
        check("Gemini MAX_TOKENS", NetRules.isTruncated("MAX_TOKENS"), true);
        check("带空白的 length", NetRules.isTruncated(" length "), true);
        check("正常结束 stop", NetRules.isTruncated("stop"), false);
        check("Anthropic end_turn", NetRules.isTruncated("end_turn"), false);
        check("Gemini STOP", NetRules.isTruncated("STOP"), false);
        check("空字符串", NetRules.isTruncated(""), false);
        check("null", NetRules.isTruncated(null), false);

        System.out.println();
        System.out.println(failed == 0
                ? "全部通过：" + passed + " 项"
                : "失败 " + failed + " 项（通过 " + passed + " 项）");
        if (failed != 0) System.exit(1);
    }

    private static void check(String name, boolean got, boolean expect) {
        if (got == expect) {
            passed++;
            System.out.println("  ok  " + name);
        } else {
            failed++;
            System.out.println("  FAIL " + name + "\n      得到 [" + got + "]\n      期望 [" + expect + "]");
        }
    }
}
