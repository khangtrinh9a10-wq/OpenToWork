package com.donateguard.scan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.donateguard.campaign.CampaignDto.VerifiedAccountJson;
import com.donateguard.campaign.VerifiedCampaign;
import com.donateguard.common.PiiRedactionService;
import com.donateguard.common.exception.AppException;
import com.donateguard.report.ReportedClone;
import com.donateguard.report.ReportedCloneRepository;
import com.donateguard.scan.AiWorkerClient.AnalyzeAiResponse;
import com.donateguard.scan.AiWorkerClient.ExtractResponse;
import com.donateguard.scan.AiWorkerClient.ImageHashDto;
import com.donateguard.scan.AiWorkerClient.QrResultDto;
import com.donateguard.scan.AiWorkerClient.TextStkDto;
import com.donateguard.scan.CampaignCacheService.CacheSnapshot;
import com.donateguard.scan.ScanDto.ScanVerifyResponse;
import com.donateguard.scan.ScanEnums.AiStatus;
import com.donateguard.scan.ScanEnums.FlagCode;
import com.donateguard.scan.ScanEnums.RiskStatus;
import com.donateguard.whitelist.OfficialWhitelist;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;

class PolicyEngineAndMatcherTest {

    private AiWorkerClient aiWorkerClient;
    private CampaignCacheService cacheService;
    private ReportedCloneRepository reportedCloneRepository;
    private ScanAuditLogRepository auditLogRepository;
    private PolicyEngineService policyEngineService;

    private static final String YAGI_TEXT =
            "uy ban trung uong mat tran to quoc viet nam ban van dong cuu tro trung uong "
                    + "keu goi ung ho dong bao bi thiet hai do con bao so 3 yagi gay ra moi dong gop xin chuyen ve";

    @BeforeEach
    void setUp() {
        aiWorkerClient = mock(AiWorkerClient.class);
        cacheService = mock(CampaignCacheService.class);
        reportedCloneRepository = mock(ReportedCloneRepository.class);
        auditLogRepository = mock(ScanAuditLogRepository.class);

        OfficialWhitelist vcb = OfficialWhitelist.builder()
                .id(1L).organizationId("MTTQ_VN").organizationName("MTTQ Việt Nam")
                .bankBin("970436").bankName("Vietcombank").normalizedStk("0011001932418")
                .accountHolder("MTTQ").sourceUrl("https://mattran.org.vn")
                .verifiedAt(OffsetDateTime.now(ZoneOffset.UTC)).isActive(true)
                .build();
        OfficialWhitelist bidv = OfficialWhitelist.builder()
                .id(2L).organizationId("MTTQ_VN").organizationName("MTTQ Việt Nam")
                .bankBin("970418").bankName("BIDV").normalizedStk("1200979797")
                .accountHolder("MTTQ").sourceUrl("https://mattran.org.vn")
                .verifiedAt(OffsetDateTime.now(ZoneOffset.UTC)).isActive(true)
                .build();

        VerifiedCampaign campaign = VerifiedCampaign.builder()
                .id(10L).campaignCode("CAMP_2026_001").title("Cứu trợ bão số 3 (Yagi)")
                .normalizedContent(YAGI_TEXT)
                .sourceName("MTTQ").sourceUrl("https://mattran.org.vn")
                .verifiedAccounts(List.of(
                        new VerifiedAccountJson("970436", "Vietcombank", "0011001932418", "MTTQ"),
                        new VerifiedAccountJson("970418", "BIDV", "1200979797", "MTTQ")))
                .imagePhashes(List.of("000000000000000f"))
                .imageDhashes(List.of("00000000000000ff"))
                .verifiedAt(OffsetDateTime.now(ZoneOffset.UTC)).status("ACTIVE")
                .build();

        CacheSnapshot snapshot = CampaignCacheService.buildSnapshot(List.of(vcb, bidv), List.of(campaign));
        when(cacheService.getSnapshot()).thenReturn(snapshot);
        when(reportedCloneRepository.findByNormalizedStkInAndReviewStatus(anyList(), anyString()))
                .thenReturn(List.of());
        when(reportedCloneRepository.findCommunityFlaggedStks(anyList(), anyLong())).thenReturn(List.of());

        policyEngineService = new PolicyEngineService(
                aiWorkerClient,
                cacheService,
                new MatcherService(),
                reportedCloneRepository,
                auditLogRepository,
                new PiiRedactionService("test-salt"));
    }

