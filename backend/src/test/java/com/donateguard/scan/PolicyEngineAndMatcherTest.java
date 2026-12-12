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
    void pass1OcrCatchesScreenshotAccountSwapWithoutRunningPass2Ocr() {
        MockMultipartFile img = new MockMultipartFile("images", "shot.png", "image/png", new byte[] {1, 2, 3});
        when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(new ExtractResponse(
                List.of(),
                List.of(new TextStkDto("970422", "MB Bank", "8888777766")),
                YAGI_TEXT,
                MatcherService.extractWord2Grams(YAGI_TEXT),
                List.of(),
                YAGI_TEXT + " STK 8888777766",
                List.of()));

        ScanVerifyResponse res = policyEngineService.verify(null, null, List.of(img), true);

        assertThat(res.riskStatus()).isEqualTo(RiskStatus.HIGH_RISK_ACCOUNT_SWAP);
        assertThat(res.flags()).contains(FlagCode.ACCOUNT_SWAP_DETECTED, FlagCode.OCR_FALLBACK_USED);
        verify(aiWorkerClient, never()).analyzeAi(any(), anyBoolean(), anyList());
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
    void flagsAiContextContradictionWithoutReRunningOcrOnPass2() {
        MockMultipartFile img = new MockMultipartFile("images", "shot.png", "image/png", new byte[] {1, 2, 3});
        when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(new ExtractResponse(
                List.of(),
                List.of(new TextStkDto("970422", "MB Bank", "4444555566")),
                "ung ho hoan canh kho khan",
                List.of("ung ho"),
                List.of(),
                "Nội dung OCR ủng hộ cá nhân 4444555566",
                List.of()));
        when(aiWorkerClient.analyzeAi(any(), anyBoolean(), anyList())).thenReturn(
                new AnalyzeAiResponse("COMPLETED", null, true, "Ngữ cảnh không khớp chứng từ", null));

        ScanVerifyResponse res = policyEngineService.verify(null, null, List.of(img), true);

        assertThat(res.riskStatus()).isEqualTo(RiskStatus.SUSPICIOUS);
        assertThat(res.flags()).contains(FlagCode.AI_CONTEXT_CONTRADICTION, FlagCode.OCR_FALLBACK_USED);
        verify(aiWorkerClient).analyzeAi(any(), org.mockito.ArgumentMatchers.eq(false), org.mockito.ArgumentMatchers.eq(List.of()));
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

    @Test
    void sample3WithUnlistedImageAccountNeverVerifiesAndDoesNotRunDoubleOcr() {
        String sample3 = "Hưởng ứng chương trình 65 năm nghĩa tình Việt Nam – Cuba do Hội Chữ thập đỏ Việt Nam "
                + "phát động. Ủng hộ trực tiếp qua Ngân hàng Quân đội (MB Bank), số tài khoản 2022.";
        String cubaContent = "hoi chu thap do viet nam phat dong chuong trinh van dong ung ho nhan dan cuba "
                + "nhan ky niem 65 nam nghia tinh viet nam cuba tiep nhan dong gop qua tai khoan thien nguyen 2022 tai mb bank";
        VerifiedCampaign cubaCamp = VerifiedCampaign.builder()
                .id(20L).campaignCode("CAMP_2026_002")
                .title("65 năm nghĩa tình Việt Nam – Cuba")
                .normalizedContent(cubaContent)
                .sourceName("Hội Chữ thập đỏ Việt Nam")
                .sourceUrl("https://redcross.org.vn/cuba")
                .verifiedAccounts(List.of(new VerifiedAccountJson("970422", "MB Bank", "2022", "REDCROSS")))
                .verifiedAt(OffsetDateTime.now(ZoneOffset.UTC)).status("CLOSED")
                .build();
        OfficialWhitelist cubaWl = OfficialWhitelist.builder()
                .id(3L).organizationId("REDCROSS_VN").organizationName("Hội Chữ thập đỏ Việt Nam")
                .bankBin("970422").bankName("MB Bank").normalizedStk("2022")
                .accountHolder("REDCROSS").sourceUrl("https://redcross.org.vn/cuba")
                .verifiedAt(OffsetDateTime.now(ZoneOffset.UTC)).isActive(true)
                .build();
        when(cacheService.getSnapshot()).thenReturn(
                CampaignCacheService.buildSnapshot(List.of(cubaWl), List.of(cubaCamp)));

        MockMultipartFile img = new MockMultipartFile("images", "banner.png", "image/png", new byte[] {1, 2, 3});
        when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(new ExtractResponse(
                List.of(),
                List.of(
                        new TextStkDto("970422", "MB", "2022"),
                        new TextStkDto("970422", "MB", "0000000002")),
                cubaContent + " stk 0000000002 mb",
                MatcherService.extractWord2Grams(cubaContent),
                List.of(),
                "STK: 0000000002 - MB",
                List.of("Ảnh 1: Không đọc được QR. Thử tải ảnh rõ hơn hoặc dán STK vào ô văn bản.")));

        for (boolean enableAi : new boolean[] {true, false}) {
            ScanVerifyResponse res = policyEngineService.verify(sample3, null, List.of(img), enableAi);
            assertThat(res.riskStatus()).isEqualTo(RiskStatus.HIGH_RISK_ACCOUNT_SWAP);
            assertThat(res.extractedAccounts()).hasSize(2);
            assertThat(res.flags()).contains(FlagCode.ACCOUNT_SWAP_DETECTED, FlagCode.OCR_FALLBACK_USED);
        }
        verify(aiWorkerClient, never()).analyzeAi(any(), anyBoolean(), anyList());

        // Short caption + image with extra unverified STK must stay UNVERIFIED and analyzeAi must NOT re-run OCR
        when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(new ExtractResponse(
                List.of(),
                List.of(
                        new TextStkDto("970422", "MB", "2022"),
                        new TextStkDto("970422", "MB", "0000000002")),
                "stk 2022 mb stk 0000000002 mb",
                List.of("stk 2022", "2022 mb"),
                List.of(),
                "STK: 0000000002 - MB",
                List.of("Ảnh 1: Không đọc được QR.")));
        when(aiWorkerClient.analyzeAi(any(), anyBoolean(), anyList()))
                .thenReturn(new AnalyzeAiResponse("COMPLETED", null, false, null, null));

        ScanVerifyResponse shortRes = policyEngineService.verify("STK 2022 MB", null, List.of(img), true);
        assertThat(shortRes.riskStatus()).isEqualTo(RiskStatus.UNVERIFIED);
        assertThat(shortRes.extractedAccounts()).hasSize(2);
        verify(aiWorkerClient).analyzeAi(any(), org.mockito.ArgumentMatchers.eq(false), org.mockito.ArgumentMatchers.eq(List.of()));

        // OCR failure warning while image is present must block VERIFIED_OFFICIAL
        when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(new ExtractResponse(
                List.of(),
                List.of(new TextStkDto("970422", "MB", "2022")),
                cubaContent,
                MatcherService.extractWord2Grams(cubaContent),
                List.of(),
                null,
                List.of("Ảnh 1: OCR chưa sẵn sàng.", "Ảnh 1: Không đọc được QR.")));
        ScanVerifyResponse ocrFailRes = policyEngineService.verify(sample3, null, List.of(img), false);
        assertThat(ocrFailRes.riskStatus()).isEqualTo(RiskStatus.SUSPICIOUS);
        assertThat(ocrFailRes.warnings()).anyMatch(w -> w.contains("OCR chưa sẵn sàng"));

        // Counter-example: image with no STK (plain photo, no OCR error) still allows VERIFIED_OFFICIAL
        when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(new ExtractResponse(
                List.of(),
                List.of(new TextStkDto("970422", "MB", "2022")),
                cubaContent,
                MatcherService.extractWord2Grams(cubaContent),
                List.of(),
                null,
                List.of("Ảnh 1: Không đọc được QR. Thử tải ảnh rõ hơn hoặc dán STK vào ô văn bản.")));
        ScanVerifyResponse plainImgOk = policyEngineService.verify(sample3, null, List.of(img), false);
        assertThat(plainImgOk.riskStatus()).isEqualTo(RiskStatus.VERIFIED_OFFICIAL);
        assertThat(plainImgOk.warnings()).noneMatch(w -> w.contains("Không đọc được QR"));
    }

    @Test
    void flagsBadQrCrcFromWarningsAndDetectsExtraMismatchedMultiQr() {
        // 1) Worker omits bad-CRC QR from qr_results and reports CRC-16 in warnings
        when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(new ExtractResponse(
                List.of(),
                List.of(new TextStkDto("970436", "Vietcombank", "0011001932418")),
                "ung ho mttq",
                List.of("ung ho"),
                List.of(),
                null,
                List.of("CRC-16 sai hoặc thiếu. Hãy kiểm tra lại ảnh QR.")));

        for (boolean enableAi : new boolean[] {true, false}) {
            ScanVerifyResponse badCrc = policyEngineService.verify(
                    "Ủng hộ MTTQ STK 0011001932418", "000201...6304DEAD", List.of(), enableAi);
            assertThat(badCrc.riskStatus()).isEqualTo(RiskStatus.SUSPICIOUS);
            assertThat(badCrc.flags()).contains(FlagCode.QR_CRC_INVALID);
            assertThat(badCrc.warnings()).anyMatch(w -> w.contains("CRC-16"));
            assertThat(badCrc.extractedAccounts())
                    .noneMatch(acc -> "QR".equals(acc.source()));
        }

        // 2) If worker ever sends crcValid=false in qr_results, still flag QR_CRC_INVALID and withhold account
        when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(new ExtractResponse(
                List.of(new QrResultDto("bad", false, "970422", "MB", "0000000001", "QRIBFTTA", null)),
                List.of(new TextStkDto("970436", "Vietcombank", "0011001932418")),
                "ung ho mttq",
                List.of("ung ho"),
                List.of(),
                null,
                List.of()));
        ScanVerifyResponse dtoBadCrc = policyEngineService.verify(
                "Ủng hộ MTTQ STK 0011001932418", null, List.of(), false);
        assertThat(dtoBadCrc.riskStatus()).isEqualTo(RiskStatus.SUSPICIOUS);
        assertThat(dtoBadCrc.flags()).contains(FlagCode.QR_CRC_INVALID);
        assertThat(dtoBadCrc.extractedAccounts())
                .noneMatch(acc -> "0000000001".equals(acc.normalizedStk()));

        // 3) Typed text has MB 0000000001, two QRs have MB 0000000001 and MB 0000000002 -> HIGH_RISK mismatch
        when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(new ExtractResponse(
                List.of(
                        new QrResultDto("q1", true, "970422", "MB", "0000000001", "QRIBFTTA", null),
                        new QrResultDto("q2", true, "970422", "MB", "0000000002", "QRIBFTTA", null)),
                List.of(new TextStkDto("970422", "MB", "0000000001")),
                "stk 0000000001 mb",
                List.of("stk 0000000001"),
                List.of(),
                null,
                List.of()));
        ScanVerifyResponse multiQrMismatch = policyEngineService.verify(
                "STK 0000000001 MB", null, List.of(), false);
        assertThat(multiQrMismatch.riskStatus()).isEqualTo(RiskStatus.HIGH_RISK);
        assertThat(multiQrMismatch.flags()).contains(FlagCode.QR_TEXT_ACCOUNT_MISMATCH);

        // 4) Counter-example: typed text has VCB 0011001932418, QRs have VCB + BIDV from same MTTQ org -> VERIFIED_OFFICIAL
        when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(new ExtractResponse(
                List.of(
                        new QrResultDto("q1", true, "970436", "Vietcombank", "0011001932418", "QRIBFTTA", null),
                        new QrResultDto("q2", true, "970418", "BIDV", "1200979797", "QRIBFTTA", null)),
                List.of(new TextStkDto("970436", "Vietcombank", "0011001932418")),
                "ung ho mttq",
                List.of("ung ho"),
                List.of(),
                null,
                List.of()));
        ScanVerifyResponse multiQrSameOrg = policyEngineService.verify(
                "Ủng hộ MTTQ STK 0011001932418", null, List.of(), false);
        assertThat(multiQrSameOrg.riskStatus()).isEqualTo(RiskStatus.VERIFIED_OFFICIAL);
        assertThat(multiQrSameOrg.flags()).doesNotContain(FlagCode.QR_TEXT_ACCOUNT_MISMATCH);

        // 5) Counter-example: image-only partial OCR (no typed text) with 2 QRs must NOT falsely trigger mismatch
        MockMultipartFile img = new MockMultipartFile("images", "multi.png", "image/png", new byte[] {1, 2, 3});
        when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(new ExtractResponse(
                List.of(
                        new QrResultDto("q1", true, "970422", "MB", "0000000001", "QRIBFTTA", null),
                        new QrResultDto("q2", true, "970422", "MB", "0000000002", "QRIBFTTA", null)),
                List.of(new TextStkDto("970422", "MB", "0000000001")),
                "stk 0000000001 mb",
                List.of("stk 0000000001"),
                List.of(),
                "STK 0000000001 MB",
                List.of()));
        ScanVerifyResponse partialOcr = policyEngineService.verify(null, null, List.of(img), false);
        assertThat(partialOcr.riskStatus()).isEqualTo(RiskStatus.UNVERIFIED);
        assertThat(partialOcr.flags()).doesNotContain(FlagCode.QR_TEXT_ACCOUNT_MISMATCH);
    }

    @Test
    void separatesIncompleteSeedFromOrgImpersonation() {
        // Notice mentioning MTTQ + solicitation with 2 whitelisted MTTQ accounts AND 2 unseeded accounts
        // (like chinhphu_3.jpg): must NOT falsely fire ORG_IMPERSONATION -> UNVERIFIED
        MockMultipartFile img = new MockMultipartFile("images", "chinhphu_3.jpg", "image/jpeg", new byte[] {1, 2, 3});
        when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(new ExtractResponse(
                List.of(
                        new QrResultDto("q1", true, "970436", "Vietcombank", "0011001932418", "QRIBFTTA", null),
                        new QrResultDto("q2", true, "970418", "BIDV", "1200979797", "QRIBFTTA", null),
                        new QrResultDto("q3", true, "970436", "Vietcombank", "0011001932999", "QRIBFTTA", null),
                        new QrResultDto("q4", true, "970415", "VietinBank", "110602391111", "QRIBFTTA", null)),
                List.of(
                        new TextStkDto("970436", "Vietcombank", "0011001932418"),
                        new TextStkDto("970436", "Vietcombank", "0011001932999"),
                        new TextStkDto("970415", "VietinBank", "110602391111")),
                "ban cuu tro trung uong mttq tiep nhan ung ho chuyen khoan",
                List.of("ban cuu", "cuu tro"),
                List.of(),
                "Ban Cứu trợ Trung ương MTTQ tiếp nhận ủng hộ",
                List.of()));

        ScanVerifyResponse partialSeed = policyEngineService.verify(null, null, List.of(img), false);
        assertThat(partialSeed.riskStatus()).isEqualTo(RiskStatus.UNVERIFIED);
        assertThat(partialSeed.flags()).doesNotContain(FlagCode.ORG_IMPERSONATION);
        assertThat(partialSeed.extractedAccounts().stream().filter(a -> a.isVerified()).map(a -> a.normalizedStk()).distinct().count()).isGreaterThanOrEqualTo(2);
        assertThat(partialSeed.extractedAccounts().stream().filter(a -> !a.isVerified()).map(a -> a.normalizedStk()).distinct()).containsExactlyInAnyOrder("0011001932999", "110602391111");

        // Counter-example: MTTQ solicitation with ONLY unwhitelisted account must still fire ORG_IMPERSONATION
        when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(new ExtractResponse(
                List.of(),
                List.of(new TextStkDto("970422", "MB", "0999888777")),
                "ban cuu tro trung uong mttq keu goi chuyen khoan ung ho stk 0999888777",
                List.of("ban cuu", "cuu tro"),
                List.of(),
                null,
                List.of()));
        ScanVerifyResponse impersonation = policyEngineService.verify(
                "MTTQ kêu gọi chuyển khoản ủng hộ STK 0999888777", null, List.of(), false);
        assertThat(impersonation.riskStatus()).isEqualTo(RiskStatus.HIGH_RISK);
        assertThat(impersonation.flags()).contains(FlagCode.ORG_IMPERSONATION);
    }

    @Test
    void rejectsMissingBankBinVerificationWithoutFalseAccountSwap() {
        // 1) "STK 2022" without bank -> MUST NOT verify (UNVERIFIED, isVerified=false, bankBin=null)
        OfficialWhitelist hopeVcb = OfficialWhitelist.builder()
                .id(4L).organizationId("HOPE_VN").organizationName("Quỹ Hy vọng")
                .bankBin("970436").bankName("Vietcombank").normalizedStk("0011007300602")
                .accountHolder("QUY HY VONG").sourceUrl("https://quyhyvong.com/ung-ho")
                .verifiedAt(OffsetDateTime.now(ZoneOffset.UTC)).isActive(true)
                .build();
        OfficialWhitelist rcMb = OfficialWhitelist.builder()
                .id(5L).organizationId("REDCROSS_VN").organizationName("Hội Chữ thập đỏ Việt Nam")
                .bankBin("970422").bankName("MB Bank").normalizedStk("2022")
                .accountHolder("HOI CHU THAP DO VIET NAM").sourceUrl("https://redcross.org.vn/cuba")
                .verifiedAt(OffsetDateTime.now(ZoneOffset.UTC)).isActive(true)
                .build();
        when(cacheService.getSnapshot()).thenReturn(
                CampaignCacheService.buildSnapshot(
                        List.of(hopeVcb, rcMb),
                        List.of(VerifiedCampaign.builder()
                                .id(10L).campaignCode("CAMP_2026_001").title("Yagi")
                                .normalizedContent(YAGI_TEXT).sourceName("MTTQ")
                                .sourceUrl("https://mattran.org.vn")
                                .verifiedAccounts(List.of(
                                        new VerifiedAccountJson("970436", "Vietcombank", "0011001932418", "MTTQ")))
                                .verifiedAt(OffsetDateTime.now(ZoneOffset.UTC)).status("ACTIVE")
                                .build())));

        for (String stk : List.of("2022", "0011007300602")) {
            when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(new ExtractResponse(
                    List.of(),
                    List.of(new TextStkDto(null, null, stk)),
                    "stk " + stk,
                    List.of("stk " + stk),
                    List.of(),
                    null,
                    List.of()));

            ScanVerifyResponse res = policyEngineService.verify("STK " + stk, null, List.of(), false);
            assertThat(res.riskStatus()).isEqualTo(RiskStatus.UNVERIFIED);
            assertThat(res.extractedAccounts()).hasSize(1);
            assertThat(res.extractedAccounts().getFirst().bankBin()).isNull();
            assertThat(res.extractedAccounts().getFirst().isVerified()).isFalse();
            assertThat(res.warnings()).anyMatch(w -> w.toLowerCase().contains("ngân hàng"));
        }

        // 2) Campaign-matching text + missing BIN on campaign's STK -> UNVERIFIED (NEVER VERIFIED_OFFICIAL and NEVER ACCOUNT_SWAP)
        when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(new ExtractResponse(
                List.of(),
                List.of(new TextStkDto(null, null, "0011001932418")),
                YAGI_TEXT,
                MatcherService.extractWord2Grams(YAGI_TEXT),
                List.of(),
                null,
                List.of()));
        ScanVerifyResponse yagiMissingBin = policyEngineService.verify(
                YAGI_TEXT + " STK 0011001932418", null, List.of(), false);
        assertThat(yagiMissingBin.riskStatus()).isEqualTo(RiskStatus.UNVERIFIED);
        assertThat(yagiMissingBin.flags()).doesNotContain(FlagCode.ACCOUNT_SWAP_DETECTED);
        assertThat(yagiMissingBin.extractedAccounts().getFirst().isVerified()).isFalse();

        // 3) Same STK with WRONG BIN -> SUSPICIOUS + bank mismatch warning
        when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(new ExtractResponse(
                List.of(),
                List.of(new TextStkDto("970422", "MB", "0011007300602")),
                "stk 0011007300602 mb",
                List.of("stk 0011007300602"),
                List.of(),
                null,
                List.of()));
        ScanVerifyResponse wrongBin = policyEngineService.verify("STK 0011007300602 MB", null, List.of(), false);
        assertThat(wrongBin.riskStatus()).isEqualTo(RiskStatus.SUSPICIOUS);
        assertThat(wrongBin.extractedAccounts().getFirst().isVerified()).isFalse();
        assertThat(wrongBin.warnings()).anyMatch(w -> w.toLowerCase().contains("khác mã ngân hàng"));

        // 4) Valid QR + text missing BIN on same STK -> QR verified, TEXT unverified, NEVER copies BIN into text/OCR, NOT VERIFIED_OFFICIAL
        when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(new ExtractResponse(
                List.of(new QrResultDto("qr", true, "970422", "MB", "2022", "QRIBFTTA", null)),
                List.of(new TextStkDto(null, null, "2022")),
                "stk 2022",
                List.of("stk 2022"),
                List.of(),
                null,
                List.of()));
        ScanVerifyResponse qrWithMissingTextBin = policyEngineService.verify("STK 2022", null, List.of(), false);
        assertThat(qrWithMissingTextBin.riskStatus()).isEqualTo(RiskStatus.UNVERIFIED);
        assertThat(qrWithMissingTextBin.flags()).doesNotContain(FlagCode.QR_TEXT_ACCOUNT_MISMATCH);
        assertThat(qrWithMissingTextBin.extractedAccounts().stream()
                .filter(a -> "QR".equals(a.source())).findFirst().orElseThrow().isVerified()).isTrue();
        var txtRow = qrWithMissingTextBin.extractedAccounts().stream()
                .filter(a -> "TEXT".equals(a.source())).findFirst().orElseThrow();
        assertThat(txtRow.bankBin()).isNull();
        assertThat(txtRow.isVerified()).isFalse();
    }

    @Test
    void detectsWrongMentionedOrganizationAndBidirectionalQrTextMismatch() {
        OfficialWhitelist mttqVcb = OfficialWhitelist.builder()
                .id(1L).organizationId("MTTQ_VN").organizationName("Ủy ban Trung ương MTTQ Việt Nam")
                .bankBin("970436").bankName("Vietcombank").normalizedStk("0011001932418")
                .accountHolder("MTTQ").sourceUrl("https://mattran.org.vn")
                .verifiedAt(OffsetDateTime.now(ZoneOffset.UTC)).isActive(true)
                .build();
        OfficialWhitelist rcMb = OfficialWhitelist.builder()
                .id(2L).organizationId("REDCROSS_VN").organizationName("Hội Chữ thập đỏ Việt Nam")
                .bankBin("970422").bankName("MB Bank").normalizedStk("2022")
                .accountHolder("HOI CHU THAP DO VIET NAM").sourceUrl("https://redcross.org.vn")
                .verifiedAt(OffsetDateTime.now(ZoneOffset.UTC)).isActive(true)
                .build();
        OfficialWhitelist hopeVcb = OfficialWhitelist.builder()
                .id(3L).organizationId("HOPE_VN").organizationName("Quỹ Hy vọng")
                .bankBin("970436").bankName("Vietcombank").normalizedStk("0011007300602")
                .accountHolder("QUY HY VONG").sourceUrl("https://quyhyvong.com/ung-ho")
                .verifiedAt(OffsetDateTime.now(ZoneOffset.UTC)).isActive(true)
                .build();
        when(cacheService.getSnapshot()).thenReturn(
                CampaignCacheService.buildSnapshot(List.of(mttqVcb, rcMb, hopeVcb), List.of()));

        MockMultipartFile img = new MockMultipartFile("images", "hope_qr.png", "image/png", new byte[] {1, 2, 3});
        for (String caption : List.of(
                "Mời ủng hộ MTTQ Việt Nam",
                "Xin mời ủng hộ Hội Chữ thập đỏ Việt Nam")) {
            when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(new ExtractResponse(
                    List.of(new QrResultDto("qr", true, "970436", "Vietcombank", "0011007300602", "QRIBFTTA", null)),
                    List.of(),
                    MatcherService.normalizeText(caption),
                    MatcherService.extractWord2Grams(caption),
                    List.of(),
                    null,
                    List.of()));

            ScanVerifyResponse mismatchOrg = policyEngineService.verify(caption, null, List.of(img), false);
            assertThat(mismatchOrg.riskStatus()).isEqualTo(RiskStatus.SUSPICIOUS);
            assertThat(mismatchOrg.flags()).doesNotContain(FlagCode.CONFIRMED_SCAM_STK);
            assertThat(mismatchOrg.warnings()).anyMatch(w -> w.toLowerCase().contains("tổ chức"));
        }

        // Real E2E reproduction: Hope QR poster's own OCR contains "QUY HY VONG" while user caption solicits MTTQ_VN
        String realHopeOcr = "IETQR\nnapas 247\nVietcombank\nTên ch TK: QUY HY VONG\nS TK: 001****602";
        when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(new ExtractResponse(
                List.of(new QrResultDto("qr", true, "970436", "Vietcombank", "0011007300602", "QRIBFTTA", null)),
                List.of(),
                List.of(),
                List.of(),
                MatcherService.normalizeText("Mời ủng hộ MTTQ Việt Nam " + realHopeOcr),
                MatcherService.extractWord2Grams("Mời ủng hộ MTTQ Việt Nam " + realHopeOcr),
                List.of(),
                realHopeOcr,
                List.of()));
        ScanVerifyResponse mismatchWithPosterOcr = policyEngineService.verify(
                "Mời ủng hộ MTTQ Việt Nam", null, List.of(img), false);
        assertThat(mismatchWithPosterOcr.riskStatus()).isEqualTo(RiskStatus.SUSPICIOUS);
        assertThat(mismatchWithPosterOcr.warnings()).anyMatch(w -> w.toLowerCase().contains("tổ chức"));

        // Caption mentions MTTQ + Hope VCB in text too -> still SUSPICIOUS, not VERIFIED_OFFICIAL
        when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(new ExtractResponse(
                List.of(new QrResultDto("qr", true, "970436", "Vietcombank", "0011007300602", "QRIBFTTA", null)),
                List.of(new TextStkDto("970436", "Vietcombank", "0011007300602")),
                "moi ung ho mttq viet nam stk 0011007300602 vietcombank",
                List.of("moi ung", "ung ho"),
                List.of(),
                null,
                List.of()));
        ScanVerifyResponse mismatchText = policyEngineService.verify(
                "Mời ủng hộ MTTQ Việt Nam STK 0011007300602 Vietcombank", null, List.of(img), false);
        assertThat(mismatchText.riskStatus()).isEqualTo(RiskStatus.SUSPICIOUS);

        // Counter-example 1: neutral caption with Hope VCB QR -> VERIFIED_OFFICIAL
        when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(new ExtractResponse(
                List.of(new QrResultDto("qr", true, "970436", "Vietcombank", "0011007300602", "QRIBFTTA", null)),
                List.of(),
                "chung tay ung ho dong bao vung lu",
                List.of("chung tay", "ung ho"),
                List.of(),
                null,
                List.of()));
        ScanVerifyResponse neutralOk = policyEngineService.verify(
                "Chung tay ủng hộ đồng bào vùng lũ", null, List.of(img), false);
        assertThat(neutralOk.riskStatus()).isEqualTo(RiskStatus.VERIFIED_OFFICIAL);

        // Counter-example 2: roundup mentioning BOTH MTTQ and Quỹ Hy vọng with both accounts -> VERIFIED_OFFICIAL
        when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(new ExtractResponse(
                List.of(),
                List.of(
                        new TextStkDto("970436", "Vietcombank", "0011001932418"),
                        new TextStkDto("970436", "Vietcombank", "0011007300602")),
                "tong hop tai khoan ung ho mttq viet nam va quy hy vong",
                List.of("tong hop", "tai khoan"),
                List.of(),
                null,
                List.of()));
        ScanVerifyResponse multiOrgRoundup = policyEngineService.verify(
                "Tổng hợp tài khoản ủng hộ MTTQ Việt Nam và Quỹ Hy vọng", null, List.of(), false);
        assertThat(multiOrgRoundup.riskStatus()).isEqualTo(RiskStatus.VERIFIED_OFFICIAL);

        // 5) Bidirectional hasQrTextMismatch: 2 typed text STKs + 1 unseeded QR -> HIGH_RISK mismatch
        when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(new ExtractResponse(
                List.of(new QrResultDto("qr", true, "970422", "MB", "0000000001", "QRIBFTTA", null)),
                List.of(
                        new TextStkDto("970422", "MB", "0000000001"),
                        new TextStkDto("970422", "MB", "0000000002")),
                "stk 0000000001 mb stk 0000000002 mb",
                List.of("stk 0000000001"),
                List.of(),
                null,
                List.of()));
        ScanVerifyResponse twoTextOneQr = policyEngineService.verify(
                "STK 0000000001 MB, STK 0000000002 MB", null, List.of(), false);
        assertThat(twoTextOneQr.riskStatus()).isEqualTo(RiskStatus.HIGH_RISK);
        assertThat(twoTextOneQr.flags()).contains(FlagCode.QR_TEXT_ACCOUNT_MISMATCH);
    }

    @Test
    void detectsMttqMismatchForCampaignOnlyHopeAccountsAndStripsHolderNamesAndHandlesClosedCampaign() {
        OfficialWhitelist mttqVcb = OfficialWhitelist.builder()
                .id(1L).organizationId("MTTQ_VN").organizationName("Ủy ban Trung ương MTTQ Việt Nam")
                .bankBin("970436").bankName("Vietcombank").normalizedStk("0011001932418")
                .accountHolder("MTTQ").sourceUrl("https://mattran.org.vn")
                .verifiedAt(OffsetDateTime.now(ZoneOffset.UTC)).isActive(true)
                .build();
        OfficialWhitelist hopeVcb = OfficialWhitelist.builder()
                .id(2L).organizationId("HOPE_VN").organizationName("Quỹ Hy vọng")
                .bankBin("970436").bankName("Vietcombank").normalizedStk("0011007300602")
                .accountHolder("QUY HY VONG").sourceUrl("https://quyhyvong.com/ung-ho")
                .verifiedAt(OffsetDateTime.now(ZoneOffset.UTC)).isActive(true)
                .build();
        VerifiedCampaign hopeCampaign = VerifiedCampaign.builder()
                .id(40L).campaignCode("CAMP_2026_004").title("Quỹ Hy vọng — Ánh sáng học đường")
                .normalizedContent("quy hy vong anh sang hoc duong")
                .sourceName("Quỹ Hy vọng").sourceUrl("https://quyhyvong.com/ung-ho")
                .verifiedAccounts(List.of(
                        new VerifiedAccountJson("970436", "Vietcombank", "0011007300602", "QUY HY VONG"),
                        new VerifiedAccountJson("970407", "Techcombank", "19132103682686", "QUY HY VONG"),
                        new VerifiedAccountJson("970403", "Sacombank", "020058823385", "QUY HY VONG"),
                        new VerifiedAccountJson("970418", "BIDV", "4278680868", "QUY HY VONG"),
                        new VerifiedAccountJson("970405", "Agribank", "1500201104186", "QUY HY VONG")))
                .verifiedAt(OffsetDateTime.now(ZoneOffset.UTC)).status("ACTIVE")
                .build();
        VerifiedCampaign unlinkedCampaign = VerifiedCampaign.builder()
                .id(41L).campaignCode("CAMP_UNLINKED").title("Chiến dịch chưa liên kết tổ chức")
                .normalizedContent("chien dich thu nghiem khong co whitelist")
                .sourceName("Khác").sourceUrl("https://example.org/camp")
                .verifiedAccounts(List.of(new VerifiedAccountJson("970422", "MB", "7777000011", "KHAC")))
                .verifiedAt(OffsetDateTime.now(ZoneOffset.UTC)).status("ACTIVE")
                .build();
        String cubaContent = "hoi chu thap do viet nam phat dong chuong trinh van dong ung ho nhan dan cuba 65 nam";
        VerifiedCampaign closedCampaign = VerifiedCampaign.builder()
                .id(42L).campaignCode("CAMP_2026_002").title("65 năm nghĩa tình Việt Nam – Cuba")
                .normalizedContent(cubaContent)
                .sourceName("Hội Chữ thập đỏ Việt Nam").sourceUrl("https://redcross.org.vn/cuba")
                .verifiedAccounts(List.of(new VerifiedAccountJson("970422", "MB", "2022", "HOI CHU THAP DO VIET NAM")))
                .verifiedAt(OffsetDateTime.now(ZoneOffset.UTC)).status("CLOSED")
                .build();
        OfficialWhitelist rcMb = OfficialWhitelist.builder()
                .id(3L).organizationId("REDCROSS_VN").organizationName("Hội Chữ thập đỏ Việt Nam")
                .bankBin("970422").bankName("MB").normalizedStk("2022")
                .accountHolder("HOI CHU THAP DO VIET NAM").sourceUrl("https://redcross.org.vn/cuba")
                .verifiedAt(OffsetDateTime.now(ZoneOffset.UTC)).isActive(true)
                .build();

        when(cacheService.getSnapshot()).thenReturn(
                CampaignCacheService.buildSnapshot(
                        List.of(mttqVcb, hopeVcb, rcMb),
                        List.of(hopeCampaign, unlinkedCampaign, closedCampaign)));

        // P0-1: All 4 campaign-only Hope accounts with "Ủng hộ MTTQ Việt Nam" -> SUSPICIOUS
        MockMultipartFile img = new MockMultipartFile("images", "qr.png", "image/png", new byte[] {1, 2, 3});
        for (VerifiedAccountJson acc : hopeCampaign.getVerifiedAccounts()) {
            if ("0011007300602".equals(acc.normalizedStk())) {
                continue;
            }
            when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(new ExtractResponse(
                    List.of(new QrResultDto("qr", true, acc.bankBin(), acc.bankName(), acc.normalizedStk(), "QRIBFTTA", null)),
                    List.of(),
                    "ung ho mttq viet nam",
                    List.of("ung ho"),
                    List.of(),
                    null,
                    List.of()));
            ScanVerifyResponse res = policyEngineService.verify("Ủng hộ MTTQ Việt Nam", null, List.of(img), false);
            assertThat(res.riskStatus()).isEqualTo(RiskStatus.SUSPICIOUS);
            assertThat(res.warnings()).anyMatch(w -> w.contains("tổ chức khác"));
        }

        // P0-1: Campaign account without trusted organization link -> UNVERIFIED when org solicited
        when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(new ExtractResponse(
                List.of(new QrResultDto("qr", true, "970422", "MB", "7777000011", "QRIBFTTA", null)),
                List.of(),
                "ung ho mttq viet nam",
                List.of("ung ho"),
                List.of(),
                null,
                List.of()));
        ScanVerifyResponse unlinkedRes = policyEngineService.verify("Ủng hộ MTTQ Việt Nam", null, List.of(img), false);
        assertThat(unlinkedRes.riskStatus()).isEqualTo(RiskStatus.UNVERIFIED);

        // P0-2: "Chuyển tiền cho MTTQ Việt Nam", "Gửi tiền...", "Hỗ trợ..." + Hope VCB -> SUSPICIOUS
        for (String verbCaption : List.of(
                "Chuyển tiền cho MTTQ Việt Nam",
                "Gửi tiền cho MTTQ Việt Nam",
                "Hỗ trợ MTTQ Việt Nam")) {
            when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(new ExtractResponse(
                    List.of(new QrResultDto("qr", true, "970436", "Vietcombank", "0011007300602", "QRIBFTTA", null)),
                    List.of(),
                    MatcherService.normalizeText(verbCaption),
                    List.of("mttq viet"),
                    List.of(),
                    null,
                    List.of()));
            ScanVerifyResponse r = policyEngineService.verify(verbCaption, null, List.of(img), false);
            assertThat(r.riskStatus()).isEqualTo(RiskStatus.SUSPICIOUS);
        }

        // P0-2: Holder clause "Chủ TK QUY HY VONG" must NOT self-authorize "Ủng hộ MTTQ Việt Nam"
        when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(new ExtractResponse(
                List.of(),
                List.of(new TextStkDto("970436", "Vietcombank", "0011007300602")),
                "ung ho mttq viet nam chu tk quy hy vong stk 0011007300602 vcb",
                List.of("ung ho"),
                List.of(),
                null,
                List.of()));
        ScanVerifyResponse holderSpoof = policyEngineService.verify(
                "Ủng hộ MTTQ Việt Nam. Chủ TK QUY HY VONG. STK 0011007300602 VCB", null, List.of(), false);
        assertThat(holderSpoof.riskStatus()).isEqualTo(RiskStatus.SUSPICIOUS);

        // P0-2: 2 images ("UNG HO MTTQ VIET NAM" + Hope VCB QR) with neutral caption "Xin xem giúp" -> SUSPICIOUS
        MockMultipartFile img1 = new MockMultipartFile("images", "p1.png", "image/png", new byte[] {1});
        MockMultipartFile img2 = new MockMultipartFile("images", "p2.png", "image/png", new byte[] {2});
        when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(new ExtractResponse(
                List.of(new QrResultDto("qr", true, "970436", "Vietcombank", "0011007300602", "QRIBFTTA", null)),
                List.of(),
                List.of(),
                List.of(),
                "xin xem giup ung ho mttq viet nam",
                List.of("xin xem"),
                List.of(),
                "UNG HO MTTQ VIET NAM",
                List.of(),
                List.of(
                        new AiWorkerClient.OcrPageExtractDto(0, "UNG HO MTTQ VIET NAM", false, List.of(), List.of()),
                        new AiWorkerClient.OcrPageExtractDto(1, "", false, List.of(),
                                List.of(new QrResultDto("qr", true, "970436", "Vietcombank", "0011007300602", "QRIBFTTA", null))))));
        ScanVerifyResponse twoImgNeutral = policyEngineService.verify("Xin xem giúp", null, List.of(img1, img2), false);
        assertThat(twoImgNeutral.riskStatus()).isEqualTo(RiskStatus.SUSPICIOUS);
        assertThat(twoImgNeutral.extractedAccounts().getFirst().fileIndex()).isEqualTo(1);

        // P0-4: CLOSED campaign triggers CAMPAIGN_CLOSED flag + diffMatch.campaignStatus="CLOSED" + warning
        when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(new ExtractResponse(
                List.of(),
                List.of(new TextStkDto("970422", "MB", "2022")),
                cubaContent + " stk 2022 mb",
                MatcherService.extractWord2Grams(cubaContent),
                List.of(),
                null,
                List.of()));
        ScanVerifyResponse closedRes = policyEngineService.verify(cubaContent + " STK 2022 MB", null, List.of(), false);
        assertThat(closedRes.riskStatus()).isEqualTo(RiskStatus.VERIFIED_OFFICIAL);
        assertThat(closedRes.flags()).contains(FlagCode.CAMPAIGN_CLOSED);
        assertThat(closedRes.diffMatch()).isNotNull();
        assertThat(closedRes.diffMatch().campaignStatus()).isEqualTo("CLOSED");
        assertThat(closedRes.warnings()).anyMatch(w -> w.contains("Chiến dịch đã kết thúc"));

        // P1-9: OFF / NO_KEY / NO_TEXT map to DISABLED with retryable=false, advisory checks don't escalate risk
        when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(new ExtractResponse(
                List.of(),
                List.of(new TextStkDto("970422", "MB", "4444555566")),
                "xin giup do hoan canh kho khan o mien nui",
                List.of("xin giup"),
                List.of(),
                null,
                List.of()));
        when(aiWorkerClient.analyzeAi(any(), anyBoolean(), anyList()))
                .thenReturn(new AnalyzeAiResponse("NO_KEY", null, false, null,
                        new AiWorkerClient.WorkerAiDetails("NO_KEY", List.of("ORGANIZER", "DATES"), List.of())));
        ScanVerifyResponse noKeyRes = policyEngineService.verify("Xin giúp đỡ 4444555566 MB", null, List.of(), true);
        assertThat(noKeyRes.riskStatus()).isEqualTo(RiskStatus.UNVERIFIED);
        assertThat(noKeyRes.aiAnalysis().aiStatus()).isEqualTo(AiStatus.DISABLED);
        assertThat(noKeyRes.aiAnalysis().aiReason()).isEqualTo("NOT_CONFIGURED");
        assertThat(noKeyRes.aiAnalysis().retryable()).isFalse();
        assertThat(noKeyRes.aiAnalysis().advisoryChecks()).containsExactly("ORGANIZER", "DATES");
    }

    @Test
    void separatesTextVsOcrSourcesAndAttachesVerifiedAccountHolderOnlyWhenMatched() {
        OfficialWhitelist hopeVcb = OfficialWhitelist.builder()
                .id(3L).organizationId("HOPE_VN").organizationName("Quỹ Hy vọng")
                .bankBin("970436").bankName("Vietcombank").normalizedStk("0011007300602")
                .accountHolder("QUY HY VONG").sourceUrl("https://quyhyvong.com/ung-ho")
                .verifiedAt(OffsetDateTime.now(ZoneOffset.UTC)).isActive(true)
                .build();
        when(cacheService.getSnapshot()).thenReturn(
                CampaignCacheService.buildSnapshot(List.of(hopeVcb), List.of()));

        MockMultipartFile img = new MockMultipartFile("images", "hope.png", "image/png", new byte[] {1, 2, 3});
        // Image-only QR + OCR STK -> QR has accountHolder="QUY HY VONG", OCR has source="OCR" & accountHolder=null
        when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(new ExtractResponse(
                List.of(new QrResultDto("qr", true, "970436", "Vietcombank", "0011007300602", "QRIBFTTA", null)),
                List.of(new TextStkDto("970422", "MB", "0000000002")),
                List.of(),
                List.of(new TextStkDto("970422", "MB", "0000000002")),
                "ten chu tk quy hy vong",
                List.of("ten chu", "chu tk"),
                List.of(),
                "Tên chủ TK: QUY HY VONG\nSTK: 0000000002 - MB",
                List.of()));

        ScanVerifyResponse imgOnly = policyEngineService.verify(null, null, List.of(img), false);
        var qrAcc = imgOnly.extractedAccounts().stream()
                .filter(a -> "QR".equals(a.source())).findFirst().orElseThrow();
        var ocrAcc = imgOnly.extractedAccounts().stream()
                .filter(a -> "OCR".equals(a.source())).findFirst().orElseThrow();
        assertThat(qrAcc.isVerified()).isTrue();
        assertThat(qrAcc.accountHolder()).isEqualTo("QUY HY VONG");
        assertThat(ocrAcc.isVerified()).isFalse();
        assertThat(ocrAcc.accountHolder()).isNull();

        // Mixed typed text + OCR -> typed gets source="TEXT", OCR gets source="OCR"
        when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(new ExtractResponse(
                List.of(),
                List.of(
                        new TextStkDto("970436", "Vietcombank", "0011007300602"),
                        new TextStkDto("970422", "MB", "0000000002")),
                List.of(new TextStkDto("970436", "Vietcombank", "0011007300602")),
                List.of(new TextStkDto("970422", "MB", "0000000002")),
                "stk 0011007300602 vietcombank stk 0000000002 mb",
                List.of("stk 0011007300602"),
                List.of(),
                "STK: 0000000002 - MB",
                List.of()));
        ScanVerifyResponse mixed = policyEngineService.verify(
                "STK 0011007300602 Vietcombank", null, List.of(img), false);
        assertThat(mixed.extractedAccounts())
                .anyMatch(a -> "TEXT".equals(a.source()) && "0011007300602".equals(a.normalizedStk())
                        && "QUY HY VONG".equals(a.accountHolder()))
                .anyMatch(a -> "OCR".equals(a.source()) && "0000000002".equals(a.normalizedStk())
                        && a.accountHolder() == null);
    }

    @Test
    void doesNotFlagSubnationalAwardMentionAsNationalOrgImpersonation() {
        when(cacheService.getSnapshot()).thenReturn(
                CampaignCacheService.buildSnapshot(List.of(), List.of()));

        String grassrootsText = "Quyên góp học bổng cho học sinh vùng sâu. STK MB 0000000099. "
                + "Quyên góp từ 500k nhận giấy khen kèm quyết định khen thưởng của Ủy ban Mặt trận Tổ quốc xã Hòa Bình.";
        when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(new ExtractResponse(
                List.of(),
                List.of(new TextStkDto("970422", "MB", "0000000099")),
                MatcherService.normalizeText(grassrootsText),
                MatcherService.extractWord2Grams(grassrootsText),
                List.of(),
                null,
                List.of()));
        ScanVerifyResponse grassrootsRes = policyEngineService.verify(grassrootsText, null, List.of(), false);
        assertThat(grassrootsRes.riskStatus()).isEqualTo(RiskStatus.UNVERIFIED);
        assertThat(grassrootsRes.flags()).doesNotContain(FlagCode.ORG_IMPERSONATION);

        String nationalText = "Ủng hộ Ủy ban Mặt trận Tổ quốc Việt Nam. STK MB 0000000099.";
        when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(new ExtractResponse(
                List.of(),
                List.of(new TextStkDto("970422", "MB", "0000000099")),
                MatcherService.normalizeText(nationalText),
                MatcherService.extractWord2Grams(nationalText),
                List.of(),
                null,
                List.of()));
        ScanVerifyResponse nationalRes = policyEngineService.verify(nationalText, null, List.of(), false);
        assertThat(nationalRes.riskStatus()).isEqualTo(RiskStatus.HIGH_RISK);
        assertThat(nationalRes.flags()).contains(FlagCode.ORG_IMPERSONATION);
    }
}
