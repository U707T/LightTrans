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

        // 思考参数降级识别：Gemini / Anthropic 的典型 400 文案必须命中
        check("Gemini Unknown name", NetRules.isThinkParamError(400,
                "{\"error\":{\"code\":400,\"message\":\"Invalid JSON payload received. "
                        + "Unknown name \\\"thinkingConfig\\\" at 'generation_config': Cannot find field.\"}}"), true);
        check("Gemini Invalid value at", NetRules.isThinkParamError(400,
                "Invalid value at 'generation_config.thinking_config.thinking_budget' "
                        + "(type.googleapis.com/google.protobuf.Int32Value), 0"), true);
        check("Anthropic not supported for this model", NetRules.isThinkParamError(400,
                "{\"type\":\"error\",\"error\":{\"type\":\"invalid_request_error\","
                        + "\"message\":\"thinking is not supported for this model\"}}"), true);
        check("OpenAI unsupported parameter", NetRules.isThinkParamError(400,
                "Unsupported parameter: 'thinking' is not supported with this model."), true);
        check("中文 未知参数", NetRules.isThinkParamError(422, "请求参数错误：未知参数 enable_thinking"), true);

        // 不能滥判：非 400/422、或与参数无关的报错不动（否则会白掉一次重试并永久跳过参数）
        check("500 不降级", NetRules.isThinkParamError(500, "Unsupported parameter: 'thinking'"), false);
        check("401 不降级", NetRules.isThinkParamError(401, "invalid api key"), false);
        check("400 但不像参数错误", NetRules.isThinkParamError(400, "context length exceeded"), false);
        check("null raw", NetRules.isThinkParamError(400, null), false);

        // 接口地址补协议：本地/内网服务补 http，公网补 https；显式写了协议就保留
        eq("公网补 https", NetRules.normUrl("ai.pipiwangcom.com/v1"), "https://ai.pipiwangcom.com/v1");
        eq("localhost 补 http", NetRules.normUrl("localhost:11434/v1"), "http://localhost:11434/v1");
        eq("127.0.0.1 补 http", NetRules.normUrl("127.0.0.1:8000/v1"), "http://127.0.0.1:8000/v1");
        eq("IPv6 回环补 http", NetRules.normUrl("[::1]:8080/v1"), "http://[::1]:8080/v1");
        eq("10.x 补 http", NetRules.normUrl("10.0.0.2:8000"), "http://10.0.0.2:8000");
        eq("192.168.x 补 http", NetRules.normUrl("192.168.1.5:11434/v1"), "http://192.168.1.5:11434/v1");
        eq("172.16 补 http", NetRules.normUrl("172.16.5.4:11434"), "http://172.16.5.4:11434");
        eq("172.31 补 http", NetRules.normUrl("172.31.255.254:11434"), "http://172.31.255.254:11434");
        eq("172.32 是公网", NetRules.normUrl("172.32.1.1:11434"), "https://172.32.1.1:11434");
        eq("显式 http 保留", NetRules.normUrl(" http://x.com/v1 "), "http://x.com/v1");
        eq("显式 https 保留", NetRules.normUrl("https://x.com/v1"), "https://x.com/v1");
        eq("空地址", NetRules.normUrl("  "), "");

        // 缺 Key 软预检：公网接口通常必须填 Key，本地/内网允许无鉴权（只提示不拦截）
        check("公网需要 Key", NetRules.needsApiKey("https://ai.pipiwangcom.com/v1"), true);
        check("无协议公网也需要 Key", NetRules.needsApiKey("ai.pipiwangcom.com/v1"), true);
        check("172.x 内网不需要 Key", NetRules.needsApiKey("172.20.3.4:11434/v1"), false);
        check("localhost 不需要 Key", NetRules.needsApiKey("http://localhost:11434/v1"), false);
        check("127 不需要 Key", NetRules.needsApiKey("http://127.0.0.1:8000/v1"), false);
        check("192.168 不需要 Key", NetRules.needsApiKey("192.168.1.5:11434/v1"), false);
        check("10.x 不需要 Key", NetRules.needsApiKey("http://10.0.0.2:8000"), false);
        check("空地址不需要 Key", NetRules.needsApiKey(""), false);
        check("null 地址不需要 Key", NetRules.needsApiKey(null), false);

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

    private static void eq(String name, String got, String expect) {
        if (expect.equals(got)) {
            passed++;
            System.out.println("  ok  " + name);
        } else {
            failed++;
            System.out.println("  FAIL " + name + "\n      得到 [" + got + "]\n      期望 [" + expect + "]");
        }
    }
}
