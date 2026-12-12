package com.donateguard.campaign;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.OffsetDateTime;
import java.util.List;

public final class CampaignDto {

    private CampaignDto() {}

    // Explicit @JsonProperty works identically across Jackson 2, Jackson 3, and Hibernate's JSONB mapper
    public record VerifiedAccountJson(
            @JsonProperty("bank_bin") String bankBin,
            @JsonProperty("bank_name") String bankName,
            @JsonProperty("normalized_stk") String normalizedStk,
            @JsonProperty("account_holder") String accountHolder,
            @JsonProperty("organization_id") String organizationId) {

        public VerifiedAccountJson(
                String bankBin,
                String bankName,
                String normalizedStk,
                String accountHolder) {
            this(bankBin, bankName, normalizedStk, accountHolder, null);
        }
    }

    public record VerifiedCampaignSummary(
            Long id,
            String campaignCode,
            String title,
            String sourceName,
            String sourceUrl,
            List<VerifiedAccountJson> verifiedAccounts,
            OffsetDateTime verifiedAt,
            String status) {

        public static VerifiedCampaignSummary from(VerifiedCampaign c) {
            return new VerifiedCampaignSummary(
                    c.getId(),
                    c.getCampaignCode(),
                    c.getTitle(),
                    c.getSourceName(),
                    c.getSourceUrl(),
                    c.getVerifiedAccounts(),
                    c.getVerifiedAt(),
                    c.getStatus());
        }
    }

    public record VerifiedCampaignDetail(
            Long id,
            String campaignCode,
            String title,
            String normalizedContent,
            String sourceName,
            String sourceUrl,
            List<VerifiedAccountJson> verifiedAccounts,
            OffsetDateTime verifiedAt,
            String status) {

        public static VerifiedCampaignDetail from(VerifiedCampaign c) {
            return new VerifiedCampaignDetail(
                    c.getId(),
                    c.getCampaignCode(),
                    c.getTitle(),
                    c.getNormalizedContent(),
                    c.getSourceName(),
                    c.getSourceUrl(),
                    c.getVerifiedAccounts(),
                    c.getVerifiedAt(),
                    c.getStatus());
        }
    }
}
