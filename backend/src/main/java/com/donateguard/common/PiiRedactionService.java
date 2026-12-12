package com.donateguard.common;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.Collection;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class PiiRedactionService {

    private static final Pattern EMAIL_PATTERN =
            Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");
    // 12-digit Vietnam CCCD (with optional spaces/dots)
    private static final Pattern CCCD_PATTERN =
            Pattern.compile("(?<!\\d)0\\d{2}[0-9][\\s.]?\\d{2}[\\s.]?\\d{6}(?!\\d)");
    // Vietnam phone numbers: 03/05/07/08/09 + 8 digits, or +84/84 + 9 digits
    private static final Pattern VN_PHONE_PATTERN =
            Pattern.compile("(?<!\\d)(?:\\+?84|0)(?:3|5|7|8|9)(?:[\\s.-]?\\d){8}(?!\\d)");
    // Long digit sequences (8-19 digits, e.g. bank accounts) — keep only last 4 digits
    private static final Pattern LONG_ACCOUNT_PATTERN =
            Pattern.compile("(?<!\\d)\\d(?:[\\s.-]?\\d){7,18}(?!\\d)");
    // Short 4-7 digit accounts immediately following explicit STK/account labels (with optional bank token)
    private static final Pattern LABELED_SHORT_STK_PATTERN = Pattern.compile(
            "(?iu)(\\b(?:stk|s[oố]\\s*tk|s[oố]\\s*t[aà]i\\s*kho[aả]n|t[aà]i\\s*kho[aả]n)\\b"
                    + "(?:\\s*[:\\-]\\s*|\\s+)(?:(?:ng[aâ]n\\s*h[aà]ng\\s+)?[a-z]{2,15}\\s*[:\\-]?\\s*)?)"
                    + "(\\d(?:[\\s.-]?\\d){3,6})(?!\\d)");
    private static final Pattern URL_QUERY_FRAGMENT_PATTERN =
            Pattern.compile("(https?://[^\\s?#]+)(?:[?#][^\\s]*)");
    private static final Pattern LABELED_HOLDER_PATTERN = Pattern.compile(
            "(?iu)(\\b(?:tên\\s*chủ\\s*tài\\s*khoản|ten\\s*chu\\s*tai\\s*khoan|tên\\s*chủ\\s*tk|ten\\s*chu\\s*tk|"
                    + "chủ\\s*tài\\s*khoản|chu\\s*tai\\s*khoan|chủ\\s*tk|chu\\s*tk|tên\\s*tài\\s*khoản|ten\\s*tai\\s*khoan|"
                    + "tên\\s*người\\s*nhận|ten\\s*nguoi\\s*nhan|người\\s*nhận|nguoi\\s*nhan|họ\\s*tên|ho\\s*ten)\\b\\s*[:：\\-]\\s*)"
                    + "([^\\r\\n·|;,\\-]{2,80}?)"
                    + "(?=\\s*(?:[·|;,\\r\\n\\-]|\\b(?:stk|số\\s*tk|so\\s*tk|số\\s*tài\\s*khoản|so\\s*tai\\s*khoan|ngân\\s*hàng|ngan\\s*hang|vcb|mb|bidv|acb|tpb|vietcombank|techcombank|sacombank|tpbank|agribank)\\b|$))");
    private static final Pattern WALLET_CONTEXT_LINE_PATTERN = Pattern.compile(
            "(?iu)(?:\\bmomo\\b|\\bví\\b|\\bvi\\b|\\bzalopay\\b|\\bvietqr\\b|\\bquét\\s*mã\\b|\\bchuyển\\s*tiền\\b|\\[REDACTED_PHONE\\]|\\d{2,4}\\*{2,}\\d{0,4})");
    private static final Pattern PERSON_NAME_LINE_PATTERN = Pattern.compile(
            "^[\\p{Lu}][\\p{L}'-]{1,18}(?:\\s+[\\p{Lu}][\\p{L}'-]{1,18}){1,3}$");
    private static final Set<String> PUBLIC_ORG_OR_BANK_TERMS = Set.of(
            "quy hy vong", "hope foundation", "mttq", "mat tran to quoc", "vietcombank",
            "tpbank", "techcombank", "sacombank", "mb bank", "bidv", "agribank",
            "napas", "vietqr", "momo", "zalopay", "vi momo", "unicef");

    private final String ipHashSalt;

    public PiiRedactionService(@Value("${app.security.ip-hash-salt}") String ipHashSalt) {
        this.ipHashSalt = ipHashSalt;
    }

    public String redact(String raw) {
        if (raw == null || raw.isBlank()) {
            return raw;
        }
        String s = URL_QUERY_FRAGMENT_PATTERN.matcher(raw).replaceAll("$1");
        s = EMAIL_PATTERN.matcher(s).replaceAll("[REDACTED_EMAIL]");
        s = VN_PHONE_PATTERN.matcher(s).replaceAll("[REDACTED_PHONE]");
        s = CCCD_PATTERN.matcher(s).replaceAll("[REDACTED_ID]");

        Matcher matcher = LONG_ACCOUNT_PATTERN.matcher(s);
        StringBuilder sb = new StringBuilder();
        while (matcher.find()) {
            String digits = normalizeStk(matcher.group());
            matcher.appendReplacement(sb, Matcher.quoteReplacement(maskStk(digits)));
        }
        matcher.appendTail(sb);

        String afterAccounts = sb.toString();
        String afterLabeledNames = redactLabeledPersonalNames(afterAccounts);
        return redactWalletAdjacentNames(afterLabeledNames);
    }

    private static String redactLabeledPersonalNames(String input) {
        Matcher m = LABELED_HOLDER_PATTERN.matcher(input);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String candidate = m.group(2).trim();
            if (isProtectedOrgOrBankName(candidate)) {
                m.appendReplacement(out, Matcher.quoteReplacement(m.group(0)));
            } else {
                m.appendReplacement(out, Matcher.quoteReplacement(m.group(1) + "[REDACTED_NAME]"));
            }
        }
        m.appendTail(out);
        return out.toString();
    }

    private static String redactWalletAdjacentNames(String input) {
        String[] lines = input.split("\\r?\\n", -1);
        if (lines.length < 2) {
            return input;
        }
        for (int i = 0; i < lines.length; i++) {
            String trimmed = lines[i].trim();
            if (!PERSON_NAME_LINE_PATTERN.matcher(trimmed).matches() || isProtectedOrgOrBankName(trimmed)) {
                continue;
            }
            boolean prevCue = i > 0 && WALLET_CONTEXT_LINE_PATTERN.matcher(lines[i - 1]).find();
            boolean nextCue = i + 1 < lines.length && WALLET_CONTEXT_LINE_PATTERN.matcher(lines[i + 1]).find();
            if (prevCue || nextCue) {
                lines[i] = "[REDACTED_NAME]";
            }
        }
        return String.join("\n", lines);
    }

    private static boolean isProtectedOrgOrBankName(String raw) {
        String fold = foldAscii(raw);
        if (fold.isEmpty()) {
            return true;
        }
        if (PUBLIC_ORG_OR_BANK_TERMS.contains(fold)) {
            return true;
        }
        return fold.startsWith("quy ")
                || fold.startsWith("uy ban ")
                || fold.startsWith("mat tran ")
                || fold.startsWith("hoi chu thap do")
                || fold.startsWith("benh vien ")
                || fold.startsWith("ban cuu tro")
                || fold.startsWith("ban van dong")
                || fold.startsWith("trung uong ")
                || fold.contains("foundation")
                || fold.contains("unicef");
    }

    private static String foldAscii(String s) {
        if (s == null) {
            return "";
        }
        String decomposed = Normalizer.normalize(s, Normalizer.Form.NFD)
                .replaceAll("\\p{InCombiningDiacriticalMarks}+", "")
                .replace('đ', 'd')
                .replace('Đ', 'D');
        return decomposed.toLowerCase(Locale.ROOT).trim().replaceAll("\\s+", " ");
    }

    public String redactSnippet(String raw, int maxChars) {
        return redactSnippet(raw, List.of(), maxChars);
    }

    public String redactSnippet(String raw, Collection<String> extractedStks, int maxChars) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String s = redact(raw);

        // Redact explicit short STKs (4-7 digits) tied to STK/tài khoản labels without masking years like "năm 2025".
        Matcher shortLabelMatcher = LABELED_SHORT_STK_PATTERN.matcher(s);
        StringBuilder labeledSb = new StringBuilder();
        while (shortLabelMatcher.find()) {
            String digits = normalizeStk(shortLabelMatcher.group(2));
            shortLabelMatcher.appendReplacement(
                    labeledSb,
                    Matcher.quoteReplacement(shortLabelMatcher.group(1) + maskStk(digits)));
        }
        shortLabelMatcher.appendTail(labeledSb);
        s = labeledSb.toString();

        // Redact every extracted STK token (including 4-7 digit STKs with spaces, dots, or hyphens).
        if (extractedStks != null) {
            for (String rawStk : extractedStks) {
                String digits = normalizeStk(rawStk);
                if (digits.length() < 4) {
                    continue;
                }
                Pattern sepPattern = buildSeparatorAwareDigitPattern(digits);
                s = sepPattern.matcher(s).replaceAll(Matcher.quoteReplacement(maskStk(digits)));
            }
        }

        String trimmed = s.trim();
        String clipped = trimmed.length() <= maxChars ? trimmed : trimmed.substring(0, maxChars);

        // Fail closed: if any extracted STK still appears unmasked, withhold snippet rather than leaking PII.
        if (extractedStks != null) {
            for (String rawStk : extractedStks) {
                String digits = normalizeStk(rawStk);
                if (digits.length() < 4) {
                    continue;
                }
                if (buildSeparatorAwareDigitPattern(digits).matcher(clipped).find()) {
                    return null;
                }
            }
        }
        return clipped;
    }

    private static Pattern buildSeparatorAwareDigitPattern(String digits) {
        StringBuilder regex = new StringBuilder("(?<!\\d)");
        for (int i = 0; i < digits.length(); i++) {
            if (i > 0) {
                regex.append("[\\s.-]?");
            }
            regex.append(digits.charAt(i));
        }
        regex.append("(?!\\d)");
        return Pattern.compile(regex.toString());
    }

    public String maskStk(String normalizedStk) {
        if (normalizedStk == null || normalizedStk.isBlank()) {
            return "";
        }
        String digits = normalizeStk(normalizedStk);
        if (digits.length() <= 7) {
            return "*".repeat(Math.max(4, digits.length()));
        }
        int maskLen = Math.min(6, digits.length() - 4);
        return "*".repeat(maskLen) + digits.substring(digits.length() - 4);
    }

    public String normalizeStk(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.replaceAll("\\D", "");
    }

    public String hashIp(String ipAddress) {
        String input = (ipAddress == null ? "unknown" : ipAddress.trim()) + ":" + ipHashSalt;
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }
}
