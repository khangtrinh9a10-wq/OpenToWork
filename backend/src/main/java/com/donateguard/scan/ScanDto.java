package com.donateguard.scan;

import com.donateguard.campaign.CampaignDto.VerifiedAccountJson;
import com.donateguard.scan.ScanEnums.AiStatus;
import com.donateguard.scan.ScanEnums.FlagCode;
import com.donateguard.scan.ScanEnums.RiskStatus;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

public final class ScanDto {

    private ScanDto() {}

    public record ExtractedAccountDto(
            String source,
            String bankBin,
            String bankName,
            String normalizedStk,
            boolean isVerified,
            Boolean qrCrcValid,
            String accountHolder) {

        public ExtractedAccountDto(
                String source,
                String bankBin,
                String bankName,
                String normalizedStk,
                boolean isVerified,
                Boolean qrCrcValid) {
            this(source, bankBin, bankName, normalizedStk, isVerified, qrCrcValid, null);
        }
    }

    public record SuspectAccountDto(
            String bankBin,
            String bankName,
            String normalizedStk) {}

    public record DiffMatchDto(
            Long campaignId,
            String campaignCode,
            String originalTitle,
            String sourceName,
            String sourceUrl,
            OffsetDateTime verifiedAt,
            Double textContainmentScore,
            Double tfidfCosineScore,
            Integer imageMinHamming,
            List<VerifiedAccountJson> officialAccounts,
            List<SuspectAccountDto> suspectAccounts) {}

    public record AiAnalysisDto(
            AiStatus aiStatus,
            boolean retryable,
            String ocrExtractedText,
            String contextReasoning) {}

    public record ObservabilityDto(
            int layer1LatencyMs,
            int totalLatencyMs,
            boolean aiEnabledRequested) {}

    public record ScanVerifyResponse(
            UUID scanId,
            RiskStatus riskStatus,
            String title,
            String summary,
            String limitationNote,
            String recommendedAction,
            List<FlagCode> flags,
            List<String> warnings,
            List<ExtractedAccountDto> extractedAccounts,
            DiffMatchDto diffMatch,
            AiAnalysisDto aiAnalysis,
            ObservabilityDto observability) {}

    public record ScanAuditLogResponse(
            UUID id,
            String riskStatus,
            List<String> flags,
            String aiStatus,
            Integer layer1LatencyMs,
            Integer totalLatencyMs,
            OffsetDateTime createdAt) {

        public static ScanAuditLogResponse from(ScanAuditLog log) {
            return new ScanAuditLogResponse(
                    log.getId(),
                    log.getRiskStatus(),
                    log.getFlags(),
                    log.getAiStatus(),
                    log.getLayer1LatencyMs(),
                    log.getTotalLatencyMs(),
                    log.getCreatedAt());
        }
    }
}
