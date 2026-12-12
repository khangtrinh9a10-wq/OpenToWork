package com.donateguard.scan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.donateguard.campaign.CampaignDto.VerifiedAccountJson;
import com.donateguard.campaign.VerifiedCampaign;
import com.donateguard.common.PiiRedactionService;
import com.donateguard.report.ReportedCloneRepository;
import com.donateguard.scan.AiWorkerClient.ExtractResponse;
import com.donateguard.scan.AiWorkerClient.OcrPageExtractDto;
import com.donateguard.scan.AiWorkerClient.QrObservationExtractDto;
import com.donateguard.scan.AiWorkerClient.QrResultDto;
import com.donateguard.scan.AiWorkerClient.TextStkDto;
import com.donateguard.scan.CampaignCacheService.CacheSnapshot;
import com.donateguard.scan.ScanDto.ScanVerifyResponse;
import com.donateguard.scan.ScanEnums.FlagCode;
import com.donateguard.scan.ScanEnums.RiskStatus;
import com.donateguard.whitelist.OfficialWhitelist;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockMultipartFile;

class MultiQrCoveragePolicyTest {

    private AiWorkerClient aiWorkerClient;
    private ScanAuditLogRepository auditLogRepository;
    private PolicyEngineService policyEngineService;

    private static QrObservationExtractDto bankObs(
            String srcId, String channel, Integer fileIdx, int qrIdx, String bin, String bank, String stk) {
        return new QrObservationExtractDto(
                srcId + ":qr:" + qrIdx,
                srcId,
                channel,
                fileIdx,
                qrIdx,
                "VIETQR_ACCOUNT",
                "BANK_ACCOUNT",
                true,
                true,
                "PARSED_BANK_ACCOUNT",
                "",
                bin,
                bank,
                bank,
                "QRIBFTTA",
                stk,
                null,
                "BANK:" + bin + ":" + stk);
    }

    private static QrObservationExtractDto walletObs(
            String srcId, String channel, Integer fileIdx, int qrIdx, String bin, String hint) {
        return new QrObservationExtractDto(
                srcId + ":qr:" + qrIdx,
                srcId,
                channel,
                fileIdx,
                qrIdx,
                "WALLET_VIETQR",
                "WALLET",
                true,
                true,
                "UNSUPPORTED_WALLET_IDENTIFIER",
                "Đã đọc QR, chưa hỗ trợ đối chiếu định danh ví này.",
                bin,
                null,
                hint,
                "QRIBFTTA",
                null,
                "Ví " + hint + " (định danh đã che)",
                "WALLET:" + bin + ":deadbeef1234");
    }

    @BeforeEach
    void setUp() {
        aiWorkerClient = mock(AiWorkerClient.class);
        CampaignCacheService cacheService = mock(CampaignCacheService.class);
        ReportedCloneRepository reportedCloneRepository = mock(ReportedCloneRepository.class);
        auditLogRepository = mock(ScanAuditLogRepository.class);

        OfficialWhitelist hopeVcb = OfficialWhitelist.builder()
                .id(1L).organizationId("HOPE_VN").organizationName("Quỹ Hy vọng")
                .bankBin("970436").bankName("Vietcombank").normalizedStk("0011007300602")
                .accountHolder("QUY HY VONG").sourceUrl("https://quyhyvong.com/ung-ho")
                .verifiedAt(OffsetDateTime.now(ZoneOffset.UTC)).isActive(true)
                .build();
        OfficialWhitelist hopeTpb = OfficialWhitelist.builder()
                .id(2L).organizationId("HOPE_VN").organizationName("Quỹ Hy vọng")
                .bankBin("970423").bankName("TPBank").normalizedStk("73007300602")
                .accountHolder("QUY HY VONG").sourceUrl("https://quyhyvong.com/ung-ho")
                .verifiedAt(OffsetDateTime.now(ZoneOffset.UTC)).isActive(true)
                .build();
        OfficialWhitelist mttqVcb = OfficialWhitelist.builder()
                .id(3L).organizationId("MTTQ_VN").organizationName("MTTQ Việt Nam")
                .bankBin("970436").bankName("Vietcombank").normalizedStk("0011001932418")
                .accountHolder("MTTQ VN").sourceUrl("https://mattran.org.vn")
                .verifiedAt(OffsetDateTime.now(ZoneOffset.UTC)).isActive(true)
                .build();

        VerifiedCampaign mttqCamp = VerifiedCampaign.builder()
                .id(10L).campaignCode("CAMP_MTTQ").title("Cứu trợ bão số 3 (Yagi)")
                .normalizedContent("uy ban trung uong mat tran to quoc viet nam keu goi ung ho dong bao bao yagi")
                .sourceName("MTTQ").sourceUrl("https://mattran.org.vn")
                .verifiedAccounts(List.of(new VerifiedAccountJson("970436", "Vietcombank", "0011001932418", "MTTQ VN")))
                .verifiedAt(OffsetDateTime.now(ZoneOffset.UTC)).status("ACTIVE")
                .build();

        CacheSnapshot snapshot = CampaignCacheService.buildSnapshot(List.of(hopeVcb, hopeTpb, mttqVcb), List.of(mttqCamp));
        when(cacheService.getSnapshot()).thenReturn(snapshot);
        when(reportedCloneRepository.findByNormalizedStkInAndReviewStatus(anyList(), anyString())).thenReturn(List.of());
        when(reportedCloneRepository.findCommunityFlaggedStks(anyList(), anyLong())).thenReturn(List.of());

        policyEngineService = new PolicyEngineService(
                aiWorkerClient,
                cacheService,
                new MatcherService(),
                reportedCloneRepository,
                auditLogRepository,
                new PiiRedactionService("unit-test-salt"));
    }

