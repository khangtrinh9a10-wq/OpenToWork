package com.donateguard.scan;

import com.donateguard.campaign.VerifiedCampaign;
import com.donateguard.common.PiiRedactionService;
import com.donateguard.common.exception.AppException;
import com.donateguard.report.ReportedClone;
import com.donateguard.report.ReportedCloneRepository;
import com.donateguard.scan.AiWorkerClient.AnalyzeAiResponse;
import com.donateguard.scan.AiWorkerClient.ExtractResponse;
import com.donateguard.scan.AiWorkerClient.ImageHashDto;
import com.donateguard.scan.AiWorkerClient.OcrPageExtractDto;
import com.donateguard.scan.AiWorkerClient.QrObservationExtractDto;
import com.donateguard.scan.AiWorkerClient.QrResultDto;
import com.donateguard.scan.AiWorkerClient.TextStkDto;
import com.donateguard.scan.CampaignCacheService.CacheSnapshot;
import com.donateguard.scan.MatcherService.MatchResult;
import com.donateguard.scan.ScanDto.AiAnalysisDto;
import com.donateguard.scan.ScanDto.AiReferenceLinkDto;
import com.donateguard.scan.ScanDto.DiffMatchDto;
import com.donateguard.scan.ScanDto.ExtractedAccountDto;
import com.donateguard.scan.ScanDto.ObservabilityDto;
import com.donateguard.scan.ScanDto.OcrPageDto;
import com.donateguard.scan.ScanDto.QrObservationDto;
import com.donateguard.scan.ScanDto.ScanAuditLogResponse;
import com.donateguard.scan.ScanDto.ScanCoverageDto;
import com.donateguard.scan.ScanDto.ScanVerifyResponse;
import com.donateguard.scan.ScanDto.SourceArticleDto;
import com.donateguard.scan.ScanDto.SuspectAccountDto;
import com.donateguard.scan.ScanEnums.AiStatus;
import com.donateguard.scan.ScanEnums.FlagCode;
import com.donateguard.scan.ScanEnums.RiskStatus;
import com.donateguard.url.ArticleIngestionService;
import com.donateguard.url.ArticleIngestionService.CardQrLinkage;
import com.donateguard.url.ArticleIngestionService.IngestedArticle;
import com.donateguard.url.ThienNguyenParser.StructuredAccount;
import com.donateguard.url.UrlSecurityPolicy;
import jakarta.annotation.PreDestroy;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

@Slf4j
@Service
public class PolicyEngineService {

    private static final int MAX_IMAGES = 3;
    private static final int MAX_URLS = 3;
    private static final int MAX_CAMERA_QRS = 6;
    private static final int MAX_CONCURRENT_URL_FETCHES = 2;
    private static final long MULTI_URL_DEADLINE_MS = 18_000L;
    private static final long MAX_IMAGE_BYTES = 5L * 1024 * 1024;
    private static final int MAX_TEXT_LENGTH = 12_000;
    private static final int MAX_URL_LENGTH = 2_048;
    private static final int MAX_QR_PAYLOAD_LENGTH = 4_096;
    private static final int COMMUNITY_FLAG_THRESHOLD = 3;
    private static final int AUDIT_SNIPPET_MAX_LEN = 500;
    private static final Set<String> ALLOWED_IMAGE_TYPES = Set.of("image/jpeg", "image/jpg", "image/png", "image/webp");
    private static final Pattern URL_TOKEN_PATTERN = Pattern.compile("(?i)https?://\\S+");
    private static final Pattern HOLDER_CLAUSE_LINE_PATTERN = Pattern.compile(
            "(?im)^\\s*(?:tên\\s*chủ\\s*tài\\s*khoản|ten\\s*chu\\s*tai\\s*khoan|tên\\s*chủ\\s*tk|ten\\s*chu\\s*tk|"
                    + "chủ\\s*tài\\s*khoản|chu\\s*tai\\s*khoan|chủ\\s*tk|chu\\s*tk|tên\\s*tài\\s*khoản|ten\\s*tai\\s*khoan|"
                    + "tên\\s*tk|ten\\s*tk|người\\s*thụ\\s*hưởng|nguoi\\s*thu\\s*huong|người\\s*nhận|nguoi\\s*nhan|"
                    + "đơn\\s*vị\\s*thụ\\s*hưởng|don\\s*vi\\s*thu\\s*huong)\\s*[:：\\-]?.*$");
    private static final Pattern INLINE_HOLDER_SEGMENT_PATTERN = Pattern.compile(
            "(?iu)(?:tên\\s*chủ\\s*tài\\s*khoản|ten\\s*chu\\s*tai\\s*khoan|tên\\s*chủ\\s*tk|ten\\s*chu\\s*tk|"
                    + "chủ\\s*tài\\s*khoản|chu\\s*tai\\s*khoan|chủ\\s*tk|chu\\s*tk|người\\s*thụ\\s*hưởng|nguoi\\s*thu\\s*huong)"
                    + "\\s*[:：\\-]?[^.\\n;]{0,120}(?=\\b(?:stk|số\\s*tk|so\\s*tk|số\\s*tài\\s*khoản|so\\s*tai\\s*khoan)\\b|[.\\n;]|$)");

    private static final Set<String> SUBNATIONAL_SENSITIVE_KEYWORDS = Set.of(
            "mttq", "mat tran to quoc", "hoi chu thap do");
    private static final Pattern SUBNATIONAL_CHAPTER_SUFFIX_PATTERN = Pattern.compile(
            "^\\s+(?:xa|phuong|thi\\s+tran)\\b");
    private static final Pattern AWARD_RECOGNITION_PREFIX_PATTERN = Pattern.compile(
            "(?:giay\\s+khen|bang\\s+khen|khen\\s+thuong|giay\\s+chung\\s+nhan|quyet\\s+dinh\\s+khen\\s+thuong)"
                    + "\\b.{0,45}\\bcua\\b.{0,20}$");

    private static final Map<String, String> PROTECTED_ORG_KEYWORD_TO_ID = Map.of(
            "mttq", "MTTQ_VN",
            "mat tran to quoc", "MTTQ_VN",
            "ban cuu tro trung uong", "MTTQ_VN",
            "ban van dong cuu tro", "MTTQ_VN",
            "hoi chu thap do", "REDCROSS_VN",
            "chu thap do viet nam", "REDCROSS_VN");
    private static final Map<String, String> ORG_KEYWORD_TO_ID = Map.ofEntries(
            Map.entry("mttq", "MTTQ_VN"),
            Map.entry("mat tran to quoc", "MTTQ_VN"),
            Map.entry("ban cuu tro trung uong", "MTTQ_VN"),
            Map.entry("ban van dong cuu tro", "MTTQ_VN"),
            Map.entry("hoi chu thap do", "REDCROSS_VN"),
            Map.entry("chu thap do viet nam", "REDCROSS_VN"),
            Map.entry("quy hy vong", "HOPE_VN"),
            Map.entry("hope foundation", "HOPE_VN"),
            Map.entry("anh sang hoc duong", "HOPE_VN"),
            Map.entry("unicef", "UNICEF_VN"),
            Map.entry("saigon children", "SAIGON_CHILDREN"));
    private static final List<String> SOLICITATION_KEYWORDS = List.of(
            "stk", "so tai khoan", "chuyen khoan", "chuyen tien", "gui tien", "ho tro",
            "ung ho", "quyen gop", "dong gop", "tai tro", "tiep nhan", "chuyen ve", "chuyen vao", "gui ve");

    private final AiWorkerClient aiWorkerClient;
    private final CampaignCacheService cacheService;
    private final MatcherService matcherService;
    private final ReportedCloneRepository reportedCloneRepository;
    private final ScanAuditLogRepository auditLogRepository;
    private final PiiRedactionService piiRedactionService;
    private final ArticleIngestionService articleIngestionService;
    private final ExecutorService urlFetchExecutor = Executors.newFixedThreadPool(
            MAX_CONCURRENT_URL_FETCHES,
            r -> {
                Thread t = new Thread(r, "dg-url-fetch");
                t.setDaemon(true);
                return t;
            });

    public PolicyEngineService(
            AiWorkerClient aiWorkerClient,
            CampaignCacheService cacheService,
            MatcherService matcherService,
            ReportedCloneRepository reportedCloneRepository,
            ScanAuditLogRepository auditLogRepository,
            PiiRedactionService piiRedactionService) {
        this(
                aiWorkerClient,
                cacheService,
                matcherService,
                reportedCloneRepository,
                auditLogRepository,
                piiRedactionService,
                null);
    }

    @Autowired
    public PolicyEngineService(
            AiWorkerClient aiWorkerClient,
            CampaignCacheService cacheService,
            MatcherService matcherService,
            ReportedCloneRepository reportedCloneRepository,
            ScanAuditLogRepository auditLogRepository,
            PiiRedactionService piiRedactionService,
            ArticleIngestionService articleIngestionService) {
        this.aiWorkerClient = aiWorkerClient;
        this.cacheService = cacheService;
        this.matcherService = matcherService;
        this.reportedCloneRepository = reportedCloneRepository;
        this.auditLogRepository = auditLogRepository;
        this.piiRedactionService = piiRedactionService;
        this.articleIngestionService = articleIngestionService;
    }

    @PreDestroy
    void shutdownUrlExecutor() {
        urlFetchExecutor.shutdownNow();
    }

    record Evaluation(
            RiskStatus riskStatus,
            Set<FlagCode> flags,
            List<String> warnings,
            MatchResult match,
            List<ExtractedAccountDto> extractedAccounts,
            List<SuspectAccountDto> suspectAccounts,
            List<QrObservationDto> qrObservations,
            ScanCoverageDto coverage,
            List<Boolean> articleConsistencies,
            List<String> articleSummaries,
            Set<String> distinctVerifiedOrgIds) {

        Evaluation(
                RiskStatus riskStatus,
                Set<FlagCode> flags,
                List<String> warnings,
                MatchResult match,
                List<ExtractedAccountDto> extractedAccounts,
                List<SuspectAccountDto> suspectAccounts) {
            this(
                    riskStatus,
                    flags,
                    warnings,
                    match,
                    extractedAccounts,
                    suspectAccounts,
                    List.of(),
                    null,
                    List.of(),
                    List.of(),
                    Set.of());
        }
    }

    private record ArticleBundle(
            int sourceIndex,
            IngestedArticle article,
            ExtractResponse extract,
            List<ExtractedAccountDto> qrAccounts,
            List<ExtractedAccountDto> textAccounts,
            List<ExtractedAccountDto> ocrAccounts,
            List<ExtractedAccountDto> structuredAccounts,
            List<QrObservationDto> qrObservations,
            boolean internalConflict,
            boolean hasOcrError,
            boolean hasInvalidCrc) {}

    public ScanVerifyResponse verify(
            String text,
            String qrRawPayload,
            List<MultipartFile> images,
            boolean enableAi) {
        return verify(text, null, qrRawPayload, images, enableAi);
    }

    public ScanVerifyResponse verify(
            String text,
            String url,
            String qrRawPayload,
            List<MultipartFile> images,
            boolean enableAi) {
        List<String> urls = (url != null && !url.isBlank()) ? List.of(url) : List.of();
        List<String> qrs = (qrRawPayload != null && !qrRawPayload.isBlank()) ? List.of(qrRawPayload) : List.of();
        return verifyMulti(text, urls, qrs, images, enableAi, false);
    }