    @Test
    void detectsAccountSwapAndShortCircuitsLayer2() {
        when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(new ExtractResponse(
                List.of(new QrResultDto("qr", true, "970422", "MB Bank", "0987654321", "QRIBFTTA", null)),
                List.of(),
                YAGI_TEXT,
                MatcherService.extractWord2Grams(YAGI_TEXT),
                List.of(),
                null,
                List.of()));

        ScanVerifyResponse res = policyEngineService.verify(YAGI_TEXT, null, List.of(), true);

        assertThat(res.riskStatus()).isEqualTo(RiskStatus.HIGH_RISK_ACCOUNT_SWAP);
        assertThat(res.flags()).contains(FlagCode.ACCOUNT_SWAP_DETECTED);
        assertThat(res.aiAnalysis().aiStatus()).isEqualTo(AiStatus.SKIPPED_DETERMINISTIC_HIT);
        assertThat(res.diffMatch()).isNotNull();
        assertThat(res.diffMatch().suspectAccounts()).hasSize(1);
        verify(aiWorkerClient, never()).analyzeAi(any(), anyBoolean(), anyList());
    }

    @Test
    void allowsDifferentAccountsFromSameOfficialOrganization() {
        when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(new ExtractResponse(
                List.of(new QrResultDto("qr", true, "970418", "BIDV", "1200979797", "QRIBFTTA", null)),
                List.of(new TextStkDto("970436", "Vietcombank", "0011001932418")),
                "ung ho mttq",
                List.of("ung ho", "ho mttq"),
                List.of(),
                null,
                List.of()));

        ScanVerifyResponse res = policyEngineService.verify("Ủng hộ MTTQ", null, List.of(), true);

        assertThat(res.riskStatus()).isEqualTo(RiskStatus.VERIFIED_OFFICIAL);
        assertThat(res.flags()).doesNotContain(FlagCode.QR_TEXT_ACCOUNT_MISMATCH);
        assertThat(res.aiAnalysis().aiStatus()).isEqualTo(AiStatus.SKIPPED_DETERMINISTIC_HIT);
    }

    @Test
    void flagsHighRiskWhenQrAndTextAccountsMismatchAcrossUnrelatedAccounts() {
        when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(new ExtractResponse(
                List.of(new QrResultDto("qr", true, "970422", "MB Bank", "9999888877", "QRIBFTTA", null)),
                List.of(new TextStkDto("970436", "Vietcombank", "1111222233")),
                "xin giup do hoan canh kho khan",
                List.of("xin giup", "giup do"),
                List.of(),
                null,
                List.of()));

        ScanVerifyResponse res = policyEngineService.verify("Xin giúp đỡ hoàn cảnh khó khăn", null, List.of(), true);

        assertThat(res.riskStatus()).isEqualTo(RiskStatus.HIGH_RISK);
        assertThat(res.flags()).contains(FlagCode.QR_TEXT_ACCOUNT_MISMATCH);
    }

    @Test
    void flagsHighRiskWhenStkIsConfirmedScam() {
        when(reportedCloneRepository.findByNormalizedStkInAndReviewStatus(anyList(), anyString()))
                .thenReturn(List.of(ReportedClone.builder()
                        .bankBin("970422").normalizedStk("5555666677").reviewStatus("CONFIRMED_SCAM").build()));
        when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(new ExtractResponse(
                List.of(),
                List.of(new TextStkDto("970422", "MB Bank", "5555666677")),
                "keu goi tu thien",
                List.of("keu goi"),
                List.of(),
                null,
                List.of()));

        ScanVerifyResponse res = policyEngineService.verify("Kêu gọi từ thiện 5555666677", null, List.of(), true);

        assertThat(res.riskStatus()).isEqualTo(RiskStatus.HIGH_RISK);
        assertThat(res.flags()).contains(FlagCode.CONFIRMED_SCAM_STK);
    }

