package com.donateguard.url;

import com.donateguard.url.BankBinRegistry.BankInfo;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

public final class ThienNguyenParser {

    private static final int MAX_NEXT_DATA_CHARS = 1_500_000;
    private static final Pattern TARGET_PATH_PATTERN = Pattern.compile("^/donate-target/([0-9]{1,30})/?$");
    private static final Pattern HOLDER_LABEL_PATTERN = Pattern.compile(
            "(?im)^\\s*(?:tên\\s*chủ\\s*tài\\s*khoản|tên\\s*chủ\\s*tk|chủ\\s*tài\\s*khoản|chủ\\s*tk|"
                    + "người\\s*thụ\\s*hưởng|đơn\\s*vị\\s*thụ\\s*hưởng|tên\\s*tài\\s*khoản)\\s*[:：\\-]\\s*([^\\n]+)$");
    private static final Pattern HOLDER_LABEL_ONLY_PATTERN = Pattern.compile(
            "(?im)^\\s*(?:tên\\s*chủ\\s*tài\\s*khoản|tên\\s*chủ\\s*tk|chủ\\s*tài\\s*khoản|chủ\\s*tk|"
                    + "người\\s*thụ\\s*hưởng|đơn\\s*vị\\s*thụ\\s*hưởng|tên\\s*tài\\s*khoản)\\s*[:：\\-]?\\s*$");

    private static final JsonMapper BOUNDED_MAPPER = JsonMapper.builder(
            JsonFactory.builder()
                    .streamReadConstraints(StreamReadConstraints.builder()
                            .maxNestingDepth(64)
                            .maxStringLength(500_000)
                            .build())
                    .build())
            .build();

    public record StructuredAccount(
            String bankBin,
            String bankName,
            String normalizedStk,
            String accountHolder) {}

    public record ParsedThienNguyen(
            String campaignTitle,
            Long targetAmount,
            String pageCampaignStatus,
            String descriptionText,
            String holderNameFromText,
            String holderNameFromStructured,
            List<StructuredAccount> structuredAccounts,
            boolean structuredConflict,
            String vietQrPayload,
            String completeness,
            List<String> warnings) {}

    private ThienNguyenParser() {}

    public static boolean supports(URI uri) {
        if (uri == null || uri.getHost() == null) {
            return false;
        }
        return "thiennguyen.app".equalsIgnoreCase(uri.getHost())
                && TARGET_PATH_PATTERN.matcher(uri.getPath() != null ? uri.getPath() : "").matches();
    }

    public static String extractTargetId(URI uri) {
        if (uri == null || uri.getPath() == null) {
            return null;
        }
        Matcher m = TARGET_PATH_PATTERN.matcher(uri.getPath());
        return m.matches() ? m.group(1) : null;
    }

    public static ParsedThienNguyen parse(String html, URI canonicalUri) {
        String expectedId = extractTargetId(canonicalUri);
        Document doc = Jsoup.parse(html, canonicalUri.toASCIIString());
        Element nextScript = doc.selectFirst("script#__NEXT_DATA__[type=application/json]");
        List<String> warnings = new ArrayList<>();

        if (nextScript != null) {
            String rawJson = nextScript.data();
            if (rawJson.length() > MAX_NEXT_DATA_CHARS) {
                warnings.add("Dữ liệu cấu trúc trên trang vượt giới hạn kích thước an toàn.");
                return fallbackFromHtml(doc, warnings);
            }
            try {
                JsonNode root = BOUNDED_MAPPER.readTree(rawJson);
                JsonNode item = root.path("props").path("pageProps").path("pageData").path("item");
                if (item.isObject()) {
                    String itemId = item.path("id").asString("").trim();
                    if (expectedId != null && !itemId.isEmpty() && !expectedId.equals(itemId)) {
                        warnings.add("ID chiến dịch trong dữ liệu trang không khớp với liên kết đã nhập.");
                        return fallbackFromHtml(doc, warnings);
                    }
                    if (itemId.isEmpty()) {
                        warnings.add("Dữ liệu trang thiếu mã định danh chiến dịch.");
                        return fallbackFromHtml(doc, warnings);
                    }
                    return parseItemNode(item, doc, warnings);
                }
                warnings.add("Cấu trúc __NEXT_DATA__ không chứa dữ liệu chiến dịch.");
            } catch (Exception ex) {
                warnings.add("Không thể đọc dữ liệu cấu trúc JSON từ trang Thiện Nguyện.");
            }
        } else {
            warnings.add("Không tìm thấy dữ liệu cấu trúc __NEXT_DATA__ trên trang.");
        }

        return fallbackFromHtml(doc, warnings);
    }