    public ScanVerifyResponse verifyMulti(
            String text,
            List<String> rawUrls,
            List<String> rawQrPayloads,
            List<MultipartFile> images,
            boolean enableAi,
            boolean explicitUrlSelection) {
        List<String> preWarnings = new ArrayList<>();
        String effectiveText = text;
        List<String> requestedUrls = deduplicateAndNormalizeUrls(rawUrls);

        if (!explicitUrlSelection && requestedUrls.isEmpty() && text != null && !text.isBlank()) {
            List<String> foundUrls = deduplicateAndNormalizeUrls(findUrls(text));
            if (foundUrls.size() > MAX_URLS) {
                throw new AppException(
                        HttpStatus.BAD_REQUEST,
                        "TOO_MANY_URLS",
                        "Phát hiện " + foundUrls.size() + " liên kết; vui lòng chọn tối đa " + MAX_URLS + " liên kết mỗi lượt kiểm tra.");
            }
            if (!foundUrls.isEmpty()) {
                requestedUrls = foundUrls;
                effectiveText = blankToNull(stripUrlTokens(text));
            }
        } else if (text != null && !text.isBlank()) {
            // Strip URL tokens from caption text so URL IDs / tracking parameters never bleed into STK/Gemini/audit
            String stripped = stripUrlTokens(text);
            effectiveText = blankToNull(stripped);
        }

        List<String> qrPayloads = sanitizeRawQrList(rawQrPayloads);
        List<MultipartFile> validImages = validateMultiInputs(effectiveText, requestedUrls, qrPayloads, images);

        boolean hasUserTypedText = effectiveText != null && !effectiveText.isBlank();
        boolean hasUserQr = !qrPayloads.isEmpty();
        boolean hasUserImages = !validImages.isEmpty();
        boolean hasUserEvidenceInput = hasUserTypedText || hasUserQr || hasUserImages;

        long startNanos = System.nanoTime();
        long deadlineNanos = startNanos + MULTI_URL_DEADLINE_MS * 1_000_000L;
        CacheSnapshot snapshot = cacheService.getSnapshot();

        List<IngestedArticle> ingestedArticles = new ArrayList<>(
                ingestUrlsConcurrently(requestedUrls, deadlineNanos, preWarnings));

        // Handle URL-only failure cleanly without calling AI Worker with empty payload
        if (!hasUserEvidenceInput
                && !ingestedArticles.isEmpty()
                && ingestedArticles.stream().noneMatch(IngestedArticle::hasExtractableData)) {
            int layer1LatencyMs = elapsedMs(startNanos);
            List<String> failWarnings = new ArrayList<>(preWarnings);
            List<SourceArticleDto> sourceDtos = new ArrayList<>();
            for (int i = 0; i < ingestedArticles.size(); i++) {
                IngestedArticle art = ingestedArticles.get(i);
                if ("SUCCESS".equals(art.fetchStatus())) {
                    failWarnings.add("Liên kết #" + (i + 1) + ": Đã đọc trang nhưng chưa tìm thấy văn bản, ảnh hoặc thông tin tài khoản để kiểm tra.");
                }
                sourceDtos.add(buildSourceArticleDto(
                        art,
                        i,
                        "SUCCESS".equals(art.fetchStatus()) ? "NO_ACCOUNT_FOUND" : null,
                        null,
                        null));
            }
            ScanCoverageDto coverage = buildCoverage(
                    List.of(), ingestedArticles, false, preWarnings);
            AiStatus aiStatus = AiStatus.DISABLED;
            String aiReason = enableAi ? "INSUFFICIENT_TEXT" : "DISABLED";
            UUID scanId = UUID.randomUUID();
            ScanVerifyResponse emptyUrlResp = new ScanVerifyResponse(
                    scanId,
                    RiskStatus.UNVERIFIED,
                    "Chưa đọc được thông tin tài khoản từ liên kết",
                    "Không thể lấy đủ thông tin chuyển khoản từ các liên kết đã gửi để đối chiếu.",
                    "Bạn có thể sao chép nội dung bài kêu gọi hoặc tải ảnh chụp màn hình/mã QR để kiểm tra trực tiếp.",
                    "Dán nội dung bài đăng hoặc tải ảnh mã QR vào ô kiểm tra thủ công bên trên.",
                    List.of(),
                    List.copyOf(failWarnings),
                    List.of(),
                    null,
                    new AiAnalysisDto(aiStatus, false, null, null, aiReason, List.of(), List.of(), List.of()),
                    new ObservabilityDto(layer1LatencyMs, elapsedMs(startNanos), enableAi),
                    sourceDtos.getFirst(),
                    List.copyOf(sourceDtos),
                    List.of(),
                    coverage);
            persistAuditLogSafe(scanId, null, emptyUrlResp.riskStatus(), List.of(), List.of(), null, aiStatus,
                    layer1LatencyMs, emptyUrlResp.observability().totalLatencyMs());
            return emptyUrlResp;
        }

        // Pass 1A: User-provided text / camera QRs / user images
        ExtractResponse userExtract;
        if (!hasUserEvidenceInput) {
            userExtract = emptyExtractResponse();
        } else if (qrPayloads.size() <= 1) {
            userExtract = aiWorkerClient.extract(
                    effectiveText,
                    qrPayloads.isEmpty() ? null : qrPayloads.getFirst(),
                    validImages);
        } else {
            userExtract = aiWorkerClient.extractMultiQr(
                    effectiveText,
                    qrPayloads,
                    validImages,
                    !validImages.isEmpty());
        }

        // Pass 1B: Per-article extraction (strictly separated per URL source)
        List<ExtractResponse> articleExtracts = new ArrayList<>(ingestedArticles.size());
        for (int i = 0; i < ingestedArticles.size(); i++) {
            IngestedArticle art = ingestedArticles.get(i);
            boolean shouldExtractArticle = art.hasExtractableData()
                    && ((art.articleText() != null && !art.articleText().isBlank())
                            || (art.vietQrPayload() != null && !art.vietQrPayload().isBlank())
                            || !art.articleImages().isEmpty());
            if (shouldExtractArticle) {
                boolean needOcr = !art.skipOcrForArticleImages() && !art.articleImages().isEmpty();
                ExtractResponse extracted = aiWorkerClient.extractFromBytes(
                        art.articleText(),
                        art.vietQrPayload(),
                        art.articleImages(),
                        needOcr);
                articleExtracts.add(extracted);
                // A downloaded image can yield zero observations. Do not let the other cards
                // turn that incomplete scan into a verified result.
                long missing = art.cardQrLinkages().stream().filter(link ->
                        extracted.safeQrObservations().stream().noneMatch(obs ->
                                obs.fileIndex() != null && obs.fileIndex() == link.fileIndex())).count();
                if (missing > 0) ingestedArticles.set(i, art.withUndecodedCards(missing));
            } else {
                articleExtracts.add(emptyExtractResponse());
            }
        }

        StringBuilder workingTextBuilder = new StringBuilder();
        appendTextLine(workingTextBuilder, effectiveText);
        appendTextLine(workingTextBuilder, userExtract.ocrExtractedText());
        for (int i = 0; i < ingestedArticles.size(); i++) {
            appendTextLine(workingTextBuilder, ingestedArticles.get(i).articleText());
            appendTextLine(workingTextBuilder, articleExtracts.get(i).ocrExtractedText());
        }
        String workingText = workingTextBuilder.toString();

        Evaluation eval = evaluateDeterministicMulti(
                snapshot,
                userExtract,
                ingestedArticles,
                articleExtracts,
                effectiveText,
                hasUserTypedText,
                hasUserImages,
                preWarnings);

        boolean anyOcrText = (userExtract.ocrExtractedText() != null && !userExtract.ocrExtractedText().isBlank())
                || articleExtracts.stream().anyMatch(e -> e.ocrExtractedText() != null && !e.ocrExtractedText().isBlank());
        if (anyOcrText) {
            eval.flags().add(FlagCode.OCR_FALLBACK_USED);
        }
        int layer1LatencyMs = elapsedMs(startNanos);

        AiStatus aiStatus;
        String aiReason;
        boolean retryable = false;
        StringBuilder ocrCombined = new StringBuilder();
        appendTextLine(ocrCombined, userExtract.ocrExtractedText());
        for (ExtractResponse artExt : articleExtracts) {
            appendTextLine(ocrCombined, artExt.ocrExtractedText());
        }
        String ocrText = ocrCombined.toString().isBlank() ? null : ocrCombined.toString();
        String contextReasoning = null;
        List<String> advisoryChecks = List.of();
        List<AiReferenceLinkDto> advisoryLinks = List.of();

        boolean shortCircuited = isShortCircuit(eval.riskStatus());
        if (shortCircuited) {
            aiStatus = AiStatus.SKIPPED_DETERMINISTIC_HIT;
            aiReason = "DETERMINISTIC_HIT";
        } else if (!enableAi) {
            aiStatus = AiStatus.DISABLED;
            aiReason = "DISABLED";
        } else {
            boolean hasTextForAi = workingText != null && !workingText.isBlank();
            boolean shouldCallPass2 = eval.riskStatus() == RiskStatus.UNVERIFIED && hasTextForAi;

            if (!shouldCallPass2) {
                aiStatus = AiStatus.SKIPPED_DETERMINISTIC_HIT;
                aiReason = "DETERMINISTIC_HIT";
            } else {
                List<String> extractedStks = eval.extractedAccounts().stream()
                        .map(ExtractedAccountDto::normalizedStk)
                        .distinct()
                        .toList();
                String redacted = piiRedactionService.redactSnippet(workingText, extractedStks, MAX_TEXT_LENGTH);
                if (redacted == null || redacted.isBlank()) {
                    aiStatus = AiStatus.DISABLED;
                    aiReason = "INSUFFICIENT_TEXT";
                } else {
                    AnalyzeAiResponse aiRes = aiWorkerClient.analyzeAi(redacted, false, List.of());
                    aiStatus = aiRes.resolvedStatus();
                    aiReason = aiRes.resolvedAiReason();
                    retryable = (aiStatus == AiStatus.UNAVAILABLE);
                    contextReasoning = aiRes.resolvedReasoning();
                    advisoryChecks = aiRes.advisoryChecks();
                    advisoryLinks = aiRes.advisoryLinks().stream()
                            .map(l -> new AiReferenceLinkDto(l.url(), l.published(), l.label()))
                            .toList();

                    if (aiStatus == AiStatus.COMPLETED
                            && aiRes.hasContradiction()
                            && eval.riskStatus() == RiskStatus.UNVERIFIED) {
                        Set<FlagCode> updatedFlags = new LinkedHashSet<>(eval.flags());
                        updatedFlags.add(FlagCode.AI_CONTEXT_CONTRADICTION);
                        eval = new Evaluation(
                                RiskStatus.SUSPICIOUS,
                                updatedFlags,
                                eval.warnings(),
                                eval.match(),
                                eval.extractedAccounts(),
                                eval.suspectAccounts(),
                                eval.qrObservations(),
                                eval.coverage(),
                                eval.articleConsistencies(),
                                eval.articleSummaries(),
                                eval.distinctVerifiedOrgIds());
                    }
                }
            }
        }

        List<OcrPageDto> combinedOcrPages = new ArrayList<>();
        for (OcrPageExtractDto page : userExtract.safeOcrPages()) {
            Integer localIdx = page.fileIndex();
            combinedOcrPages.add(new OcrPageDto(
                    localIdx,
                    page.text(),
                    page.ocrUnavailable(),
                    localIdx != null ? "user_img:" + localIdx : null,
                    null,
                    localIdx));
        }
        int runningOffset = hasUserImages ? validImages.size() : 0;
        for (int uIdx = 0; uIdx < ingestedArticles.size(); uIdx++) {
            ExtractResponse artExt = articleExtracts.get(uIdx);
            for (OcrPageExtractDto page : artExt.safeOcrPages()) {
                Integer localIdx = page.fileIndex();
                Integer globalIdx = localIdx != null ? localIdx + runningOffset : null;
                combinedOcrPages.add(new OcrPageDto(
                        globalIdx,
                        page.text(),
                        page.ocrUnavailable(),
                        localIdx != null ? "url:" + uIdx + ":img:" + localIdx : "url:" + uIdx,
                        uIdx,
                        localIdx));
            }
            runningOffset += ingestedArticles.get(uIdx).articleImages().size();
        }

        List<SourceArticleDto> sourceArticleDtos = new ArrayList<>(ingestedArticles.size());
        for (int uIdx = 0; uIdx < ingestedArticles.size(); uIdx++) {
            IngestedArticle art = ingestedArticles.get(uIdx);
            Boolean consistent = uIdx < eval.articleConsistencies().size()
                    ? eval.articleConsistencies().get(uIdx)
                    : resolveArticleConsistency(art, uIdx, eval.extractedAccounts());
            String artSummary = (uIdx < eval.articleSummaries().size() && eval.articleSummaries().get(uIdx) != null)
                    ? eval.articleSummaries().get(uIdx)
                    : resolveArticleSummary(art, uIdx, eval.extractedAccounts(), consistent);
            sourceArticleDtos.add(buildSourceArticleDto(
                    art,
                    uIdx,
                    resolveArticleFetchStatus(art, uIdx, eval.extractedAccounts()),
                    consistent,
                    artSummary));
        }
        SourceArticleDto primaryArticleDto = sourceArticleDtos.isEmpty() ? null : sourceArticleDtos.getFirst();

        int totalLatencyMs = elapsedMs(startNanos);
        UUID scanId = UUID.randomUUID();
        ScanVerifyResponse response = buildResponse(
                scanId,
                eval,
                aiStatus,
                aiReason,
                retryable,
                ocrText,
                contextReasoning,
                advisoryChecks,
                advisoryLinks,
                combinedOcrPages,
                primaryArticleDto,
                sourceArticleDtos,
                layer1LatencyMs,
                totalLatencyMs,
                enableAi);

        StringBuilder auditTextBuilder = new StringBuilder();
        appendTextLine(auditTextBuilder, effectiveText);
        for (IngestedArticle art : ingestedArticles) {
            appendTextLine(auditTextBuilder, art.articleText());
        }
        String auditSourceText = auditTextBuilder.toString();

        persistAuditLogSafe(
                scanId,
                auditSourceText,
                eval.riskStatus(),
                eval.flags().stream().map(Enum::name).toList(),
                eval.extractedAccounts(),
                eval.match().hasMatch() ? eval.match().campaign().getId() : null,
                aiStatus,
                layer1LatencyMs,
                totalLatencyMs);
        return response;
    }

    @Transactional(readOnly = true)
    public ScanAuditLogResponse getAuditLog(UUID scanId) {
        ScanAuditLog log = auditLogRepository.findById(scanId)
                .orElseThrow(() -> new AppException(
                        HttpStatus.NOT_FOUND,
                        "SCAN_NOT_FOUND",
                        "Không tìm thấy phiên kiểm tra này."));
        return ScanAuditLogResponse.from(log);
    }

    Evaluation evaluateDeterministic(CacheSnapshot snapshot, ExtractResponse extract, String rawText) {
        return evaluateDeterministic(snapshot, extract, rawText, rawText != null && !rawText.isBlank(), false);
    }

    Evaluation evaluateDeterministic(
            CacheSnapshot snapshot,
            ExtractResponse extract,
            String rawText,
            boolean hasUserTypedText,
            boolean hasImages) {
        return evaluateDeterministic(
                snapshot,
                extract,
                rawText,
                hasUserTypedText ? rawText : null,
                hasUserTypedText,
                hasImages);
    }

    Evaluation evaluateDeterministic(
            CacheSnapshot snapshot,
            ExtractResponse extract,
            String rawText,
            String userTypedText,
            boolean hasUserTypedText,
            boolean hasImages) {
        return evaluateDeterministicMulti(
                snapshot,
                extract,
                List.of(),
                List.of(),
                userTypedText,
                hasUserTypedText,
                hasImages,
                List.of());
    }

    private List<IngestedArticle> ingestUrlsConcurrently(
            List<String> requestedUrls, long deadlineNanos, List<String> preWarnings) {
        if (requestedUrls.isEmpty()) {
            return List.of();
        }
        if (articleIngestionService == null) {
            preWarnings.add("Dịch vụ đọc liên kết công khai chưa được bật trong cấu hình này.");
            List<IngestedArticle> disabled = new ArrayList<>(requestedUrls.size());
            for (String u : requestedUrls) {
                disabled.add(failedIngestedArticle(
                        "FETCH_FAILED", null, u,
                        "Dịch vụ đọc liên kết công khai chưa được bật trong cấu hình này.", false));
            }
            return disabled;
        }

        int urlCount = requestedUrls.size();
        int maxImagesPerArticle = urlCount <= 2 ? 8 : 4;

        if (urlCount == 1) {
            IngestedArticle single = articleIngestionService.ingest(requestedUrls.getFirst(), maxImagesPerArticle, deadlineNanos);
            preWarnings.addAll(single.warnings());
            return List.of(single);
        }

        List<CompletableFuture<IngestedArticle>> futures = new ArrayList<>(urlCount);
        for (String url : requestedUrls) {
            futures.add(CompletableFuture.supplyAsync(
                    () -> articleIngestionService.ingest(url, maxImagesPerArticle, deadlineNanos),
                    urlFetchExecutor));
        }

        List<IngestedArticle> orderedResults = new ArrayList<>(urlCount);
        for (int i = 0; i < urlCount; i++) {
            CompletableFuture<IngestedArticle> fut = futures.get(i);
            long remainingMs = Math.max(50L, (deadlineNanos - System.nanoTime()) / 1_000_000L);
            try {
                IngestedArticle art = fut.get(remainingMs, TimeUnit.MILLISECONDS);
                orderedResults.add(art);
                preWarnings.addAll(art.warnings());
            } catch (TimeoutException ex) {
                fut.cancel(true);
                String msg = "Liên kết #" + (i + 1) + " quá thời gian chờ; các liên kết khác vẫn được giữ nguyên.";
                preWarnings.add(msg);
                orderedResults.add(failedIngestedArticle(
                        "FETCH_FAILED", extractHostSafe(requestedUrls.get(i)), requestedUrls.get(i), msg, true));
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                String msg = "Tác vụ đọc liên kết #" + (i + 1) + " bị gián đoạn.";
                preWarnings.add(msg);
                orderedResults.add(failedIngestedArticle(
                        "FETCH_FAILED", extractHostSafe(requestedUrls.get(i)), requestedUrls.get(i), msg, true));
            } catch (ExecutionException ex) {
                String msg = "Không thể tải liên kết #" + (i + 1) + " do lỗi xử lý nội bộ.";
                preWarnings.add(msg);
                orderedResults.add(failedIngestedArticle(
                        "FETCH_FAILED", extractHostSafe(requestedUrls.get(i)), requestedUrls.get(i), msg, true));
            }
        }
        return orderedResults;
    }

