package com.donateguard.url;

import com.donateguard.url.BankBinRegistry.BankInfo;
import com.donateguard.url.ThienNguyenParser.StructuredAccount;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

public final class QuyHyVongParser {

    private static final Pattern SUPPORTED_PATH_PATTERN = Pattern.compile("^/ung-ho/?$", Pattern.CASE_INSENSITIVE);

    public record CardQrTarget(
            int cardIndex,
            String bankBin,
            String bankName,
            String normalizedStk,
            String accountHolder,
            String qrImageUrl,
            String missingQrReason) {}

    public record ParsedQuyHyVong(
            String title,
            String extractedText,
            List<StructuredAccount> structuredAccounts,
            List<CardQrTarget> cardTargets,
            int totalCards,
            int cardsWithoutQr,
            List<String> warnings) {}

    private QuyHyVongParser() {}

    public static boolean supports(URI uri) {
        if (uri == null || uri.getHost() == null) {
            return false;
        }
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        if (!"quyhyvong.com".equals(host) && !"www.quyhyvong.com".equals(host)) {
            return false;
        }
        String path = uri.getPath() == null ? "/" : uri.getPath();
        return SUPPORTED_PATH_PATTERN.matcher(path).matches();
    }

    public static ParsedQuyHyVong parse(String html, URI baseUri, UrlSecurityPolicy securityPolicy) {
        Document doc = Jsoup.parse(html, baseUri.toASCIIString());
        String title = GenericArticleParser.extractTitle(doc);

        Document cleanDoc = doc.clone();
        cleanDoc.select("script,style,noscript,iframe,nav,header,footer,aside,form").remove();
        String extractedText = GenericArticleParser.elementToLinePreservingText(
                GenericArticleParser.findMainContainer(cleanDoc));

        Elements bankCards = doc.select(".item-bank");
        List<StructuredAccount> structuredAccounts = new ArrayList<>();
        Set<String> seenAccountKeys = new LinkedHashSet<>();
        List<CardQrTarget> cardTargets = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        int cardsWithoutQr = 0;

        for (int i = 0; i < bankCards.size(); i++) {
            Element card = bankCards.get(i);
            int displayIdx = i + 1;
            String rawBankName = nonBlank(card.attr("data-name"));
            String rawOwner = nonBlank(card.attr("data-owner"));
            String rawNumber = card.attr("data-number");
            String normalizedStk = rawNumber == null ? "" : rawNumber.replaceAll("\\D", "");
            String rawQr = nonBlank(card.attr("data-qrcode"));

            BankInfo bank = BankBinRegistry.resolve(null, rawBankName);
            boolean validStk = normalizedStk.length() >= 4 && normalizedStk.length() <= 19;
            String bankBin = bank != null ? bank.bin() : null;
            String canonicalBank = bank != null ? bank.canonicalName() : rawBankName;

            if (bank != null && validStk) {
                String key = bank.bin() + "|" + normalizedStk;
                if (seenAccountKeys.add(key)) {
                    structuredAccounts.add(
                            new StructuredAccount(bank.bin(), bank.canonicalName(), normalizedStk, rawOwner));
                }
            } else {
                warnings.add("Thẻ ngân hàng #" + displayIdx + " trên Quỹ Hy Vọng chưa đủ thông tin ngân hàng hoặc STK hợp lệ.");
            }

            if (rawQr == null) {
                cardsWithoutQr++;
                String label = canonicalBank != null ? canonicalBank : ("Thẻ #" + displayIdx);
                String reason = "Thẻ #" + displayIdx + " (" + label + "): không có ảnh QR đính kèm.";
                warnings.add(reason);
                cardTargets.add(new CardQrTarget(
                        i,
                        bankBin,
                        canonicalBank,
                        validStk ? normalizedStk : null,
                        rawOwner,
                        null,
                        reason));
                continue;
            }

            URI resolvedUri;
            try {
                resolvedUri = baseUri.resolve(rawQr);
            } catch (IllegalArgumentException ex) {
                cardsWithoutQr++;
                String reason = "Thẻ #" + displayIdx + ": đường dẫn ảnh QR không hợp lệ.";
                warnings.add(reason);
                cardTargets.add(new CardQrTarget(
                        i, bankBin, canonicalBank, validStk ? normalizedStk : null, rawOwner, null, reason));
                continue;
            }

            String absQrUrl = resolvedUri.toASCIIString();
            String qrHost = resolvedUri.getHost() == null ? "" : resolvedUri.getHost().toLowerCase(Locale.ROOT);
            boolean sameOrigin = "quyhyvong.com".equals(qrHost) || qrHost.endsWith(".quyhyvong.com");
            boolean policyOk = sameOrigin
                    && (securityPolicy == null || securityPolicy.validateImageUrl(absQrUrl).isOk());

            if (!policyOk) {
                cardsWithoutQr++;
                String reason = "Thẻ #" + displayIdx + ": ảnh QR nằm ngoài miền quyhyvong.com hoặc không đạt kiểm tra an toàn.";
                warnings.add(reason);
                cardTargets.add(new CardQrTarget(
                        i, bankBin, canonicalBank, validStk ? normalizedStk : null, rawOwner, null, reason));
                continue;
            }

            cardTargets.add(new CardQrTarget(
                    i,
                    bankBin,
                    canonicalBank,
                    validStk ? normalizedStk : null,
                    rawOwner,
                    absQrUrl,
                    null));
        }

        if (bankCards.isEmpty()) {
            warnings.add("Không tìm thấy thẻ thông tin chuyển khoản (.item-bank) trên trang Quỹ Hy Vọng.");
        }

        if (extractedText.length() > GenericArticleParser.MAX_WORKER_TEXT_CHARS) {
            extractedText = extractedText.substring(0, GenericArticleParser.MAX_WORKER_TEXT_CHARS);
        }

        return new ParsedQuyHyVong(
                title,
                extractedText,
                List.copyOf(structuredAccounts),
                List.copyOf(cardTargets),
                bankCards.size(),
                cardsWithoutQr,
                List.copyOf(warnings));
    }

    private static String nonBlank(String s) {
        return (s == null || s.isBlank()) ? null : s.trim();
    }
}
