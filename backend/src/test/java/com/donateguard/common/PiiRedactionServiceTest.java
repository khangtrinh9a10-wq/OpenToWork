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
}
