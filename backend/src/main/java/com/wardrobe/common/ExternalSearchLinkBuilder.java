package com.wardrobe.common;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Shared builder for multi-platform external search URLs (Taobao, JD, 1688, PDD, Xiaohongshu)
 * so street-snap matching and community worn-items always provide real actionable fallback links.
 */
public final class ExternalSearchLinkBuilder {

    private ExternalSearchLinkBuilder() {}

    @Data
    @Builder(builderClassName = "LinkBuilder")
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ExternalSearchLink {
        private String platform;   // taobao | jd | 1688 | pdd | xhs
        private String label;      // 淘宝搜同款 / 京东搜同款 / ...
        private String url;
        private String badgeColor; // #FF5000 / #E1251B / #FF6A00 / #E02E24 / #FF2442
        private String hint;
    }

    public static String buildCleanQuery(String color, String name, String keywords) {
        Set<String> tokens = new LinkedHashSet<>();
        addTokens(tokens, color);
        addTokens(tokens, name);
        addTokens(tokens, keywords);
        String joined = String.join(" ", tokens)
                .replaceAll("（待复核）|\\(待复核\\)", "")
                .replaceAll("\\s+", " ")
                .trim();
        return joined.isBlank() ? "日常质感穿搭单品" : joined;
    }

    private static void addTokens(Set<String> out, String raw) {
        if (raw == null || raw.isBlank()) return;
        for (String t : raw.split("[\\s,，、/|+]+")) {
            String clean = t.trim();
            if (clean.isEmpty()) continue;
            if ("待复核".equals(clean) || "拆解单品".equals(clean) || "识别单品".equals(clean)) continue;
            out.add(clean);
        }
    }

    public static List<ExternalSearchLink> buildLinks(String cleanQuery, String category, BigDecimal budgetLimit) {
        String q = (cleanQuery == null || cleanQuery.isBlank()) ? "质感基础款穿搭" : cleanQuery.trim();
        String encoded = URLEncoder.encode(q, StandardCharsets.UTF_8);
        String xhsEncoded = URLEncoder.encode(q + " 穿搭", StandardCharsets.UTF_8);

        int cap = (budgetLimit != null && budgetLimit.intValue() > 0) ? budgetLimit.intValue() : 0;
        String taobaoUrl = "https://s.taobao.com/search?q=" + encoded
                + (cap > 0 ? "&filter=" + URLEncoder.encode("reserve_price[0," + cap + "]", StandardCharsets.UTF_8) : "");
        String jdUrl = "https://search.jd.com/Search?keyword=" + encoded
                + (cap > 0 ? "&ev=" + URLEncoder.encode("exprice_0-" + cap + "^", StandardCharsets.UTF_8) : "");
        String ali1688Url = "https://s.1688.com/selloffer/offer_search.htm?keywords=" + encoded;
        String pddUrl = "https://mobile.yangkeduo.com/search_result.html?search_key=" + encoded;
        String xhsUrl = "https://www.xiaohongshu.com/search_result?keyword=" + xhsEncoded;

        String priceHint = cap > 0 ? ("含 ≤ ¥" + cap + " 预算筛选") : "全网综合排序";
        return List.of(
                ExternalSearchLink.builder()
                        .platform("taobao")
                        .label("淘宝搜同款")
                        .url(taobaoUrl)
                        .badgeColor("#FF5000")
                        .hint(priceHint)
                        .build(),
                ExternalSearchLink.builder()
                        .platform("jd")
                        .label("京东搜同款")
                        .url(jdUrl)
                        .badgeColor("#E1251B")
                        .hint(priceHint)
                        .build(),
                ExternalSearchLink.builder()
                        .platform("1688")
                        .label("1688 找源头平替")
                        .url(ali1688Url)
                        .badgeColor("#FF6A00")
                        .hint("工厂直供 · 性价比同款")
                        .build(),
                ExternalSearchLink.builder()
                        .platform("pdd")
                        .label("拼多多比价")
                        .url(pddUrl)
                        .badgeColor("#E02E24")
                        .hint("百亿补贴与日常低价")
                        .build(),
                ExternalSearchLink.builder()
                        .platform("xhs")
                        .label("小红书看实拍测评")
                        .url(xhsUrl)
                        .badgeColor("#FF2442")
                        .hint("真实素人上身反馈")
                        .build()
        );
    }

    public static String taobaoSearchUrl(String keyword) {
        return "https://s.taobao.com/search?q=" + URLEncoder.encode(keyword == null ? "" : keyword, StandardCharsets.UTF_8);
    }

    public static String jdSearchUrl(String keyword) {
        return "https://search.jd.com/Search?keyword=" + URLEncoder.encode(keyword == null ? "" : keyword, StandardCharsets.UTF_8);
    }

    public static String xhsSearchUrl(String keyword) {
        return "https://www.xiaohongshu.com/search_result?keyword="
                + URLEncoder.encode(keyword == null ? "日常穿搭" : keyword, StandardCharsets.UTF_8);
    }
}