    private Evaluation evaluateDeterministicMulti(
            CacheSnapshot snapshot,
            ExtractResponse userExtract,
            List<IngestedArticle> articles,
            List<ExtractResponse> articleExtracts,
            String userTypedText,
            boolean hasUserTypedText,
            boolean hasUserImages,
            List<String> preWarnings) {
        Set<FlagCode> flags = new LinkedHashSet<>();

        List<ExtractedAccountDto> userQrAccounts = new ArrayList<>();
        List<ExtractedAccountDto> userTypedTextAccounts = new ArrayList<>();
        List<ExtractedAccountDto> userOcrAccounts = new ArrayList<>();
        List<QrObservationDto> allQrObservations = new ArrayList<>();

        boolean hasInvalidQrCrc = hasInvalidQrCrcWarning(userExtract.safeWarnings());
        hasInvalidQrCrc = collectQrObservationsAndAccounts(
                snapshot,
                userExtract,
                "QR",
                null,
                0,
                userQrAccounts,
                allQrObservations,
                hasInvalidQrCrc);

        boolean userOcrError = hasUserImages && (hasOcrUnavailableWarning(userExtract.safeWarnings())
                || userExtract.safeOcrPages().stream().anyMatch(p -> Boolean.TRUE.equals(p.ocrUnavailable())));
        collectTextAndOcrAccounts(snapshot, userExtract, hasUserTypedText, "TEXT", "OCR", 0, null,
                userTypedTextAccounts, userOcrAccounts);

        int runningImageOffset = hasUserImages ? Math.max(userExtract.safeOcrPages().size(), 0) : 0;
        List<ArticleBundle> articleBundles = new ArrayList<>(articles.size());
        List<Boolean> articleConsistencies = new ArrayList<>(articles.size());
        List<String> articleSummaries = new ArrayList<>(articles.size());
        boolean anyArticleOcrError = false;
        boolean anyArticleInternalConflict = false;

        for (int uIdx = 0; uIdx < articles.size(); uIdx++) {
            IngestedArticle art = articles.get(uIdx);
            ExtractResponse artExt = uIdx < articleExtracts.size() ? articleExtracts.get(uIdx) : emptyExtractResponse();
            List<ExtractedAccountDto> artQr = new ArrayList<>();
            List<ExtractedAccountDto> artText = new ArrayList<>();
            List<ExtractedAccountDto> artOcr = new ArrayList<>();
            List<ExtractedAccountDto> artStruct = new ArrayList<>();
            List<QrObservationDto> artObs = new ArrayList<>();

            boolean artInvalidCrc = hasInvalidQrCrcWarning(artExt.safeWarnings());
            artInvalidCrc = collectQrObservationsAndAccounts(
                    snapshot,
                    artExt,
                    "ARTICLE_QR",
                    uIdx,
                    runningImageOffset,
                    artQr,
                    artObs,
                    artInvalidCrc);
            if (artInvalidCrc) {
                hasInvalidQrCrc = true;
            }
            allQrObservations.addAll(artObs);

            boolean artHasImages = !art.articleImages().isEmpty();
            boolean artOcrErr = artHasImages && !art.skipOcrForArticleImages()
                    && (hasOcrUnavailableWarning(artExt.safeWarnings())
                            || artExt.safeOcrPages().stream().anyMatch(p -> Boolean.TRUE.equals(p.ocrUnavailable())));
            if (artOcrErr) {
                anyArticleOcrError = true;
            }

            boolean artHasText = art.articleText() != null && !art.articleText().isBlank();
            collectTextAndOcrAccounts(
                    snapshot, artExt, artHasText, "ARTICLE_TEXT", "ARTICLE_OCR",
                    runningImageOffset, uIdx, artText, artOcr);

            if (art.structuredAccounts() != null) {
                for (StructuredAccount sa : art.structuredAccounts()) {
                    String stk = piiRedactionService.normalizeStk(sa.normalizedStk());
                    if (stk.isEmpty()) {
                        continue;
                    }
                    String bin = blankToNull(sa.bankBin());
                    boolean verified = snapshot.matchesOfficialAccount(bin, stk);
                    String holder = verified ? snapshot.findVerifiedAccountHolder(bin, stk) : null;
                    String orgName = verified ? snapshot.findPrimaryOrganizationName(bin, stk) : null;
                    artStruct.add(new ExtractedAccountDto(
                            "ARTICLE_STRUCTURED",
                            bin,
                            blankToNull(sa.bankName()),
                            stk,
                            verified,
                            null,
                            holder,
                            null,
                            "url:" + uIdx + ":structured",
                            null,
                            uIdx,
                            orgName));
                }
            }

            boolean cardQrMismatch = false;
            int matchedCardQrCount = 0;
            int undecodedCardQrCount = 0;
            if (!art.cardQrLinkages().isEmpty()) {
                for (CardQrLinkage link : art.cardQrLinkages()) {
                    int expectedGlobalIdx = link.fileIndex() + runningImageOffset;
                    List<ExtractedAccountDto> cardQrs = artQr.stream()
                            .filter(q -> q.fileIndex() != null && q.fileIndex() == expectedGlobalIdx)
                            .toList();
                    if (cardQrs.isEmpty()) {
                        undecodedCardQrCount++;
                        continue;
                    }
                    boolean anyCardMismatch = false;
                    for (ExtractedAccountDto cq : cardQrs) {
                        if (!CacheSnapshot.accountEquals(cq.bankBin(), cq.normalizedStk(), link.bankBin(), link.normalizedStk())) {
                            cardQrMismatch = true;
                            anyCardMismatch = true;
                            break;
                        }
                    }
                    if (!anyCardMismatch) {
                        matchedCardQrCount++;
                    }
                }
            }

            boolean hasExplicitCardLinkages = !art.cardQrLinkages().isEmpty();
            int cardsWithoutQr = hasExplicitCardLinkages ? Math.max(0, artStruct.size() - art.imagesFoundCount()) : 0;
            int missingOrSkippedQr = hasExplicitCardLinkages
                    ? cardsWithoutQr + art.imagesSkippedCount() + undecodedCardQrCount
                    : 0;
            boolean artInternalConflict = art.structuredConflict()
                    || cardQrMismatch
                    || hasPairwiseBidirectionalMismatch(snapshot, artText, artQr)
                    || (!hasExplicitCardLinkages && hasPairwiseBidirectionalMismatch(snapshot, artStruct, artQr))
                    || hasPairwiseBidirectionalMismatch(snapshot, artText, artStruct)
                    || hasOcrVsQrMismatch(snapshot, artOcr, artQr);
            if (artInternalConflict) {
                anyArticleInternalConflict = true;
            }

            List<ExtractedAccountDto> artCombined = deduplicateAccounts(List.of(artQr, artStruct, artText, artOcr));
            Boolean artConsistent;
            if (artInternalConflict) {
                artConsistent = Boolean.FALSE;
            } else if (artCombined.isEmpty()) {
                artConsistent = null;
            } else if (hasExplicitCardLinkages) {
                artConsistent = (missingOrSkippedQr == 0 && matchedCardQrCount > 0) ? Boolean.TRUE : null;
            } else {
                Set<String> pairs = new LinkedHashSet<>();
                Set<String> orgIds = new LinkedHashSet<>();
                boolean allLinkedSameOrg = true;
                for (ExtractedAccountDto acc : artCombined) {
                    pairs.add((acc.bankBin() == null ? "" : acc.bankBin()) + "|" + acc.normalizedStk());
                    Set<String> orgs = snapshot.findOrganizationIds(acc.bankBin(), acc.normalizedStk());
                    if (orgs.isEmpty()) {
                        allLinkedSameOrg = false;
                    } else {
                        orgIds.addAll(orgs);
                    }
                }
                artConsistent = (pairs.size() == 1 || (allLinkedSameOrg && orgIds.size() == 1)) ? Boolean.TRUE : null;
            }
            articleConsistencies.add(artConsistent);

            String artSummary;
            if (Boolean.FALSE.equals(artConsistent)) {
                artSummary = cardQrMismatch
                        ? "Phát hiện mã QR trên thẻ không khớp với thông tin số tài khoản trên chính thẻ đó."
                        : "Phát hiện các nguồn thông tin chuyển khoản trên trang không trùng khớp.";
            } else if (hasExplicitCardLinkages) {
                if (cardsWithoutQr > 0 && art.imagesSkippedCount() == 0 && undecodedCardQrCount == 0) {
                    artSummary = matchedCardQrCount + " QR trùng thông tin trên thẻ. "
                            + cardsWithoutQr + " thẻ chưa có QR để đối chiếu.";
                } else if (missingOrSkippedQr > 0) {
                    artSummary = matchedCardQrCount + " QR trùng thông tin trên thẻ. Còn "
                            + missingOrSkippedQr + " thẻ hoặc ảnh QR chưa có hoặc chưa đối chiếu được.";
                } else {
                    artSummary = matchedCardQrCount + " QR đều trùng thông tin trên thẻ.";
                }
            } else if (artCombined.isEmpty()) {
                artSummary = "SUCCESS".equals(art.fetchStatus())
                        ? "Đã đọc trang nhưng chưa tìm thấy thông tin số tài khoản chuyển khoản."
                        : null;
            } else {
                boolean anyArtVerified = artCombined.stream().anyMatch(ExtractedAccountDto::isVerified);
                boolean allArtVerified = artCombined.stream().allMatch(ExtractedAccountDto::isVerified);
                if (!anyArtVerified) {
                    artSummary = "Thông tin chuyển khoản trên trang trùng khớp · Chưa có hồ sơ đối chiếu trong danh mục của DonateGuard";
                } else if (!allArtVerified) {
                    artSummary = "Trang có cả tài khoản khớp danh mục và tài khoản chưa có hồ sơ đối chiếu";
                } else {
                    artSummary = "Thông tin chuyển khoản trên trang trùng khớp";
                }
            }
            articleSummaries.add(artSummary);

            articleBundles.add(new ArticleBundle(
                    uIdx, art, artExt, artQr, artText, artOcr, artStruct, artObs,
                    artInternalConflict, artOcrErr, artInvalidCrc));
            runningImageOffset += Math.max(artExt.safeOcrPages().size(), art.articleImages().size());
        }

        if (hasInvalidQrCrc) {
            flags.add(FlagCode.QR_CRC_INVALID);
        }
        boolean hasOcrError = userOcrError || anyArticleOcrError;

        List<List<ExtractedAccountDto>> accountGroups = new ArrayList<>();
        accountGroups.add(userQrAccounts);
        accountGroups.add(userTypedTextAccounts);
        accountGroups.add(userOcrAccounts);
        for (ArticleBundle b : articleBundles) {
            accountGroups.add(b.qrAccounts());
            accountGroups.add(b.structuredAccounts());
            accountGroups.add(b.textAccounts());
            accountGroups.add(b.ocrAccounts());
        }
        List<ExtractedAccountDto> allAccounts = deduplicateAccounts(accountGroups);

        boolean hasMissingBankBin = allAccounts.stream()
                .anyMatch(acc -> !CacheSnapshot.isValidBankBin(acc.bankBin()));
        boolean hasBankBinMismatch = allAccounts.stream()
                .anyMatch(acc -> CacheSnapshot.isValidBankBin(acc.bankBin())
                        && !acc.isVerified()
                        && snapshot.matchesOfficialStkWithDifferentBin(acc.bankBin(), acc.normalizedStk()));

        List<String> extraWarnings = new ArrayList<>(preWarnings);
        if (hasMissingBankBin) {
            extraWarnings.add("Thiếu mã ngân hàng cho một hoặc nhiều STK; vui lòng ghi rõ tên ngân hàng để đối chiếu chính xác.");
        }
        if (hasBankBinMismatch) {
            extraWarnings.add("Cùng số tài khoản nhưng khác mã ngân hàng (BIN) với danh mục chính thức. Tạm dừng chuyển tiền để xác minh.");
        }

        List<String> workerWarnings = new ArrayList<>(userExtract.safeWarnings());
        for (ExtractResponse artExt : articleExtracts) {
            workerWarnings.addAll(artExt.safeWarnings());
        }

        ScanCoverageDto coverage = buildCoverage(allQrObservations, articles, hasOcrError, preWarnings);

        // Partition article bundles into evidence-bearing and readable subsets so failed/unsupported/empty URLs
        // never erase an active conflict from another source or hide a CLOSED campaign match.
        List<ArticleBundle> evidenceBundles = articleBundles.stream()
                .filter(b -> !b.qrAccounts().isEmpty()
                        || !b.structuredAccounts().isEmpty()
                        || !b.textAccounts().isEmpty()
                        || !b.ocrAccounts().isEmpty())
                .toList();
        List<ArticleBundle> readableBundles = articleBundles.stream()
                .filter(b -> b.article().hasExtractableData())
                .toList();
        boolean singleReadableArticleFlow = readableBundles.size() <= 1;

        StringBuilder readableArticleText = new StringBuilder();
        List<IngestedArticle> readableArticles = new ArrayList<>(readableBundles.size());
        List<ExtractResponse> readableExtracts = new ArrayList<>(readableBundles.size());
        for (ArticleBundle b : readableBundles) {
            readableArticles.add(b.article());
            readableExtracts.add(b.extract());
            appendTextLine(readableArticleText, b.article().articleText());
        }
        List<String> combinedWord2Grams = mergeWord2Grams(
                userExtract, readableExtracts, combineText(userTypedText, readableArticleText.toString()));
        List<ImageHashDto> combinedImageHashes = new ArrayList<>(userExtract.safeImageHashes());
        for (ExtractResponse artExt : readableExtracts) {
            combinedImageHashes.addAll(artExt.safeImageHashes());
        }

        MatchResult globalMatch = singleReadableArticleFlow
                ? matcherService.match(snapshot, combinedWord2Grams, combinedImageHashes)
                : MatchResult.none();
        boolean closedWarningAdded = false;
        boolean matchedCampaignClosed = globalMatch.hasMatch()
                && globalMatch.campaign() != null
                && "CLOSED".equalsIgnoreCase(globalMatch.campaign().getStatus());
        if (matchedCampaignClosed) {
            flags.add(FlagCode.CAMPAIGN_CLOSED);
            extraWarnings.add("Chiến dịch đã kết thúc: Hồ sơ gốc đã đóng tiếp nhận. Tài khoản chỉ khớp lịch sử, vui lòng kiểm tra thông báo mới trước khi chuyển khoản.");
            closedWarningAdded = true;
        }

        // Cross-source conflict check:
        // - Always check user typed vs user QR and user OCR vs user QR
        // - Always check internal conflict inside each article
        // - Only check cross-boundary (userAll vs articleAll) when there is a single article with extracted accounts,
        //   keeping multiple independent campaigns with real evidence strictly isolated.
        boolean userInternalConflict = hasPairwiseBidirectionalMismatch(snapshot, userTypedTextAccounts, userQrAccounts)
                || hasOcrVsQrMismatch(snapshot, userOcrAccounts, userQrAccounts);
        boolean crossBoundaryConflict = false;
        if (evidenceBundles.size() == 1) {
            ArticleBundle only = evidenceBundles.getFirst();
            List<ExtractedAccountDto> userAll = new ArrayList<>();
            userAll.addAll(userTypedTextAccounts);
            userAll.addAll(userQrAccounts);
            userAll.addAll(userOcrAccounts);
            List<ExtractedAccountDto> artAll = new ArrayList<>();
            artAll.addAll(only.structuredAccounts());
            artAll.addAll(only.qrAccounts());
            artAll.addAll(only.textAccounts());
            artAll.addAll(only.ocrAccounts());
            crossBoundaryConflict = hasCrossListMismatch(snapshot, userAll, artAll);
        }
        boolean crossSourceConflict = userInternalConflict || anyArticleInternalConflict || crossBoundaryConflict;

        // 1. HIGH_RISK_ACCOUNT_SWAP:
        List<SuspectAccountDto> suspectAccounts = new ArrayList<>();
        if (singleReadableArticleFlow) {
            if (globalMatch.textMatched() && globalMatch.campaign() != null && !allAccounts.isEmpty()) {
                for (ExtractedAccountDto acc : allAccounts) {
                    if (!CacheSnapshot.isValidBankBin(acc.bankBin())) {
                        continue;
                    }
                    if (!CacheSnapshot.campaignHasAccount(globalMatch.campaign(), acc.bankBin(), acc.normalizedStk())) {
                        suspectAccounts.add(new SuspectAccountDto(acc.bankBin(), acc.bankName(), acc.normalizedStk()));
                    }
                }
                if (!suspectAccounts.isEmpty()) {
                    flags.add(FlagCode.ACCOUNT_SWAP_DETECTED);
                    if (crossSourceConflict) {
                        flags.add(FlagCode.QR_TEXT_ACCOUNT_MISMATCH);
                    }
                    List<String> warnings = mergeWarnings(
                            filterWarnings(workerWarnings, RiskStatus.HIGH_RISK_ACCOUNT_SWAP), extraWarnings);
                    return new Evaluation(
                            RiskStatus.HIGH_RISK_ACCOUNT_SWAP, flags, warnings, globalMatch, allAccounts, suspectAccounts,
                            allQrObservations, coverage, articleConsistencies, articleSummaries, collectVerifiedOrgIds(snapshot, allAccounts));
                }
            }
        } else {
            // Multi-URL: run campaign match per source independently so independent campaigns never accuse each other,
            // while preserving any CLOSED campaign match or account swap on a source.
            MatchResult matchedSourceSwap = null;
            MatchResult fallbackMultiMatch = null;
            List<ExtractedAccountDto> userAccountsAll = deduplicateAccounts(
                    List.of(userQrAccounts, userTypedTextAccounts, userOcrAccounts));
            boolean hasUserMatchInput = hasUserTypedText
                    || !userAccountsAll.isEmpty()
                    || !userExtract.safeImageHashes().isEmpty();
            if (hasUserMatchInput) {
                List<String> uGrams = mergeWord2Grams(userExtract, List.of(), userTypedText);
                MatchResult uMatch = matcherService.match(snapshot, uGrams, userExtract.safeImageHashes());
                if (uMatch.hasMatch() && uMatch.campaign() != null) {
                    if ("CLOSED".equalsIgnoreCase(uMatch.campaign().getStatus())) {
                        flags.add(FlagCode.CAMPAIGN_CLOSED);
                        if (!closedWarningAdded) {
                            extraWarnings.add("Chiến dịch đã kết thúc: Hồ sơ gốc đã đóng tiếp nhận. Tài khoản chỉ khớp lịch sử, vui lòng kiểm tra thông báo mới trước khi chuyển khoản.");
                            closedWarningAdded = true;
                        }
                        if (fallbackMultiMatch == null) {
                            fallbackMultiMatch = uMatch;
                        }
                    } else if (fallbackMultiMatch == null && evidenceBundles.size() <= 1) {
                        fallbackMultiMatch = uMatch;
                    }
                    if (uMatch.textMatched() && !userAccountsAll.isEmpty()) {
                        for (ExtractedAccountDto acc : userAccountsAll) {
                            if (CacheSnapshot.isValidBankBin(acc.bankBin())
                                    && !CacheSnapshot.campaignHasAccount(uMatch.campaign(), acc.bankBin(), acc.normalizedStk())) {
                                suspectAccounts.add(new SuspectAccountDto(acc.bankBin(), acc.bankName(), acc.normalizedStk()));
                                matchedSourceSwap = uMatch;
                            }
                        }
                    }
                }
            }
            for (ArticleBundle b : readableBundles) {
                List<ExtractedAccountDto> bAccs = deduplicateAccounts(
                        List.of(b.qrAccounts(), b.structuredAccounts(), b.textAccounts(), b.ocrAccounts()));
                List<String> bGrams = mergeWord2Grams(emptyExtractResponse(), List.of(b.extract()), b.article().articleText());
                MatchResult bMatch = matcherService.match(snapshot, bGrams, b.extract().safeImageHashes());
                if (bMatch.hasMatch() && bMatch.campaign() != null) {
                    if ("CLOSED".equalsIgnoreCase(bMatch.campaign().getStatus())) {
                        flags.add(FlagCode.CAMPAIGN_CLOSED);
                        if (!closedWarningAdded) {
                            extraWarnings.add("Chiến dịch đã kết thúc: Hồ sơ gốc đã đóng tiếp nhận. Tài khoản chỉ khớp lịch sử, vui lòng kiểm tra thông báo mới trước khi chuyển khoản.");
                            closedWarningAdded = true;
                        }
                        if (fallbackMultiMatch == null) {
                            fallbackMultiMatch = bMatch;
                        }
                    }
                    if (bMatch.textMatched() && !bAccs.isEmpty()) {
                        for (ExtractedAccountDto acc : bAccs) {
                            if (CacheSnapshot.isValidBankBin(acc.bankBin())
                                    && !CacheSnapshot.campaignHasAccount(bMatch.campaign(), acc.bankBin(), acc.normalizedStk())) {
                                suspectAccounts.add(new SuspectAccountDto(acc.bankBin(), acc.bankName(), acc.normalizedStk()));
                                if (matchedSourceSwap == null) {
                                    matchedSourceSwap = bMatch;
                                }
                            }
                        }
                    }
                }
            }
            if (fallbackMultiMatch != null && !globalMatch.hasMatch()) {
                globalMatch = fallbackMultiMatch;
            }
            if (!suspectAccounts.isEmpty() && matchedSourceSwap != null) {
                flags.add(FlagCode.ACCOUNT_SWAP_DETECTED);
                if (crossSourceConflict) {
                    flags.add(FlagCode.QR_TEXT_ACCOUNT_MISMATCH);
                }
                List<String> warnings = mergeWarnings(
                        filterWarnings(workerWarnings, RiskStatus.HIGH_RISK_ACCOUNT_SWAP), extraWarnings);
                return new Evaluation(
                        RiskStatus.HIGH_RISK_ACCOUNT_SWAP, flags, warnings, matchedSourceSwap, allAccounts, suspectAccounts,
                        allQrObservations, coverage, articleConsistencies, articleSummaries, collectVerifiedOrgIds(snapshot, allAccounts));
            }
        }

        // 2. HIGH_RISK: Cross-source mismatch, Org impersonation, Confirmed scam STK
        boolean highRisk = false;
        if (crossSourceConflict) {
            flags.add(FlagCode.QR_TEXT_ACCOUNT_MISMATCH);
            highRisk = true;
        }

        boolean mentionsProtectedOrg;
        boolean hasSolicitation;
        boolean hasMentionedOrgMismatch;
        boolean hasUnlinkedOrgAccount;
        boolean orgImpersonationDetected;

        if (singleReadableArticleFlow) {
            String singleArtText = readableArticles.isEmpty() ? null : readableArticles.getFirst().articleText();
            String singleArtOcr = readableExtracts.isEmpty() ? null : readableExtracts.getFirst().ocrExtractedText();
            String normalizedAllNonHolder = MatcherService.normalizeText(stripAccountHolderClauses(
                    combineText(
                            combineText(userTypedText, userExtract.ocrExtractedText()),
                            combineText(singleArtText, singleArtOcr))));
            String normalizedUserNonHolder = hasUserTypedText
                    ? MatcherService.normalizeText(stripAccountHolderClauses(userTypedText))
                    : "";

            Set<String> mentionedProtectedOrgIds = findMentionedOrgIds(normalizedAllNonHolder, PROTECTED_ORG_KEYWORD_TO_ID);
            mentionsProtectedOrg = !mentionedProtectedOrgIds.isEmpty();

            Set<String> solicitedUserOrgIds = findSolicitedOrgsInText(userTypedText, hasUserTypedText);
            Set<String> solicitedOcrOrgIds = findSolicitedOrgsInOcrPages(userExtract);
            Set<String> solicitedArticleOrgIds = new LinkedHashSet<>();
            if (singleArtText != null && !singleArtText.isBlank()) {
                solicitedArticleOrgIds.addAll(findSolicitedOrgsInText(singleArtText, true));
            }
            if (!readableArticles.isEmpty()) {
                solicitedArticleOrgIds.addAll(findSolicitedOrgsInOcrPages(readableExtracts.getFirst()));
            }

            Set<String> solicitedOrgIds = new LinkedHashSet<>();
            if (!solicitedUserOrgIds.isEmpty()) {
                solicitedOrgIds.addAll(solicitedUserOrgIds);
            } else {
                solicitedOrgIds.addAll(solicitedOcrOrgIds);
                solicitedOrgIds.addAll(solicitedArticleOrgIds);
            }
            if (solicitedOrgIds.isEmpty() && !hasUserTypedText) {
                Set<String> fallbackOrgs = findMentionedOrgIds(normalizedAllNonHolder, ORG_KEYWORD_TO_ID);
                if (!fallbackOrgs.isEmpty() && containsAny(normalizedAllNonHolder, SOLICITATION_KEYWORDS)) {
                    solicitedOrgIds.addAll(fallbackOrgs);
                }
            }

            hasSolicitation = containsAny(normalizedAllNonHolder, SOLICITATION_KEYWORDS)
                    || !solicitedUserOrgIds.isEmpty()
                    || !solicitedOcrOrgIds.isEmpty()
                    || !solicitedArticleOrgIds.isEmpty();
            boolean hasCaptionOrPosterSolicitation = !solicitedUserOrgIds.isEmpty()
                    ? containsAny(normalizedUserNonHolder, SOLICITATION_KEYWORDS)
                    : hasSolicitation;

            boolean hasUnwhitelistedAccount = allAccounts.stream().anyMatch(acc ->
                    !snapshot.matchesOfficialAccount(acc.bankBin(), acc.normalizedStk())
                            && (CacheSnapshot.isValidBankBin(acc.bankBin())
                                    || !snapshot.matchesOfficialStkOnly(acc.normalizedStk())));
            boolean hasVerifiedAccountForMentionedOrg = allAccounts.stream().anyMatch(acc ->
                    snapshot.findOrganizationIds(acc.bankBin(), acc.normalizedStk()).stream()
                            .anyMatch(mentionedProtectedOrgIds::contains));

            hasMentionedOrgMismatch = !solicitedOrgIds.isEmpty()
                    && hasCaptionOrPosterSolicitation
                    && allAccounts.stream().anyMatch(acc -> {
                        Set<String> accOrgs = snapshot.findOrganizationIds(acc.bankBin(), acc.normalizedStk());
                        return !accOrgs.isEmpty() && accOrgs.stream().noneMatch(solicitedOrgIds::contains);
                    });
            hasUnlinkedOrgAccount = !solicitedOrgIds.isEmpty()
                    && hasCaptionOrPosterSolicitation
                    && allAccounts.stream().anyMatch(acc ->
                            CacheSnapshot.isValidBankBin(acc.bankBin())
                                    && snapshot.matchesOfficialAccount(acc.bankBin(), acc.normalizedStk())
                                    && snapshot.findOrganizationIds(acc.bankBin(), acc.normalizedStk()).isEmpty());
            orgImpersonationDetected = mentionsProtectedOrg && hasSolicitation && !allAccounts.isEmpty()
                    && hasUnwhitelistedAccount && !hasVerifiedAccountForMentionedOrg && !hasMentionedOrgMismatch;
        } else {
            // Multi-URL: evaluate org mismatch & impersonation per source so independent campaigns don't collide
            mentionsProtectedOrg = false;
            hasSolicitation = false;
            hasMentionedOrgMismatch = false;
            hasUnlinkedOrgAccount = false;
            orgImpersonationDetected = false;

            List<ExtractedAccountDto> userAccs = deduplicateAccounts(
                    List.of(userQrAccounts, userTypedTextAccounts, userOcrAccounts));
            if (hasUserTypedText || !userAccs.isEmpty() || (userExtract.ocrExtractedText() != null && !userExtract.ocrExtractedText().isBlank())) {
                String uNorm = MatcherService.normalizeText(stripAccountHolderClauses(
                        combineText(userTypedText, userExtract.ocrExtractedText())));
                Set<String> uProt = findMentionedOrgIds(uNorm, PROTECTED_ORG_KEYWORD_TO_ID);
                Set<String> uSol = new LinkedHashSet<>(findSolicitedOrgsInText(userTypedText, hasUserTypedText));
                uSol.addAll(findSolicitedOrgsInOcrPages(userExtract));
                boolean uHasSol = containsAny(uNorm, SOLICITATION_KEYWORDS) || !uSol.isEmpty();
                if (!uProt.isEmpty()) {
                    mentionsProtectedOrg = true;
                }
                if (uHasSol) {
                    hasSolicitation = true;
                }
                if (!uSol.isEmpty() && uHasSol) {
                    if (userAccs.stream().anyMatch(acc -> {
                        Set<String> accOrgs = snapshot.findOrganizationIds(acc.bankBin(), acc.normalizedStk());
                        return !accOrgs.isEmpty() && accOrgs.stream().noneMatch(uSol::contains);
                    })) {
                        hasMentionedOrgMismatch = true;
                    }
                }
                if (!uProt.isEmpty() && uHasSol && !userAccs.isEmpty()) {
                    boolean uUnwl = userAccs.stream().anyMatch(acc -> !snapshot.matchesOfficialAccount(acc.bankBin(), acc.normalizedStk()));
                    boolean uVer = userAccs.stream().anyMatch(acc -> snapshot.findOrganizationIds(acc.bankBin(), acc.normalizedStk()).stream().anyMatch(uProt::contains));
                    if (uUnwl && !uVer && !hasMentionedOrgMismatch) {
                        orgImpersonationDetected = true;
                    }
                }
            }

            for (ArticleBundle b : readableBundles) {
                List<ExtractedAccountDto> bAccs = deduplicateAccounts(
                        List.of(b.qrAccounts(), b.structuredAccounts(), b.textAccounts(), b.ocrAccounts()));
                String bNorm = MatcherService.normalizeText(stripAccountHolderClauses(
                        combineText(b.article().articleText(), b.extract().ocrExtractedText())));
                Set<String> bProt = findMentionedOrgIds(bNorm, PROTECTED_ORG_KEYWORD_TO_ID);
                Set<String> bSol = new LinkedHashSet<>(findSolicitedOrgsInText(b.article().articleText(), true));
                bSol.addAll(findSolicitedOrgsInOcrPages(b.extract()));
                boolean bHasSol = containsAny(bNorm, SOLICITATION_KEYWORDS) || !bSol.isEmpty();
                if (!bProt.isEmpty()) {
                    mentionsProtectedOrg = true;
                }
                if (bHasSol) {
                    hasSolicitation = true;
                }
                if (!bSol.isEmpty() && bHasSol && bAccs.stream().anyMatch(acc -> {
                    Set<String> accOrgs = snapshot.findOrganizationIds(acc.bankBin(), acc.normalizedStk());
                    return !accOrgs.isEmpty() && accOrgs.stream().noneMatch(bSol::contains);
                })) {
                    hasMentionedOrgMismatch = true;
                }
                if (!bProt.isEmpty() && bHasSol && !bAccs.isEmpty()) {
                    boolean bUnwl = bAccs.stream().anyMatch(acc -> !snapshot.matchesOfficialAccount(acc.bankBin(), acc.normalizedStk()));
                    boolean bVer = bAccs.stream().anyMatch(acc -> snapshot.findOrganizationIds(acc.bankBin(), acc.normalizedStk()).stream().anyMatch(bProt::contains));
                    if (bUnwl && !bVer && !hasMentionedOrgMismatch) {
                        orgImpersonationDetected = true;
                    }
                }
            }
        }

        if (hasMentionedOrgMismatch) {
            extraWarnings.add("Tài khoản khớp danh mục của tổ chức khác với tổ chức được nêu trong bài đăng. Hãy đối chiếu kỹ nguồn chính thống trước khi chuyển khoản.");
        }
        if (hasUnlinkedOrgAccount) {
            extraWarnings.add("Chưa xác minh được liên kết tổ chức cho một hoặc nhiều tài khoản trong bài.");
        }
        if (orgImpersonationDetected) {
            flags.add(FlagCode.ORG_IMPERSONATION);
            highRisk = true;
        }
        if (hasConfirmedScamAccount(allAccounts)) {
            flags.add(FlagCode.CONFIRMED_SCAM_STK);
            highRisk = true;
        }

        Set<String> distinctVerifiedOrgIds = collectVerifiedOrgIds(snapshot, allAccounts);

        if (highRisk) {
            List<String> warnings = mergeWarnings(
                    filterWarnings(workerWarnings, RiskStatus.HIGH_RISK), extraWarnings);
            return new Evaluation(
                    RiskStatus.HIGH_RISK, flags, warnings, globalMatch, allAccounts, suspectAccounts,
                    allQrObservations, coverage, articleConsistencies, articleSummaries, distinctVerifiedOrgIds);
        }

        boolean hasPartialOrFailedArticle = articles.stream().anyMatch(art ->
                !"COMPLETE".equals(art.completeness())
                        || !"SUCCESS".equals(art.fetchStatus())
                        || art.imagesSkippedCount() > 0);
        boolean hasUnprocessedQr = coverage.qrUnprocessedCount() > 0;

        // 3. VERIFIED_OFFICIAL:
        //    Strict gate: >= 1 account, zero unprocessed QR/URL/OCR/BIN/org issues, ALL accounts verified!
        if (!allAccounts.isEmpty()
                && !hasInvalidQrCrc
                && !hasUnprocessedQr
                && !hasOcrError
                && !hasMissingBankBin
                && !hasBankBinMismatch
                && !hasMentionedOrgMismatch
                && !hasUnlinkedOrgAccount
                && !hasPartialOrFailedArticle) {
            final MatchResult effectiveMatchForVerify = globalMatch;
            boolean allVerified = allAccounts.stream().allMatch(acc ->
                    (effectiveMatchForVerify.campaign() != null
                            && CacheSnapshot.campaignHasAccount(effectiveMatchForVerify.campaign(), acc.bankBin(), acc.normalizedStk()))
                            || snapshot.matchesOfficialAccount(acc.bankBin(), acc.normalizedStk()));
            if (allVerified) {
                if (distinctVerifiedOrgIds.size() > 1) {
                    extraWarnings.add("Phát hiện " + distinctVerifiedOrgIds.size()
                            + " tổ chức độc lập trong cùng lượt kiểm tra; từng tài khoản khớp danh mục riêng, không tự gộp chung một chiến dịch.");
                }
                List<String> warnings = mergeWarnings(
                        filterWarnings(workerWarnings, RiskStatus.VERIFIED_OFFICIAL), extraWarnings);
                return new Evaluation(
                        RiskStatus.VERIFIED_OFFICIAL, flags, warnings, globalMatch, allAccounts, List.of(),
                        allQrObservations, coverage, articleConsistencies, articleSummaries, distinctVerifiedOrgIds);
            }
        }

        // 4. SUSPICIOUS
        boolean suspicious = false;
        if (globalMatch.imageMatched() && !globalMatch.textMatched()) {
            flags.add(FlagCode.IMAGE_MATCH_ONLY);
            suspicious = true;
        }
        if (hasCommunityFlaggedAccount(allAccounts)) {
            flags.add(FlagCode.COMMUNITY_FLAGGED);
            suspicious = true;
        }
        if (mentionsProtectedOrg && (allAccounts.isEmpty() || !hasSolicitation)) {
            suspicious = true;
        }
        if (hasInvalidQrCrc || hasOcrError || hasBankBinMismatch || hasMentionedOrgMismatch) {
            suspicious = true;
        }
        if (suspicious) {
            List<String> warnings = mergeWarnings(
                    filterWarnings(workerWarnings, RiskStatus.SUSPICIOUS), extraWarnings);
            return new Evaluation(
                    RiskStatus.SUSPICIOUS, flags, warnings, globalMatch, allAccounts, suspectAccounts,
                    allQrObservations, coverage, articleConsistencies, articleSummaries, distinctVerifiedOrgIds);
        }

        // 5. UNVERIFIED
        List<String> warnings = mergeWarnings(
                filterWarnings(workerWarnings, RiskStatus.UNVERIFIED), extraWarnings);
        return new Evaluation(
                RiskStatus.UNVERIFIED, flags, warnings, globalMatch, allAccounts, suspectAccounts,
                allQrObservations, coverage, articleConsistencies, articleSummaries, distinctVerifiedOrgIds);
    }

