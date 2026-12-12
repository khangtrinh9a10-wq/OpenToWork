package com.donateguard.report;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;

public final class ReportDto {

    private ReportDto() {}

    public record CreateReportRequest(
            @Size(max = 10) String bankBin,
            @NotBlank @Size(max = 32) String normalizedStk,
            @Size(max = 2048) String suspectUrl,
            @NotBlank @Size(min = 5, max = 2000) String reason,
            Long matchedCampaignId) {}

    public record ReportResponse(
            Long id,
            String reviewStatus,
            String message,
            OffsetDateTime createdAt) {}
}
