package com.Lighttrans.app;

/**
 * 输出清洗：把模型爱加的“壳”去掉，只留译文。
 *
 * 提示词已经写了“只输出译文”，但模型（尤其是套了代理的）照样会加：
 *   “好的，以下是翻译：” / “译文：xxx” / ``` 包一层 / 首尾引号 / “（注：…）” / <think>…
 * 这里统一剥掉，纯 JDK，可单测（见 test/TextCleanerTest.java）。
 */
final class TextCleaner {

    /** 单行前缀标签 */
    private static final String[] LABELS = {
            "译文：", "译文:", "翻译：", "翻译:", "Translation:", "Translation：", "Translated text:", "Translated:"
    };

    /** 纯客套的一行（必须整行精确匹配才丢） */
    private static final String[] COURTESY = {
            "好的", "好的。", "好的!", "好的！", "当然", "当然。", "没问题", "没问题。",
            "ok", "ok.", "ok!", "sure", "sure.", "sure!"
    };

    /**
     * 开场白第一行的开头词。
     *
     * 只认这些“明确的翻译开场白”前缀，还必须同时提到“翻译/译文/translat”：
     * 正常译文的第一行也常常以冒号结尾（“以下是步骤：”“Here are the steps:”），
     * 以前按「冒号 + 任意 marker 子串」判会整行删掉，导致译文静默缺行。
     */
    private static final String[] PREAMBLE_HEADS = {
            "以下是", "以下为", "下面是", "下面为", "如下是", "以下内容", "下面内容",
            "翻译如下", "译文如下", "翻译结果", "英文翻译", "中文翻译",
            "here is", "here's", "here are", "below is", "below are", "the following is",
            "the translation", "translation", "translated text", "translated version"
    };

    /** 客套话引导词（“好的，以下是翻译：”）：先剥掉它，再看真正的开头。 */
    private static final String[] LEAD_INS = {
            "好的，", "好的,", "好的：", "好的:", "当然，", "当然,", "可以，", "可以,",
            "没问题，", "没问题,", "ok，", "ok,", "ok ", "sure，", "sure,", "sure ", "嗯，"
    };

    /** 结尾说明行（行级） */
    private static final String[] TAIL_MARKS = {
            "（注", "(注", "注：", "注:", "ps:", "p.s.", "note:", "希望", "如需", "以上为", "以上是"
    };

    private TextCleaner() {
    }

    static String clean(String s) {
        return cleanInternal(s, null);
    }

    /** 主清洗流程；source 只用于判断“结尾那一行是不是模型多出来的”（拿不到原文时宁可不删）。 */
    private static String cleanInternal(String s, String source) {
        if (s == null) return "";
        s = s.replaceAll("(?s)<(think|thinking|reasoning)>.*?</\\1>", "");
        s = stripFence(s.trim());
        s = stripPreamble(s);
        s = stripInlineLabel(s);
        s = stripLabel(s.trim());
        s = stripQuotes(s.trim());
        s = stripTail(s, source);
        return s.trim();
    }

    /**
     * 带原文的清洗：如果原文只有一段，而译文多出一段、且那一段像 AI 在说话，
     * 就把它当“聊天天回复”删掉。
     *
     * 例：原文 "I can verify the source is correct..."（一段）
     *     译文 "验证来源正确……\n\n我无法确认“来源正确”这一论断……请提供构建记录。"
     *     → 只保留第一段。
     * 原文本身就是多段时不动，避免误删真正的译文。
     */
    static String clean(String s, String source) {
        return dropMetaParagraphs(cleanInternal(s, source), source);
    }

    /** 流式用：第一段一写完（出现空行）就能把“任务分析”剔掉，不用等整段结束 */
    static String cleanPartial(String s, String source) {
        return dropMetaParagraphs(cleanPartial(s), source);
    }

    /**
     * 原文只有一段、译文却拆成多段时，把“分析/闲聊”段删掉。
     * 原文本身就是多段就不动，避免误删真正的译文。
     */
    private static String dropMetaParagraphs(String out, String source) {
        if (out == null || out.length() == 0) return "";
        String src = source == null ? "" : source.trim();
        if (src.indexOf("\n\n") >= 0 || out.indexOf("\n\n") < 0) return out;

        String[] paras = out.split("\n\n");
        StringBuilder keep = new StringBuilder();
        for (int i = 0; i < paras.length; i++) {
            String p = paras[i].trim();
            if (p.length() == 0) continue;
            if (isMetaParagraph(p, src)) continue;
            if (keep.length() > 0) keep.append("\n\n");
            keep.append(p);
        }
        if (keep.length() == 0) return out; // 全被判成分析：宁可原样留着
        return keep.toString();
    }

