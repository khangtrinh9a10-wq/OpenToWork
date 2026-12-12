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
            String accountHolder,
            Integer fileIndex,
            String sourceId,
            Integer qrIndex,
            Integer sourceUrlIndex,
            String organizationName) {

        public ExtractedAccountDto(
                String source,
                String bankBin,
                String bankName,
                String normalizedStk,
                boolean isVerified,
                Boolean qrCrcValid) {
            this(source, bankBin, bankName, normalizedStk, isVerified, qrCrcValid, null, null, null, null, null, null);
        }

        public ExtractedAccountDto(
                String source,
                String bankBin,
                String bankName,
                String normalizedStk,
                boolean isVerified,
                Boolean qrCrcValid,
                String accountHolder) {
            this(source, bankBin, bankName, normalizedStk, isVerified, qrCrcValid, accountHolder, null, null, null, null, null);
        }

        public ExtractedAccountDto(
                String source,
                String bankBin,
                String bankName,
                String normalizedStk,
                boolean isVerified,
                Boolean qrCrcValid,
                String accountHolder,
                Integer fileIndex) {
            this(source, bankBin, bankName, normalizedStk, isVerified, qrCrcValid, accountHolder, fileIndex, null, null, null, null);
        }
    }

    public record QrObservationDto(
            String observationId,
            String sourceId,
            String channel,
            Integer fileIndex,
            Integer qrIndex,
            Integer sourceUrlIndex,
            String payloadType,
            String accountKind,
            boolean decoded,
            Boolean crcValid,
            String statusCode,
            String verificationStatus,
            String reason,
            String bankBin,
            String bankName,
            String providerHint,
            String serviceCode,
            String normalizedStk,
            String maskedIdentifier,
            String targetKey,
            String accountHolder) {}

    public record ScanCoverageDto(
            String completeness,
            int qrDetectedCount,
            int qrDistinctTargetCount,
            int qrVerifiedTargetCount,
            int qrUnverifiedTargetCount,
            int qrUnprocessedCount,
            int urlRequestedCount,
            int urlProcessedCount,
            int urlPartialOrFailedCount,
            boolean hasUnprocessedSources,
            String summaryLabel,
            List<String> unprocessedReasons) {}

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
            String campaignStatus,
            Double textContainmentScore,
            Double tfidfCosineScore,
            Integer imageMinHamming,
            List<VerifiedAccountJson> officialAccounts,
            List<SuspectAccountDto> suspectAccounts) {

        public DiffMatchDto(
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
                List<SuspectAccountDto> suspectAccounts) {
            this(
                    campaignId,
                    campaignCode,
                    originalTitle,
                    sourceName,
                    sourceUrl,
                    verifiedAt,
                    null,
                    textContainmentScore,
                    tfidfCosineScore,
                    imageMinHamming,
                    officialAccounts,
                    suspectAccounts);
        }
    }

    public record AiReferenceLinkDto(
            String url,
            String published,
            String label) {}

    public record OcrPageDto(
            Integer fileIndex,
            String text,
            Boolean ocrUnavailable,
            String sourceId,
            Integer sourceUrlIndex,
            Integer localFileIndex) {

        public OcrPageDto(Integer fileIndex, String text, Boolean ocrUnavailable) {
            this(fileIndex, text, ocrUnavailable, null, null, fileIndex);
        }
    }

    public record AiAnalysisDto(
            AiStatus aiStatus,
            boolean retryable,
            String ocrExtractedText,
            String contextReasoning,
            String aiReason,
            List<String> advisoryChecks,
            List<AiReferenceLinkDto> advisoryLinks,
            List<OcrPageDto> ocrPages) {

        public AiAnalysisDto(
                AiStatus aiStatus,
                boolean retryable,
                String ocrExtractedText,
                String contextReasoning) {
            this(aiStatus, retryable, ocrExtractedText, contextReasoning, null, List.of(), List.of(), List.of());
        }
    }

    public record SourceArticleDto(
            String fetchStatus,
            String domain,
            String displayUrl,
            String title,
            OffsetDateTime fetchedAt,
            String completeness,
            Long targetAmount,
            String pageCampaignStatus,
            String holderNameFromText,
            String holderNameFromStructured,
            Boolean evidenceConsistent,
            String evidenceSummary,
            List<String> warnings,
            String sourceId,
            Integer sourceIndex,
            Boolean retryable,
            Integer imagesFoundCount,
            Integer imagesProcessedCount,
            Integer imagesSkippedCount,
            List<String> unprocessedReasons) {

        public SourceArticleDto(
                String fetchStatus,
                String domain,
                String displayUrl,
                String title,
                OffsetDateTime fetchedAt,
                String completeness,
                Long targetAmount,
                String pageCampaignStatus,
                String holderNameFromText,
                String holderNameFromStructured,
                Boolean evidenceConsistent,
                String evidenceSummary,
                List<String> warnings) {
            this(
                    fetchStatus,
                    domain,
                    displayUrl,
                    title,
                    fetchedAt,
                    completeness,
                    targetAmount,
                    pageCampaignStatus,
                    holderNameFromText,
                    holderNameFromStructured,
                    evidenceConsistent,
                    evidenceSummary,
                    warnings,
                    null,
                    null,
                    false,
                    null,
                    null,
                    null,
                    List.of());
        }
    }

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
            ObservabilityDto observability,
            SourceArticleDto sourceArticle,
            List<SourceArticleDto> sourceArticles,
            List<QrObservationDto> qrObservations,
            ScanCoverageDto coverage) {

        public ScanVerifyResponse(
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
                ObservabilityDto observability) {
            this(
                    scanId,
                    riskStatus,
                    title,
                    summary,
                    limitationNote,
                    recommendedAction,
                    flags,
                    warnings,
                    extractedAccounts,
                    diffMatch,
                    aiAnalysis,
                    observability,
                    null,
                    List.of(),
                    List.of(),
                    null);
        }

        public ScanVerifyResponse(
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
                ObservabilityDto observability,
                SourceArticleDto sourceArticle) {
            this(
                    scanId,
                    riskStatus,
                    title,
                    summary,
                    limitationNote,
                    recommendedAction,
                    flags,
                    warnings,
                    extractedAccounts,
                    diffMatch,
                    aiAnalysis,
                    observability,
                    sourceArticle,
                    sourceArticle != null ? List.of(sourceArticle) : List.of(),
                    List.of(),
                    null);
        }
    }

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
