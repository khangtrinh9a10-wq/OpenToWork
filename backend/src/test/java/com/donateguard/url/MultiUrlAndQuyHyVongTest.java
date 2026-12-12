package com.donateguard.url;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.donateguard.campaign.CampaignDto.VerifiedAccountJson;
import com.donateguard.campaign.VerifiedCampaign;
import com.donateguard.common.PiiRedactionService;
import com.donateguard.common.exception.AppException;
import com.donateguard.report.ReportedCloneRepository;
import com.donateguard.scan.AiWorkerClient;
import com.donateguard.scan.AiWorkerClient.ExtractResponse;
import com.donateguard.scan.AiWorkerClient.ImagePayload;
import com.donateguard.scan.AiWorkerClient.QrObservationExtractDto;
import com.donateguard.scan.AiWorkerClient.QrResultDto;
import com.donateguard.scan.AiWorkerClient.TextStkDto;
import com.donateguard.scan.CampaignCacheService;
import com.donateguard.scan.CampaignCacheService.CacheSnapshot;
import com.donateguard.scan.MatcherService;
import com.donateguard.scan.PolicyEngineService;
import com.donateguard.scan.ScanAuditLogRepository;
import com.donateguard.scan.ScanDto.ScanVerifyResponse;
import com.donateguard.scan.ScanEnums.FlagCode;
import com.donateguard.scan.ScanEnums.RiskStatus;
import com.donateguard.url.SafeHttpFetcher.HttpTransport;
import com.donateguard.url.SafeHttpFetcher.RawHttpResponse;
import com.donateguard.whitelist.OfficialWhitelist;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

class MultiUrlAndQuyHyVongTest {

    private AiWorkerClient aiWorkerClient;
    private Map<String, RawHttpResponse> fakeResponses;
    private List<String> fetchedUrls;
    private PolicyEngineService policyEngineService;

