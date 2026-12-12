package com.donateguard.campaign;

import java.time.OffsetDateTime;
import java.util.List;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

public final class CampaignDto {

    private CampaignDto() {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record VerifiedAccountJson(
            String bankBin,
            String bankName,
            String normalizedStk,
            String accountHolder) {}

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
