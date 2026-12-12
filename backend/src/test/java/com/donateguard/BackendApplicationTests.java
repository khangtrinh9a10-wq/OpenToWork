package com.donateguard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.donateguard.campaign.CampaignDto.VerifiedAccountJson;
import com.donateguard.campaign.VerifiedCampaign;
import com.donateguard.campaign.VerifiedCampaignRepository;
import com.donateguard.report.ReportedCloneRepository;
import com.donateguard.scan.AiWorkerClient;
import com.donateguard.scan.AiWorkerClient.ExtractResponse;
import com.donateguard.scan.AiWorkerClient.QrObservationExtractDto;
import com.donateguard.scan.AiWorkerClient.QrResultDto;
import com.donateguard.scan.AiWorkerClient.TextStkDto;
import com.donateguard.scan.CampaignCacheService;
import com.donateguard.scan.MatcherService;
import com.donateguard.scan.ScanAuditLogRepository;
import com.donateguard.whitelist.OfficialWhitelist;
import com.donateguard.whitelist.OfficialWhitelistRepository;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class BackendApplicationTests {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private OfficialWhitelistRepository whitelistRepository;

    @Autowired
    private VerifiedCampaignRepository campaignRepository;

    @Autowired
    private ReportedCloneRepository reportRepository;

    @Autowired
    private ScanAuditLogRepository auditLogRepository;

    @Autowired
    private CampaignCacheService cacheService;

    @Autowired
    private JsonMapper jsonMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @MockitoBean
    private AiWorkerClient aiWorkerClient;

    private VerifiedCampaign seededCampaign;

    @BeforeEach
    void seedH2() {
        auditLogRepository.deleteAll();
        reportRepository.deleteAll();
        campaignRepository.deleteAll();
        whitelistRepository.deleteAll();

        whitelistRepository.save(OfficialWhitelist.builder()
                .organizationId("MTTQ_VN")
                .organizationName("Ủy ban Trung ương MTTQ Việt Nam")
                .bankBin("970436")
                .bankName("Vietcombank")
                .normalizedStk("0011001932418")
                .accountHolder("MTTQ VN")
                .sourceUrl("https://mattran.org.vn")
                .verifiedAt(OffsetDateTime.now(ZoneOffset.UTC))
                .isActive(true)
                .build());

        seededCampaign = campaignRepository.save(VerifiedCampaign.builder()
                .campaignCode("CAMP_2026_001")
                .title("Cứu trợ bão số 3 (Yagi)")
                .normalizedContent("uy ban trung uong mat tran to quoc viet nam keu goi ung ho dong bao bao yagi")
                .sourceName("MTTQ")
                .sourceUrl("https://mattran.org.vn")
                .verifiedAccounts(List.of(
                        new VerifiedAccountJson("970436", "Vietcombank", "0011001932418", "MTTQ VN")))
                .verifiedAt(OffsetDateTime.now(ZoneOffset.UTC))
                .status("ACTIVE")
                .build());

        cacheService.reload();
    }

    @Test
    void listsWhitelistsAndCampaignsInSnakeCase() throws Exception {
        mockMvc.perform(get("/api/v1/whitelists").param("q", "MTTQ"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].organization_id").value("MTTQ_VN"))
                .andExpect(jsonPath("$[0].normalized_stk").value("0011001932418"));

        mockMvc.perform(get("/api/v1/campaigns"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].campaign_code").value("CAMP_2026_001"))
                .andExpect(jsonPath("$[0].verified_accounts[0].bank_bin").value("970436"));

        mockMvc.perform(get("/api/v1/campaigns/{id}", seededCampaign.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.normalized_content").isNotEmpty());
    }

    @Test
    void blocksCommunityReportAgainstOfficialWhitelistWith409Conflict() throws Exception {
        String body = """
                {
                  "bank_bin": "970436",
                  "normalized_stk": "0011001932418",
                  "reason": "Thử gắn cờ tài khoản chính thống"
                }
                """;
        mockMvc.perform(post("/api/v1/reports")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error_code").value("PROTECTED_OFFICIAL_ACCOUNT"))
                .andExpect(jsonPath("$.retryable").value(false));
    }

    @Test
    void acceptsValidReportAndRedactsPiiInReason() throws Exception {
        String body = """
                {
                  "bank_bin": "970422",
                  "normalized_stk": "9999888877",
                  "suspect_url": "https://example.com/fake",
                  "reason": "Kẻ gian dùng SĐT 0912345678 để giả mạo"
                }
                """;
        mockMvc.perform(post("/api/v1/reports")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.review_status").value("PENDING_REVIEW"));

        assertThat(reportRepository.findAll()).hasSize(1);
        assertThat(reportRepository.findAll().getFirst().getReason())
                .doesNotContain("0912345678")
                .contains("[REDACTED_PHONE]");
    }

    @Test
    void verifiesScanReturnsSnakeCaseContractAndSavesMaskedAuditLog() throws Exception {
        when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(new ExtractResponse(
                List.of(),
                List.of(new TextStkDto("970436", "Vietcombank", "0011001932418")),
                "ung ho mttq",
                List.of("ung ho"),
                List.of(),
                null,
                List.of()));

        MvcResult result = mockMvc.perform(multipart("/api/v1/scans/verify")
                        .param("text", "Ủng hộ MTTQ STK 0011001932418 SĐT 0987654321")
                        .param("enable_ai", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.risk_status").value("VERIFIED_OFFICIAL"))
                .andExpect(jsonPath("$.extracted_accounts[0].is_verified").value(true))
                .andExpect(jsonPath("$.extracted_accounts[0].normalized_stk").value("0011001932418"))
                .andExpect(jsonPath("$.ai_analysis.ai_status").value("SKIPPED_DETERMINISTIC_HIT"))
                .andExpect(jsonPath("$.observability.ai_enabled_requested").value(true))
                .andReturn();

        JsonNode json = jsonMapper.readTree(result.getResponse().getContentAsString());
        String scanId = json.get("scan_id").asString();

        mockMvc.perform(get("/api/v1/scans/{scan_id}", scanId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(scanId))
                .andExpect(jsonPath("$.risk_status").value("VERIFIED_OFFICIAL"));

        var savedLog = auditLogRepository.findAll().getFirst();
        assertThat(savedLog.getRedactedTextSnippet()).doesNotContain("0987654321").doesNotContain("0011001932418");
        assertThat(savedLog.getExtractedStksMasked()).containsExactly("******2418");
    }

    @Test
    void rejectsEmptyScanWithStandardErrorResponse() throws Exception {
        mockMvc.perform(multipart("/api/v1/scans/verify"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error_code").value("INVALID_INPUT"))
                .andExpect(jsonPath("$.retryable").value(false))
                .andExpect(jsonPath("$.timestamp").isNotEmpty());
    }

    @Test
    void hydratesSnakeCaseJsonbCampaignAccountsIntoRamCacheAndProtectsCampaignOnlyAccounts() throws Exception {
        String campaignText = "quy ca nuoc chung tay xoa nha tam nha dot nat cho ho ngheo ho can ngheo "
                + "do bo tai chinh va bao dien tu chinh phu cong khai tai khoan tiep nhan ung ho";
        jdbcTemplate.update(
                """
                INSERT INTO verified_campaigns
                  (campaign_code, title, normalized_content, source_name, source_url,
                   verified_accounts, image_phashes, image_dhashes, verified_at, status)
                VALUES (?, ?, ?, ?, ?, ? FORMAT JSON, JSON '[]', JSON '[]', CURRENT_TIMESTAMP, 'ACTIVE')
                """,
                "CAMP_SQL_003",
                "Quỹ xóa nhà tạm",
                campaignText,
                "Báo Điện tử Chính phủ",
                "https://baochinhphu.vn/xoa-nha-tam",
                "[{\"bank_bin\":\"970418\",\"bank_name\":\"BIDV\",\"normalized_stk\":\"9990016666\",\"account_holder\":\"QUY XOA NHA TAM\"}]");
        cacheService.reload();

        // 1. Campaign-only STK (not in official_whitelists) must still return 409 Conflict on report
        mockMvc.perform(post("/api/v1/reports")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bank_bin": "970418",
                                  "normalized_stk": "9990016666",
                                  "reason": "Thử báo cáo STK chỉ thuộc chiến dịch"
                                }
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error_code").value("PROTECTED_OFFICIAL_ACCOUNT"));

        // 2. Scanning matching campaign text with its official STK must return VERIFIED_OFFICIAL (never false ACCOUNT_SWAP)
        when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(new ExtractResponse(
                List.of(),
                List.of(new TextStkDto("970418", "BIDV", "9990016666")),
                campaignText,
                MatcherService.extractWord2Grams(campaignText),
                List.of(),
                null,
                List.of()));

        mockMvc.perform(multipart("/api/v1/scans/verify")
                        .param("text", campaignText + " STK 9990016666 BIDV")
                        .param("enable_ai", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.risk_status").value("VERIFIED_OFFICIAL"))
                .andExpect(jsonPath("$.diff_match.official_accounts[0].normalized_stk").value("9990016666"));
    }

    @Test
    void returnsClient4xxErrorsInsteadOf500ForMalformedJsonWrongMediaTypeAndOversizedText() throws Exception {
        mockMvc.perform(post("/api/v1/reports")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{invalid json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error_code").value("INVALID_JSON"))
                .andExpect(jsonPath("$.retryable").value(false));

        mockMvc.perform(post("/api/v1/scans/verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.error_code").value("UNSUPPORTED_MEDIA_TYPE"));

        mockMvc.perform(multipart("/api/v1/scans/verify")
                        .param("text", "a".repeat(12_001)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error_code").value("INVALID_INPUT"));
    }

    @Test
    void defaultsEnableAiToFalseWhenOmittedAndRedactsShortStksInAuditLog() throws Exception {
        when(aiWorkerClient.extract(any(), any(), anyList())).thenReturn(new ExtractResponse(
                List.of(),
                List.of(new TextStkDto("970422", "MB", "4123")),
                "ho tro ca nhan stk 4123 mb",
                List.of("ho tro"),
                List.of(),
                null,
                List.of()));

        mockMvc.perform(multipart("/api/v1/scans/verify")
                        .param("text", "Hỗ trợ cá nhân STK MB 4123 năm 2025"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.risk_status").value("UNVERIFIED"))
                .andExpect(jsonPath("$.ai_analysis.ai_status").value("DISABLED"))
                .andExpect(jsonPath("$.ai_analysis.ai_reason").value("DISABLED"))
                .andExpect(jsonPath("$.ai_analysis.retryable").value(false))
                .andExpect(jsonPath("$.observability.ai_enabled_requested").value(false));

        var savedLog = auditLogRepository.findAll().getFirst();
        assertThat(savedLog.getRedactedTextSnippet()).doesNotContain("4123").contains("năm 2025");
        assertThat(savedLog.getExtractedStksMasked()).containsExactly("****");
    }

    @Test
    void bindsRepeatedQrPayloadsAndUrlsViaHttpMultipartWithoutCommaSplittingAndEnforcesLimits() throws Exception {
        var vcbObs = new QrObservationExtractDto(
                "raw:0:qr:0", "raw:0", "CAMERA_RAW", null, 0, "VIETQR_ACCOUNT", "BANK_ACCOUNT",
                true, true, "PARSED_BANK_ACCOUNT", "", "970436", "Vietcombank", "Vietcombank",
                "QRIBFTTA", "0011001932418", null, "BANK:970436:0011001932418");
        var momoObs = new QrObservationExtractDto(
                "raw:1:qr:1", "raw:1", "CAMERA_RAW", null, 1, "WALLET_VIETQR", "WALLET",
                true, true, "UNSUPPORTED_WALLET_IDENTIFIER", "Đã đọc QR, chưa hỗ trợ đối chiếu định danh ví này.",
                "971025", null, "MoMo", "QRIBFTTA", null, "Ví MoMo (định danh đã che)", "WALLET:971025:abc123def456");
        when(aiWorkerClient.extractMultiQr(any(), anyList(), anyList(), org.mockito.ArgumentMatchers.anyBoolean()))
                .thenReturn(new ExtractResponse(
                        List.of(new QrResultDto("q", true, "970436", "Vietcombank", "0011001932418", "QRIBFTTA", null)),
                        List.of(), List.of(), List.of(), "", List.of(), List.of(), null, List.of(), List.of(),
                        List.of(vcbObs, momoObs)));

        // Repeated qr_raw_payload with commas inside payload must NOT split on comma
        mockMvc.perform(multipart("/api/v1/scans/verify")
                        .param("qr_raw_payload", "000201_VCB,PART1")
                        .param("qr_raw_payload", "000201_MOMO,PART2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.risk_status").value("UNVERIFIED"))
                .andExpect(jsonPath("$.coverage.qr_detected_count").value(2))
                .andExpect(jsonPath("$.coverage.qr_verified_target_count").value(1))
                .andExpect(jsonPath("$.coverage.qr_unprocessed_count").value(1))
                .andExpect(jsonPath("$.qr_observations[1].provider_hint").value("MoMo"));

        // Repeated url fields with commas in path & explicit_url_selection=true
        mockMvc.perform(multipart("/api/v1/scans/verify")
                        .param("url", "https://unknown-one.example.com/a,b")
                        .param("url", "https://unknown-two.example.com/c,d")
                        .param("explicit_url_selection", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.risk_status").value("UNVERIFIED"))
                .andExpect(jsonPath("$.source_articles.length()").value(2))
                .andExpect(jsonPath("$.source_articles[0].domain").value("unknown-one.example.com"))
                .andExpect(jsonPath("$.source_articles[1].domain").value("unknown-two.example.com"));

        // Over 3 URLs rejected with 400 TOO_MANY_URLS (no silent truncation)
        mockMvc.perform(multipart("/api/v1/scans/verify")
                        .param("url", "https://example.com/1")
                        .param("url", "https://example.com/2")
                        .param("url", "https://example.com/3")
                        .param("url", "https://example.com/4")
                        .param("explicit_url_selection", "true"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error_code").value("TOO_MANY_URLS"));
    }
}