    @Test
    void q01_q02_mixedVerifiedBankAndMoMoWalletNeverTurnsGreen() {
        // Standalone MoMo wallet -> UNVERIFIED with explicit wallet reason
        when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(new ExtractResponse(
                List.of(), List.of(), List.of(), List.of(), "", List.of(), List.of(),
                "NGUYEN VAN A\n090****123", List.of("Đã đọc QR, chưa hỗ trợ đối chiếu định danh ví này."),
                List.of(new OcrPageExtractDto(0, "NGUYEN VAN A\n090****123", false, List.of(), List.of(),
                        List.of(walletObs("img:0", "IMAGE", 0, 0, "971025", "MoMo")))),
                List.of(walletObs("img:0", "IMAGE", 0, 0, "971025", "MoMo"))));

        MockMultipartFile momoImg = new MockMultipartFile("images", "momo.png", "image/png", new byte[] {1, 2, 3});
        ScanVerifyResponse momoOnly = policyEngineService.verify(null, null, List.of(momoImg), false);
        assertThat(momoOnly.riskStatus()).isEqualTo(RiskStatus.UNVERIFIED);
        assertThat(momoOnly.coverage().qrDetectedCount()).isEqualTo(1);
        assertThat(momoOnly.coverage().qrUnprocessedCount()).isEqualTo(1);
        assertThat(momoOnly.qrObservations().getFirst().maskedIdentifier()).contains("MoMo");

        // Hope VCB + MoMo wallet (2 QRs in 1 image, or 2 files, or camera + image) -> NEVER VERIFIED_OFFICIAL
        var vcbObs = bankObs("img:0", "IMAGE", 0, 0, "970436", "Vietcombank", "0011007300602");
        var momoInSameImg = walletObs("img:0", "IMAGE", 0, 1, "971025", "MoMo");
        when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(new ExtractResponse(
                List.of(new QrResultDto("qr", true, "970436", "Vietcombank", "0011007300602", "QRIBFTTA", null)),
                List.of(), List.of(), List.of(), "", List.of(), List.of(), null,
                List.of("Đã đọc QR, chưa hỗ trợ đối chiếu định danh ví này."),
                List.of(new OcrPageExtractDto(0, "", false, List.of(),
                        List.of(new QrResultDto("qr", true, "970436", "Vietcombank", "0011007300602", "QRIBFTTA", null)),
                        List.of(vcbObs, momoInSameImg))),
                List.of(vcbObs, momoInSameImg)));

        ScanVerifyResponse mixed = policyEngineService.verify(null, null, List.of(momoImg), false);
        assertThat(mixed.riskStatus()).isEqualTo(RiskStatus.UNVERIFIED);
        assertThat(mixed.coverage().qrDetectedCount()).isEqualTo(2);
        assertThat(mixed.coverage().qrVerifiedTargetCount()).isEqualTo(1);
        assertThat(mixed.coverage().qrUnprocessedCount()).isEqualTo(1);
        assertThat(mixed.coverage().summaryLabel())
                .contains("2 mã QR")
                .contains("1 đích đã xác minh")
                .contains("1 lượt chưa đối chiếu được");
    }