    @BeforeEach
    void setUp() {
        aiWorkerClient = mock(AiWorkerClient.class);
        CampaignCacheService cacheService = mock(CampaignCacheService.class);
        ReportedCloneRepository reportedCloneRepository = mock(ReportedCloneRepository.class);
        ScanAuditLogRepository auditLogRepository = mock(ScanAuditLogRepository.class);
        fakeResponses = new ConcurrentHashMap<>();
        fetchedUrls = Collections.synchronizedList(new ArrayList<>());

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
        OfficialWhitelist hopeMb = OfficialWhitelist.builder()
                .id(3L).organizationId("HOPE_VN").organizationName("Quỹ Hy vọng")
                .bankBin("970422").bankName("MB Bank").normalizedStk("1304")
                .accountHolder("QUY HY VONG").sourceUrl("https://quyhyvong.com/ung-ho")
                .verifiedAt(OffsetDateTime.now(ZoneOffset.UTC)).isActive(true)
                .build();

        VerifiedCampaign hopeCamp = VerifiedCampaign.builder()
                .id(4L).campaignCode("CAMP_HOPE").title("Quỹ Hy vọng — Ánh sáng học đường")
                .normalizedContent("quy hy vong chung tay dong gop cho tre em vung cao")
                .sourceName("Quỹ Hy vọng").sourceUrl("https://quyhyvong.com/ung-ho")
                .verifiedAccounts(List.of(
                        new VerifiedAccountJson("970436", "Vietcombank", "0011007300602", "QUY HY VONG"),
                        new VerifiedAccountJson("970423", "TPBank", "73007300602", "QUY HY VONG"),
                        new VerifiedAccountJson("970422", "MB Bank", "1304", "QUY HY VONG")))
                .verifiedAt(OffsetDateTime.now(ZoneOffset.UTC)).status("ACTIVE")
                .build();

        VerifiedCampaign closedCamp = VerifiedCampaign.builder()
                .id(5L).campaignCode("CAMP_CLOSED_TEST").title("Chiến dịch lịch sử đã đóng tiếp nhận")
                .normalizedContent("chien dich lich su mien trung da hoan thanh giai ngan quy ung ho bao lu 2024")
                .sourceName("Cổng Nhân Ái Mẫu").sourceUrl("https://thiennguyen.app/donate-target/9990001")
                .verifiedAccounts(List.of(
                        new VerifiedAccountJson("970422", "MB Bank", "55556666", "CHU TK LICH SU")))
                .verifiedAt(OffsetDateTime.now(ZoneOffset.UTC).minusYears(1)).status("CLOSED")
                .build();

        CacheSnapshot snapshot = CampaignCacheService.buildSnapshot(
                List.of(hopeVcb, hopeTpb, hopeMb), List.of(hopeCamp, closedCamp));
        when(cacheService.getSnapshot()).thenReturn(snapshot);
        when(reportedCloneRepository.findByNormalizedStkInAndReviewStatus(anyList(), anyString())).thenReturn(List.of());
        when(reportedCloneRepository.findCommunityFlaggedStks(anyList(), anyLong())).thenReturn(List.of());

        UrlSecurityPolicy policy = new UrlSecurityPolicy(
                UrlSecurityPolicy.DEFAULT_PAGE_HOSTS,
                UrlSecurityPolicy.DEFAULT_IMAGE_HOST_SUFFIXES,
                host -> new InetAddress[] {InetAddress.getByAddress(new byte[] {93, (byte) 184, (byte) 216, 34})});

        HttpTransport transport = (target, maxBytes, ctMs, rtMs, isImg) -> {
            String url = target.fetchUri().toASCIIString();
            fetchedUrls.add(url);
            if (url.contains("slow-timeout")) {
                try {
                    Thread.sleep(500);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            }
            RawHttpResponse res = fakeResponses.get(url);
            if (res == null) {
                throw new IOException("No stub for " + url);
            }
            return res;
        };

        SafeHttpFetcher fetcher = new SafeHttpFetcher(policy, transport);
        ArticleIngestionService ingestionService = new ArticleIngestionService(policy, fetcher);
        policyEngineService = new PolicyEngineService(
                aiWorkerClient,
                cacheService,
                new MatcherService(),
                reportedCloneRepository,
                auditLogRepository,
                new PiiRedactionService("unit-test-salt"),
                ingestionService);
    }

    private static RawHttpResponse htmlOk(String html) {
        return new RawHttpResponse(200, "text/html; charset=utf-8", null, null, html.getBytes(StandardCharsets.UTF_8));
    }

    private static String syntheticQuyHyVongHtml() {
        return """
                <!doctype html>
                <html><head><title>Quỹ Hy vọng · Đóng góp</title></head><body><main>
                <h1>Thông tin tài khoản Quỹ Hy vọng</h1>
                <div class="item-bank active" data-name="Ngân hàng Vietcombank" data-owner="QUY HY VONG" data-number="0011007300602" data-qrcode="https://quyhyvong.com/qr/vcb.jpg"></div>
                <div class="item-bank" data-name="TIEN PHONG COMMERCIAL JOINT STOCK BANK, HANOI, VIETNAM" data-owner="HOPE FOUNDATION" data-number="73007300503" data-qrcode=""></div>
                <div class="item-bank" data-name="Ngân hàng TpBank" data-owner="QUY HY VONG" data-number="73007300602" data-qrcode="https://quyhyvong.com/qr/tpb.jpg"></div>
                <div class="item-bank" data-name="Ngân hàng Techcombank" data-owner="QUY HY VONG" data-number="19132103682686" data-qrcode="https://quyhyvong.com/qr/tcb.jpg"></div>
                <div class="item-bank" data-name="Ngân hàng Sacombank" data-owner="QUY HY VONG" data-number="020058823385" data-qrcode="https://quyhyvong.com/qr/stb.png"></div>
                <div class="item-bank" data-name="Ngân hàng MB" data-owner="QUY HY VONG" data-number="1304" data-qrcode="https://quyhyvong.com/qr/mb.png"></div>
                <div class="item-bank" data-name="Ngân hàng BIDV" data-owner="QUY HY VONG" data-number="4278680868" data-qrcode="https://quyhyvong.com/qr/bidv.png"></div>
                <div class="item-bank" data-name="Ngân hàng Agribank" data-owner="QUY HY VONG" data-number="1500201104186" data-qrcode="https://quyhyvong.com/qr/agri.png"></div>
                </main></body></html>
                """;
    }

    private static String syntheticThienNguyenHtml(String id, String stk) {
        String json = String.format(
                """
                {"props":{"pageProps":{"pageData":{"item":{
                  "id":"%s","name":"Chiến dịch Mẫu TN","targetAmount":68000000,"status":"ACTIVE",
                  "description":"<p>Ngân hàng: MB<br/>Số tài khoản: %s</p>",
                  "bankAccount":{"bankCode":"MB","bankName":"MB Bank","accountNo":"%s","accountName":"CHU TK MAU"},
                  "payment":{"vietQrCode":"000201...","bankAccount":{"bankCode":"MB","bankName":"MB Bank","accountNo":"%s","accountName":"CHU TK MAU"}}
                }}}}}
                """, id, stk, stk, stk);
        return "<html><body><script id=\"__NEXT_DATA__\" type=\"application/json\">" + json + "</script></body></html>";
    }

    @Test
    void oneSilentDecodeFailurePreventsVerification() {
        String page = "https://quybongsen.org/dong-gop/1/";
        String image = "https://img.vietqr.io/image/970422-1304-demo.jpg";
        String second = "https://img.vietqr.io/image/970422-0000-demo.jpg";
        fakeResponses.put(page, htmlOk("<title>Quỹ thử</title><div class='entry-content'><img src='"
                + image + "'><img src='" + second + "'></div>"));
        for (String src : List.of(image, second)) {
            fakeResponses.put(src, new RawHttpResponse(200, "image/png", null, null, new byte[] {1}));
        }
        when(aiWorkerClient.extractFromBytes(anyString(), any(), anyList(), anyBoolean()))
                .thenReturn(new ExtractResponse(List.of(new QrResultDto("q", true, "970422", "MB",
                        "1304", "QRIBFTTA", null)), List.of(), List.of(), List.of(), "", List.of(),
                        List.of(), null, List.of(), List.of(), List.of(obs(0, "970422", "MB", "1304"))));
        var result = policyEngineService.verifyMulti(null, List.of(page), List.of(), List.of(), false, true);
        assertThat(result.extractedAccounts()).hasSize(1);
        assertThat(result.riskStatus()).isEqualTo(RiskStatus.UNVERIFIED);
        assertThat(result.coverage().hasUnprocessedSources()).isTrue();
    }

    @Test
    void u05_quyHyVongParserReads8CardsAnd7QrImagesWithoutFalseNoAccountOrFalseGreen() {
        String qhvUrl = "https://quyhyvong.com/ung-ho";
        fakeResponses.put(qhvUrl, htmlOk(syntheticQuyHyVongHtml()));
        List<String> qrImgUrls = List.of(
                "https://quyhyvong.com/qr/vcb.jpg",
                "https://quyhyvong.com/qr/tpb.jpg",
                "https://quyhyvong.com/qr/tcb.jpg",
                "https://quyhyvong.com/qr/stb.png",
                "https://quyhyvong.com/qr/mb.png",
                "https://quyhyvong.com/qr/bidv.png",
                "https://quyhyvong.com/qr/agri.png");
        for (String imgUrl : qrImgUrls) {
            fakeResponses.put(imgUrl, new RawHttpResponse(200, "image/png", null, null, new byte[] {1, 2, 3}));
        }

        doAnswer(inv -> {
            List<ImagePayload> imgs = inv.getArgument(2);
            boolean needOcr = inv.getArgument(3);
            assertThat(imgs).hasSize(7);
            assertThat(needOcr).isFalse();
            return new ExtractResponse(
                    List.of(
                            new QrResultDto("q0", true, "970436", "Vietcombank", "0011007300602", "QRIBFTTA", null),
                            new QrResultDto("q1", true, "970423", "TPBank", "73007300602", "QRIBFTTA", null),
                            new QrResultDto("q2", true, "970407", "Techcombank", "19132103682686", "QRIBFTTA", null),
                            new QrResultDto("q3", true, "970403", "Sacombank", "020058823385", "QRIBFTTA", null),
                            new QrResultDto("q4", true, "970422", "MB", "1304", "QRIBFTTA", null),
                            new QrResultDto("q5", true, "970418", "BIDV", "4278680868", "QRIBFTTA", null),
                            new QrResultDto("q6", true, "970405", "Agribank", "1500201104186", "QRIBFTTA", null)),
                    List.of(), List.of(), List.of(), "quy hy vong", List.of("quy hy"), List.of(), null, List.of(), List.of(),
                    List.of(
                            obs(0, "970436", "Vietcombank", "0011007300602"),
                            obs(1, "970423", "TPBank", "73007300602"),
                            obs(2, "970407", "Techcombank", "19132103682686"),
                            obs(3, "970403", "Sacombank", "020058823385"),
                            obs(4, "970422", "MB", "1304"),
                            obs(5, "970418", "BIDV", "4278680868"),
                            obs(6, "970405", "Agribank", "1500201104186")));
        }).when(aiWorkerClient).extractFromBytes(anyString(), any(), anyList(), anyBoolean());

        ScanVerifyResponse res = policyEngineService.verify(null, qhvUrl, null, List.of(), false);
        assertThat(res.sourceArticle()).isNotNull();
        assertThat(res.sourceArticle().fetchStatus()).isEqualTo("PARTIAL");
        assertThat(res.sourceArticle().imagesFoundCount()).isEqualTo(7);
        assertThat(res.sourceArticle().imagesProcessedCount()).isEqualTo(7);
        assertThat(res.qrObservations()).hasSize(7);
        assertThat(res.extractedAccounts()).anyMatch(a -> "0011007300602".equals(a.normalizedStk()));
        assertThat(res.extractedAccounts()).anyMatch(a -> "1304".equals(a.normalizedStk()));
        // Card #2 has no QR & several cards aren't in the 3-account test seed -> must not be green, and must NOT report conflict!
        assertThat(res.riskStatus()).isEqualTo(RiskStatus.UNVERIFIED);
        assertThat(res.sourceArticle().evidenceConsistent()).isNotEqualTo(Boolean.FALSE);
        assertThat(res.sourceArticle().evidenceSummary()).contains("7 QR trùng thông tin trên thẻ. 1 thẻ chưa có QR để đối chiếu.");
    }

    @Test
    void p1_quyHyVongCardQrActuallyMismatchedTriggersHighRiskAndConflict() {
        String qhvUrl = "https://quyhyvong.com/ung-ho";
        fakeResponses.put(qhvUrl, htmlOk(syntheticQuyHyVongHtml()));
        for (String imgUrl : List.of(
                "https://quyhyvong.com/qr/vcb.jpg", "https://quyhyvong.com/qr/tpb.jpg",
                "https://quyhyvong.com/qr/tcb.jpg", "https://quyhyvong.com/qr/stb.png",
                "https://quyhyvong.com/qr/mb.png", "https://quyhyvong.com/qr/bidv.png",
                "https://quyhyvong.com/qr/agri.png")) {
            fakeResponses.put(imgUrl, new RawHttpResponse(200, "image/png", null, null, new byte[] {1, 2, 3}));
        }

        // Card #1 (Vietcombank 0011007300602) QR image secretly holds a swapped MB account!
        doAnswer(inv -> new ExtractResponse(
                List.of(
                        new QrResultDto("q0", true, "970422", "MB", "888899990000", "QRIBFTTA", null),
                        new QrResultDto("q1", true, "970423", "TPBank", "73007300602", "QRIBFTTA", null),
                        new QrResultDto("q2", true, "970407", "Techcombank", "19132103682686", "QRIBFTTA", null),
                        new QrResultDto("q3", true, "970403", "Sacombank", "020058823385", "QRIBFTTA", null),
                        new QrResultDto("q4", true, "970422", "MB", "1304", "QRIBFTTA", null),
                        new QrResultDto("q5", true, "970418", "BIDV", "4278680868", "QRIBFTTA", null),
                        new QrResultDto("q6", true, "970405", "Agribank", "1500201104186", "QRIBFTTA", null)),
                List.of(), List.of(), List.of(), "quy hy vong", List.of("quy hy"), List.of(), null, List.of(), List.of(),
                List.of(
                        obs(0, "970422", "MB", "888899990000"),
                        obs(1, "970423", "TPBank", "73007300602"),
                        obs(2, "970407", "Techcombank", "19132103682686"),
                        obs(3, "970403", "Sacombank", "020058823385"),
                        obs(4, "970422", "MB", "1304"),
                        obs(5, "970418", "BIDV", "4278680868"),
                        obs(6, "970405", "Agribank", "1500201104186"))))
                .when(aiWorkerClient).extractFromBytes(anyString(), any(), anyList(), anyBoolean());

        ScanVerifyResponse mismatchRes = policyEngineService.verifyMulti(
                null, List.of(qhvUrl), List.of(), List.of(), false, true);
        assertThat(mismatchRes.riskStatus()).isEqualTo(RiskStatus.HIGH_RISK);
        assertThat(mismatchRes.flags()).contains(FlagCode.QR_TEXT_ACCOUNT_MISMATCH);
        assertThat(mismatchRes.sourceArticle().evidenceConsistent()).isEqualTo(Boolean.FALSE);
    }

    @Test
    void p0_unsupportedOrTimeoutOrEmptyUrlsPreserveExistingConflictAlertRegardlessOfOrder() {
        String tnUrl = "https://thiennguyen.app/donate-target/2119811529900609536";
        String noAccUrl = "https://vnexpress.net/bai-bao-khong-stk.html";
        String timeoutUrl = "https://vnexpress.net/slow-timeout.html";
        fakeResponses.put(tnUrl, htmlOk(syntheticThienNguyenHtml("2119811529900609536", "0999")));
        fakeResponses.put(noAccUrl, htmlOk("<html><body><article><h1>Tin thien nguyen</h1><p>Khong co stk.</p></article></body></html>"));

        doAnswer(inv -> {
            String txt = inv.getArgument(0);
            if (txt.contains("0999")) {
                return new ExtractResponse(
                        List.of(new QrResultDto("q", true, "970422", "MB", "0999", "QRIBFTTA", null)),
                        List.of(new TextStkDto("970422", "MB", "0999")),
                        List.of(new TextStkDto("970422", "MB", "0999")),
                        List.of(), "chien dich tn", List.of("chien dich"), List.of(), null, List.of(), List.of(),
                        List.of(new QrObservationExtractDto(
                                "url:qr:0", "url:qr:0", "CAMERA_RAW", null, 0, "VIETQR_ACCOUNT", "BANK_ACCOUNT",
                                true, true, "PARSED_BANK_ACCOUNT", "", "970422", "MB", "MB", "QRIBFTTA", "0999",
                                null, "BANK:970422:0999")));
            }
            return new ExtractResponse(
                    List.of(), List.of(), List.of(), List.of(), "tin thien nguyen",
                    List.of("tin thien"), List.of(), null, List.of(), List.of(), List.of());
        }).when(aiWorkerClient).extractFromBytes(anyString(), any(), anyList(), anyBoolean());

        var vcbResp = new ExtractResponse(
                List.of(new QrResultDto("q", true, "970436", "Vietcombank", "0011007300602", "QRIBFTTA", null)),
                List.of(), List.of(), List.of(), "", List.of(), List.of(), null, List.of(), List.of(),
                List.of(obs(0, "970436", "Vietcombank", "0011007300602")));
        when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(vcbResp);
        when(aiWorkerClient.extractMultiQr(any(), anyList(), anyList(), anyBoolean())).thenReturn(vcbResp);

        MockMultipartFile vcbImg = new MockMultipartFile("images", "vcb.png", "image/png", new byte[] {1, 2});

        ScanVerifyResponse base = policyEngineService.verifyMulti(
                null, List.of(tnUrl), List.of(), List.of(vcbImg), false, true);
        assertThat(base.riskStatus()).isEqualTo(RiskStatus.HIGH_RISK);
        assertThat(base.flags()).contains(FlagCode.QR_TEXT_ACCOUNT_MISMATCH);

        for (List<String> urls : List.of(
                List.of(tnUrl, "https://example.org"),
                List.of("https://example.org", tnUrl),
                List.of(tnUrl, "https://example.org", "https://example.com"),
                List.of(tnUrl, timeoutUrl))) {
            ScanVerifyResponse withExtra = policyEngineService.verifyMulti(
                    null, urls, List.of(), List.of(vcbImg), false, true);
            assertThat(withExtra.riskStatus()).isEqualTo(RiskStatus.HIGH_RISK);
            assertThat(withExtra.flags()).contains(FlagCode.QR_TEXT_ACCOUNT_MISMATCH);
            assertThat(withExtra.coverage().urlPartialOrFailedCount()).isGreaterThanOrEqualTo(1);
        }

        ScanVerifyResponse withEmptyAccountUrl = policyEngineService.verifyMulti(
                null, List.of(tnUrl, noAccUrl), List.of(), List.of(vcbImg), false, true);
        assertThat(withEmptyAccountUrl.riskStatus()).isEqualTo(RiskStatus.HIGH_RISK);
        assertThat(withEmptyAccountUrl.flags()).contains(FlagCode.QR_TEXT_ACCOUNT_MISMATCH);
        assertThat(withEmptyAccountUrl.sourceArticles().get(1).fetchStatus()).isEqualTo("NO_ACCOUNT_FOUND");
    }

    @Test
    void p1_closedCampaignPreservedEvenWithOneOrTwoUnsupportedUrls() {
        String closedCaption = "Chiến dịch lịch sử miền Trung đã hoàn thành giải ngân quỹ ủng hộ bão lũ 2024 MB Bank 55556666";
        var closedResp = new ExtractResponse(
                List.of(),
                List.of(new TextStkDto("970422", "MB Bank", "55556666")),
                List.of(new TextStkDto("970422", "MB Bank", "55556666")),
                List.of(),
                "chien dich lich su mien trung da hoan thanh giai ngan quy ung ho bao lu 2024 mb bank 55556666",
                MatcherService.extractWord2Grams("chien dich lich su mien trung da hoan thanh giai ngan quy ung ho bao lu 2024"),
                List.of(), null, List.of(), List.of(), List.of());
        when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(closedResp);
        when(aiWorkerClient.extractMultiQr(any(), anyList(), anyList(), anyBoolean())).thenReturn(closedResp);

        ScanVerifyResponse single = policyEngineService.verifyMulti(
                closedCaption, List.of(), List.of(), List.of(), false, true);
        assertThat(single.flags()).contains(FlagCode.CAMPAIGN_CLOSED);
        assertThat(single.diffMatch()).isNotNull();
        assertThat(single.diffMatch().campaignStatus()).isEqualTo("CLOSED");

        ScanVerifyResponse withTwoUnsupported = policyEngineService.verifyMulti(
                closedCaption, List.of("https://example.org", "https://example.com"), List.of(), List.of(), false, true);
        assertThat(withTwoUnsupported.flags()).contains(FlagCode.CAMPAIGN_CLOSED);
        assertThat(withTwoUnsupported.diffMatch()).isNotNull();
        assertThat(withTwoUnsupported.diffMatch().campaignStatus()).isEqualTo("CLOSED");
        assertThat(withTwoUnsupported.warnings()).anyMatch(w -> w.contains("Chiến dịch đã kết thúc"));
    }

    @Test
    void u01_u02_u03_u06_multiUrlOrderIsolationDedupeAndExplicitUncheck() {
        String tnUrl = "https://thiennguyen.app/donate-target/2119811529900609536";
        String qhvUrl = "https://quyhyvong.com/ung-ho";
        fakeResponses.put(tnUrl, htmlOk(syntheticThienNguyenHtml("2119811529900609536", "0999")));
        fakeResponses.put(qhvUrl, htmlOk("""
                <html><body><main>
                <div class="item-bank" data-name="Ngân hàng Vietcombank" data-owner="QUY HY VONG" data-number="0011007300602" data-qrcode="https://quyhyvong.com/qr/vcb.jpg"></div>
                </main></body></html>
                """));
        fakeResponses.put("https://quyhyvong.com/qr/vcb.jpg", new RawHttpResponse(200, "image/png", null, null, new byte[] {1, 2}));

        doAnswer(inv -> {
            String txt = inv.getArgument(0);
            if (txt.contains("0999")) {
                return new ExtractResponse(
                        List.of(new QrResultDto("q", true, "970422", "MB", "0999", "QRIBFTTA", null)),
                        List.of(new TextStkDto("970422", "MB", "0999")),
                        List.of(new TextStkDto("970422", "MB", "0999")),
                        List.of(), "chien dich tn", List.of("chien dich"), List.of(), null, List.of(), List.of(),
                        List.of(new QrObservationExtractDto(
                                "url:qr:0", "url:qr:0", "CAMERA_RAW", null, 0, "VIETQR_ACCOUNT", "BANK_ACCOUNT",
                                true, true, "PARSED_BANK_ACCOUNT", "", "970422", "MB", "MB", "QRIBFTTA", "0999",
                                null, "BANK:970422:0999")));
            }
            return new ExtractResponse(
                    List.of(new QrResultDto("q", true, "970436", "Vietcombank", "0011007300602", "QRIBFTTA", null)),
                    List.of(), List.of(), List.of(), "quy hy vong", List.of("quy hy"), List.of(), null, List.of(), List.of(),
                    List.of(obs(0, "970436", "Vietcombank", "0011007300602")));
        }).when(aiWorkerClient).extractFromBytes(anyString(), any(), anyList(), anyBoolean());

        // U01 + U06: Two independent campaigns pasted together -> preserved order, NOT HIGH_RISK mismatch!
        ScanVerifyResponse twoUrls = policyEngineService.verifyMulti(
                null,
                List.of(tnUrl + "?fbclid=abc123#top", qhvUrl, tnUrl),
                List.of(), List.of(), false, true);
        assertThat(twoUrls.sourceArticles()).hasSize(2);
        assertThat(twoUrls.sourceArticles().get(0).displayUrl()).isEqualTo(tnUrl);
        assertThat(twoUrls.sourceArticles().get(1).displayUrl()).isEqualTo(qhvUrl);
        assertThat(twoUrls.riskStatus()).isEqualTo(RiskStatus.UNVERIFIED);
        assertThat(twoUrls.flags()).doesNotContain(FlagCode.QR_TEXT_ACCOUNT_MISMATCH);
        assertThat(twoUrls.coverage().urlRequestedCount()).isEqualTo(2);
        assertThat(twoUrls.coverage().urlProcessedCount()).isEqualTo(2);

        // U01 reverse order
        ScanVerifyResponse reversed = policyEngineService.verifyMulti(
                null, List.of(qhvUrl, tnUrl), List.of(), List.of(), false, true);
        assertThat(reversed.sourceArticles().get(0).displayUrl()).isEqualTo(qhvUrl);
        assertThat(reversed.sourceArticles().get(1).displayUrl()).isEqualTo(tnUrl);

        // Closed campaign combined with 2 distinct valid URLs still keeps CAMPAIGN_CLOSED
        String closedCaption = "Chiến dịch lịch sử miền Trung đã hoàn thành giải ngân quỹ ủng hộ bão lũ 2024 MB Bank 55556666";
        var closedResp = new ExtractResponse(
                List.of(),
                List.of(new TextStkDto("970422", "MB Bank", "55556666")),
                List.of(new TextStkDto("970422", "MB Bank", "55556666")),
                List.of(),
                "chien dich lich su mien trung da hoan thanh giai ngan quy ung ho bao lu 2024 mb bank 55556666",
                MatcherService.extractWord2Grams("chien dich lich su mien trung da hoan thanh giai ngan quy ung ho bao lu 2024"),
                List.of(), null, List.of(), List.of(), List.of());
        when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(closedResp);
        when(aiWorkerClient.extractMultiQr(any(), anyList(), anyList(), anyBoolean())).thenReturn(closedResp);
        ScanVerifyResponse closedWithTwoRealUrls = policyEngineService.verifyMulti(
                closedCaption, List.of(tnUrl, qhvUrl), List.of(), List.of(), false, true);
        assertThat(closedWithTwoRealUrls.flags()).contains(FlagCode.CAMPAIGN_CLOSED);
        assertThat(closedWithTwoRealUrls.warnings()).anyMatch(w -> w.contains("Chiến dịch đã kết thúc"));

        // U03: explicitUrlSelection=true with empty urls and "STK 2022" in text -> ZERO URL fetches!
        int before = fetchedUrls.size();
        when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(new ExtractResponse(
                List.of(), List.of(new TextStkDto(null, null, "2022")),
                List.of(new TextStkDto(null, null, "2022")), List.of(),
                "stk 2022", List.of("stk 2022"), List.of(), null, List.of(), List.of(), List.of()));
        ScanVerifyResponse afterClear = policyEngineService.verifyMulti(
                "STK 2022", List.of(), List.of(), List.of(), false, true);
        assertThat(fetchedUrls).hasSize(before);
        assertThat(afterClear.sourceArticles()).isEmpty();
        assertThat(afterClear.riskStatus()).isEqualTo(RiskStatus.UNVERIFIED);
    }

    @Test
    void u04_u08_enforcesMax3UrlsAndKeepsSucceededUrlWhenAnotherFails() {
        assertThatThrownBy(() -> policyEngineService.verifyMulti(
                null,
                List.of(
                        "https://quyhyvong.com/a",
                        "https://quyhyvong.com/b",
                        "https://quyhyvong.com/c",
                        "https://quyhyvong.com/d"),
                List.of(), List.of(), false, true))
                .isInstanceOf(AppException.class)
                .hasMessageContaining("3");

        String okUrl = "https://quyhyvong.com/ung-ho";
        String failUrl = "https://vnexpress.net/loi-404.html";
        String badDomain = "https://unknown-charity.example.com/post";
        fakeResponses.put(okUrl, htmlOk("""
                <html><body><main>
                <div class="item-bank" data-name="Ngân hàng Vietcombank" data-owner="QUY HY VONG" data-number="0011007300602" data-qrcode="https://quyhyvong.com/qr/vcb.jpg"></div>
                </main></body></html>
                """));
        fakeResponses.put("https://quyhyvong.com/qr/vcb.jpg", new RawHttpResponse(200, "image/png", null, null, new byte[] {1, 2}));
        fakeResponses.put(failUrl, new RawHttpResponse(404, "text/html", null, null, new byte[0]));
        doAnswer(inv -> new ExtractResponse(
                List.of(new QrResultDto("q", true, "970436", "Vietcombank", "0011007300602", "QRIBFTTA", null)),
                List.of(), List.of(), List.of(), "quy hy vong", List.of("quy hy"), List.of(), null, List.of(), List.of(),
                List.of(obs(0, "970436", "Vietcombank", "0011007300602"))))
                .when(aiWorkerClient).extractFromBytes(anyString(), any(), anyList(), anyBoolean());

        MockMultipartFile vcbImg = new MockMultipartFile("images", "vcb.png", "image/png", new byte[] {1, 2});
        when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(new ExtractResponse(
                List.of(new QrResultDto("q", true, "970436", "Vietcombank", "0011007300602", "QRIBFTTA", null)),
                List.of(), List.of(), List.of(), "", List.of(), List.of(), null, List.of(), List.of(),
                List.of(obs(0, "970436", "Vietcombank", "0011007300602"))));

        ScanVerifyResponse mixed = policyEngineService.verifyMulti(
                null, List.of(okUrl, failUrl, badDomain), List.of(), List.of(vcbImg), false, true);
        assertThat(mixed.riskStatus()).isNotEqualTo(RiskStatus.VERIFIED_OFFICIAL);
        assertThat(mixed.sourceArticles()).hasSize(3);
        assertThat(mixed.sourceArticles().get(0).fetchStatus()).isEqualTo("SUCCESS");
        assertThat(mixed.sourceArticles().get(1).fetchStatus()).isEqualTo("FETCH_FAILED");
        assertThat(mixed.sourceArticles().get(1).retryable()).isTrue();
        assertThat(mixed.sourceArticles().get(2).fetchStatus()).isEqualTo("UNSUPPORTED_DOMAIN");
        assertThat(mixed.coverage().urlRequestedCount()).isEqualTo(3);
        assertThat(mixed.coverage().urlProcessedCount()).isEqualTo(1);
        assertThat(mixed.coverage().urlPartialOrFailedCount()).isEqualTo(2);
    }

    private static QrObservationExtractDto obs(int fileIdx, String bin, String bank, String stk) {
        return new QrObservationExtractDto(
                "img:" + fileIdx + ":qr:0",
                "img:" + fileIdx,
                "IMAGE",
                fileIdx,
                0,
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
}