    /**
     * 判断某一段是不是“任务分析”而不是译文。
     *
     * 最硬的信号：这一段把原文原样引用了一遍（模型思考时爱复述原文），
     * 真正的译文不会整段包含原文。其次是"我无法/作为 AI"这类口吻。
     *
     * 注意：弱口吻（"如需我 / 请提供更多 / 请提供具体"）单独出现时**不足以**判成分析 ——
     * 它们同时也是正常译文的开头（"If you need me…" → "如需我…"）。
     * 弱口吻只有在同段还提到「原文/来源/核查/译文」时才剔除，宁可留着也不误删译文。
     */
    private static boolean isMetaParagraph(String p, String src) {
        String key = normalize(src);
        if (key.length() >= 8 && normalize(p).indexOf(key) >= 0) return true;
        return startsWithMeta(p) && (isStrongMeta(p) || mentionsOriginal(p));
    }

    /** 出现就基本可以确定是模型在“说话”，而不是在译文。 */
    private static final String[] STRONG_META = {
            "我无法确认", "我无法核实", "我无法判断", "我无法查看", "我无法访问",
            "作为 ai", "作为一个 ai", "我是一个人工智能", "我是一个语言模型"
    };

    private static boolean isStrongMeta(String t) {
        String low = t.toLowerCase();
        for (int i = 0; i < STRONG_META.length; i++) {
            if (low.startsWith(STRONG_META[i])) return true;
        }
        return false;
    }

    /** 同段提到这些词，说明它在讨论「怎么翻/原话是什么」，而不是在给译文。 */
    private static boolean mentionsOriginal(String t) {
        return t.indexOf("原文") >= 0 || t.indexOf("来源") >= 0
                || t.indexOf("核查") >= 0 || t.indexOf("译文") >= 0;
    }