    @Test
    void q04_q05_duplicateQrsAndBadCrcWithValidQrHandledAccurately() {
        // Camera VCB + Image VCB -> 2 occurrences, 1 distinct target, both verified -> VERIFIED_OFFICIAL
        var camObs = bankObs("raw:0", "CAMERA_RAW", null, 0, "970436", "Vietcombank", "0011007300602");
        var imgObs = bankObs("img:0", "IMAGE", 0, 0, "970436", "Vietcombank", "0011007300602");
        when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(new ExtractResponse(
                List.of(new QrResultDto("qr", true, "970436", "Vietcombank", "0011007300602", "QRIBFTTA", null)),
                List.of(), List.of(), List.of(), "", List.of(), List.of(), null, List.of(),
                List.of(new OcrPageExtractDto(0, "", false, List.of(),
                        List.of(new QrResultDto("qr", true, "970436", "Vietcombank", "0011007300602", "QRIBFTTA", null)),
                        List.of(imgObs))),
                List.of(camObs, imgObs)));

        MockMultipartFile vcbImg = new MockMultipartFile("images", "vcb.png", "image/png", new byte[] {1, 2, 3});
        ScanVerifyResponse dupRes = policyEngineService.verify(null, "000201...", List.of(vcbImg), false);
        assertThat(dupRes.riskStatus()).isEqualTo(RiskStatus.VERIFIED_OFFICIAL);
        assertThat(dupRes.coverage().qrDetectedCount()).isEqualTo(2);
        assertThat(dupRes.coverage().qrDistinctTargetCount()).isEqualTo(1);
        assertThat(dupRes.coverage().qrVerifiedTargetCount()).isEqualTo(1);

        // Verified VCB + bad CRC QR + non-payment URL QR -> SUSPICIOUS + QR_CRC_INVALID
        var badCrc = new QrObservationExtractDto(
                "raw:1:qr:1", "raw:1", "CAMERA_RAW", null, 1, "MALFORMED_EMV", "NONE", true, false,
                "INVALID_CRC", "CRC-16 sai hoặc thiếu. Hãy kiểm tra lại ảnh QR.",
                null, null, null, null, null, null, null);
        var urlQr = new QrObservationExtractDto(
                "raw:2:qr:2", "raw:2", "CAMERA_RAW", null, 2, "NON_PAYMENT_URL", "NONE", true, null,
                "NON_PAYMENT_QR", "Mã QR chứa liên kết web, không phải mã thanh toán VietQR.",
                null, null, null, null, null, null, null);
        when(aiWorkerClient.extractMultiQr(any(), anyList(), anyList(), anyBoolean())).thenReturn(new ExtractResponse(
                List.of(new QrResultDto("qr", true, "970436", "Vietcombank", "0011007300602", "QRIBFTTA", null)),
                List.of(), List.of(), List.of(), "", List.of(), List.of(), null,
                List.of("CRC-16 sai hoặc thiếu. Hãy kiểm tra lại ảnh QR."),
                List.of(),
                List.of(camObs, badCrc, urlQr)));

        ScanVerifyResponse mixedInvalid = policyEngineService.verifyMulti(
                null, List.of(), List.of("000201_vcb", "000201_badcrc", "https://example.org"),
                List.of(), false, false);
        assertThat(mixedInvalid.riskStatus()).isEqualTo(RiskStatus.SUSPICIOUS);
        assertThat(mixedInvalid.flags()).contains(FlagCode.QR_CRC_INVALID);
        assertThat(mixedInvalid.coverage().qrUnprocessedCount()).isEqualTo(2);
    }