    private boolean collectQrObservationsAndAccounts(
            CacheSnapshot snapshot,
            ExtractResponse extract,
            String sourceLabel,
            Integer sourceUrlIndex,
            int fileIndexOffset,
            List<ExtractedAccountDto> targetAccounts,
            List<QrObservationDto> targetObservations,
            boolean currentInvalidCrc) {
        boolean hasInvalidCrc = currentInvalidCrc;
        List<QrObservationExtractDto> rawObsList = extract.safeQrObservations();
        if (!rawObsList.isEmpty()) {
            for (QrObservationExtractDto obs : rawObsList) {
                Integer localFileIdx = obs.fileIndex();
                Integer globalFileIdx = localFileIdx != null ? localFileIdx + fileIndexOffset : null;
                boolean isCamera = "CAMERA_RAW".equals(obs.channel());
                String scopedSourceId;
                if (sourceUrlIndex != null) {
                    scopedSourceId = localFileIdx != null
                            ? "url:" + sourceUrlIndex + ":img:" + localFileIdx
                            : "url:" + sourceUrlIndex + ":qr:" + (obs.qrIndex() != null ? obs.qrIndex() : 0);
                } else if (isCamera) {
                    scopedSourceId = "camera:" + (obs.qrIndex() != null ? obs.qrIndex() : 0);
                } else {
                    scopedSourceId = "user_img:" + (localFileIdx != null ? localFileIdx : 0);
                }

                String statusCode = obs.statusCode() != null ? obs.statusCode() : "";
                boolean crcInvalid = "INVALID_CRC".equals(statusCode) || Boolean.FALSE.equals(obs.crcValid());
                if (crcInvalid) {
                    hasInvalidCrc = true;
                }

                String verificationStatus;
                String accountHolder = null;
                String orgName = null;
                String normalizedStk = null;
                String bankBin = blankToNull(obs.bankBin());
                String bankName = blankToNull(obs.bankName());

                if (crcInvalid || "MALFORMED_VIETQR".equals(statusCode)) {
                    verificationStatus = "INVALID";
                } else if (!"PARSED_BANK_ACCOUNT".equals(statusCode)) {
                    verificationStatus = "UNSUPPORTED";
                } else {
                    normalizedStk = piiRedactionService.normalizeStk(obs.normalizedStk());
                    boolean verified = !normalizedStk.isEmpty() && snapshot.matchesOfficialAccount(bankBin, normalizedStk);
                    verificationStatus = verified ? "VERIFIED_MATCH" : "UNVERIFIED_ACCOUNT";
                    if (verified) {
                        accountHolder = snapshot.findVerifiedAccountHolder(bankBin, normalizedStk);
                        orgName = snapshot.findPrimaryOrganizationName(bankBin, normalizedStk);
                    }
                    if (!normalizedStk.isEmpty()) {
                        targetAccounts.add(new ExtractedAccountDto(
                                sourceLabel,
                                bankBin,
                                bankName,
                                normalizedStk,
                                verified,
                                obs.crcValid(),
                                accountHolder,
                                globalFileIdx,
                                scopedSourceId,
                                obs.qrIndex(),
                                sourceUrlIndex,
                                orgName));
                    }
                }

                targetObservations.add(new QrObservationDto(
                        scopedSourceId + ":qr:" + (obs.qrIndex() != null ? obs.qrIndex() : 0),
                        scopedSourceId,
                        sourceUrlIndex != null && !isCamera ? "ARTICLE_IMAGE" : (sourceUrlIndex != null ? "ARTICLE_QR" : obs.channel()),
                        globalFileIdx,
                        obs.qrIndex(),
                        sourceUrlIndex,
                        obs.payloadType(),
                        obs.accountKind(),
                        !Boolean.FALSE.equals(obs.decoded()),
                        obs.crcValid(),
                        statusCode,
                        verificationStatus,
                        obs.reason(),
                        bankBin,
                        bankName,
                        obs.providerHint(),
                        obs.serviceCode(),
                        normalizedStk,
                        obs.maskedIdentifier(),
                        obs.targetKey(),
                        accountHolder));
            }
            return hasInvalidCrc;
        }

        // Legacy compatibility path when mocked ExtractResponse only populates qrResults / ocrPages
        List<OcrPageExtractDto> pages = extract.safeOcrPages();
        int obsSeq = 0;
        if (!pages.isEmpty() && hasImageQrMatches(pages, extract.safeQrResults())) {
            Set<String> seenFromPages = new LinkedHashSet<>();
            for (OcrPageExtractDto page : pages) {
                Integer localFileIdx = page.fileIndex();
                Integer fIdx = localFileIdx != null ? localFileIdx + fileIndexOffset : null;
                int qrIdxInPage = 0;
                for (QrResultDto qr : page.safeQrResults()) {
                    if (Boolean.FALSE.equals(qr.crcValid())) {
                        hasInvalidCrc = true;
                        targetObservations.add(legacyInvalidCrcObservation(
                                sourceUrlIndex, fIdx, qrIdxInPage++));
                        continue;
                    }
                    String stk = piiRedactionService.normalizeStk(qr.normalizedStk());
                    if (!stk.isEmpty()) {
                        String bin = blankToNull(qr.bankBin());
                        boolean verified = snapshot.matchesOfficialAccount(bin, stk);
                        String holder = verified ? snapshot.findVerifiedAccountHolder(bin, stk) : null;
                        String orgName = verified ? snapshot.findPrimaryOrganizationName(bin, stk) : null;
                        String scopedId = sourceUrlIndex != null
                                ? "url:" + sourceUrlIndex + ":img:" + (localFileIdx != null ? localFileIdx : 0)
                                : "user_img:" + (localFileIdx != null ? localFileIdx : 0);
                        targetAccounts.add(new ExtractedAccountDto(
                                sourceLabel, bin, blankToNull(qr.bankName()), stk, verified, qr.crcValid(), holder, fIdx,
                                scopedId, qrIdxInPage, sourceUrlIndex, orgName));
                        targetObservations.add(legacyParsedObservation(
                                scopedId, "IMAGE", fIdx, qrIdxInPage, sourceUrlIndex,
                                bin, blankToNull(qr.bankName()), stk, verified, holder));
                        qrIdxInPage++;
                        seenFromPages.add(bin + "|" + stk);
                    }
                }
            }
            for (QrResultDto qr : extract.safeQrResults()) {
                if (Boolean.FALSE.equals(qr.crcValid())) {
                    hasInvalidCrc = true;
                    targetObservations.add(legacyInvalidCrcObservation(sourceUrlIndex, null, obsSeq++));
                    continue;
                }
                String stk = piiRedactionService.normalizeStk(qr.normalizedStk());
                String bin = blankToNull(qr.bankBin());
                if (!stk.isEmpty() && !seenFromPages.contains(bin + "|" + stk)) {
                    boolean verified = snapshot.matchesOfficialAccount(bin, stk);
                    String holder = verified ? snapshot.findVerifiedAccountHolder(bin, stk) : null;
                    String orgName = verified ? snapshot.findPrimaryOrganizationName(bin, stk) : null;
                    String scopedId = sourceUrlIndex != null ? "url:" + sourceUrlIndex + ":qr:" + obsSeq : "camera:" + obsSeq;
                    targetAccounts.add(new ExtractedAccountDto(
                            sourceLabel, bin, blankToNull(qr.bankName()), stk, verified, qr.crcValid(), holder, null,
                            scopedId, obsSeq, sourceUrlIndex, orgName));
                    targetObservations.add(legacyParsedObservation(
                            scopedId, sourceUrlIndex != null ? "ARTICLE_QR" : "CAMERA_RAW",
                            null, obsSeq, sourceUrlIndex, bin, blankToNull(qr.bankName()), stk, verified, holder));
                    obsSeq++;
                }
            }
            return hasInvalidCrc;
        }

        for (QrResultDto qr : extract.safeQrResults()) {
            if (Boolean.FALSE.equals(qr.crcValid())) {
                hasInvalidCrc = true;
                targetObservations.add(legacyInvalidCrcObservation(sourceUrlIndex, null, obsSeq++));
                continue;
            }
            String stk = piiRedactionService.normalizeStk(qr.normalizedStk());
            if (!stk.isEmpty()) {
                String bin = blankToNull(qr.bankBin());
                boolean verified = snapshot.matchesOfficialAccount(bin, stk);
                String holder = verified ? snapshot.findVerifiedAccountHolder(bin, stk) : null;
                String orgName = verified ? snapshot.findPrimaryOrganizationName(bin, stk) : null;
                String scopedId = sourceUrlIndex != null ? "url:" + sourceUrlIndex + ":qr:" + obsSeq : "camera:" + obsSeq;
                targetAccounts.add(new ExtractedAccountDto(
                        sourceLabel, bin, blankToNull(qr.bankName()), stk, verified, qr.crcValid(), holder, null,
                        scopedId, obsSeq, sourceUrlIndex, orgName));
                targetObservations.add(legacyParsedObservation(
                        scopedId, sourceUrlIndex != null ? "ARTICLE_QR" : "CAMERA_RAW",
                        null, obsSeq, sourceUrlIndex, bin, blankToNull(qr.bankName()), stk, verified, holder));
                obsSeq++;
            }
        }
        if (hasInvalidCrc && targetObservations.stream().noneMatch(o -> "INVALID".equals(o.verificationStatus()))) {
            targetObservations.add(legacyInvalidCrcObservation(sourceUrlIndex, null, obsSeq));
        }
        return hasInvalidCrc;
    }

