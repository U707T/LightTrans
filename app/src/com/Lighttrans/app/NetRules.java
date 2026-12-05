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
}