    @Test
    void q06_q08_multiAccountSameOrgAllowedAndCaptionMismatchFlagged() {
        // Two valid accounts of same org HOPE_VN -> VERIFIED_OFFICIAL
        var hope1 = bankObs("raw:0", "CAMERA_RAW", null, 0, "970436", "Vietcombank", "0011007300602");
        var hope2 = bankObs("raw:1", "CAMERA_RAW", null, 1, "970423", "TPBank", "73007300602");
        when(aiWorkerClient.extractMultiQr(any(), anyList(), anyList(), anyBoolean())).thenReturn(new ExtractResponse(
                List.of(
                        new QrResultDto("q1", true, "970436", "Vietcombank", "0011007300602", "QRIBFTTA", null),
                        new QrResultDto("q2", true, "970423", "TPBank", "73007300602", "QRIBFTTA", null)),
                List.of(), List.of(), List.of(), "", List.of(), List.of(), null, List.of(), List.of(),
                List.of(hope1, hope2)));

        ScanVerifyResponse twoSameOrg = policyEngineService.verifyMulti(
                null, List.of(), List.of("000201_hope1", "000201_hope2"), List.of(), false, false);
        assertThat(twoSameOrg.riskStatus()).isEqualTo(RiskStatus.VERIFIED_OFFICIAL);
        assertThat(twoSameOrg.coverage().qrDetectedCount()).isEqualTo(2);
        assertThat(twoSameOrg.coverage().qrVerifiedTargetCount()).isEqualTo(2);

        // Two different independent orgs (HOPE VCB + MTTQ VCB) with no conflicting solicitation -> VERIFIED_OFFICIAL with multi-org note
        var mttqObs = bankObs("raw:1", "CAMERA_RAW", null, 1, "970436", "Vietcombank", "0011001932418");
        when(aiWorkerClient.extractMultiQr(any(), anyList(), anyList(), anyBoolean())).thenReturn(new ExtractResponse(
                List.of(
                        new QrResultDto("q1", true, "970436", "Vietcombank", "0011007300602", "QRIBFTTA", null),
                        new QrResultDto("q2", true, "970436", "Vietcombank", "0011001932418", "QRIBFTTA", null)),
                List.of(), List.of(), List.of(), "", List.of(), List.of(), null, List.of(), List.of(),
                List.of(hope1, mttqObs)));

        ScanVerifyResponse twoDiffOrgs = policyEngineService.verifyMulti(
                null, List.of(), List.of("000201_hope1", "000201_mttq"), List.of(), false, false);
        assertThat(twoDiffOrgs.riskStatus()).isEqualTo(RiskStatus.VERIFIED_OFFICIAL);
        assertThat(twoDiffOrgs.diffMatch()).isNull();
        assertThat(twoDiffOrgs.warnings()).anyMatch(w -> w.contains("tổ chức độc lập"));

        // Q08: Text explicitly specifies MTTQ + Yagi, QR swaps in foreign account -> HIGH_RISK_ACCOUNT_SWAP
        when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(new ExtractResponse(
                List.of(new QrResultDto("q", true, "970422", "MB", "999900001111", "QRIBFTTA", null)),
                List.of(new TextStkDto("970436", "Vietcombank", "0011001932418")),
                List.of(new TextStkDto("970436", "Vietcombank", "0011001932418")),
                List.of(),
                "uy ban trung uong mat tran to quoc viet nam keu goi ung ho dong bao bao yagi",
                MatcherService.extractWord2Grams("uy ban trung uong mat tran to quoc viet nam keu goi ung ho dong bao bao yagi"),
                List.of(), null, List.of(), List.of(),
                List.of(bankObs("raw:0", "CAMERA_RAW", null, 0, "970422", "MB", "999900001111"))));

        ScanVerifyResponse swap = policyEngineService.verify(
                "Ủy ban Trung ương MTTQ Việt Nam kêu gọi ủng hộ đồng bào bão Yagi STK 0011001932418 Vietcombank",
                "000201_foreign", List.of(), false);
        assertThat(swap.riskStatus()).isEqualTo(RiskStatus.HIGH_RISK_ACCOUNT_SWAP);
        assertThat(swap.flags()).contains(FlagCode.ACCOUNT_SWAP_DETECTED, FlagCode.QR_TEXT_ACCOUNT_MISMATCH);
    }

