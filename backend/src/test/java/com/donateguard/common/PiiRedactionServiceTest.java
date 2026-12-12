package com.donateguard.common;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class PiiRedactionServiceTest {

    private final PiiRedactionService service = new PiiRedactionService("unit-test-salt");

    @Test
    void redactsPhoneCccdEmailAndMasksFullStk() {
        String raw = "Liên hệ 0912345678, CCCD 079201012345, email test@example.com, STK 0011001932418 VCB";
        String redacted = service.redact(raw);

        assertThat(redacted)
                .doesNotContain("0912345678")
                .doesNotContain("079201012345")
                .doesNotContain("test@example.com")
                .doesNotContain("0011001932418")
                .contains("[REDACTED_PHONE]")
                .contains("[REDACTED_ID]")
                .contains("[REDACTED_EMAIL]")
                .contains("******2418");
    }

    @Test
    void preservesLeadingZerosWhenNormalizingStkAndMasksLast4() {
        assertThat(service.normalizeStk("0011.00.1932418")).isEqualTo("0011001932418");
        assertThat(service.maskStk("0011001932418")).isEqualTo("******2418");
        assertThat(service.maskStk("2022")).isEqualTo("****");
        assertThat(service.maskStk("12345")).isEqualTo("*****");
        assertThat(service.maskStk("123456")).isEqualTo("******");
        assertThat(service.maskStk("1234567")).isEqualTo("*******");
    }

    @Test
    void redactsShortStksWithSeparatorsWithoutMaskingYearsAndStripsTrackingQueries() {
        for (String stk : java.util.List.of("4123", "51234", "612345", "7123456")) {
            String raw = "Ủng hộ năm 2025. STK MB " + stk;
            String redacted = service.redactSnippet(raw, java.util.List.of(stk), 500);
            assertThat(redacted).isNotNull();
            assertThat(redacted).doesNotContain(stk);
            assertThat(redacted).contains("năm 2025");
        }

        String spaced = "Số tài khoản 12.34-56 MB năm 2026 https://thiennguyen.app/donate-target/123?fbclid=secret";
        String redactedSpaced = service.redactSnippet(spaced, java.util.List.of("123456"), 500);
        assertThat(redactedSpaced)
                .isNotNull()
                .doesNotContain("12.34-56")
                .doesNotContain("123456")
                .doesNotContain("fbclid")
                .contains("năm 2026");
    }

    @Test
    void truncatesRedactedSnippetToMaxCharsAndHashesIpDeterministically() {
        String longText = "a".repeat(700);
        assertThat(service.redactSnippet(longText, 500)).hasSize(500);

        String h1 = service.hashIp("203.0.113.10");
        String h2 = service.hashIp("203.0.113.10");
        String h3 = service.hashIp("203.0.113.11");
        assertThat(h1).hasSize(64).isEqualTo(h2).isNotEqualTo(h3);
    }

    @Test
    void redactsLabeledPersonalNamesAndUnlabeledWalletNamesWhilePreservingOrgNames() {
        String labeled = "Chủ TK: Nguyễn Văn Giả Lập · STK 0011001932418 · Quỹ Hy vọng";
        String redactedLabeled = service.redact(labeled);
        assertThat(redactedLabeled)
                .doesNotContain("Nguyễn Văn Giả Lập")
                .contains("[REDACTED_NAME]")
                .contains("Quỹ Hy vọng");

        String momoPoster = "Ví MoMo\nTRAN MINH GIA LAP\n090****123\nQUY HY VONG";
        String redactedPoster = service.redact(momoPoster);
        assertThat(redactedPoster)
                .doesNotContain("TRAN MINH GIA LAP")
                .contains("[REDACTED_NAME]")
                .contains("QUY HY VONG");
    }
}
