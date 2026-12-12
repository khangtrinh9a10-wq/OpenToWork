package com.donateguard.url;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.donateguard.campaign.CampaignDto.VerifiedAccountJson;
import com.donateguard.campaign.VerifiedCampaign;
import com.donateguard.common.PiiRedactionService;
import com.donateguard.report.ReportedCloneRepository;
import com.donateguard.scan.AiWorkerClient;
import com.donateguard.scan.AiWorkerClient.ExtractResponse;
import com.donateguard.scan.AiWorkerClient.ImagePayload;
import com.donateguard.scan.AiWorkerClient.OcrPageExtractDto;
import com.donateguard.scan.AiWorkerClient.QrResultDto;
import com.donateguard.scan.AiWorkerClient.TextStkDto;
import com.donateguard.scan.CampaignCacheService;
import com.donateguard.scan.CampaignCacheService.CacheSnapshot;
import com.donateguard.scan.MatcherService;
import com.donateguard.scan.ScanAuditLog;
import com.donateguard.scan.ScanAuditLogRepository;
import com.donateguard.scan.ScanDto.ScanVerifyResponse;
import com.donateguard.scan.ScanEnums.AiStatus;
import com.donateguard.scan.ScanEnums.FlagCode;
import com.donateguard.scan.ScanEnums.RiskStatus;
import com.donateguard.scan.PolicyEngineService;
import com.donateguard.url.SafeHttpFetcher.HttpTransport;
import com.donateguard.url.SafeHttpFetcher.RawHttpResponse;
import com.donateguard.whitelist.OfficialWhitelist;
import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class UrlIngestionAndThienNguyenTest {

    private AiWorkerClient aiWorkerClient;
    private CampaignCacheService cacheService;
    private ReportedCloneRepository reportedCloneRepository;
    private ScanAuditLogRepository auditLogRepository;
    private Map<String, RawHttpResponse> fakeResponses;
    private List<String> fetchedUrls;
    private PolicyEngineService policyEngineService;

    @BeforeEach
    void setUp() {
        aiWorkerClient = mock(AiWorkerClient.class);
        cacheService = mock(CampaignCacheService.class);
        reportedCloneRepository = mock(ReportedCloneRepository.class);
        auditLogRepository = mock(ScanAuditLogRepository.class);
        fakeResponses = new HashMap<>();
        fetchedUrls = new ArrayList<>();

        OfficialWhitelist mttqVcb = OfficialWhitelist.builder()
                .id(1L).organizationId("MTTQ_VN").organizationName("Ủy ban Trung ương MTTQ Việt Nam")
                .bankBin("970436").bankName("Vietcombank").normalizedStk("0011001932418")
                .accountHolder("MTTQ VN").sourceUrl("https://mattran.org.vn")
                .verifiedAt(OffsetDateTime.now(ZoneOffset.UTC)).isActive(true)
                .build();
        OfficialWhitelist hopeVcb = OfficialWhitelist.builder()
                .id(2L).organizationId("HOPE_VN").organizationName("Quỹ Hy vọng")
                .bankBin("970436").bankName("Vietcombank").normalizedStk("0011007300602")
                .accountHolder("QUY HY VONG").sourceUrl("https://quyhyvong.com/ung-ho")
                .verifiedAt(OffsetDateTime.now(ZoneOffset.UTC)).isActive(true)
                .build();
        VerifiedCampaign hopeCamp = VerifiedCampaign.builder()
                .id(4L).campaignCode("CAMP_2026_004").title("Quỹ Hy vọng — Ánh sáng học đường")
                .normalizedContent("quy hy vong anh sang hoc duong")
                .sourceName("Quỹ Hy vọng").sourceUrl("https://quyhyvong.com/ung-ho")
                .verifiedAccounts(List.of(
                        new VerifiedAccountJson("970436", "Vietcombank", "0011007300602", "QUY HY VONG")))
                .verifiedAt(OffsetDateTime.now(ZoneOffset.UTC)).status("ACTIVE")
                .build();

        CacheSnapshot snapshot = CampaignCacheService.buildSnapshot(List.of(mttqVcb, hopeVcb), List.of(hopeCamp));
        when(cacheService.getSnapshot()).thenReturn(snapshot);
        when(reportedCloneRepository.findByNormalizedStkInAndReviewStatus(anyList(), anyString())).thenReturn(List.of());
        when(reportedCloneRepository.findCommunityFlaggedStks(anyList(), anyLong())).thenReturn(List.of());

        UrlSecurityPolicy policy = new UrlSecurityPolicy(
                UrlSecurityPolicy.DEFAULT_PAGE_HOSTS,
                UrlSecurityPolicy.DEFAULT_IMAGE_HOST_SUFFIXES,
                host -> {
                    if ("mattran.org.vn".equals(host)) {
                        return new InetAddress[] {InetAddress.getByAddress(new byte[] {10, 0, 0, 5})};
                    }
                    if ("baochinhphu.vn".equals(host)) {
                        byte[] mapped = new byte[16];
                        mapped[10] = (byte) 0xFF;
                        mapped[11] = (byte) 0xFF;
                        mapped[12] = 127;
                        mapped[15] = 1;
                        return new InetAddress[] {InetAddress.getByAddress(mapped)};
                    }
                    if ("vietnamnet.vn".equals(host)) {
                        return new InetAddress[] {InetAddress.getByAddress(new byte[] {(byte) 169, (byte) 254, (byte) 169, (byte) 254})};
                    }
                    if ("redcross.org.vn".equals(host)) {
                        byte[] ula = new byte[16];
                        ula[0] = (byte) 0xFD;
                        ula[15] = 1;
                        return new InetAddress[] {InetAddress.getByAddress(ula)};
                    }
                    return new InetAddress[] {InetAddress.getByAddress(new byte[] {93, (byte) 184, (byte) 216, 34})};
                });

        HttpTransport transport = (target, maxBytes, ctMs, rtMs, isImg) -> {
            String url = target.fetchUri().toASCIIString();
            fetchedUrls.add(url);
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

    private static String syntheticThienNguyenHtml(
            String id,
            String name,
            long targetAmount,
            String status,
            String descriptionHtml,
            String bankCode1,
            String bankName1,
            String stk1,
            String holder1,
            String bankCode2,
            String bankName2,
            String stk2,
            String holder2,
            String vietQr) {
        String json = String.format(
                """
                {
                  "props": {
                    "pageProps": {
                      "pageData": {
                        "item": {
                          "id": "%s",
                          "name": "%s",
                          "targetAmount": %d,
                          "actualAmount": 12500000,
                          "status": "%s",
                          "description": "%s",
                          "bankAccount": {
                            "bankCode": "%s",
                            "bankName": "%s",
                            "accountNo": "%s",
                            "accountName": "%s",
                            "accountBalance": 99999999
                          },
                          "payment": {
                            "vietQrCode": "%s",
                            "mbAppDeepLinkUrl": "mbbank://transfer?acc=99998888",
                            "bankAccount": {
                              "bankCode": "%s",
                              "bankName": "%s",
                              "accountNo": "%s",
                              "accountName": "%s"
                            }
                          },
                          "listDonateTargets": [
                            {"id": "8888888888888888888", "bankAccount": {"accountNo": "77776666"}}
                          ],
                          "owner": {"phone": "0909111222", "name": "Chủ trang thử nghiệm"}
                        }
                      }
                    }
                  }
                }
                """,
                id,
                name,
                targetAmount,
                status,
                descriptionHtml.replace("\"", "\\\""),
                bankCode1,
                bankName1,
                stk1,
                holder1,
                vietQr,
                bankCode2,
                bankName2,
                stk2,
                holder2);
        return "<!doctype html><html><head><title>" + name + "</title></head><body>"
                + "<div id='__next'><p>Trang tải bằng Next.js</p></div>"
                + "<script id=\"__NEXT_DATA__\" type=\"application/json\">" + json + "</script>"
                + "</body></html>";
    }

    @Test
    void section4_generalArticleCasesAndSsrfAndNoNetworkRegression() {
        // Case 1 & 6: Article body has leading-zero STK + ads/comments have noise STK -> ads/comments ignored
        String newsUrl = "https://vnexpress.net/chung-tay-ho-tro-vung-lu-123456.html";
        String newsHtml = """
                <html><head><title>Chung tay hỗ trợ vùng lũ</title></head><body>
                <nav>Menu STK 9999888877 MB</nav>
                <article>
                  <h1>Chung tay hỗ trợ vùng lũ</h1>
                  <p>Mọi đóng góp xin chuyển về Ủy ban Trung ương MTTQ Việt Nam, Vietcombank STK 0011001932418.</p>
                </article>
                <div class="comments"><p>Bình luận spam: STK 5555444433 MB</p></div>
                <div class="ads-box"><p>Quảng cáo: STK 6666555544 BIDV</p></div>
                </body></html>
                """;
        fakeResponses.put(newsUrl, htmlOk(newsHtml));
        doAnswer(inv -> {
            String txt = inv.getArgument(0);
            assertThat(txt).doesNotContain("5555444433").doesNotContain("6666555544").doesNotContain("9999888877");
            return new ExtractResponse(
                    List.of(),
                    List.of(new TextStkDto("970436", "Vietcombank", "0011001932418")),
                    List.of(new TextStkDto("970436", "Vietcombank", "0011001932418")),
                    List.of(),
                    "mttq vietcombank 0011001932418",
                    List.of("mttq vietcombank"),
                    List.of(),
                    null,
                    List.of(),
                    List.of());
        }).when(aiWorkerClient).extractFromBytes(anyString(), any(), anyList(), anyBoolean());

        ScanVerifyResponse okNews = policyEngineService.verify(null, newsUrl, null, List.of(), false);
        assertThat(okNews.riskStatus()).isEqualTo(RiskStatus.VERIFIED_OFFICIAL);
        assertThat(okNews.extractedAccounts().getFirst().source()).isEqualTo("ARTICLE_TEXT");
        assertThat(okNews.extractedAccounts().getFirst().normalizedStk()).isEqualTo("0011001932418");
        assertThat(okNews.aiAnalysis().aiStatus()).isEqualTo(AiStatus.SKIPPED_DETERMINISTIC_HIT);

        // Case 2: Long article > 12,000 chars with STK at tail -> PARTIAL blocks VERIFIED_OFFICIAL
        String longUrl = "https://tuoitre.vn/bai-dai-12000-ky-tu.htm";
        String filler = "Đây là đoạn tường thuật dài về tình hình mưa lũ tại địa phương. ".repeat(240);
        String longHtml = "<html><body><article><h1>Bài dài</h1><p>" + filler + "</p>"
                + "<p>Chuyển khoản về Vietcombank STK 0011001932418</p></article></body></html>";
        fakeResponses.put(longUrl, htmlOk(longHtml));
        doReturn(new ExtractResponse(
                        List.of(),
                        List.of(new TextStkDto("970436", "Vietcombank", "0011001932418")),
                        List.of(new TextStkDto("970436", "Vietcombank", "0011001932418")),
                        List.of(),
                        "chuyen khoan ve vietcombank",
                        List.of("chuyen khoan"),
                        List.of(),
                        null,
                        List.of(),
                        List.of()))
                .when(aiWorkerClient).extractFromBytes(anyString(), any(), anyList(), anyBoolean());
        ScanVerifyResponse partialLong = policyEngineService.verify(null, longUrl, null, List.of(), false);
        assertThat(partialLong.sourceArticle().completeness()).isEqualTo("PARTIAL");
        assertThat(partialLong.riskStatus()).isNotEqualTo(RiskStatus.VERIFIED_OFFICIAL);

        // Case 3: Image-only QR in article (needs OCR/QR)
        String imgNewsUrl = "https://thanhnien.vn/tin-co-anh-qr.htm";
        String imgCdnUrl = "https://cdn.thanhnien.vn/uploads/qr-chuyen-khoan.png";
        fakeResponses.put(imgNewsUrl, htmlOk("<html><body><article><h1>Tin ảnh QR</h1>"
                + "<img src=\"https://cdn.thanhnien.vn/uploads/qr-chuyen-khoan.png\" alt=\"Mã QR chuyển khoản\"/>"
                + "</article></body></html>"));
        fakeResponses.put(imgCdnUrl, new RawHttpResponse(200, "image/png", null, null, new byte[] {1, 2, 3, 4}));
        doAnswer(inv -> {
            List<ImagePayload> imgs = inv.getArgument(2);
            boolean needOcr = inv.getArgument(3);
            assertThat(imgs).hasSize(1);
            assertThat(needOcr).isTrue();
            return new ExtractResponse(
                    List.of(new QrResultDto("qr", true, "970436", "Vietcombank", "0011001932418", "QRIBFTTA", null)),
                    List.of(),
                    List.of(),
                    List.of(),
                    "tin anh qr",
                    List.of("tin anh"),
                    List.of(),
                    null,
                    List.of(),
                    List.of(new OcrPageExtractDto(0, "", false, List.of(),
                            List.of(new QrResultDto("qr", true, "970436", "Vietcombank", "0011001932418", "QRIBFTTA", null)))));
        }).when(aiWorkerClient).extractFromBytes(anyString(), any(), anyList(), anyBoolean());
        ScanVerifyResponse imgNewsRes = policyEngineService.verify(null, imgNewsUrl, null, List.of(), false);
        assertThat(imgNewsRes.riskStatus()).isEqualTo(RiskStatus.VERIFIED_OFFICIAL);
        assertThat(imgNewsRes.extractedAccounts().getFirst().source()).isEqualTo("ARTICLE_QR");

        // Case 4 & 5: Caption soliciting MTTQ + article has Hope VCB QR -> SUSPICIOUS, never green
        String hopeNewsUrl = "https://quyhyvong.com/tin-moi.html";
        fakeResponses.put(hopeNewsUrl, htmlOk("<html><body><article><p>Trang hướng dẫn</p>"
                + "<img src=\"https://quyhyvong.com/qr-hope.png\" alt=\"VietQR\"/></article></body></html>"));
        fakeResponses.put("https://quyhyvong.com/qr-hope.png",
                new RawHttpResponse(200, "image/png", null, null, new byte[] {9, 8, 7}));
        doReturn(new ExtractResponse(List.of(), List.of(), "ung ho mttq viet nam", List.of("ung ho"), List.of(), null, List.of()))
                .when(aiWorkerClient).extract(any(), any(), anyList());
        doReturn(new ExtractResponse(
                        List.of(new QrResultDto("qr", true, "970436", "Vietcombank", "0011007300602", "QRIBFTTA", null)),
                        List.of(),
                        List.of(),
                        List.of(),
                        "trang huong dan",
                        List.of("trang huong"),
                        List.of(),
                        null,
                        List.of(),
                        List.of()))
                .when(aiWorkerClient).extractFromBytes(anyString(), any(), anyList(), anyBoolean());
        ScanVerifyResponse captionVsArticle = policyEngineService.verify(
                "Ủng hộ MTTQ Việt Nam", hopeNewsUrl, null, List.of(), false);
        assertThat(captionVsArticle.riskStatus()).isEqualTo(RiskStatus.SUSPICIOUS);

        // Case 7: Open article with no STK -> NO_ACCOUNT_FOUND
        String noStkUrl = "https://dantri.com.vn/tin-khong-co-stk.htm";
        fakeResponses.put(noStkUrl, htmlOk("<html><body><article><p>Hoạt động thiện nguyện mùa đông.</p></article></body></html>"));
        doReturn(new ExtractResponse(List.of(), List.of(), "hoat dong thien nguyen", List.of("hoat dong"), List.of(), null, List.of()))
                .when(aiWorkerClient).extractFromBytes(anyString(), any(), anyList(), anyBoolean());
        ScanVerifyResponse noStkRes = policyEngineService.verify(null, noStkUrl, null, List.of(), false);
        assertThat(noStkRes.riskStatus()).isEqualTo(RiskStatus.UNVERIFIED);
        assertThat(noStkRes.sourceArticle().fetchStatus()).isEqualTo("NO_ACCOUNT_FOUND");

        // Case 8: 403 / 404 / timeout -> FETCH_FAILED with manual input guidance
        String errUrl = "https://vnexpress.net/loi-403.html";
        fakeResponses.put(errUrl, new RawHttpResponse(403, "text/html", null, null, new byte[0]));
        ScanVerifyResponse errRes = policyEngineService.verify(null, errUrl, null, List.of(), false);
        assertThat(errRes.riskStatus()).isEqualTo(RiskStatus.UNVERIFIED);
        assertThat(errRes.sourceArticle().fetchStatus()).isEqualTo("FETCH_FAILED");
        assertThat(errRes.recommendedAction()).contains("Dán nội dung");

        // Case 9: SSRF & redirect out of scope blocked
        String redirectUrl = "https://vnexpress.net/chuyen-huong.html";
        fakeResponses.put(redirectUrl, new RawHttpResponse(302, "text/html", "https://169.254.169.254/latest/meta-data/", null, new byte[0]));
        ScanVerifyResponse redirectBlocked = policyEngineService.verify(null, redirectUrl, null, List.of(), false);
        assertThat(redirectBlocked.sourceArticle().fetchStatus()).isEqualTo("BLOCKED_UNSAFE_URL");

        for (String unsafeUrl : List.of(
                "http://vnexpress.net/insecure.html",
                "https://127.0.0.1/admin",
                "https://user:pass@vnexpress.net/auth",
                "https://mattran.org.vn/a",
                "https://baochinhphu.vn/a",
                "https://vietnamnet.vn/a",
                "https://redcross.org.vn/a")) {
            ScanVerifyResponse blocked = policyEngineService.verify(null, unsafeUrl, null, List.of(), false);
            assertThat(blocked.sourceArticle().fetchStatus()).isEqualTo("BLOCKED_UNSAFE_URL");
        }
        ScanVerifyResponse unsupported = policyEngineService.verify(null, "https://unknown-blog.example.com/post", null, List.of(), false);
        assertThat(unsupported.sourceArticle().fetchStatus()).isEqualTo("UNSUPPORTED_DOMAIN");

        // Case 11: Legacy text-only scan makes 0 outbound URL fetches
        int fetchesBefore = fetchedUrls.size();
        when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(
                new ExtractResponse(List.of(), List.of(new TextStkDto("970436", "Vietcombank", "0011001932418")),
                        "ung ho mttq", List.of("ung ho"), List.of(), null, List.of()));
        ScanVerifyResponse legacy = policyEngineService.verify("Ủng hộ MTTQ STK 0011001932418 Vietcombank", null, List.of(), false);
        assertThat(legacy.riskStatus()).isEqualTo(RiskStatus.VERIFIED_OFFICIAL);
        assertThat(fetchedUrls).hasSize(fetchesBefore);
    }

    @Test
    void section5_thienNguyenSyntheticSuite_TN01_to_TN09() {
        String targetId = "9000123456789012345";
        String cleanUrl = "https://thiennguyen.app/donate-target/" + targetId;
        String trackingUrl = cleanUrl + "?fbclid=IwAR_demo_token&utm_source=facebook#section";
        String syntheticStk = "0387";
        String syntheticName = "Chiến dịch Mái ấm Thử Nghiệm 99";
        String syntheticHolder = "NGUYỄN THỊ MINH THƯ";
        String syntheticPhone = "0909111222";

        // TN01, TN02, TN03, TN04, TN05, TN09:
        // HTML visible text has NO STK; JSON has valid item with 4-digit leading-zero STK 0387, decoys & tracking
        String tnHtml = syntheticThienNguyenHtml(
                targetId,
                syntheticName,
                45_000_000L,
                "ACTIVE",
                "<p>Ngân hàng: MB<br/>Số tài khoản: " + syntheticStk + "<br/>Chủ tài khoản: " + syntheticHolder
                        + "<br/>Hotline hỗ trợ: " + syntheticPhone + "</p>",
                "MB", "Ngân hàng TMCP Quân Đội", syntheticStk, "NGUYEN THI MINH THU",
                "MB", "Ngân hàng TMCP Quân Đội", syntheticStk, "NGUYEN THI MINH THU",
                "000201010211...");
        fakeResponses.put(cleanUrl, htmlOk(tnHtml));

        doAnswer(inv -> {
            String descText = inv.getArgument(0);
            String qr = inv.getArgument(1);
            assertThat(descText).contains(syntheticStk).doesNotContain("77776666");
            assertThat(qr).startsWith("000201");
            return new ExtractResponse(
                    List.of(new QrResultDto("qr", true, "970422", "MB", syntheticStk, "QRIBFTTA", null)),
                    List.of(new TextStkDto("970422", "MB", syntheticStk)),
                    List.of(new TextStkDto("970422", "MB", syntheticStk)),
                    List.of(),
                    "ngan hang mb so tai khoan " + syntheticStk,
                    List.of("ngan hang", "so tai"),
                    List.of(),
                    null,
                    List.of(),
                    List.of());
        }).when(aiWorkerClient).extractFromBytes(anyString(), anyString(), anyList(), anyBoolean());

        ScanVerifyResponse tnRes = policyEngineService.verify(null, trackingUrl, null, List.of(), false);
        assertThat(tnRes.riskStatus()).isEqualTo(RiskStatus.UNVERIFIED);
        assertThat(tnRes.sourceArticle()).isNotNull();
        assertThat(tnRes.sourceArticle().displayUrl()).isEqualTo(cleanUrl);
        assertThat(tnRes.sourceArticle().title()).isEqualTo(syntheticName);
        assertThat(tnRes.sourceArticle().targetAmount()).isEqualTo(45_000_000L);
        assertThat(tnRes.sourceArticle().holderNameFromText()).isEqualTo(syntheticHolder);
        assertThat(tnRes.sourceArticle().holderNameFromStructured()).isEqualTo("NGUYEN THI MINH THU");
        assertThat(tnRes.sourceArticle().evidenceConsistent()).isTrue();
        assertThat(tnRes.sourceArticle().evidenceSummary()).contains("Thông tin chuyển khoản trên trang trùng khớp");
        assertThat(tnRes.sourceArticle().evidenceSummary()).contains("Chưa có hồ sơ đối chiếu trong danh mục của DonateGuard");
        //TN04: must not extract decoy targetAmount, ID, or related campaign account 77776666
        assertThat(tnRes.extractedAccounts())
                .allSatisfy(a -> assertThat(a.normalizedStk()).isEqualTo(syntheticStk))
                .extracting("source")
                .containsExactlyInAnyOrder("ARTICLE_QR", "ARTICLE_STRUCTURED", "ARTICLE_TEXT");
        // TN09: Zero Gemini calls when default AI off + privacy audit log check
        verify(aiWorkerClient, never()).analyzeAi(any(), anyBoolean(), anyList());
        ArgumentCaptor<ScanAuditLog> logCaptor = ArgumentCaptor.forClass(ScanAuditLog.class);
        verify(auditLogRepository).save(logCaptor.capture());
        ScanAuditLog saved = logCaptor.getValue();
        assertThat(saved.getRedactedTextSnippet())
                .doesNotContain(syntheticStk)
                .doesNotContain(syntheticPhone)
                .doesNotContain("fbclid")
                .doesNotContain("__NEXT_DATA__");
        assertThat(saved.getExtractedStksMasked()).containsExactly("****");

        // TN06: Conflicting QR or conflicting payment.bankAccount -> HIGH_RISK
        String conflictId = "9000999999999999999";
        String conflictUrl = "https://thiennguyen.app/donate-target/" + conflictId;
        fakeResponses.put(conflictUrl, htmlOk(syntheticThienNguyenHtml(
                conflictId, "Chiến dịch Xung Đột", 10_000_000L, "ACTIVE",
                "<p>Ngân hàng: MB<br/>Số tài khoản: 0387</p>",
                "MB", "MB", "0387", "NGUYEN VAN A",
                "VCB", "Vietcombank", "0011009999999", "NGUYEN VAN B",
                "000201010211...")));
        doReturn(new ExtractResponse(
                        List.of(new QrResultDto("qr", true, "970422", "MB", "0387", "QRIBFTTA", null)),
                        List.of(new TextStkDto("970422", "MB", "0387")),
                        List.of(new TextStkDto("970422", "MB", "0387")),
                        List.of(),
                        "ngan hang mb",
                        List.of("ngan hang"),
                        List.of(),
                        null,
                        List.of(),
                        List.of()))
                .when(aiWorkerClient).extractFromBytes(anyString(), anyString(), anyList(), anyBoolean());
        ScanVerifyResponse tnConflict = policyEngineService.verify(null, conflictUrl, null, List.of(), false);
        assertThat(tnConflict.riskStatus()).isEqualTo(RiskStatus.HIGH_RISK);
        assertThat(tnConflict.flags()).contains(FlagCode.QR_TEXT_ACCOUNT_MISMATCH);
        assertThat(tnConflict.sourceArticle().evidenceConsistent()).isFalse();

        // TN07a: Mismatched item.id in JSON -> falls back to PARTIAL and blocks green
        String badIdUrl = "https://thiennguyen.app/donate-target/1111222233334444555";
        fakeResponses.put(badIdUrl, htmlOk(syntheticThienNguyenHtml(
                "9999999999999999999", "Chiến dịch Sai ID", 10_000_000L, "ACTIVE",
                "<p>Không có STK</p>",
                "MB", "MB", "0011001932418", "FAKE",
                "MB", "MB", "0011001932418", "FAKE",
                "")));
        doReturn(new ExtractResponse(List.of(), List.of(), List.of(), List.of(), "trang tai", List.of("trang tai"), List.of(), null, List.of(), List.of()))
                .when(aiWorkerClient).extractFromBytes(anyString(), any(), anyList(), anyBoolean());
        ScanVerifyResponse badIdRes = policyEngineService.verify(null, badIdUrl, null, List.of(), false);
        assertThat(badIdRes.riskStatus()).isNotEqualTo(RiskStatus.VERIFIED_OFFICIAL);
        assertThat(badIdRes.sourceArticle().completeness()).isEqualTo("PARTIAL");
        assertThat(badIdRes.warnings()).anyMatch(w -> w.contains("ID chiến dịch"));

        // TN07b: Corrupt JSON -> graceful PARTIAL fallback
        String badJsonUrl = "https://thiennguyen.app/donate-target/2222333344445555666";
        fakeResponses.put(badJsonUrl, htmlOk(
                "<html><body><main><p>Thông tin thử nghiệm</p></main>"
                        + "<script id=\"__NEXT_DATA__\" type=\"application/json\">{broken json</script></body></html>"));
        ScanVerifyResponse badJsonRes = policyEngineService.verify(null, badJsonUrl, null, List.of(), false);
        assertThat(badJsonRes.sourceArticle().completeness()).isEqualTo("PARTIAL");
        assertThat(badJsonRes.warnings()).anyMatch(w -> w.contains("Chưa đọc đủ thông tin"));

        // TN07c: Bad CRC QR on Thien Nguyen -> QR withheld, SUSPICIOUS + QR_CRC_INVALID
        String badCrcUrl = "https://thiennguyen.app/donate-target/" + targetId;
        fakeResponses.put(badCrcUrl, htmlOk(syntheticThienNguyenHtml(
                targetId, syntheticName, 45_000_000L, "ACTIVE",
                "<p>Ngân hàng: Vietcombank<br/>Số tài khoản: 0011007300602</p>",
                "VCB", "Vietcombank", "0011007300602", "QUY HY VONG",
                "VCB", "Vietcombank", "0011007300602", "QUY HY VONG",
                "000201...6304DEAD")));
        doReturn(new ExtractResponse(
                        List.of(),
                        List.of(new TextStkDto("970436", "Vietcombank", "0011007300602")),
                        List.of(new TextStkDto("970436", "Vietcombank", "0011007300602")),
                        List.of(),
                        "vietcombank 0011007300602",
                        List.of("vietcombank"),
                        List.of(),
                        null,
                        List.of("CRC-16 sai hoặc thiếu. Hãy kiểm tra lại ảnh QR."),
                        List.of()))
                .when(aiWorkerClient).extractFromBytes(anyString(), anyString(), anyList(), anyBoolean());
        ScanVerifyResponse badCrcRes = policyEngineService.verify(null, badCrcUrl, null, List.of(), false);
        assertThat(badCrcRes.riskStatus()).isEqualTo(RiskStatus.SUSPICIOUS);
        assertThat(badCrcRes.flags()).contains(FlagCode.QR_CRC_INVALID);

        // TN08: Extra user caption & user QR contradicting Thien Nguyen page -> HIGH_RISK, never green, user input kept
        fakeResponses.put(cleanUrl, htmlOk(tnHtml));
        doReturn(new ExtractResponse(
                        List.of(new QrResultDto("qr", true, "970436", "Vietcombank", "999900001111", "QRIBFTTA", null)),
                        List.of(),
                        "ung ho thien nguyen",
                        List.of("ung ho"),
                        List.of(),
                        null,
                        List.of()))
                .when(aiWorkerClient).extract(any(), any(), anyList());
        doReturn(new ExtractResponse(
                        List.of(new QrResultDto("qr", true, "970422", "MB", syntheticStk, "QRIBFTTA", null)),
                        List.of(new TextStkDto("970422", "MB", syntheticStk)),
                        List.of(new TextStkDto("970422", "MB", syntheticStk)),
                        List.of(),
                        "ngan hang mb",
                        List.of("ngan hang"),
                        List.of(),
                        null,
                        List.of(),
                        List.of()))
                .when(aiWorkerClient).extractFromBytes(anyString(), anyString(), anyList(), anyBoolean());
        ScanVerifyResponse userVsPage = policyEngineService.verify(
                "Mời chuyển qua QR cá nhân", cleanUrl, "000201...", List.of(), false);
        assertThat(userVsPage.riskStatus()).isEqualTo(RiskStatus.HIGH_RISK);
        assertThat(userVsPage.flags()).contains(FlagCode.QR_TEXT_ACCOUNT_MISMATCH);
        assertThat(userVsPage.extractedAccounts()).anyMatch(a -> "QR".equals(a.source()) && "999900001111".equals(a.normalizedStk()));
        assertThat(userVsPage.extractedAccounts()).anyMatch(a -> "ARTICLE_QR".equals(a.source()) && syntheticStk.equals(a.normalizedStk()));
    }
}
