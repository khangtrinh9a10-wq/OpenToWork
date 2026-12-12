package com.donateguard.scan;

import com.donateguard.campaign.VerifiedCampaign;
import com.donateguard.common.PiiRedactionService;
import com.donateguard.common.exception.AppException;
import com.donateguard.report.ReportedClone;
import com.donateguard.report.ReportedCloneRepository;
import com.donateguard.scan.AiWorkerClient.AnalyzeAiResponse;
import com.donateguard.scan.AiWorkerClient.ExtractResponse;
import com.donateguard.scan.AiWorkerClient.QrResultDto;
import com.donateguard.scan.AiWorkerClient.TextStkDto;
import com.donateguard.scan.CampaignCacheService.CacheSnapshot;
import com.donateguard.scan.MatcherService.MatchResult;
import com.donateguard.scan.ScanDto.AiAnalysisDto;
import com.donateguard.scan.ScanDto.DiffMatchDto;
import com.donateguard.scan.ScanDto.ExtractedAccountDto;
import com.donateguard.scan.ScanDto.ObservabilityDto;
import com.donateguard.scan.ScanDto.ScanAuditLogResponse;
import com.donateguard.scan.ScanDto.ScanVerifyResponse;
import com.donateguard.scan.ScanDto.SuspectAccountDto;
import com.donateguard.scan.ScanEnums.AiStatus;
import com.donateguard.scan.ScanEnums.FlagCode;
import com.donateguard.scan.ScanEnums.RiskStatus;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

@Slf4j
@Service
@RequiredArgsConstructor
public class PolicyEngineService {

    private static final int MAX_IMAGES = 3;
    private static final long MAX_IMAGE_BYTES = 5L * 1024 * 1024;
    private static final int MAX_TEXT_LENGTH = 12_000;
    private static final int MAX_QR_PAYLOAD_LENGTH = 4_096;
    private static final int COMMUNITY_FLAG_THRESHOLD = 3;
    private static final int AUDIT_SNIPPET_MAX_LEN = 500;
    private static final Set<String> ALLOWED_IMAGE_TYPES = Set.of("image/jpeg", "image/jpg", "image/png", "image/webp");
    private static final Map<String, String> PROTECTED_ORG_KEYWORD_TO_ID = Map.of(
            "mttq", "MTTQ_VN",
            "mat tran to quoc", "MTTQ_VN",
            "ban cuu tro trung uong", "MTTQ_VN",
            "ban van dong cuu tro", "MTTQ_VN",
            "hoi chu thap do", "REDCROSS_VN",
            "chu thap do viet nam", "REDCROSS_VN");
    private static final List<String> SOLICITATION_KEYWORDS = List.of(
            "stk", "so tai khoan", "chuyen khoan", "ung ho", "quyen gop", "dong gop", "tai tro", "tiep nhan");

    private final AiWorkerClient aiWorkerClient;
    private final CampaignCacheService cacheService;
    private final MatcherService matcherService;
    private final ReportedCloneRepository reportedCloneRepository;
    private final ScanAuditLogRepository auditLogRepository;
    private final PiiRedactionService piiRedactionService;

    record Evaluation(
            RiskStatus riskStatus,
            Set<FlagCode> flags,
            List<String> warnings,
            MatchResult match,
            List<ExtractedAccountDto> extractedAccounts,
            List<SuspectAccountDto> suspectAccounts) {}

