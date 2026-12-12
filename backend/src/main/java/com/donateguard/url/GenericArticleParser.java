package com.donateguard.url;

import java.net.URI;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

public final class GenericArticleParser {

    public static final int MAX_WORKER_TEXT_CHARS = 12_000;
    private static final Pattern BANKING_HINT_PATTERN = Pattern.compile(
            "(?i)(?:stk|so\\s*tk|tài\\s*khoản|tai\\s*khoan|ngân\\s*hàng|ngan\\s*hang|vietqr|qr|"
                    + "chuyển\\s*khoản|chuyen\\s*khoan|ủy\\s*nhiệm|ủng\\s*hộ|ung\\s*ho|đóng\\s*góp|dong\\s*gop|"
                    + "vietcombank|vcb|bidv|vietinbank|agribank|mb\\s*bank|mbbank|tpbank|techcombank|sacombank|acb|vib)");

    public record ParsedArticle(
            String title,
            String extractedText,
            List<String> candidateImageUrls,
            String completeness,
            List<String> warnings) {}

    private GenericArticleParser() {}

    public static ParsedArticle parse(String html, URI baseUri, UrlSecurityPolicy securityPolicy) {
        Document doc = Jsoup.parse(html, baseUri.toASCIIString());
        String title = extractTitle(doc);
        List<String> warnings = new ArrayList<>();

        Document cleanDoc = doc.clone();
        cleanDoc.select(
                "script,style,noscript,iframe,nav,header,footer,aside,form,"
                        + ".comment,#comments,.comments,.box-comment,.comment-list,"
                        + "[class*=comment],[id*=comment],"
                        + "[class*=related],[id*=related],[class*=sidebar],[id*=sidebar],"
                        + "[class*=advert],[id*=advert],[class*=ads-],[class*=-ads],[class*=banner]")
                .remove();

        Element container = findMainContainer(cleanDoc);
        List<String> candidateImages = extractCandidateImages(container, baseUri, securityPolicy);
        String fullText = elementToLinePreservingText(container);

        String completeness = "COMPLETE";
        String finalText = fullText;
        if (fullText.length() > MAX_WORKER_TEXT_CHARS) {
            finalText = prioritizeLongArticleText(fullText);
            completeness = "PARTIAL";
            warnings.add("Bài viết dài hơn 12.000 ký tự; hệ thống ưu tiên phần đầu, các đoạn có thông tin tài khoản và phần cuối bài.");
        }

        return new ParsedArticle(
                title,
                finalText,
                candidateImages,
                completeness,
                List.copyOf(warnings));
    }

    static String extractTitle(Document doc) {
        Element ogTitle = doc.selectFirst("meta[property=og:title]");
        if (ogTitle != null && !ogTitle.attr("content").isBlank()) {
            return ogTitle.attr("content").trim();
        }
        Element h1 = doc.selectFirst("h1");
        if (h1 != null && !h1.text().isBlank()) {
            return h1.text().trim();
        }
        String t = doc.title();
        return t != null && !t.isBlank() ? t.trim() : null;
    }

    static String extractMainText(Document doc) {
        Document clone = doc.clone();
        clone.select("script,style,noscript,nav,header,footer,aside,form").remove();
        return elementToLinePreservingText(findMainContainer(clone));
    }

    static Element findMainContainer(Document cleanDoc) {
        String[] selectors = {
                "[itemprop=articleBody]",
                "article .fck_detail",
                "article",
                "main",
                ".fck_detail",
                ".detail-content",
                "#main-detail-body",
                ".article-body",
                ".entry-content",
                ".post-content"
        };
        for (String sel : selectors) {
            Element el = cleanDoc.selectFirst(sel);
            if (el != null && !el.text().isBlank()) {
                return el;
            }
        }
        return cleanDoc.body() != null ? cleanDoc.body() : cleanDoc;
    }

