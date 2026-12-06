package com.Lighttrans.app;

import java.util.Locale;

/**
 * 服务商响应与接口地址的纯规则判断（不依赖 Android，可直接单测）。
 *
 * 目前负责三件事：
 *   - 地址没写协议时补协议（本地/内网服务补 http，公网补 https）
 *   - 结束原因是不是“被输出上限截断”
 *   - 400/422 报错是不是“不认识思考参数”（用于自动去参重试一次）
 */
final class NetRules {

    private NetRules() {
    }

    /**
     * 接口地址补协议：用户经常只填 {@code ai.com/v1}，补 {@code https://}；
     * 但本地/内网服务（Ollama、LM Studio、局域网 one-api）基本都没有 TLS，
     * 填 {@code localhost:11434/v1} / {@code 192.168.x.x:11434/v1} 时必须补 {@code http://}，
     * 否则会一直报“HTTPS 连接失败”。用户显式写了协议则原样保留。
     */
    static String normUrl(String u) {
        String s = u == null ? "" : u.trim();
        if (s.length() == 0) return "";
        if (s.indexOf("://") >= 0) return s;
        return (isLocalHost(hostOf(s)) ? "http://" : "https://") + s;
    }

    /** 取出 host（去掉 path 与端口；IPv6 字面量保留方括号），统一小写。 */
    private static String hostOf(String u) {
        String host = u;
        int slash = host.indexOf('/');
        if (slash >= 0) host = host.substring(0, slash);
        if (host.startsWith("[")) { // [::1]:8080/v1
            int end = host.indexOf(']');
            return (end > 0 ? host.substring(0, end + 1) : host).toLowerCase(Locale.ROOT);
        }
        int colon = host.indexOf(':');
        if (colon >= 0) host = host.substring(0, colon);
        return host.toLowerCase(Locale.ROOT);
    }

    /**
     * 本地/内网地址：这些服务通常只提供明文 http，也常常没有鉴权（不需要 API Key）。
     *
     * 覆盖常见的自建部署写法，避免把内网地址误判成公网：
     *   - 本机：localhost、127.0.0.0/8、[::1]、0.0.0.0、[::]
     *   - IPv4 私网：10/8、172.16/12、192.168/16
     *   - 链路本地 / 运营商 NAT：169.254/16、100.64/10（Tailscale 等）
     *   - IPv6 私网：ULA fc00::/7、链路本地 fe80::/10、IPv4 映射地址
     *   - 局域网主机名：单段主机名（nas、myserver）、.local（mDNS）、.lan、
     *     .internal（host.docker.internal）、.home.arpa 等
     */
    static boolean isLocalHost(String host) {
        if (host == null) return false;
        String h = host.trim().toLowerCase(Locale.ROOT);
        if (h.length() == 0) return false;
        // IPv6 字面量统一去掉方括号（[::1] → ::1），下面按有无冒号区分 IPv4 / IPv6
        if (h.length() > 2 && h.charAt(0) == '[' && h.charAt(h.length() - 1) == ']') {
            h = h.substring(1, h.length() - 1);
        }
        if ("localhost".equals(h) || "0.0.0.0".equals(h)) return true;
        if (h.indexOf(':') >= 0) return isLocalIpv6(h);
        if (isPrivateIpv4(h)) return true;
        // 局域网主机名：单段主机名（没有 DNS 域名后缀）只可能是本机/局域网；
        // .local 是 mDNS 保留后缀，.lan/.internal/.home.arpa 也不是公网域名。
        if (h.indexOf('.') < 0) return true;
        return h.endsWith(".local") || h.endsWith(".lan") || h.endsWith(".internal")
                || h.endsWith(".home.arpa") || h.endsWith(".localhost");
    }

    /** IPv4 私网 / 回环 / 链路本地 / CGNAT；非标准写法（解析失败）按公网处理。 */
    private static boolean isPrivateIpv4(String h) {
        String[] parts = h.split("\\.", -1);
        if (parts.length != 4) return false;
        int[] n = new int[4];
        for (int i = 0; i < 4; i++) {
            int v;
            try {
                v = Integer.parseInt(parts[i]);
            } catch (NumberFormatException ignore) {
                return false;
            }
            if (v < 0 || v > 255) return false;
            n[i] = v;
        }
        if (n[0] == 127) return true;                                   // 回环 127.0.0.0/8
        if (n[0] == 10) return true;                                    // 10.0.0.0/8
        if (n[0] == 192 && n[1] == 168) return true;                    // 192.168.0.0/16
        if (n[0] == 172 && n[1] >= 16 && n[1] <= 31) return true;       // 172.16.0.0/12
        if (n[0] == 169 && n[1] == 254) return true;                    // 链路本地 169.254.0.0/16
        if (n[0] == 100 && n[1] >= 64 && n[1] <= 127) return true;      // CGNAT 100.64.0.0/10
        return false;
    }

    /** IPv6 本机/私网：回环、ULA fc00::/7、链路本地 fe80::/10、IPv4 映射地址。 */
    private static boolean isLocalIpv6(String h) {
        if ("::".equals(h) || "::1".equals(h)) return true;
        if (h.startsWith("::ffff:")) return isPrivateIpv4(h.substring(7));
        // ULA：首字节 fc/fd（fc00::/7）
        if (h.startsWith("fc") || h.startsWith("fd")) return true;
        // 链路本地 fe80::/10：首段 fe80–febf
        int colon = h.indexOf(':');
        String first = colon >= 0 ? h.substring(0, colon) : h;
        return first.startsWith("fe8") || first.startsWith("fe9")
                || first.startsWith("fea") || first.startsWith("feb");
    }

    /**
     * 接口地址是否属于「公网、通常必须填 API Key」。
     *
     * 用于缺 Key 软预检：公网接口没填 Key 基本必然 401，提前提示用户；
     * 本地/内网服务（Ollama、LM Studio、局域网 one-api）允许无鉴权，不能一刀切。
     */
    static boolean needsApiKey(String url) {
        String u = url == null ? "" : url.trim();
        if (u.length() == 0) return false;
        int i = u.indexOf("://");
        if (i >= 0) u = u.substring(i + 3);
        return !isLocalHost(hostOf(u));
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
