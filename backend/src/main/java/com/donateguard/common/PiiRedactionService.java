package com.donateguard.common;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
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

    private final String ipHashSalt;

    public PiiRedactionService(@Value("${app.security.ip-hash-salt}") String ipHashSalt) {
        this.ipHashSalt = ipHashSalt;
    }

    public String redact(String raw) {
        if (raw == null || raw.isBlank()) {
            return raw;
        }
        String s = EMAIL_PATTERN.matcher(raw).replaceAll("[REDACTED_EMAIL]");
        s = VN_PHONE_PATTERN.matcher(s).replaceAll("[REDACTED_PHONE]");
        s = CCCD_PATTERN.matcher(s).replaceAll("[REDACTED_ID]");

        Matcher matcher = LONG_ACCOUNT_PATTERN.matcher(s);
        StringBuilder sb = new StringBuilder();
        while (matcher.find()) {
            String digits = normalizeStk(matcher.group());
            matcher.appendReplacement(sb, Matcher.quoteReplacement(maskStk(digits)));
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    public String redactSnippet(String raw, int maxChars) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String redacted = redact(raw).trim();
        return redacted.length() <= maxChars ? redacted : redacted.substring(0, maxChars);
    }

    public String maskStk(String normalizedStk) {
        if (normalizedStk == null || normalizedStk.isBlank()) {
            return "";
        }
        String digits = normalizeStk(normalizedStk);
        if (digits.length() <= 4) {
            return "****";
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