    @Test
    void flagsSuspiciousOnImageMatchOnlyWithinHammingThreshold() {
        when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(new ExtractResponse(
                List.of(),
                List.of(),
                "",
                List.of(),
                List.of(new ImageHashDto(0, "000000000000000e", "00000000000000fe")),
                null,
                List.of()));

        MockMultipartFile img = new MockMultipartFile("images", "a.jpg", "image/jpeg", new byte[] {1, 2, 3});
        ScanVerifyResponse res = policyEngineService.verify(null, null, List.of(img), false);

        assertThat(res.riskStatus()).isEqualTo(RiskStatus.SUSPICIOUS);
        assertThat(res.flags()).contains(FlagCode.IMAGE_MATCH_ONLY);
        assertThat(res.diffMatch().imageMinHamming()).isEqualTo(1);
        assertThat(res.aiAnalysis().aiStatus()).isEqualTo(AiStatus.DISABLED);
    }

    @Test
    void degradesGracefullyWhenLayer2AiIsUnavailable() {
        when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(new ExtractResponse(
                List.of(),
                List.of(new TextStkDto("970422", "MB Bank", "4444555566")),
                "xin giup do gia dinh kho khan o tinh xa",
                List.of("xin giup", "giup do"),
                List.of(),
                null,
                List.of()));
        when(aiWorkerClient.analyzeAi(any(), anyBoolean(), anyList()))
                .thenReturn(AnalyzeAiResponse.unavailable());

        ScanVerifyResponse res = policyEngineService.verify(
                "Xin giúp đỡ gia đình khó khăn 4444555566 SĐT 0912345678", null, List.of(), true);

        assertThat(res.riskStatus()).isEqualTo(RiskStatus.UNVERIFIED);
        assertThat(res.aiAnalysis().aiStatus()).isEqualTo(AiStatus.UNAVAILABLE);
        assertThat(res.aiAnalysis().retryable()).isTrue();
    }

    @Test
    void pass2OcrFallbackCatchesScreenshotAccountSwap() {
        MockMultipartFile img = new MockMultipartFile("images", "shot.png", "image/png", new byte[] {1, 2, 3});
        when(aiWorkerClient.extract(any(), any(), anyList()))
                .thenReturn(new ExtractResponse(List.of(), List.of(), "", List.of(), List.of(), null, List.of()))
                .thenReturn(new ExtractResponse(
                        List.of(),
                        List.of(new TextStkDto("970422", "MB Bank", "8888777766")),
                        YAGI_TEXT,
                        MatcherService.extractWord2Grams(YAGI_TEXT),
                        List.of(),
                        YAGI_TEXT,
                        List.of()));
        when(aiWorkerClient.analyzeAi(any(), anyBoolean(), anyList())).thenReturn(
                new AnalyzeAiResponse("COMPLETED", YAGI_TEXT + " STK 8888777766", false, null, null));

        ScanVerifyResponse res = policyEngineService.verify(null, null, List.of(img), true);

        assertThat(res.riskStatus()).isEqualTo(RiskStatus.HIGH_RISK_ACCOUNT_SWAP);
        assertThat(res.flags()).contains(FlagCode.ACCOUNT_SWAP_DETECTED, FlagCode.OCR_FALLBACK_USED);
    }

    @Test
    void skipsPass2ForQrOnlyUnverifiedScanWithoutText() {
        when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(new ExtractResponse(
                List.of(new QrResultDto("qr", true, "970422", "MB Bank", "4444555566", "QRIBFTTA", null)),
                List.of(),
                "",
                List.of(),
                List.of(),
                null,
                List.of()));

        ScanVerifyResponse res = policyEngineService.verify(null, "000201010211...", List.of(), true);

        assertThat(res.riskStatus()).isEqualTo(RiskStatus.UNVERIFIED);
        assertThat(res.aiAnalysis().aiStatus()).isEqualTo(AiStatus.SKIPPED_DETERMINISTIC_HIT);
        verify(aiWorkerClient, never()).analyzeAi(any(), anyBoolean(), anyList());
    }

