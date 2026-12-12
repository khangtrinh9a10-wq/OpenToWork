package com.donateguard.whitelist;

import java.time.OffsetDateTime;

public final class WhitelistDto {

    private WhitelistDto() {}

    public record OfficialWhitelistResponse(
            Long id,
            String organizationId,
            String organizationName,
            String bankBin,
            String bankName,
            String normalizedStk,
            String accountHolder,
            String sourceUrl,
            OffsetDateTime verifiedAt) {

        public static OfficialWhitelistResponse from(OfficialWhitelist w) {
            return new OfficialWhitelistResponse(
                    w.getId(),
                    w.getOrganizationId(),
                    w.getOrganizationName(),
                    w.getBankBin(),
                    w.getBankName(),
                    w.getNormalizedStk(),
                    w.getAccountHolder(),
                    w.getSourceUrl(),
                    w.getVerifiedAt());
        }
    }
}