    /** 只保留字母/数字/汉字，忽略空白与标点，便于判断“这段是不是引用了原文”。 */
    private static String normalize(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isLetterOrDigit(c)) sb.append(Character.toLowerCase(c));
        }
        return sb.toString();
    }

    private static final String[] META = {
            "我无法确认", "我无法核实", "我无法判断", "我无法查看", "我无法访问",
            "作为 ai", "作为一个 ai", "我是一个人工智能", "我是一个语言模型",
            "若需我", "需要我核查", "如需我", "请提供更多", "请提供来源", "请提供具体"
    };

    private static boolean startsWithMeta(String t) {
        String low = t.toLowerCase();
        for (int i = 0; i < META.length; i++) {
            if (low.startsWith(META[i])) return true;
        }
        return false;
    }

    private static final String[] INLINE_LABELS = {
            "译文：", "译文:", "翻译：", "翻译:", "Translation:", "translation:"
    };

    private static final String PUNCT = "。！？，、；：“”‘’「」『』()（）《》";

    /** “xxx译文：”这种行内前缀：冒号前 ≤12 个字符且不含标点，就砍到冒号后面 */
    private static String stripInlineLabel(String s) {
        for (int i = 0; i < INLINE_LABELS.length; i++) {
            String lab = INLINE_LABELS[i];
            int at = s.indexOf(lab);
            if (at > 0 && at <= 12) {
                String head = s.substring(0, at);
                boolean punct = false;
                for (int j = 0; j < PUNCT.length(); j++) {
                    if (head.indexOf(PUNCT.charAt(j)) >= 0) punct = true;
                }
                if (!punct) return s.substring(at + lab.length()).trim();
            }
        }
        return s;
    }

    /**
     * 流式渲染用：已经写完的开场白、还没闭合的思维链、开头的代码块围栏先藏起来，
     * 但不动还没写完的正文（所以不能用完整版 clean，会把半个引号当包裹）。
     */
    static String cleanPartial(String s) {
        if (s == null) return "";
        int t = s.indexOf("<think");
        if (t < 0) t = s.indexOf("<thinking>");
        if (t < 0) t = s.indexOf("<reasoning>");
        if (t >= 0) s = s.substring(0, t);
        s = s.replaceAll("(?s)<(think|thinking|reasoning)>.*?</\\1>", "");
        s = stripFence(s);
        s = stripPreamble(s);
        return stripInlineLabel(s);
    }

    /** ```lang ... ``` 整段包裹时取里面 */
    private static String stripFence(String s) {
        if (!s.startsWith("```")) return s;
        int nl = s.indexOf('\n');
        String body = nl >= 0 ? s.substring(nl + 1) : s.substring(3);
        int end = body.lastIndexOf("```");
        if (end >= 0) body = body.substring(0, end);
        return body.trim();
    }

    /** 丢掉第一行的开场白（“好的，以下是翻译：”这类），正常译文的首行标题不动。 */
    private static String stripPreamble(String s) {
        int nl = s.indexOf('\n');
        if (nl < 0) return s; // 只有一行：多半就是译文，不动
        String first = s.substring(0, nl).trim();
        if (first.length() == 0) return s.substring(nl + 1);
        if (first.length() > 40) return s;
        String low = first.toLowerCase();

        // “好的”单独一行：纯客套
        for (int i = 0; i < COURTESY.length; i++) {
            if (low.equals(COURTESY[i])) return s.substring(nl + 1);
        }

        // “好的，以下是翻译：”→“以下是翻译：”，再看真正开头
        String head = low;
        for (int i = 0; i < LEAD_INS.length; i++) {
            if (head.startsWith(LEAD_INS[i])) {
                head = head.substring(LEAD_INS[i].length()).trim();
                break;
            }
        }
        if (head.length() == 0 || head.length() > 40) return s;
        if (!looksLikeTranslationIntro(head)) return s;
        for (int i = 0; i < PREAMBLE_HEADS.length; i++) {
            if (head.startsWith(PREAMBLE_HEADS[i])) return s.substring(nl + 1);
        }
        return s;
    }

    /** 这一行必须真的在说“翻译”，才可能是开场白；“以下是步骤：”这类正常标题不能删。 */
    private static boolean looksLikeTranslationIntro(String low) {
        return low.indexOf("翻译") >= 0 || low.indexOf("译文") >= 0 || low.indexOf("translat") >= 0
                || low.indexOf("中译") >= 0 || low.indexOf("英译") >= 0;
    }

    /** 单行开头的“译文：” */
    private static String stripLabel(String s) {
        for (int i = 0; i < LABELS.length; i++) {
            if (s.startsWith(LABELS[i])) return s.substring(LABELS[i].length()).trim();
        }
        return s;
    }

    /** 整段被引号包住时去掉引号 */
    private static String stripQuotes(String s) {
        if (s.length() < 4) return s;
        char a = s.charAt(0);
        char b = s.charAt(s.length() - 1);
        boolean wrapped = (a == '“' && b == '”') || (a == '「' && b == '」') || (a == '『' && b == '』');
        if (!wrapped) return s;
        String inner = s.substring(1, s.length() - 1).trim();
        if (inner.length() == 0 || inner.indexOf(b) >= 0) return s;
        return inner;
    }

    /** 丢掉结尾的“（注：…）”“希望对你有帮助”之类（只删译文比原文多出来的那一行）。 */
    private static String stripTail(String s, String source) {
        int nl = s.lastIndexOf('\n');
        if (nl < 0) return s;
        String last = s.substring(nl + 1).trim();
        if (last.length() == 0) return s.substring(0, nl);
        if (last.length() > 60) return s;
        if (!isTailNote(last)) return s;
        // 正常译文的末行也可能就是“注：…”（原文末行本来也是 Note:…）：
        // 只有译文比原文多出来的那一行，才当“模型自己加的说明”删掉；拿不到原文时宁可留着。
        String src = source == null ? "" : source.trim();
        if (src.length() == 0 || lineCount(s) <= lineCount(src)) return s;
        return s.substring(0, nl);
    }

    private static boolean isTailNote(String last) {
        String low = last.toLowerCase();
        for (int i = 0; i < TAIL_MARKS.length; i++) {
            if (low.startsWith(TAIL_MARKS[i])) return true;
        }
        boolean paren = (last.startsWith("（") && last.endsWith("）"))
                || (last.startsWith("(") && last.endsWith(")"));
        return paren && (low.indexOf("注") >= 0 || low.indexOf("希望") >= 0 || low.indexOf("说明") >= 0);
    }

    private static int lineCount(String s) {
        int n = 1;
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) == '\n') n++;
        }
        return n;
    }
}