    private static QrObservationDto legacyParsedObservation(
            String sourceId,
            String channel,
            Integer fileIndex,
            int qrIndex,
            Integer sourceUrlIndex,
            String bankBin,
            String bankName,
            String stk,
            boolean verified,
            String holder) {
        return new QrObservationDto(
                sourceId + ":qr:" + qrIndex,
                sourceId,
                channel,
                fileIndex,
                qrIndex,
                sourceUrlIndex,
                "VIETQR_ACCOUNT",
                "BANK_ACCOUNT",
                true,
                true,
                "PARSED_BANK_ACCOUNT",
                verified ? "VERIFIED_MATCH" : "UNVERIFIED_ACCOUNT",
                "",
                bankBin,
                bankName,
                bankName,
                "QRIBFTTA",
                stk,
                null,
                "BANK:" + (bankBin == null ? "" : bankBin) + ":" + stk,
                holder);
    }

    private static QrObservationDto legacyInvalidCrcObservation(
            Integer sourceUrlIndex, Integer fileIndex, int qrIndex) {
        String sourceId = sourceUrlIndex != null
                ? "url:" + sourceUrlIndex + ":qr:" + qrIndex
                : (fileIndex != null ? "user_img:" + fileIndex : "camera:" + qrIndex);
        return new QrObservationDto(
                sourceId + ":qr:" + qrIndex,
                sourceId,
                fileIndex != null ? "IMAGE" : "CAMERA_RAW",
                fileIndex,
                qrIndex,
                sourceUrlIndex,
                "MALFORMED_EMV",
                "NONE",
                true,
                false,
                "INVALID_CRC",
                "INVALID",
                "CRC-16 sai hoặc thiếu. Hãy kiểm tra lại ảnh QR.",
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null);
    }