    @Test
    void p2_twoMalformedCrcQrsHaveZeroDistinctTargetsAndDuplicateWalletCountsOccurrencesSeparately() {
        var bad1 = new QrObservationExtractDto(
                "img:0:qr:0", "img:0", "IMAGE", 0, 0, "MALFORMED_EMV", "NONE", true, false,
                "INVALID_CRC", "CRC-16 sai hoặc thiếu.", null, null, null, null, null, null, null);
        var bad2 = new QrObservationExtractDto(
                "img:1:qr:0", "img:1", "IMAGE", 1, 0, "MALFORMED_EMV", "NONE", true, false,
                "INVALID_CRC", "CRC-16 sai hoặc thiếu.", null, null, null, null, null, null, null);
        var badResp = new ExtractResponse(
                List.of(), List.of(), List.of(), List.of(), "", List.of(), List.of(), null,
                List.of("CRC-16 sai hoặc thiếu."), List.of(), List.of(bad1, bad2));
        when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(badResp);
        when(aiWorkerClient.extractMultiQr(any(), anyList(), anyList(), anyBoolean())).thenReturn(badResp);

        MockMultipartFile f1 = new MockMultipartFile("images", "bad1.png", "image/png", new byte[] {1});
        MockMultipartFile f2 = new MockMultipartFile("images", "bad2.png", "image/png", new byte[] {2});
        ScanVerifyResponse twoBad = policyEngineService.verifyMulti(null, List.of(), List.of(), List.of(f1, f2), false, false);
        assertThat(twoBad.riskStatus()).isEqualTo(RiskStatus.SUSPICIOUS);
        assertThat(twoBad.flags()).contains(FlagCode.QR_CRC_INVALID);
        assertThat(twoBad.coverage().qrDetectedCount()).isEqualTo(2);
        assertThat(twoBad.coverage().qrDistinctTargetCount()).isEqualTo(0);
        assertThat(twoBad.coverage().qrUnprocessedCount()).isEqualTo(2);
        assertThat(twoBad.coverage().summaryLabel()).contains("0 đích nhận giải mã được");

        var wallet1 = walletObs("raw:0", "CAMERA_RAW", null, 0, "971025", "MoMo");
        var wallet2 = walletObs("img:0", "IMAGE", 0, 0, "971025", "MoMo");
        var walletResp = new ExtractResponse(
                List.of(), List.of(), List.of(), List.of(), "", List.of(), List.of(), null,
                List.of("Đã đọc QR, chưa hỗ trợ đối chiếu định danh ví này."), List.of(), List.of(wallet1, wallet2));
        when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(walletResp);
        when(aiWorkerClient.extractMultiQr(any(), anyList(), anyList(), anyBoolean())).thenReturn(walletResp);

        ScanVerifyResponse twoWalletScans = policyEngineService.verifyMulti(
                null, List.of(), List.of("000201_w1"), List.of(f1), false, false);
        assertThat(twoWalletScans.coverage().qrDetectedCount()).isEqualTo(2);
        assertThat(twoWalletScans.coverage().qrDistinctTargetCount()).isEqualTo(1);
        assertThat(twoWalletScans.coverage().qrUnprocessedCount()).isEqualTo(2);
        assertThat(twoWalletScans.coverage().summaryLabel())
                .contains("2 lượt mã QR")
                .contains("1 đích nhận duy nhất");
    }

    @Test
    void p1_auditLogDoesNotStoreUnlabeledWalletOcrNameInRedactedTextSnippet() {
        var momoObs = walletObs("img:0", "IMAGE", 0, 0, "971025", "MoMo");
        var momoResp = new ExtractResponse(
                List.of(), List.of(), List.of(), List.of(), "", List.of(), List.of(),
                "Ví MoMo\nTRAN MINH GIA LAP\n090****123",
                List.of("Đã đọc QR, chưa hỗ trợ đối chiếu định danh ví này."),
                List.of(new OcrPageExtractDto(0, "Ví MoMo\nTRAN MINH GIA LAP\n090****123", false,
                        List.of(), List.of(), List.of(momoObs))),
                List.of(momoObs));
        when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(momoResp);
        when(aiWorkerClient.extractMultiQr(any(), anyList(), anyList(), anyBoolean())).thenReturn(momoResp);

        MockMultipartFile momoImg = new MockMultipartFile("images", "momo.png", "image/png", new byte[] {1, 2});
        policyEngineService.verifyMulti(null, List.of(), List.of(), List.of(momoImg), false, false);
        policyEngineService.verifyMulti("Kiểm tra hộ mình ảnh ví này với", List.of(), List.of(), List.of(momoImg), false, false);

        ArgumentCaptor<ScanAuditLog> captor = ArgumentCaptor.forClass(ScanAuditLog.class);
        org.mockito.Mockito.verify(auditLogRepository, org.mockito.Mockito.times(2)).save(captor.capture());
        for (ScanAuditLog saved : captor.getAllValues()) {
            if (saved.getRedactedTextSnippet() != null) {
                assertThat(saved.getRedactedTextSnippet()).doesNotContain("TRAN MINH GIA LAP");
            }
        }
        assertThat(captor.getAllValues().getFirst().getRedactedTextSnippet()).isNull();
    }
}