    private static ParsedThienNguyen parseItemNode(JsonNode item, Document doc, List<String> warnings) {
        String title = nonBlank(item.path("name").asString(null));
        if (title == null) {
            title = nonBlank(item.path("title").asString(null));
        }
        if (title == null) {
            title = nonBlank(doc.title());
        }

        Long targetAmount = null;
        JsonNode targetNode = item.path("targetAmount");
        if (targetNode.isNumber() && targetNode.asLong() > 0) {
            targetAmount = targetNode.asLong();
        } else if (targetNode.isString()) {
            String digits = targetNode.asString("").replaceAll("\\D", "");
            if (!digits.isEmpty()) {
                try {
                    long parsed = Long.parseLong(digits);
                    if (parsed > 0) {
                        targetAmount = parsed;
                    }
                } catch (NumberFormatException ignored) {
                    // ignore malformed amount
                }
            }
        }

        String pageStatus = nonBlank(item.path("status").asString(null));
        String descriptionHtml = item.path("description").asString("");
        String descriptionText = htmlToLinePreservingText(descriptionHtml);
        String holderFromText = extractHolderFromText(descriptionText);

        List<StructuredAccount> candidates = new ArrayList<>();
        extractBankBlock(item.path("bankAccount"), candidates);
        extractBankBlock(item.path("payment").path("bankAccount"), candidates);

        List<StructuredAccount> deduped = new ArrayList<>();
        Set<String> distinctKeys = new LinkedHashSet<>();
        for (StructuredAccount acc : candidates) {
            String key = acc.bankBin() + "|" + acc.normalizedStk();
            if (distinctKeys.add(key)) {
                deduped.add(acc);
            }
        }
        boolean structuredConflict = deduped.size() > 1;
        if (structuredConflict) {
            warnings.add("Hai khối thông tin tài khoản trong dữ liệu trang không khớp nhau.");
        }

        String holderStructured = deduped.stream()
                .map(StructuredAccount::accountHolder)
                .filter(h -> h != null && !h.isBlank())
                .findFirst()
                .orElse(null);

        String vietQr = nonBlank(item.path("payment").path("vietQrCode").asString(null));

        boolean hasEnough = !descriptionText.isBlank() || !deduped.isEmpty() || vietQr != null;
        String completeness = hasEnough ? "COMPLETE" : "PARTIAL";
        if (!hasEnough) {
            warnings.add("Chưa đọc đủ thông tin từ trang.");
        }

        return new ParsedThienNguyen(
                title,
                targetAmount,
                pageStatus,
                descriptionText,
                holderFromText,
                holderStructured,
                List.copyOf(deduped),
                structuredConflict,
                vietQr,
                completeness,
                List.copyOf(warnings));
    }

    private static void extractBankBlock(JsonNode node, List<StructuredAccount> out) {
        if (!node.isObject()) {
            return;
        }
        String rawStk = node.path("accountNo").asString("");
        String normalizedStk = rawStk.replaceAll("\\D", "");
        if (normalizedStk.length() < 4 || normalizedStk.length() > 19) {
            return;
        }
        String bankCode = node.path("bankCode").asString(null);
        String bankName = node.path("bankName").asString(null);
        BankInfo bank = BankBinRegistry.resolve(bankCode, bankName);
        if (bank == null) {
            return;
        }
        String holder = nonBlank(node.path("accountName").asString(null));
        out.add(new StructuredAccount(bank.bin(), bank.canonicalName(), normalizedStk, holder));
    }

    private static ParsedThienNguyen fallbackFromHtml(Document doc, List<String> warnings) {
        String title = GenericArticleParser.extractTitle(doc);
        String visibleBody = GenericArticleParser.extractMainText(doc);
        if (visibleBody.isBlank()) {
            Element metaDesc = doc.selectFirst("meta[name=description], meta[property=og:description]");
            if (metaDesc != null) {
                visibleBody = metaDesc.attr("content").trim();
            }
        }
        String holderFromText = extractHolderFromText(visibleBody);
        warnings.add("Chưa đọc đủ thông tin từ trang.");
        return new ParsedThienNguyen(
                title,
                null,
                null,
                visibleBody,
                holderFromText,
                null,
                List.of(),
                false,
                null,
                "PARTIAL",
                List.copyOf(warnings));
    }

    static String htmlToLinePreservingText(String htmlFragment) {
        if (htmlFragment == null || htmlFragment.isBlank()) {
            return "";
        }
        Document frag = Jsoup.parseBodyFragment(htmlFragment);
        frag.select("script,style,noscript").remove();
        frag.select("br").after("\n");
        frag.select("p,div,li,tr,h1,h2,h3,h4,h5,h6,blockquote").after("\n");
        frag.select("td,th").after(" ");
        String raw = frag.body().wholeText();
        return normalizeLines(raw);
    }

    static String extractHolderFromText(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        Matcher m = HOLDER_LABEL_PATTERN.matcher(text);
        if (m.find()) {
            String candidate = m.group(1).trim();
            if (!candidate.isEmpty() && !candidate.matches(".*\\d{4,}.*") && candidate.length() <= 120) {
                return candidate;
            }
        }
        String[] lines = text.split("\\R");
        for (int i = 0; i < lines.length - 1; i++) {
            if (HOLDER_LABEL_ONLY_PATTERN.matcher(lines[i]).matches()) {
                String next = lines[i + 1].trim();
                if (!next.isEmpty()
                        && !next.contains(":")
                        && !next.matches(".*\\d{4,}.*")
                        && next.length() <= 120) {
                    return next;
                }
            }
        }
        return null;
    }

    private static String normalizeLines(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String[] lines = raw.replace('\u00A0', ' ').split("\\R");
        List<String> clean = new ArrayList<>();
        for (String line : lines) {
            String collapsed = line.replaceAll("[ \\t\\r\\f]+", " ").trim();
            if (!collapsed.isEmpty()) {
                clean.add(collapsed);
            }
        }
        return String.join("\n", clean);
    }

    private static String nonBlank(String s) {
        return (s == null || s.isBlank()) ? null : s.trim();
    }
}