    private static ScanCoverageDto buildCoverage(
            List<QrObservationDto> observations,
            List<IngestedArticle> articles,
            boolean hasOcrError,
            List<String> preWarnings) {
        int qrDetectedCount = observations.size();
        Set<String> distinctTargets = new LinkedHashSet<>();
        Set<String> verifiedTargets = new LinkedHashSet<>();
        Set<String> unverifiedTargets = new LinkedHashSet<>();
        int qrUnprocessedCount = 0;

        for (QrObservationDto obs : observations) {
            String effectiveTargetKey = blankToNull(obs.targetKey());
            if (effectiveTargetKey == null && obs.normalizedStk() != null && !obs.normalizedStk().isBlank()) {
                effectiveTargetKey = "BANK:" + (obs.bankBin() == null ? "" : obs.bankBin()) + ":" + obs.normalizedStk();
            }
            if (effectiveTargetKey != null) {
                distinctTargets.add(effectiveTargetKey);
            }
            if ("VERIFIED_MATCH".equals(obs.verificationStatus())) {
                if (effectiveTargetKey != null) {
                    verifiedTargets.add(effectiveTargetKey);
                }
            } else if ("UNVERIFIED_ACCOUNT".equals(obs.verificationStatus())) {
                if (effectiveTargetKey != null) {
                    unverifiedTargets.add(effectiveTargetKey);
                }
            } else {
                qrUnprocessedCount++;
            }
        }
        // If a target key matched in one observation, do not also count it in unverifiedTargets
        unverifiedTargets.removeAll(verifiedTargets);

        int urlRequestedCount = articles.size();
        int urlProcessedCount = 0;
        int urlPartialCount = 0;
        int urlPartialOrFailedCount = 0;
        List<String> unprocessedReasons = new ArrayList<>();

        for (int i = 0; i < articles.size(); i++) {
            IngestedArticle art = articles.get(i);
            boolean readPage = "SUCCESS".equals(art.fetchStatus()) || "PARTIAL".equals(art.fetchStatus());
            if (readPage) {
                urlProcessedCount++;
            }
            boolean isPartialOrFailed = !"SUCCESS".equals(art.fetchStatus())
                    || !"COMPLETE".equals(art.completeness())
                    || art.imagesSkippedCount() > 0;
            if (isPartialOrFailed) {
                urlPartialOrFailedCount++;
                if (readPage) {
                    urlPartialCount++;
                }
                if (art.unprocessedReasons() != null && !art.unprocessedReasons().isEmpty()) {
                    unprocessedReasons.addAll(art.unprocessedReasons());
                } else if (art.warnings() != null && !art.warnings().isEmpty()) {
                    unprocessedReasons.addAll(art.warnings());
                } else {
                    unprocessedReasons.add("Liên kết #" + (i + 1) + " chỉ xử lý được một phần hoặc không tải được.");
                }
            }
        }
        for (QrObservationDto obs : observations) {
            if ("UNSUPPORTED".equals(obs.verificationStatus()) || "INVALID".equals(obs.verificationStatus())) {
                if (obs.reason() != null && !obs.reason().isBlank() && !unprocessedReasons.contains(obs.reason())) {
                    unprocessedReasons.add(obs.reason());
                }
            }
        }
        if (hasOcrError) {
            unprocessedReasons.add("Chưa đọc được chữ từ một hoặc nhiều ảnh cần kiểm tra.");
        }
        if (unprocessedReasons.isEmpty() && urlPartialOrFailedCount > 0 && preWarnings != null) {
            unprocessedReasons.addAll(preWarnings);
        }

        boolean hasUnprocessedSources = qrUnprocessedCount > 0 || urlPartialOrFailedCount > 0 || hasOcrError;
        String completeness = (urlRequestedCount > 0 && urlProcessedCount == 0 && qrDetectedCount == 0)
                ? "NONE"
                : (hasUnprocessedSources ? "PARTIAL" : "COMPLETE");

        List<String> labelParts = new ArrayList<>();
        if (qrDetectedCount > 0) {
            if (distinctTargets.isEmpty()) {
                labelParts.add("Phát hiện " + qrDetectedCount + " lượt mã QR · 0 đích nhận giải mã được");
            } else if (distinctTargets.size() < qrDetectedCount) {
                labelParts.add("Phát hiện " + qrDetectedCount + " lượt mã QR (" + distinctTargets.size() + " đích nhận duy nhất)");
            } else {
                labelParts.add("Phát hiện " + qrDetectedCount + " mã QR (" + distinctTargets.size() + " đích nhận)");
            }
            if (!verifiedTargets.isEmpty()) {
                labelParts.add(verifiedTargets.size() + " đích đã xác minh");
            }
            if (!unverifiedTargets.isEmpty()) {
                labelParts.add(unverifiedTargets.size() + " đích chưa thể xác minh");
            }
            if (qrUnprocessedCount > 0) {
                labelParts.add(qrUnprocessedCount + " lượt chưa đối chiếu được");
            }
        }
        if (urlRequestedCount > 1) {
            int urlFailedCount = Math.max(0, urlRequestedCount - urlProcessedCount);
            if (urlFailedCount == 0 && urlPartialCount == 0) {
                labelParts.add("Đã đọc đầy đủ " + urlRequestedCount + "/" + urlRequestedCount + " trang");
            } else if (urlFailedCount == 0) {
                labelParts.add("Đã đọc " + urlProcessedCount + " trang, " + urlPartialCount + " trang còn thiếu dữ liệu");
            } else if (urlProcessedCount == 0) {
                labelParts.add("Không đọc được " + urlFailedCount + "/" + urlRequestedCount + " liên kết");
            } else {
                String urlSummary = "Đã đọc " + urlProcessedCount + "/" + urlRequestedCount + " trang";
                if (urlPartialCount > 0) {
                    urlSummary += ", " + urlPartialCount + " trang còn thiếu dữ liệu";
                }
                urlSummary += ", " + urlFailedCount + " liên kết không đọc được";
                labelParts.add(urlSummary);
            }
        } else if (urlRequestedCount == 1 && urlPartialOrFailedCount > 0) {
            labelParts.add(urlProcessedCount > 0
                    ? "Trang đã đọc nhưng còn thiếu dữ liệu"
                    : "Không đọc được liên kết đã gửi");
        }

        return new ScanCoverageDto(
                completeness,
                qrDetectedCount,
                distinctTargets.size(),
                verifiedTargets.size(),
                unverifiedTargets.size(),
                qrUnprocessedCount,
                urlRequestedCount,
                urlProcessedCount,
                urlPartialOrFailedCount,
                hasUnprocessedSources,
                String.join(" · ", labelParts),
                List.copyOf(new LinkedHashSet<>(unprocessedReasons)));
    }

    private static boolean hasImageQrMatches(List<OcrPageExtractDto> pages, List<QrResultDto> qrs) {
        if (qrs.isEmpty()) {
            return false;
        }
        for (OcrPageExtractDto page : pages) {
            if (!page.safeQrResults().isEmpty()) {
                return true;
            }
        }
        return false;
    }

    private void collectTextAndOcrAccounts(
            CacheSnapshot snapshot,
            ExtractResponse extract,
            boolean hasTextInput,
            String textSource,
            String ocrSource,
            int fileIndexOffset,
            Integer sourceUrlIndex,
            List<ExtractedAccountDto> textTarget,
            List<ExtractedAccountDto> ocrTarget) {
        boolean hasExplicitSplit = extract.typedStks() != null || extract.ocrStks() != null;
        if (hasExplicitSplit) {
            for (TextStkDto txt : extract.safeTypedStks()) {
                addTextOrOcrAccount(snapshot, textTarget, textSource, txt, null, sourceUrlIndex);
            }
            List<OcrPageExtractDto> pages = extract.safeOcrPages();
            if (!pages.isEmpty() && pages.stream().anyMatch(p -> !p.safeOcrStks().isEmpty())) {
                Set<String> added = new LinkedHashSet<>();
                for (OcrPageExtractDto page : pages) {
                    Integer fIdx = page.fileIndex() != null ? page.fileIndex() + fileIndexOffset : null;
                    for (TextStkDto ocrStk : page.safeOcrStks()) {
                        addTextOrOcrAccount(snapshot, ocrTarget, ocrSource, ocrStk, fIdx, sourceUrlIndex);
                        added.add(blankToNull(ocrStk.bankBin()) + "|" + piiRedactionService.normalizeStk(ocrStk.normalizedStk()));
                    }
                }
                for (TextStkDto ocrStk : extract.safeOcrStks()) {
                    String key = blankToNull(ocrStk.bankBin()) + "|" + piiRedactionService.normalizeStk(ocrStk.normalizedStk());
                    if (!added.contains(key)) {
                        addTextOrOcrAccount(snapshot, ocrTarget, ocrSource, ocrStk, null, sourceUrlIndex);
                    }
                }
            } else {
                for (TextStkDto ocrStk : extract.safeOcrStks()) {
                    addTextOrOcrAccount(snapshot, ocrTarget, ocrSource, ocrStk, null, sourceUrlIndex);
                }
            }
        } else {
            String fallbackSource = hasTextInput ? textSource : ocrSource;
            List<ExtractedAccountDto> target = hasTextInput ? textTarget : ocrTarget;
            for (TextStkDto txt : extract.safeTextStks()) {
                addTextOrOcrAccount(snapshot, target, fallbackSource, txt, null, sourceUrlIndex);
            }
        }
    }

    private void addTextOrOcrAccount(
            CacheSnapshot snapshot,
            List<ExtractedAccountDto> target,
            String source,
            TextStkDto dto,
            Integer fileIndex,
            Integer sourceUrlIndex) {
        String stk = piiRedactionService.normalizeStk(dto.normalizedStk());
        if (stk.isEmpty()) {
            return;
        }
        String bin = blankToNull(dto.bankBin());
        boolean verified = snapshot.matchesOfficialAccount(bin, stk);
        String holder = verified ? snapshot.findVerifiedAccountHolder(bin, stk) : null;
        String orgName = verified ? snapshot.findPrimaryOrganizationName(bin, stk) : null;
        String scopedId = sourceUrlIndex != null
                ? ("url:" + sourceUrlIndex + (fileIndex != null ? ":img:" + fileIndex : ":text"))
                : (fileIndex != null ? "user_img:" + fileIndex : "user_text");
        target.add(new ExtractedAccountDto(
                source,
                bin,
                blankToNull(dto.bankName()),
                stk,
                verified,
                null,
                holder,
                fileIndex,
                scopedId,
                null,
                sourceUrlIndex,
                orgName));
    }

    private static Set<String> collectVerifiedOrgIds(CacheSnapshot snapshot, List<ExtractedAccountDto> accounts) {
        Set<String> orgIds = new LinkedHashSet<>();
        for (ExtractedAccountDto acc : accounts) {
            if (acc.isVerified()) {
                orgIds.addAll(snapshot.findOrganizationIds(acc.bankBin(), acc.normalizedStk()));
            }
        }
        return orgIds;
    }

