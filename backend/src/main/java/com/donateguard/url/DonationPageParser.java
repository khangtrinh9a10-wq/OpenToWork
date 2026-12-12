package com.donateguard.url;

import com.donateguard.url.BankBinRegistry.BankInfo;
import com.donateguard.url.ThienNguyenParser.StructuredAccount;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

/** Dedicated, bounded donation layouts. No trust decision is made here. */
final class DonationPageParser {
    record CardQrTarget(int cardIndex, String bankBin, String bankName, String normalizedStk,
                        String accountHolder, String qrImageUrl, String missingQrReason) {}
    record Page(String title, String extractedText, List<StructuredAccount> structuredAccounts,
                List<CardQrTarget> cardTargets, int totalCards, int cardsWithoutQr, List<String> warnings) {}

    private static final Pattern IMAGE = Pattern.compile(
            "^https://(?:api|img)\\.vietqr\\.io/image/(\\d{6})-(\\d{4,19})-[a-zA-Z0-9_]+\\.(?:jpg|png|svg)(?:\\?[^#\\s]*)?$");
    private static final Pattern CURRENCY = Pattern.compile("(?<![0-9])([0-9][0-9 ]{2,30}[0-9]) *\\((VND|USD)\\)");
    private static final Pattern NUMBER = Pattern.compile("^(\\d{4,19})(?:\\s*\\(.*\\))?$");

    private DonationPageParser() {}

    static Page parse(String html, URI uri, UrlSecurityPolicy policy) {
        if (QuyHyVongParser.supports(uri)) return QuyHyVongParser.parse(html, uri, policy);
        String host = uri.getHost().toLowerCase(Locale.ROOT).replaceFirst("^www\\.", "");
        String path = uri.getRawPath().replaceFirst("/$", "");
        if ("nangbuoctuoitho.org".equals(host) && "/quyen-gop".equals(path)) {
            return children(Jsoup.parse(html));
        }
        if ("quybongsen.org".equals(host)) {
            if (path.matches("/dong-gop(?:/\\d+)?")) return lotus(Jsoup.parse(html));
            if ("/huong-dan-dong-gop".equals(path)) return guide(Jsoup.parse(html));
        }
        return null;
    }

    private static Page children(Document doc) {
        var accounts = new ArrayList<StructuredAccount>();
        var warnings = new ArrayList<String>();
        for (Element block : doc.select("#boxThongTinTaiKhoanNganHang_Bank")) {
            String text = block.text();
            var bank = BankBinRegistry.resolve(null, text);
            Element owner = block.selectFirst("b");
            if (bank == null || owner == null || owner.text().isBlank()) {
                warnings.add("Chưa đọc đủ tên ngân hàng hoặc chủ tài khoản.");
                continue;
            }
            var matcher = CURRENCY.matcher(text);
            var currencies = new HashSet<String>();
            var numbers = new HashSet<String>();
            while (matcher.find()) {
                String number = matcher.group(1).replace(" ", "");
                if (number.length() > 19) {
                    warnings.add("Số tài khoản vượt giới hạn độ dài.");
                    continue;
                }
                currencies.add(matcher.group(2));
                numbers.add(number);
                accounts.add(new StructuredAccount(bank.bin(), bank.canonicalName(), number, owner.text()));
            }
            if (currencies.size() != 2 || numbers.size() != 2 || accounts.size() != 2) {
                warnings.add("Chưa đối chiếu đủ hai tài khoản VND và USD trong khối chuyển khoản.");
            }
        }
        return textPage(doc, accounts, warnings);
    }

    private static Page guide(Document doc) {
        var accounts = new ArrayList<StructuredAccount>();
        var warnings = new ArrayList<String>();
        for (Element table : doc.select("table")) {
            var rows = table.select("tr");
            if (rows.isEmpty() || !rows.first().text().contains("Số tài khoản")
                    || !rows.first().text().contains("Ngân hàng")) continue;
            for (Element row : rows.subList(1, rows.size())) {
                var cells = row.select("td");
                int i = cells.size() - 3;
                if (i < 0) {
                    warnings.add("Dòng thông tin chuyển khoản thiếu cột.");
                    continue;
                }
                BankInfo bank = BankBinRegistry.resolve(null, cells.get(i + 2).text());
                var number = NUMBER.matcher(cells.get(i + 1).text());
                if (bank == null || !number.matches() || cells.get(i).text().isBlank()) {
                    warnings.add("Chưa đọc được một dòng trong bảng tài khoản.");
                    continue;
                }
                accounts.add(new StructuredAccount(bank.bin(), bank.canonicalName(),
                        number.group(1), cells.get(i).text()));
            }
        }
        return textPage(doc, accounts, warnings);
    }

    private static Page textPage(Document doc, List<StructuredAccount> accounts, List<String> warnings) {
        if (accounts.isEmpty()) warnings.add("Không tìm thấy thông tin chuyển khoản trong mẫu trang hiện tại.");
        return new Page(doc.title(), doc.title(), List.copyOf(accounts), List.of(),
                accounts.size(), 0, List.copyOf(warnings));
    }

    private static Page lotus(Document doc) {
        var cards = new ArrayList<CardQrTarget>();
        var warnings = new ArrayList<String>();
        for (Element image : doc.select(".entry-content img")) {
            String src = image.attr("src").trim();
            var m = IMAGE.matcher(src);
            if (!m.matches() || BankBinRegistry.byBin(m.group(1)) == null) {
                warnings.add("Có ảnh trong phần đóng góp chưa nhận diện được.");
                continue;
            }
            var bank = BankBinRegistry.byBin(m.group(1));
            // The URL is a cross-check only. Only the independently decoded QR enters the account list.
            cards.add(new CardQrTarget(cards.size(), bank.bin(), bank.canonicalName(),
                    m.group(2), null, src, null));
        }
        if (cards.isEmpty()) warnings.add("Không tìm thấy mã VietQR trong phần đóng góp.");
        return new Page(doc.title(), doc.title(), List.of(), List.copyOf(cards), cards.size(), 0, List.copyOf(warnings));
    }
}
