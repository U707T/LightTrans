package com.Lighttrans.app;

/**
 * 服务商响应里的纯规则判断（不依赖 Android，可直接单测）。
 *
 * 目前负责：结束原因是不是“被输出上限截断”。
 * 各协议的字段名不同，但值基本是  length / max_tokens / MAX_TOKENS。
 */
final class NetRules {

    private NetRules() {
    }

    /**
     * 结束原因是否表示“模型输出被 token 上限截断”：
     * OpenAI 兼容 {@code finish_reason=length}、Anthropic {@code stop_reason=max_tokens}、
     * Gemini {@code finishReason=MAX_TOKENS}。
     */
    static boolean isTruncated(String stopReason) {
        if (stopReason == null) return false;
        String s = stopReason.trim();
        return "length".equalsIgnoreCase(s) || "max_tokens".equalsIgnoreCase(s);
    }

    /** 服务商报错里表示“不认识/不支持这个参数”的关键词（用于自动去掉思考参数重试一次）。 */
    private static final String[] PARAM_ERROR_KEYS = {
            // 通用 / OpenAI 兼容
            "unrecognized", "unknown parameter", "unknown argument", "unknown field",
            "unsupported parameter", "unsupported field", "invalid parameter",
            "extra inputs", "extra_forbidden",
            // Gemini：Unknown name "thinkingConfig" / Cannot find field / Invalid value at ...
            "unknown name", "cannot find field", "invalid value at",
            // Anthropic：thinking is not supported for this model（旧模型/不支持思考的模型）
            "not supported for this model", "thinking is not supported", "does not support thinking",
            // 中文服务商
            "未知参数", "不支持的参数", "参数错误", "参数不合法", "不支持该参数", "多余的参数"
    };

    /**
     * 400/422 且报错信息看着像“不认识这个参数”时返回 true。
     *
     * 只用于“去掉思考参数再重试一次”：命中后该引擎会被记住不再发思考参数，
     * 所以宁可漏判（把原始 400 报给用户）也不要滥判，关键词都写得尽量具体。
     */
    static boolean isThinkParamError(int code, String raw) {
        if ((code != 400 && code != 422) || raw == null) return false;
        String s = raw.toLowerCase(java.util.Locale.ROOT);
        for (int i = 0; i < PARAM_ERROR_KEYS.length; i++) {
            if (s.indexOf(PARAM_ERROR_KEYS[i]) >= 0) return true;
        }
        return false;
    }
}