    private static boolean hasPairwiseBidirectionalMismatch(
            CacheSnapshot snapshot,
            List<ExtractedAccountDto> listA,
            List<ExtractedAccountDto> listB) {
        if (listA.isEmpty() || listB.isEmpty()) {
            return false;
        }
        for (ExtractedAccountDto a : listA) {
            if (!isAccountCoveredByAny(snapshot, a, listB, true)) {
                return true;
            }
        }
        for (ExtractedAccountDto b : listB) {
            if (!isAccountCoveredByAny(snapshot, b, listA, true)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasCrossListMismatch(
            CacheSnapshot snapshot,
            List<ExtractedAccountDto> listA,
            List<ExtractedAccountDto> listB) {
        if (listA.isEmpty() || listB.isEmpty()) {
            return false;
        }
        for (ExtractedAccountDto a : listA) {
            if (CacheSnapshot.isValidBankBin(a.bankBin()) && !isAccountCoveredByAny(snapshot, a, listB, true)) {
                return true;
            }
        }
        for (ExtractedAccountDto b : listB) {
            if (CacheSnapshot.isValidBankBin(b.bankBin()) && !isAccountCoveredByAny(snapshot, b, listA, true)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasOcrVsQrMismatch(
            CacheSnapshot snapshot,
            List<ExtractedAccountDto> ocrAccounts,
            List<ExtractedAccountDto> qrAccounts) {
        if (ocrAccounts.isEmpty() || qrAccounts.isEmpty()) {
            return false;
        }
        boolean anyOverlap = false;
        for (ExtractedAccountDto q : qrAccounts) {
            if (isAccountCoveredByAny(snapshot, q, ocrAccounts, true)) {
                anyOverlap = true;
                break;
            }
        }
        if (!anyOverlap) {
            return true;
        }
        for (ExtractedAccountDto o : ocrAccounts) {
            if (CacheSnapshot.isValidBankBin(o.bankBin())
                    && !isAccountCoveredByAny(snapshot, o, qrAccounts, false)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isAccountCoveredByAny(
            CacheSnapshot snapshot,
            ExtractedAccountDto target,
            List<ExtractedAccountDto> candidates,
            boolean tolerateMissingBinSameStk) {
        Set<String> targetOrgs = snapshot.findOrganizationIds(target.bankBin(), target.normalizedStk());
        Set<Long> targetCampaigns = snapshot.findCampaignIds(target.bankBin(), target.normalizedStk());
        for (ExtractedAccountDto c : candidates) {
            if (CacheSnapshot.accountEquals(target.bankBin(), target.normalizedStk(), c.bankBin(), c.normalizedStk())) {
                return true;
            }
            if (tolerateMissingBinSameStk
                    && (!CacheSnapshot.isValidBankBin(target.bankBin()) || !CacheSnapshot.isValidBankBin(c.bankBin()))
                    && target.normalizedStk().equals(c.normalizedStk())) {
                return true;
            }
            if (!targetOrgs.isEmpty()) {
                for (String org : snapshot.findOrganizationIds(c.bankBin(), c.normalizedStk())) {
                    if (targetOrgs.contains(org)) {
                        return true;
                    }
                }
            }
            if (!targetCampaigns.isEmpty()) {
                for (Long campId : snapshot.findCampaignIds(c.bankBin(), c.normalizedStk())) {
                    if (targetCampaigns.contains(campId)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private Set<String> findSolicitedOrgsInText(String rawText, boolean active) {
        if (!active || rawText == null || rawText.isBlank()) {
            return Set.of();
        }
        String normNonHolder = MatcherService.normalizeText(stripAccountHolderClauses(rawText));
        if (!containsAny(normNonHolder, SOLICITATION_KEYWORDS)) {
            return Set.of();
        }
        return findMentionedOrgIds(normNonHolder, ORG_KEYWORD_TO_ID);
    }

    private Set<String> findSolicitedOrgsInOcrPages(ExtractResponse extract) {
        Set<String> orgs = new LinkedHashSet<>();
        List<OcrPageExtractDto> pages = extract.safeOcrPages();
        if (!pages.isEmpty()) {
            for (OcrPageExtractDto page : pages) {
                orgs.addAll(findSolicitedOrgsInText(page.text(), true));
            }
            return orgs;
        }
        if (extract.ocrExtractedText() != null && !extract.ocrExtractedText().isBlank()) {
            orgs.addAll(findSolicitedOrgsInText(extract.ocrExtractedText(), true));
        }
        return orgs;
    }

    static String stripAccountHolderClauses(String rawText) {
        if (rawText == null || rawText.isBlank()) {
            return "";
        }
        String lineStripped = HOLDER_CLAUSE_LINE_PATTERN.matcher(rawText).replaceAll(" ");
        return INLINE_HOLDER_SEGMENT_PATTERN.matcher(lineStripped).replaceAll(" ");
    }

    private boolean hasConfirmedScamAccount(List<ExtractedAccountDto> accounts) {
        if (accounts.isEmpty()) {
            return false;
        }
        List<String> stks = accounts.stream().map(ExtractedAccountDto::normalizedStk).distinct().toList();
        List<ReportedClone> confirmed = reportedCloneRepository
                .findByNormalizedStkInAndReviewStatus(stks, "CONFIRMED_SCAM");
        for (ExtractedAccountDto acc : accounts) {
            for (ReportedClone r : confirmed) {
                boolean strictMatch = CacheSnapshot.accountEquals(
                        acc.bankBin(), acc.normalizedStk(), r.getBankBin(), r.getNormalizedStk());
                boolean missingBinScamMatch = (!CacheSnapshot.isValidBankBin(acc.bankBin())
                        || !CacheSnapshot.isValidBankBin(r.getBankBin()))
                        && acc.normalizedStk().equals(r.getNormalizedStk());
                if (strictMatch || missingBinScamMatch) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean hasCommunityFlaggedAccount(List<ExtractedAccountDto> accounts) {
        if (accounts.isEmpty()) {
            return false;
        }
        List<String> stks = accounts.stream().map(ExtractedAccountDto::normalizedStk).distinct().toList();
        return !reportedCloneRepository.findCommunityFlaggedStks(stks, COMMUNITY_FLAG_THRESHOLD).isEmpty();
    }

    private ScanVerifyResponse buildResponse(
            UUID scanId,
            Evaluation eval,
            AiStatus aiStatus,
            String aiReason,
            boolean retryable,
            String ocrText,
            String contextReasoning,
            List<String> advisoryChecks,
            List<AiReferenceLinkDto> advisoryLinks,
            List<OcrPageDto> ocrPages,
            SourceArticleDto primarySourceArticle,
            List<SourceArticleDto> sourceArticles,
            int layer1LatencyMs,
            int totalLatencyMs,
            boolean enableAi) {
        DiffMatchDto diffMatch = null;
        String verifiedDate = "bản ghi mới nhất";
        boolean isClosedCampaign = false;
        if (eval.match().hasMatch() && eval.distinctVerifiedOrgIds().size() <= 1) {
            VerifiedCampaign c = eval.match().campaign();
            isClosedCampaign = "CLOSED".equalsIgnoreCase(c.getStatus());
            if (c.getVerifiedAt() != null) {
                verifiedDate = c.getVerifiedAt().format(DateTimeFormatter.ISO_LOCAL_DATE);
            }
            diffMatch = new DiffMatchDto(
                    c.getId(),
                    c.getCampaignCode(),
                    c.getTitle(),
                    c.getSourceName(),
                    c.getSourceUrl(),
                    c.getVerifiedAt(),
                    c.getStatus(),
                    eval.match().textContainmentScore(),
                    eval.match().tfidfCosineScore(),
                    eval.match().imageMinHamming(),
                    c.getVerifiedAccounts(),
                    eval.suspectAccounts());
        } else if (eval.flags().contains(FlagCode.CAMPAIGN_CLOSED)) {
            isClosedCampaign = true;
        }

        String title;
        String summary;
        String limitation;
        String action;
        ScanCoverageDto cov = eval.coverage();

        switch (eval.riskStatus()) {
            case HIGH_RISK_ACCOUNT_SWAP -> {
                int pct = eval.match().textContainmentScore() != null
                        ? (int) Math.round(eval.match().textContainmentScore() * 100)
                        : 0;
                title = "Cảnh báo cao: Khớp bài gốc nhưng lệch Số tài khoản";
                summary = String.format(
                        "Nội dung bài đăng khớp %d%% với chiến dịch chính thống nhưng chứa số tài khoản lạ không thuộc bài gốc.",
                        pct);
                limitation = "Đối chiếu theo bản ghi cập nhật ngày " + verifiedDate
                        + (isClosedCampaign ? "; lưu ý chiến dịch đã kết thúc tiếp nhận." : "; bài gốc có thể có thêm STK phụ chưa được cập nhật.");
                action = "Dừng chuyển khoản vào STK lạ. Mở bài gốc chính thống bên dưới để kiểm tra trạng thái chiến dịch và lấy STK.";
            }
            case HIGH_RISK -> {
                title = "Cảnh báo rủi ro cao: Phát hiện dấu hiệu bất thường nghiêm trọng";
                summary = "Hệ thống phát hiện mâu thuẫn giữa các nguồn STK/QR, dấu hiệu mạo danh tổ chức, hoặc STK đã bị xác nhận lừa đảo.";
                limitation = "Kết quả dựa trên đối chiếu kỹ thuật và dữ liệu cộng đồng đã duyệt tại thời điểm kiểm tra.";
                action = "Không chuyển khoản ngay. Xác minh trực tiếp qua trang chính thức hoặc đường dây nóng của tổ chức.";
            }
            case VERIFIED_OFFICIAL -> {
                if (eval.distinctVerifiedOrgIds().size() > 1) {
                    title = "Khớp tài khoản niêm yết (nhiều tổ chức độc lập)";
                    summary = "Các số tài khoản trích xuất đều khớp danh mục của từng tổ chức tương ứng; mỗi tổ chức được đối chiếu độc lập và không tự gộp thành một chiến dịch chung.";
                } else {
                    title = isClosedCampaign
                            ? "Khớp tài khoản lịch sử · Chiến dịch đã kết thúc"
                            : "Khớp tài khoản công bố chính thống";
                    summary = isClosedCampaign
                            ? "Số tài khoản khớp với hồ sơ chiến dịch chính thống trong kho lưu trữ, nhưng chiến dịch này đã kết thúc tiếp nhận."
                            : "Toàn bộ số tài khoản trích xuất khớp với danh sách niêm yết của tổ chức hoặc chiến dịch chính thống.";
                }
                limitation = isClosedCampaign
                        ? "Chiến dịch đã kết thúc (cập nhật ngày " + verifiedDate + "); chỉ chuyển khoản nếu có xác nhận mở lại từ tổ chức."
                        : "Đối chiếu theo bản ghi cập nhật ngày " + verifiedDate
                                + "; vui lòng kiểm tra xem chiến dịch còn mở tiếp nhận hay đã đóng trước khi chuyển khoản.";
                action = isClosedCampaign
                        ? "Chiến dịch đã kết thúc — không chuyển khoản theo thông tin cũ nếu chưa xác nhận trực tiếp với đơn vị tiếp nhận."
                        : "Mở liên kết nguồn chính thức để xác nhận trạng thái tiếp nhận hiện tại trước khi giao dịch.";
            }
            case SUSPICIOUS -> {
                title = "Cần thận trọng: Xuất hiện tín hiệu đáng ngờ";
                summary = "Bài đăng có tín hiệu cần rà soát thêm (chỉ khớp ảnh, nhiều báo cáo cộng đồng, mã QR lỗi hoặc thiếu thông tin đối chiếu).";
                limitation = "Tín hiệu đáng ngờ chưa đủ để kết luận chắc chắn là lừa đảo nhưng không nên chuyển khoản khi chưa xác minh.";
                action = "Liên hệ trực tiếp nguồn công bố gốc hoặc kiểm tra thêm từ nhiều kênh báo chí chính thống.";
            }
            default -> {
                boolean hasPartialCoverage = cov != null && cov.hasUnprocessedSources();
                boolean hasMixedQrMatch = cov != null && cov.qrDetectedCount() > 0 && cov.qrVerifiedTargetCount() > 0;
                if (hasMixedQrMatch && hasPartialCoverage) {
                    title = "Chưa thể xác minh toàn bộ nguồn · " + cov.summaryLabel();
                    summary = "Có mã khớp danh mục nhưng vẫn còn mã QR hoặc nguồn chưa đối chiếu được, nên hệ thống chưa thể xác nhận toàn bộ.";
                } else if (hasPartialCoverage && cov.summaryLabel() != null && !cov.summaryLabel().isBlank()) {
                    title = "Chưa thể xác minh đầy đủ · " + cov.summaryLabel();
                    summary = "Một số nguồn (mã QR ví điện tử, ảnh chưa đọc hết hoặc liên kết thiếu dữ liệu) chưa thể đối chiếu với danh mục chính thống.";
                } else {
                    title = "Chưa thể xác minh: Ngoài kho dữ liệu chính thống";
                    summary = "Không tìm thấy tài khoản hoặc chiến dịch trùng khớp trong kho dữ liệu đã xác minh và chưa thấy dấu hiệu rủi ro rõ ràng.";
                }
                limitation = "Hệ thống chỉ đối chiếu trên kho dữ liệu hiện có; trạng thái chưa thể xác minh không đồng nghĩa an toàn.";
                action = "Tự xác minh nhân thân người kêu gọi, bệnh viện hoặc chính quyền địa phương trước khi ủng hộ.";
            }
        }

        return new ScanVerifyResponse(
                scanId,
                eval.riskStatus(),
                title,
                summary,
                limitation,
                action,
                List.copyOf(eval.flags()),
                List.copyOf(eval.warnings()),
                eval.extractedAccounts(),
                diffMatch,
                new AiAnalysisDto(
                        aiStatus,
                        retryable,
                        ocrText,
                        contextReasoning,
                        aiReason,
                        advisoryChecks,
                        advisoryLinks,
                        ocrPages),
                new ObservabilityDto(layer1LatencyMs, totalLatencyMs, enableAi),
                primarySourceArticle,
                sourceArticles,
                eval.qrObservations(),
                cov);
    }

    private void persistAuditLogSafe(
            UUID scanId,
            String workingText,
            RiskStatus riskStatus,
            List<String> flagNames,
            List<ExtractedAccountDto> extractedAccounts,
            Long matchedCampaignId,
            AiStatus aiStatus,
            int layer1LatencyMs,
            int totalLatencyMs) {
        try {
            List<String> stks = extractedAccounts.stream()
                    .map(ExtractedAccountDto::normalizedStk)
                    .distinct()
                    .toList();
            List<String> maskedStks = stks.stream()
                    .map(piiRedactionService::maskStk)
                    .distinct()
                    .toList();
            String redactedSnippet = piiRedactionService.redactSnippet(workingText, stks, AUDIT_SNIPPET_MAX_LEN);

            ScanAuditLog auditLog = ScanAuditLog.builder()
                    .id(scanId)
                    .redactedTextSnippet(redactedSnippet)
                    .extractedStksMasked(maskedStks)
                    .riskStatus(riskStatus.name())
                    .flags(flagNames)
                    .matchedCampaignId(matchedCampaignId)
                    .aiStatus(aiStatus.name())
                    .layer1LatencyMs(layer1LatencyMs)
                    .totalLatencyMs(totalLatencyMs)
                    .build();
            auditLogRepository.save(auditLog);
        } catch (RuntimeException ex) {
            log.warn("Failed to persist scan audit log: {}", ex.getClass().getSimpleName());
        }
    }

    private static SourceArticleDto buildSourceArticleDto(
            IngestedArticle ingested,
            int sourceIndex,
            String overrideFetchStatus,
            Boolean consistent,
            String summary) {
        if (ingested == null) {
            return null;
        }
        String status = overrideFetchStatus != null ? overrideFetchStatus : ingested.fetchStatus();
        boolean retryable = "FETCH_FAILED".equals(status);
        return new SourceArticleDto(
                status,
                ingested.domain(),
                ingested.displayUrl(),
                ingested.title(),
                ingested.fetchedAt(),
                ingested.completeness(),
                ingested.targetAmount(),
                ingested.pageCampaignStatus(),
                ingested.holderNameFromText(),
                ingested.holderNameFromStructured(),
                consistent,
                summary,
                ingested.warnings(),
                "url:" + sourceIndex,
                sourceIndex,
                retryable,
                ingested.imagesFoundCount(),
                ingested.imagesProcessedCount(),
                ingested.imagesSkippedCount(),
                ingested.unprocessedReasons());
    }

    private static String resolveArticleFetchStatus(
            IngestedArticle ingested, int sourceUrlIndex, List<ExtractedAccountDto> allAccounts) {
        if (ingested == null) {
            return null;
        }
        if ("SUCCESS".equals(ingested.fetchStatus()) || "PARTIAL".equals(ingested.fetchStatus())) {
            boolean hasArticleAcc = allAccounts.stream()
                    .anyMatch(a -> a.source() != null
                            && a.source().startsWith("ARTICLE_")
                            && (a.sourceUrlIndex() == null || a.sourceUrlIndex() == sourceUrlIndex));
            if (!hasArticleAcc && "SUCCESS".equals(ingested.fetchStatus())) {
                return "NO_ACCOUNT_FOUND";
            }
        }
        return ingested.fetchStatus();
    }

    private static Boolean resolveArticleConsistency(
            IngestedArticle ingested, int sourceUrlIndex, List<ExtractedAccountDto> allAccounts) {
        if (ingested == null) {
            return null;
        }
        if (ingested.structuredConflict()) {
            return Boolean.FALSE;
        }
        List<ExtractedAccountDto> articleAccs = allAccounts.stream()
                .filter(a -> a.source() != null
                        && a.source().startsWith("ARTICLE_")
                        && (a.sourceUrlIndex() == null || a.sourceUrlIndex() == sourceUrlIndex))
                .toList();
        if (articleAccs.isEmpty()) {
            return null;
        }
        Set<String> pairs = new LinkedHashSet<>();
        for (ExtractedAccountDto acc : articleAccs) {
            pairs.add((acc.bankBin() == null ? "" : acc.bankBin()) + "|" + acc.normalizedStk());
        }
        return pairs.size() == 1 ? Boolean.TRUE : null;
    }

    private static String resolveArticleSummary(
            IngestedArticle ingested, int sourceUrlIndex, List<ExtractedAccountDto> allAccounts, Boolean consistent) {
        if (ingested == null) {
            return null;
        }
        List<ExtractedAccountDto> articleAccs = allAccounts.stream()
                .filter(a -> a.source() != null
                        && a.source().startsWith("ARTICLE_")
                        && (a.sourceUrlIndex() == null || a.sourceUrlIndex() == sourceUrlIndex))
                .toList();
        if (articleAccs.isEmpty()) {
            if ("SUCCESS".equals(ingested.fetchStatus())) {
                return "Đã đọc trang nhưng chưa tìm thấy thông tin số tài khoản chuyển khoản.";
            }
            return null;
        }
        boolean anyVerified = articleAccs.stream().anyMatch(ExtractedAccountDto::isVerified);
        boolean allVerified = articleAccs.stream().allMatch(ExtractedAccountDto::isVerified);
        if (Boolean.FALSE.equals(consistent)) {
            return "Phát hiện các nguồn thông tin chuyển khoản trên trang không trùng khớp.";
        }
        if (!anyVerified) {
            return "Thông tin chuyển khoản trên trang trùng khớp · Chưa có hồ sơ đối chiếu trong danh mục của DonateGuard";
        }
        if (!allVerified) {
            return "Trang có cả tài khoản khớp danh mục và tài khoản chưa có hồ sơ đối chiếu";
        }
        return "Thông tin chuyển khoản trên trang trùng khớp";
    }

    private List<MultipartFile> validateMultiInputs(
            String text, List<String> urls, List<String> qrPayloads, List<MultipartFile> images) {
        List<MultipartFile> validImages = images == null ? List.of()
                : images.stream().filter(f -> f != null && !f.isEmpty()).toList();

        boolean hasText = text != null && !text.isBlank();
        boolean hasUrls = urls != null && !urls.isEmpty();
        boolean hasQr = qrPayloads != null && !qrPayloads.isEmpty();
        if (!hasText && !hasUrls && !hasQr && validImages.isEmpty()) {
            throw new AppException(HttpStatus.BAD_REQUEST, "INVALID_INPUT",
                    "Vui lòng nhập văn bản, liên kết, mã QR hoặc tải lên ít nhất 1 hình ảnh.");
        }
        if (hasText && text.length() > MAX_TEXT_LENGTH) {
            throw new AppException(HttpStatus.BAD_REQUEST, "INVALID_INPUT",
                    "Nội dung văn bản vượt quá giới hạn 12.000 ký tự.");
        }
        if (hasUrls) {
            if (urls.size() > MAX_URLS) {
                throw new AppException(HttpStatus.BAD_REQUEST, "TOO_MANY_URLS",
                        "Chỉ cho phép tối đa " + MAX_URLS + " liên kết duy nhất mỗi lượt kiểm tra.");
            }
            for (String url : urls) {
                if (url.length() > MAX_URL_LENGTH) {
                    throw new AppException(HttpStatus.BAD_REQUEST, "INVALID_INPUT",
                            "Đường dẫn liên kết vượt quá giới hạn 2.048 ký tự.");
                }
            }
        }
        if (hasQr) {
            if (qrPayloads.size() > MAX_CAMERA_QRS) {
                throw new AppException(HttpStatus.BAD_REQUEST, "TOO_MANY_QR_PAYLOADS",
                        "Chỉ cho phép tối đa " + MAX_CAMERA_QRS + " mã QR quét từ camera mỗi lượt.");
            }
            for (String qr : qrPayloads) {
                if (qr.length() > MAX_QR_PAYLOAD_LENGTH) {
                    throw new AppException(HttpStatus.BAD_REQUEST, "INVALID_INPUT",
                            "Chuỗi mã QR vượt quá giới hạn 4.096 ký tự.");
                }
            }
        }
        if (validImages.size() > MAX_IMAGES) {
            throw new AppException(HttpStatus.BAD_REQUEST, "TOO_MANY_IMAGES",
                    "Chỉ cho phép tải lên tối đa 3 hình ảnh mỗi lần kiểm tra.");
        }
        for (MultipartFile img : validImages) {
            if (img.getSize() > MAX_IMAGE_BYTES) {
                throw new AppException(HttpStatus.CONTENT_TOO_LARGE, "PAYLOAD_TOO_LARGE",
                        "Mỗi hình ảnh không được vượt quá 5MB.");
            }
            String contentType = img.getContentType();
            if (contentType != null && !ALLOWED_IMAGE_TYPES.contains(contentType.toLowerCase(Locale.ROOT))) {
                throw new AppException(HttpStatus.BAD_REQUEST, "INVALID_IMAGE_TYPE",
                        "Chỉ hỗ trợ định dạng ảnh JPEG, PNG hoặc WebP.");
            }
        }
        return validImages;
    }

    private List<ExtractedAccountDto> deduplicateAccounts(List<List<ExtractedAccountDto>> groups) {
        Map<String, ExtractedAccountDto> map = new LinkedHashMap<>();
        for (List<ExtractedAccountDto> group : groups) {
            for (ExtractedAccountDto acc : group) {
                String key = acc.source() + "|" + acc.sourceUrlIndex() + "|" + acc.fileIndex()
                        + "|" + acc.qrIndex() + "|" + acc.bankBin() + "|" + acc.normalizedStk();
                map.putIfAbsent(key, acc);
            }
        }
        return List.copyOf(map.values());
    }

    private static List<String> deduplicateAndNormalizeUrls(List<String> rawUrls) {
        if (rawUrls == null || rawUrls.isEmpty()) {
            return List.of();
        }
        Map<String, String> unique = new LinkedHashMap<>();
        for (String raw : rawUrls) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            String norm = UrlSecurityPolicy.normalizeUrlForDedupe(raw);
            if (norm != null && !norm.isBlank()) {
                unique.putIfAbsent(norm, norm);
            }
        }
        return List.copyOf(unique.values());
    }

    private static List<String> sanitizeRawQrList(List<String> rawPayloads) {
        if (rawPayloads == null || rawPayloads.isEmpty()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (String raw : rawPayloads) {
            if (raw != null && !raw.isBlank()) {
                out.add(raw.trim());
            }
        }
        return List.copyOf(out);
    }

    private static List<String> findUrls(String text) {
        List<String> urls = new ArrayList<>();
        Matcher m = URL_TOKEN_PATTERN.matcher(text);
        while (m.find()) {
            urls.add(m.group());
        }
        return urls;
    }

    private static String stripUrlTokens(String text) {
        if (text == null || text.isBlank()) {
            return "";
        }
        String withoutUrls = URL_TOKEN_PATTERN.matcher(text).replaceAll(" ");
        return withoutUrls.replaceAll("[ \\t]+", " ").replaceAll("\\n{3,}", "\n\n").trim();
    }

    private static IngestedArticle failedIngestedArticle(
            String status, String domain, String displayUrl, String reason, boolean retryable) {
        List<String> reasons = reason == null ? List.of() : List.of(reason);
        return new IngestedArticle(
                status,
                domain,
                displayUrl,
                null,
                OffsetDateTime.now(ZoneOffset.UTC),
                "NONE",
                null,
                null,
                null,
                null,
                "",
                null,
                List.of(),
                false,
                List.of(),
                reasons,
                0,
                0,
                0,
                false,
                List.of(),
                reasons);
    }

    private static String extractHostSafe(String rawUrl) {
        try {
            return java.net.URI.create(rawUrl).getHost();
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static ExtractResponse emptyExtractResponse() {
        return new ExtractResponse(List.of(), List.of(), List.of(), List.of(), "", List.of(), List.of(), null, List.of(), List.of(), List.of());
    }

    private static List<String> mergeWord2Grams(
            ExtractResponse userExtract, List<ExtractResponse> articleExtracts, String fallbackText) {
        List<String> combined = new ArrayList<>(userExtract.safeWord2grams());
        for (ExtractResponse artExt : articleExtracts) {
            combined.addAll(artExt.safeWord2grams());
        }
        if (!combined.isEmpty()) {
            return combined;
        }
        StringBuilder normText = new StringBuilder();
        appendTextLine(normText, userExtract.normalizedText());
        for (ExtractResponse artExt : articleExtracts) {
            appendTextLine(normText, artExt.normalizedText());
        }
        String mergedNorm = normText.toString();
        return MatcherService.extractWord2Grams(!mergedNorm.isBlank() ? mergedNorm : fallbackText);
    }

    private static void appendTextLine(StringBuilder sb, String value) {
        if (value == null || value.isBlank()) {
            return;
        }
        if (!sb.isEmpty()) {
            sb.append('\n');
        }
        sb.append(value.trim());
    }

    private static boolean isShortCircuit(RiskStatus status) {
        return status == RiskStatus.HIGH_RISK_ACCOUNT_SWAP
                || status == RiskStatus.HIGH_RISK
                || status == RiskStatus.VERIFIED_OFFICIAL;
    }

    private static boolean hasInvalidQrCrcWarning(List<String> warnings) {
        for (String w : warnings) {
            if (w == null) {
                continue;
            }
            String lower = w.toLowerCase(Locale.ROOT);
            if (lower.contains("crc-16") || lower.contains("crc sai") || lower.contains("sai crc")) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasOcrUnavailableWarning(List<String> warnings) {
        for (String w : warnings) {
            if (w != null && w.toLowerCase(Locale.ROOT).contains("ocr chưa sẵn sàng")) {
                return true;
            }
        }
        return false;
    }

    private static List<String> filterWarnings(List<String> rawWarnings, RiskStatus riskStatus) {
        if (rawWarnings == null || rawWarnings.isEmpty()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (String w : rawWarnings) {
            if (w == null || w.isBlank()) {
                continue;
            }
            if (riskStatus == RiskStatus.VERIFIED_OFFICIAL && w.contains("Không đọc được QR")) {
                continue;
            }
            out.add(w);
        }
        return List.copyOf(out);
    }

    private static List<String> mergeWarnings(List<String> base, List<String> extra) {
        if (extra == null || extra.isEmpty()) {
            return base;
        }
        Set<String> merged = new LinkedHashSet<>(base);
        merged.addAll(extra);
        return List.copyOf(merged);
    }

    private static Set<String> findMentionedOrgIds(String normalizedText, Map<String, String> keywordMap) {
        if (normalizedText == null || normalizedText.isBlank()) {
            return Set.of();
        }
        Set<String> orgIds = new LinkedHashSet<>();
        int textLen = normalizedText.length();
        for (Map.Entry<String, String> entry : keywordMap.entrySet()) {
            String kw = entry.getKey();
            int kwLen = kw.length();
            boolean subnationalSensitive = SUBNATIONAL_SENSITIVE_KEYWORDS.contains(kw);
            int searchFrom = 0;
            while (searchFrom <= textLen - kwLen) {
                int idx = normalizedText.indexOf(kw, searchFrom);
                if (idx < 0) {
                    break;
                }
                int end = idx + kwLen;
                searchFrom = idx + 1;
                boolean leftBoundary = idx == 0 || !Character.isLetterOrDigit(normalizedText.charAt(idx - 1));
                boolean rightBoundary = end == textLen || !Character.isLetterOrDigit(normalizedText.charAt(end));
                if (!leftBoundary || !rightBoundary) {
                    continue;
                }
                if (subnationalSensitive) {
                    String suffix = normalizedText.substring(end, Math.min(textLen, end + 32));
                    if (SUBNATIONAL_CHAPTER_SUFFIX_PATTERN.matcher(suffix).find()) {
                        continue;
                    }
                    String prefix = normalizedText.substring(Math.max(0, idx - 110), idx);
                    if (AWARD_RECOGNITION_PREFIX_PATTERN.matcher(prefix).find()) {
                        continue;
                    }
                }
                orgIds.add(entry.getValue());
                break;
            }
        }
        return orgIds;
    }

    private static boolean containsAny(String normalizedText, List<String> keywords) {
        if (normalizedText == null || normalizedText.isBlank()) {
            return false;
        }
        for (String kw : keywords) {
            if (normalizedText.contains(kw)) {
                return true;
            }
        }
        return false;
    }

    private static String combineText(String a, String b) {
        boolean hasA = a != null && !a.isBlank();
        boolean hasB = b != null && !b.isBlank();
        if (hasA && hasB) {
            return a.trim() + "\n" + b.trim();
        }
        return hasA ? a.trim() : (hasB ? b.trim() : "");
    }

    private static String blankToNull(String value) {
        return (value == null || value.isBlank()) ? null : value.trim();
    }

    private static int elapsedMs(long startNanos) {
        return (int) Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
    }
}
