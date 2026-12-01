package com.aies.search;

import java.util.Locale;

/**
 * 摘要截取工具（MySQL 与 ES 两条链路共用）。
 *
 * <p>取关键词首次出现位置前后各 40 字；无关键词命中时取前 80 字。
 * 仅做原文截取，不做 HTML 高亮（前端根据关键词自行高亮）。</p>
 */
final class SearchSnippets {

    private static final int CONTEXT_CHARS = 40;

    private SearchSnippets() {
    }

    static String build(String content, String keyword) {
        if (content == null || content.isBlank()) {
            return "";
        }
        String text = content.replaceAll("\\s+", " ").trim();
        String needle = keyword == null ? "" : keyword.trim();
        if (needle.isEmpty()) {
            return truncate(text, CONTEXT_CHARS * 2);
        }
        int index = text.toLowerCase(Locale.ROOT).indexOf(needle.toLowerCase(Locale.ROOT));
        if (index < 0) {
            return truncate(text, CONTEXT_CHARS * 2);
        }
        int start = Math.max(0, index - CONTEXT_CHARS);
        int end = Math.min(text.length(), index + needle.length() + CONTEXT_CHARS);
        StringBuilder snippet = new StringBuilder();
        if (start > 0) {
            snippet.append('…');
        }
        snippet.append(text, start, end);
        if (end < text.length()) {
            snippet.append('…');
        }
        return snippet.toString();
    }

    static String truncate(String text, int max) {
        if (text == null || text.length() <= max) {
            return text == null ? "" : text;
        }
        return text.substring(0, max) + "…";
    }
}