    @Test
    void keepsLayer1ResultWhenPass2OcrReExtractFails() {
        MockMultipartFile img = new MockMultipartFile("images", "shot.png", "image/png", new byte[] {1, 2, 3});
        when(aiWorkerClient.extract(any(), any(), anyList()))
                .thenReturn(new ExtractResponse(List.of(), List.of(), "", List.of(), List.of(), null, List.of()))
                .thenThrow(new AppException(HttpStatus.SERVICE_UNAVAILABLE, "AI_WORKER_UNAVAILABLE", "timeout", true));
        when(aiWorkerClient.analyzeAi(any(), anyBoolean(), anyList())).thenReturn(
                new AnalyzeAiResponse("COMPLETED", "Nội dung OCR", false, null, null));

        ScanVerifyResponse res = policyEngineService.verify(null, null, List.of(img), true);

        assertThat(res.riskStatus()).isEqualTo(RiskStatus.UNVERIFIED);
        assertThat(res.aiAnalysis().aiStatus()).isEqualTo(AiStatus.UNAVAILABLE);
        assertThat(res.aiAnalysis().retryable()).isTrue();
    }

    @Test
    void returnsVerdictEvenWhenAuditLogPersistenceFails() {
        when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(new ExtractResponse(
                List.of(),
                List.of(new TextStkDto("970436", "Vietcombank", "0011001932418")),
                "ung ho mttq",
                List.of("ung ho"),
                List.of(),
                null,
                List.of()));
        when(auditLogRepository.save(any())).thenThrow(new RuntimeException("db timeout"));

        ScanVerifyResponse res = policyEngineService.verify("Ủng hộ MTTQ 0011001932418", null, List.of(), true);

        assertThat(res.riskStatus()).isEqualTo(RiskStatus.VERIFIED_OFFICIAL);
    }

    @Test
    void flagsOrgImpersonationAndCommunityFlaggedBranches() {
        when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(new ExtractResponse(
                List.of(),
                List.of(new TextStkDto("970422", "MB Bank", "7777888899")),
                "mttq keu goi chuyen khoan ung ho stk 7777888899",
                List.of("mttq keu"),
                List.of(),
                null,
                List.of()));

        ScanVerifyResponse impersonation = policyEngineService.verify(
                "MTTQ kêu gọi chuyển khoản ủng hộ STK 7777888899", null, List.of(), true);
        assertThat(impersonation.riskStatus()).isEqualTo(RiskStatus.HIGH_RISK);
        assertThat(impersonation.flags()).contains(FlagCode.ORG_IMPERSONATION);

        when(reportedCloneRepository.findCommunityFlaggedStks(anyList(), anyLong()))
                .thenReturn(List.of("6666777788"));
        when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(new ExtractResponse(
                List.of(),
                List.of(new TextStkDto("970422", "MB Bank", "6666777788")),
                "xin giup do hoan canh kho khan",
                List.of("xin giup"),
                List.of(),
                null,
                List.of()));

        ScanVerifyResponse community = policyEngineService.verify(
                "Xin giúp đỡ hoàn cảnh khó khăn STK 6666777788", null, List.of(), false);
        assertThat(community.riskStatus()).isEqualTo(RiskStatus.SUSPICIOUS);
        assertThat(community.flags()).contains(FlagCode.COMMUNITY_FLAGGED);
    }

    @Test
    void addsOcrFallbackFlagWhenPass1WorkerExtractsOcrText() {
        MockMultipartFile img = new MockMultipartFile("images", "shot.png", "image/png", new byte[] {1, 2, 3});
        when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(new ExtractResponse(
                List.of(),
                List.of(new TextStkDto("970436", "Vietcombank", "0011001932418")),
                "ung ho mttq",
                List.of("ung ho"),
                List.of(),
                "Ủng hộ MTTQ 0011001932418",
                List.of()));

        ScanVerifyResponse res = policyEngineService.verify(null, null, List.of(img), true);

        assertThat(res.riskStatus()).isEqualTo(RiskStatus.VERIFIED_OFFICIAL);
        assertThat(res.flags()).contains(FlagCode.OCR_FALLBACK_USED);
    }
}