    static String elementToLinePreservingText(Element container) {
        if (container == null) {
            return "";
        }
        Element work = container.clone();
        work.select("br").after("\n");
        work.select("p,div,li,tr,h1,h2,h3,h4,h5,h6,figcaption,blockquote").after("\n");
        work.select("td,th").after(" ");
        String raw = work.wholeText();
        String[] lines = raw.replace('\u00A0', ' ').split("\\R");
        List<String> out = new ArrayList<>();
        for (String line : lines) {
            String clean = line.replaceAll("[ \\t\\r\\f]+", " ").trim();
            if (!clean.isEmpty()) {
                out.add(clean);
            }
        }
        return String.join("\n", out);
    }

    private static String prioritizeLongArticleText(String fullText) {
        String[] paragraphs = fullText.split("\n");
        List<String> bankingParagraphs = new ArrayList<>();
        for (String p : paragraphs) {
            if (BANKING_HINT_PATTERN.matcher(p).find()) {
                bankingParagraphs.add(p);
            }
        }

        StringBuilder sb = new StringBuilder();
        String bankingJoin = String.join("\n", bankingParagraphs);
        String tail = fullText.length() > 5500 ? fullText.substring(fullText.length() - 5500) : fullText;
        String head = fullText.substring(0, Math.min(3000, fullText.length()));

        appendBounded(sb, head, MAX_WORKER_TEXT_CHARS);
        if (!bankingJoin.isBlank()) {
            appendBounded(sb, "\n" + bankingJoin, MAX_WORKER_TEXT_CHARS);
        }
        appendBounded(sb, "\n" + tail, MAX_WORKER_TEXT_CHARS);
        return sb.toString();
    }

    private static void appendBounded(StringBuilder sb, String chunk, int limit) {
        if (sb.length() >= limit || chunk == null || chunk.isEmpty()) {
            return;
        }
        int remaining = limit - sb.length();
        sb.append(chunk.length() <= remaining ? chunk : chunk.substring(0, remaining));
    }

    private static List<String> extractCandidateImages(
            Element container, URI baseUri, UrlSecurityPolicy securityPolicy) {
        if (container == null) {
            return List.of();
        }
        record ScoredImage(String url, int score, int order) {}
        List<ScoredImage> scored = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();

        Elements imgs = container.select("img");
        int order = 0;
        for (Element img : imgs) {
            order++;
            String rawSrc = firstNonBlank(
                    img.attr("data-src"),
                    img.attr("data-original"),
                    firstSrcsetUrl(img.attr("srcset")),
                    img.attr("src"));
            if (rawSrc == null || rawSrc.startsWith("data:")) {
                continue;
            }
            URI resolved;
            try {
                resolved = baseUri.resolve(rawSrc.trim());
            } catch (IllegalArgumentException ex) {
                continue;
            }
            String absUrl = resolved.toASCIIString();
            if (!seen.add(absUrl)) {
                continue;
            }
            if (securityPolicy != null && !securityPolicy.validateImageUrl(absUrl).isOk()) {
                continue;
            }

            String context = (img.attr("alt") + " " + img.attr("title") + " "
                    + (img.parent() != null ? img.parent().text() : "")).toLowerCase(Locale.ROOT);
            int score = 0;
            if (context.contains("qr") || context.contains("vietqr")) {
                score += 10;
            }
            if (BANKING_HINT_PATTERN.matcher(context).find()) {
                score += 5;
            }
            if (absUrl.toLowerCase(Locale.ROOT).contains("qr")) {
                score += 3;
            }
            scored.add(new ScoredImage(absUrl, score, order));
        }

        scored.sort(Comparator.comparingInt(ScoredImage::score).reversed().thenComparingInt(ScoredImage::order));
        List<String> out = new ArrayList<>(Math.min(3, scored.size()));
        for (int i = 0; i < Math.min(3, scored.size()); i++) {
            out.add(scored.get(i).url());
        }
        return List.copyOf(out);
    }

    private static String firstSrcsetUrl(String srcset) {
        if (srcset == null || srcset.isBlank()) {
            return null;
        }
        String first = srcset.split(",")[0].trim();
        int sp = first.indexOf(' ');
        return sp > 0 ? first.substring(0, sp).trim() : first;
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v.trim();
            }
        }
        return null;
    }
}