    public ScanVerifyResponse verify(
            String text,
            String qrRawPayload,
            List<MultipartFile> images,
            boolean enableAi) {
        List<MultipartFile> validImages = validateInputs(text, qrRawPayload, images);
        boolean hasUserTypedText = text != null && !text.isBlank();
        boolean hasImages = !validImages.isEmpty();

        long startNanos = System.nanoTime();
        CacheSnapshot snapshot = cacheService.getSnapshot();

        // Pass 1: Deterministic extraction & matching (0% LLM; always run OCR when images exist)
        ExtractResponse extract = aiWorkerClient.extract(text, qrRawPayload, validImages);
        String workingText = combineText(text, extract.ocrExtractedText());
        Evaluation eval = evaluateDeterministic(snapshot, extract, workingText, hasUserTypedText, hasImages);
        if (extract.ocrExtractedText() != null && !extract.ocrExtractedText().isBlank()) {
            eval.flags().add(FlagCode.OCR_FALLBACK_USED);
        }
        int layer1LatencyMs = elapsedMs(startNanos);

        AiStatus aiStatus;
        boolean retryable = false;
        String ocrText = extract.ocrExtractedText();
        String contextReasoning = null;

        boolean shortCircuited = isShortCircuit(eval.riskStatus());
        if (shortCircuited) {
            aiStatus = AiStatus.SKIPPED_DETERMINISTIC_HIT;
        } else if (!enableAi) {
            aiStatus = AiStatus.DISABLED;
        } else {
            boolean hasTextForAi = workingText != null && !workingText.isBlank();
            boolean shouldCallPass2 = eval.riskStatus() == RiskStatus.UNVERIFIED && hasTextForAi;

            if (!shouldCallPass2) {
                aiStatus = AiStatus.SKIPPED_DETERMINISTIC_HIT;
            } else {
                // Redact PII before sending text to Gemini Layer 2 (Pass 1 already ran OCR when images exist)
                String redacted = piiRedactionService.redact(workingText);
                AnalyzeAiResponse aiRes = aiWorkerClient.analyzeAi(redacted, false, List.of());
                aiStatus = aiRes.resolvedStatus();
                retryable = (aiStatus == AiStatus.UNAVAILABLE);
                contextReasoning = aiRes.resolvedReasoning();

                // Hard rule: Layer 2 may NEVER upgrade to HIGH_RISK_ACCOUNT_SWAP or VERIFIED_OFFICIAL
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
                            eval.suspectAccounts());
                }
            }
        }

        int totalLatencyMs = elapsedMs(startNanos);
        UUID scanId = UUID.randomUUID();
        ScanVerifyResponse response = buildResponse(
                scanId, eval, aiStatus, retryable, ocrText, contextReasoning,
                layer1LatencyMs, totalLatencyMs, enableAi);

        try {
            persistAuditLog(scanId, workingText, eval, aiStatus, layer1LatencyMs, totalLatencyMs);
        } catch (RuntimeException ex) {
            // Never lose an already-computed anti-scam verdict on transient DB audit write error
            log.warn("Failed to persist scan audit log: {}", ex.getClass().getSimpleName());
        }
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
        Set<FlagCode> flags = new LinkedHashSet<>();

        List<ExtractedAccountDto> qrAccounts = new ArrayList<>();
        List<ExtractedAccountDto> textAccounts = new ArrayList<>();
        boolean hasInvalidQrCrc = hasInvalidQrCrcWarning(extract.safeWarnings());

        for (QrResultDto qr : extract.safeQrResults()) {
            if (Boolean.FALSE.equals(qr.crcValid())) {
                hasInvalidQrCrc = true;
                // Do NOT expose corrupted-CRC QR accounts in extractedAccounts
                continue;
            }
            String stk = piiRedactionService.normalizeStk(qr.normalizedStk());
            if (!stk.isEmpty()) {
                qrAccounts.add(new ExtractedAccountDto(
                        "QR", blankToNull(qr.bankBin()), blankToNull(qr.bankName()),
                        stk, snapshot.matchesOfficialAccount(blankToNull(qr.bankBin()), stk), qr.crcValid()));
            }
        }
        if (hasInvalidQrCrc) {
            flags.add(FlagCode.QR_CRC_INVALID);
        }

        boolean hasOcrError = hasImages && hasOcrUnavailableWarning(extract.safeWarnings());

        for (TextStkDto txt : extract.safeTextStks()) {
            String stk = piiRedactionService.normalizeStk(txt.normalizedStk());
            if (!stk.isEmpty()) {
                textAccounts.add(new ExtractedAccountDto(
                        "TEXT", blankToNull(txt.bankBin()), blankToNull(txt.bankName()),
                        stk, snapshot.matchesOfficialAccount(blankToNull(txt.bankBin()), stk), null));
            }
        }

        List<ExtractedAccountDto> allAccounts = deduplicateAccounts(qrAccounts, textAccounts);
        List<String> word2Grams = !extract.safeWord2grams().isEmpty()
                ? extract.safeWord2grams()
                : MatcherService.extractWord2Grams(
                        extract.normalizedText() != null && !extract.normalizedText().isBlank()
                                ? extract.normalizedText()
                                : rawText);

        MatchResult match = matcherService.match(snapshot, word2Grams, extract.safeImageHashes());

        // 1. HIGH_RISK_ACCOUNT_SWAP: high text match to O* AND at least 1 foreign/wrong-BIN STK
        List<SuspectAccountDto> suspectAccounts = new ArrayList<>();
        if (match.textMatched() && match.campaign() != null && !allAccounts.isEmpty()) {
            for (ExtractedAccountDto acc : allAccounts) {
                if (!CacheSnapshot.campaignHasAccount(match.campaign(), acc.bankBin(), acc.normalizedStk())) {
                    suspectAccounts.add(new SuspectAccountDto(acc.bankBin(), acc.bankName(), acc.normalizedStk()));
                }
            }
            if (!suspectAccounts.isEmpty()) {
                flags.add(FlagCode.ACCOUNT_SWAP_DETECTED);
                if (hasQrTextMismatch(snapshot, textAccounts, qrAccounts, hasUserTypedText)) {
                    flags.add(FlagCode.QR_TEXT_ACCOUNT_MISMATCH);
                }
                List<String> warnings = filterWarnings(extract.safeWarnings(), RiskStatus.HIGH_RISK_ACCOUNT_SWAP);
                return new Evaluation(
                        RiskStatus.HIGH_RISK_ACCOUNT_SWAP, flags, warnings, match, allAccounts, suspectAccounts);
            }
        }

        // 2. HIGH_RISK: QR/Text mismatch OR Org impersonation OR Confirmed scam STK
        boolean highRisk = false;
        if (hasQrTextMismatch(snapshot, textAccounts, qrAccounts, hasUserTypedText)) {
            flags.add(FlagCode.QR_TEXT_ACCOUNT_MISMATCH);
            highRisk = true;
        }

        String normalizedText = MatcherService.normalizeText(
                extract.normalizedText() != null && !extract.normalizedText().isBlank()
                        ? extract.normalizedText()
                        : rawText);
        Set<String> mentionedProtectedOrgIds = findMentionedProtectedOrgIds(normalizedText);
        boolean mentionsProtectedOrg = !mentionedProtectedOrgIds.isEmpty();
        boolean hasSolicitation = containsAny(normalizedText, SOLICITATION_KEYWORDS);
        boolean hasUnwhitelistedAccount = allAccounts.stream()
                .anyMatch(acc -> !snapshot.matchesOfficialAccount(acc.bankBin(), acc.normalizedStk()));
        boolean hasVerifiedAccountForMentionedOrg = allAccounts.stream().anyMatch(acc ->
                snapshot.findOrganizationIds(acc.bankBin(), acc.normalizedStk()).stream()
                        .anyMatch(mentionedProtectedOrgIds::contains));

        if (mentionsProtectedOrg && hasSolicitation && !allAccounts.isEmpty()
                && hasUnwhitelistedAccount && !hasVerifiedAccountForMentionedOrg) {
            flags.add(FlagCode.ORG_IMPERSONATION);
            highRisk = true;
        }

        if (hasConfirmedScamAccount(allAccounts)) {
            flags.add(FlagCode.CONFIRMED_SCAM_STK);
            highRisk = true;
        }

        if (highRisk) {
            List<String> warnings = filterWarnings(extract.safeWarnings(), RiskStatus.HIGH_RISK);
            return new Evaluation(RiskStatus.HIGH_RISK, flags, warnings, match, allAccounts, suspectAccounts);
        }

        // 3. VERIFIED_OFFICIAL: >= 1 account, no bad QR CRC, no OCR failure, and every extracted account verified
        if (!allAccounts.isEmpty() && !hasInvalidQrCrc && !hasOcrError) {
            boolean allVerified = allAccounts.stream().allMatch(acc ->
                    (match.campaign() != null
                            && CacheSnapshot.campaignHasAccount(match.campaign(), acc.bankBin(), acc.normalizedStk()))
                            || snapshot.matchesOfficialAccount(acc.bankBin(), acc.normalizedStk()));
            if (allVerified) {
                List<String> warnings = filterWarnings(extract.safeWarnings(), RiskStatus.VERIFIED_OFFICIAL);
                return new Evaluation(RiskStatus.VERIFIED_OFFICIAL, flags, warnings, match, allAccounts, List.of());
            }
        }

        // 4. SUSPICIOUS: image match only, narrative mention of official org (with no accounts/solicitation),
        //    community flagged >= 3 IPs, bad QR CRC, or OCR unavailable on attached image
        boolean suspicious = false;
        if (match.imageMatched() && !match.textMatched()) {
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
        if (hasInvalidQrCrc || hasOcrError) {
            suspicious = true;
        }
        if (suspicious) {
            List<String> warnings = filterWarnings(extract.safeWarnings(), RiskStatus.SUSPICIOUS);
            return new Evaluation(RiskStatus.SUSPICIOUS, flags, warnings, match, allAccounts, suspectAccounts);
        }

        // 5. UNVERIFIED
        List<String> warnings = filterWarnings(extract.safeWarnings(), RiskStatus.UNVERIFIED);
        return new Evaluation(RiskStatus.UNVERIFIED, flags, warnings, match, allAccounts, suspectAccounts);
    }

    private boolean hasQrTextMismatch(
            CacheSnapshot snapshot,
            List<ExtractedAccountDto> textAccounts,
            List<ExtractedAccountDto> qrAccounts,
            boolean hasUserTypedText) {
        if (textAccounts.isEmpty() || qrAccounts.isEmpty()) {
            return false;
        }
        if (hasUserTypedText) {
            // Every decoded QR must match or belong to the same official org/campaign as at least one text account
            for (ExtractedAccountDto q : qrAccounts) {
                if (!isAccountCoveredByAny(snapshot, q, textAccounts)) {
                    return true;
                }
            }
            return false;
        }
        // OCR-only (no typed caption): partial OCR missing extra QRs is not a conflict,
        // but OCR contradicting all QRs or producing an account outside QRs is a conflict.
        boolean anyOverlap = false;
        for (ExtractedAccountDto q : qrAccounts) {
            if (isAccountCoveredByAny(snapshot, q, textAccounts)) {
                anyOverlap = true;
                break;
            }
        }
        if (!anyOverlap) {
            return true;
        }
        for (ExtractedAccountDto t : textAccounts) {
            if (!isAccountCoveredByAny(snapshot, t, qrAccounts)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isAccountCoveredByAny(
            CacheSnapshot snapshot, ExtractedAccountDto target, List<ExtractedAccountDto> candidates) {
        Set<String> targetOrgs = snapshot.findOrganizationIds(target.bankBin(), target.normalizedStk());
        Set<Long> targetCampaigns = snapshot.findCampaignIds(target.bankBin(), target.normalizedStk());
        for (ExtractedAccountDto c : candidates) {
            if (CacheSnapshot.accountEquals(target.bankBin(), target.normalizedStk(), c.bankBin(), c.normalizedStk())) {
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

    private boolean hasConfirmedScamAccount(List<ExtractedAccountDto> accounts) {
        if (accounts.isEmpty()) {
            return false;
        }
        List<String> stks = accounts.stream().map(ExtractedAccountDto::normalizedStk).distinct().toList();
        List<ReportedClone> confirmed = reportedCloneRepository
                .findByNormalizedStkInAndReviewStatus(stks, "CONFIRMED_SCAM");
        for (ExtractedAccountDto acc : accounts) {
            for (ReportedClone r : confirmed) {
                if (CacheSnapshot.accountEquals(acc.bankBin(), acc.normalizedStk(), r.getBankBin(), r.getNormalizedStk())) {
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
            boolean retryable,
            String ocrText,
            String contextReasoning,
            int layer1LatencyMs,
            int totalLatencyMs,
            boolean enableAi) {
        DiffMatchDto diffMatch = null;
        String verifiedDate = "bản ghi mới nhất";
        if (eval.match().hasMatch()) {
            VerifiedCampaign c = eval.match().campaign();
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
                    eval.match().textContainmentScore(),
                    eval.match().tfidfCosineScore(),
                    eval.match().imageMinHamming(),
                    c.getVerifiedAccounts(),
                    eval.suspectAccounts());
        }

        String title;
        String summary;
        String limitation;
        String action;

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
                        + "; bài gốc có thể có thêm STK phụ chưa được cập nhật.";
                action = "Dừng chuyển khoản vào STK lạ. Mở bài gốc chính thống bên dưới để kiểm tra trạng thái chiến dịch và lấy STK.";
            }
            case HIGH_RISK -> {
                title = "Cảnh báo rủi ro cao: Phát hiện dấu hiệu bất thường nghiêm trọng";
                summary = "Hệ thống phát hiện mâu thuẫn giữa STK văn bản và mã QR, dấu hiệu mạo danh tổ chức, hoặc STK đã bị xác nhận lừa đảo.";
                limitation = "Kết quả dựa trên đối chiếu kỹ thuật và dữ liệu cộng đồng đã duyệt tại thời điểm kiểm tra.";
                action = "Không chuyển khoản ngay. Xác minh trực tiếp qua trang chính thức hoặc đường dây nóng của tổ chức.";
            }
            case VERIFIED_OFFICIAL -> {
                title = "Khớp tài khoản công bố chính thống";
                summary = "Toàn bộ số tài khoản trích xuất khớp với danh sách niêm yết của tổ chức hoặc chiến dịch chính thống.";
                limitation = "Đối chiếu theo bản ghi cập nhật ngày " + verifiedDate
                        + "; vui lòng kiểm tra xem chiến dịch còn mở tiếp nhận hay đã đóng trước khi chuyển khoản.";
                action = "Mở liên kết nguồn chính thức để xác nhận trạng thái tiếp nhận hiện tại trước khi giao dịch.";
            }
            case SUSPICIOUS -> {
                title = "Cần thận trọng: Xuất hiện tín hiệu đáng ngờ";
                summary = "Bài đăng có tín hiệu cần rà soát thêm (chỉ khớp ảnh, có nhiều báo cáo cộng đồng, mã QR lỗi hoặc mâu thuẫn ngữ cảnh).";
                limitation = "Tín hiệu đáng ngờ chưa đủ để kết luận chắc chắn là lừa đảo nhưng không nên chuyển khoản khi chưa xác minh.";
                action = "Liên hệ trực tiếp nguồn công bố gốc hoặc kiểm tra thêm từ nhiều kênh báo chí chính thống.";
            }
            default -> {
                title = "Chưa xác minh: Ngoài kho dữ liệu chính thống";
                summary = "Không tìm thấy tài khoản hoặc chiến dịch trùng khớp trong kho dữ liệu đã xác minh và chưa thấy dấu hiệu đỏ rõ ràng.";
                limitation = "Hệ thống chỉ đối chiếu trên kho dữ liệu hiện có; trạng thái chưa xác minh không đồng nghĩa an toàn.";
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
                new AiAnalysisDto(aiStatus, retryable, ocrText, contextReasoning),
                new ObservabilityDto(layer1LatencyMs, totalLatencyMs, enableAi));
    }

    private void persistAuditLog(
            UUID scanId,
            String workingText,
            Evaluation eval,
            AiStatus aiStatus,
            int layer1LatencyMs,
            int totalLatencyMs) {
        List<String> maskedStks = eval.extractedAccounts().stream()
                .map(acc -> piiRedactionService.maskStk(acc.normalizedStk()))
                .distinct()
                .toList();
        List<String> flagNames = eval.flags().stream().map(Enum::name).toList();

        ScanAuditLog auditLog = ScanAuditLog.builder()
                .id(scanId)
                .redactedTextSnippet(piiRedactionService.redactSnippet(workingText, AUDIT_SNIPPET_MAX_LEN))
                .extractedStksMasked(maskedStks)
                .riskStatus(eval.riskStatus().name())
                .flags(flagNames)
                .matchedCampaignId(eval.match().hasMatch() ? eval.match().campaign().getId() : null)
                .aiStatus(aiStatus.name())
                .layer1LatencyMs(layer1LatencyMs)
                .totalLatencyMs(totalLatencyMs)
                .build();
        auditLogRepository.save(auditLog);
    }

    private List<MultipartFile> validateInputs(String text, String qrRawPayload, List<MultipartFile> images) {
        List<MultipartFile> validImages = images == null ? List.of()
                : images.stream().filter(f -> f != null && !f.isEmpty()).toList();

        boolean hasText = text != null && !text.isBlank();
        boolean hasQr = qrRawPayload != null && !qrRawPayload.isBlank();
        if (!hasText && !hasQr && validImages.isEmpty()) {
            throw new AppException(HttpStatus.BAD_REQUEST, "INVALID_INPUT",
                    "Vui lòng nhập văn bản, mã QR hoặc tải lên ít nhất 1 hình ảnh.");
        }
        if (hasText && text.length() > MAX_TEXT_LENGTH) {
            throw new AppException(HttpStatus.BAD_REQUEST, "INVALID_INPUT",
                    "Nội dung văn bản vượt quá giới hạn 12.000 ký tự.");
        }
        if (hasQr && qrRawPayload.length() > MAX_QR_PAYLOAD_LENGTH) {
            throw new AppException(HttpStatus.BAD_REQUEST, "INVALID_INPUT",
                    "Chuỗi mã QR vượt quá giới hạn 4.096 ký tự.");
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
            if (contentType != null && !ALLOWED_IMAGE_TYPES.contains(contentType.toLowerCase())) {
                throw new AppException(HttpStatus.BAD_REQUEST, "INVALID_IMAGE_TYPE",
                        "Chỉ hỗ trợ định dạng ảnh JPEG, PNG hoặc WebP.");
            }
        }
        return validImages;
    }

    private List<ExtractedAccountDto> deduplicateAccounts(
            List<ExtractedAccountDto> qrAccounts, List<ExtractedAccountDto> textAccounts) {
        Map<String, ExtractedAccountDto> map = new LinkedHashMap<>();
        for (ExtractedAccountDto acc : qrAccounts) {
            map.putIfAbsent(acc.source() + "|" + acc.bankBin() + "|" + acc.normalizedStk(), acc);
        }
        for (ExtractedAccountDto acc : textAccounts) {
            map.putIfAbsent(acc.source() + "|" + acc.bankBin() + "|" + acc.normalizedStk(), acc);
        }
        return List.copyOf(map.values());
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
            String lower = w.toLowerCase(java.util.Locale.ROOT);
            if (lower.contains("crc-16") || lower.contains("crc sai") || lower.contains("sai crc")) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasOcrUnavailableWarning(List<String> warnings) {
        for (String w : warnings) {
            if (w != null && w.toLowerCase(java.util.Locale.ROOT).contains("ocr chưa sẵn sàng")) {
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

    private static Set<String> findMentionedProtectedOrgIds(String normalizedText) {
        if (normalizedText == null || normalizedText.isBlank()) {
            return Set.of();
        }
        Set<String> orgIds = new LinkedHashSet<>();
        for (Map.Entry<String, String> entry : PROTECTED_ORG_KEYWORD_TO_ID.entrySet()) {
            if (normalizedText.contains(entry.getKey())) {
                orgIds.add(entry.getValue());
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
