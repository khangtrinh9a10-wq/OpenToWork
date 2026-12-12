package com.donateguard.report;

import com.donateguard.campaign.VerifiedCampaignRepository;
import com.donateguard.common.PiiRedactionService;
import com.donateguard.common.exception.AppException;
import com.donateguard.report.ReportDto.CreateReportRequest;
import com.donateguard.report.ReportDto.ReportResponse;
import com.donateguard.scan.CampaignCacheService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class ReportService {

    private final ReportedCloneRepository reportedCloneRepository;
    private final CampaignCacheService campaignCacheService;
    private final VerifiedCampaignRepository campaignRepository;
    private final PiiRedactionService piiRedactionService;

    @Transactional
    public ReportResponse createReport(CreateReportRequest request, String clientIp) {
        String normalizedStk = piiRedactionService.normalizeStk(request.normalizedStk());
        if (normalizedStk.length() < 4) {
            throw new AppException(HttpStatus.BAD_REQUEST, "INVALID_INPUT",
                    "Số tài khoản không hợp lệ (cần tối thiểu 4 chữ số).");
        }
        String normalizedBin = request.bankBin() == null || request.bankBin().isBlank()
                ? null
                : request.bankBin().trim();

        // Anti-Data-Poisoning: official whitelists and verified campaigns are immune to community flags
        var snapshot = campaignCacheService.getSnapshot();
        if (snapshot.matchesOfficialAccount(normalizedBin, normalizedStk)
                || (normalizedBin == null && snapshot.matchesOfficialStkOnly(normalizedStk))) {
            throw new AppException(HttpStatus.CONFLICT, "PROTECTED_OFFICIAL_ACCOUNT",
                    "Số tài khoản này thuộc danh sách tổ chức/chiến dịch chính thống và không thể bị gắn cờ báo cáo.");
        }

        if (request.matchedCampaignId() != null
                && !campaignRepository.existsById(request.matchedCampaignId())) {
            throw new AppException(HttpStatus.BAD_REQUEST, "CAMPAIGN_NOT_FOUND",
                    "Chiến dịch liên kết không tồn tại.");
        }

        ReportedClone entity = ReportedClone.builder()
                .bankBin(normalizedBin)
                .normalizedStk(normalizedStk)
                .suspectUrl(request.suspectUrl() == null || request.suspectUrl().isBlank()
                        ? null
                        : request.suspectUrl().trim())
                .reason(piiRedactionService.redact(request.reason().trim()))
                .reporterIpHash(piiRedactionService.hashIp(clientIp))
                .matchedCampaignId(request.matchedCampaignId())
                .reviewStatus("PENDING_REVIEW")
                .build();

        ReportedClone saved = reportedCloneRepository.save(entity);
        return new ReportResponse(
                saved.getId(),
                saved.getReviewStatus(),
                "Đã ghi nhận báo cáo vào hàng đợi kiểm duyệt cộng đồng.",
                saved.getCreatedAt());
    }
}
