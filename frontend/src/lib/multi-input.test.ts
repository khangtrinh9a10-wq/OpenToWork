import assert from "node:assert/strict";
import test from "node:test";
import { ScanVerifyResponseDtoSchema } from "./schemas";
import {
  MAX_SCAN_URLS,
  extractNormalizedUrls,
  normalizeUrlForDedupe,
  stripUrlsFromCaption,
} from "./utils";

test("extracts multiple URLs, deduplicates tracking variants, preserves long IDs, and strips URLs from caption", () => {
  const tnId = "2119811529900609536";
  const raw = [
    `Xem chiến dịch https://thiennguyen.app/donate-target/${tnId}?fbclid=demo_123&utm_source=fb#top`,
    "và https://quyhyvong.com/ung-ho.",
    `Bản lặp: https://thiennguyen.app/donate-target/${tnId}`,
  ].join("\n");

  const items = extractNormalizedUrls(raw);
  assert.equal(items.length, 2);
  assert.equal(
    items[0].canonicalUrl,
    `https://thiennguyen.app/donate-target/${tnId}`
  );
  assert.equal(items[0].rawMatches.length, 2);
  assert.equal(items[1].canonicalUrl, "https://quyhyvong.com/ung-ho");

  const stripped = stripUrlsFromCaption(raw);
  assert.equal(stripped.includes("2119811529900609536"), false);
  assert.equal(stripped.includes("fbclid"), false);
  assert.equal(stripped.includes("quyhyvong"), false);

  // Replacing URL with "STK 2022" leaves 0 URLs
  assert.deepEqual(extractNormalizedUrls("STK 2022"), []);
  assert.equal(normalizeUrlForDedupe("https://quyhyvong.com/ung-ho?utm_medium=cpc"), "https://quyhyvong.com/ung-ho");
  assert.equal(MAX_SCAN_URLS, 3);
});

test("validates multi-QR coverage and multi-URL response schema", () => {
  const samplePayload = {
    scan_id: "11111111-1111-1111-1111-111111111111",
    risk_status: "UNVERIFIED",
    title: "Chưa xác minh đủ toàn bộ nguồn · Đã phát hiện 2 mã QR · 1 khớp danh mục · 1 chưa đối chiếu được",
    summary: "Một mã khớp và một mã ví chưa đối chiếu được.",
    limitation_note: "Giới hạn đối chiếu.",
    recommended_action: "Kiểm tra trực tiếp.",
    flags: [],
    warnings: [],
    extracted_accounts: [
      {
        source: "QR",
        bank_bin: "970436",
        bank_name: "Vietcombank",
        normalized_stk: "0011007300602",
        is_verified: true,
        qr_crc_valid: true,
        file_index: 0,
        source_id: "user_img:0",
        qr_index: 0,
      },
    ],
    diff_match: null,
    ai_analysis: {
      ai_status: "DISABLED",
      retryable: false,
      ocr_extracted_text: null,
      context_reasoning: null,
      ocr_pages: [],
    },
    observability: {
      layer1_latency_ms: 12,
      total_latency_ms: 15,
      ai_enabled_requested: false,
    },
    source_article: null,
    source_articles: [],
    qr_observations: [
      {
        observation_id: "user_img:0:qr:0",
        source_id: "user_img:0",
        channel: "IMAGE",
        file_index: 0,
        qr_index: 0,
        payload_type: "VIETQR_ACCOUNT",
        account_kind: "BANK_ACCOUNT",
        decoded: true,
        crc_valid: true,
        status_code: "PARSED_BANK_ACCOUNT",
        verification_status: "VERIFIED_MATCH",
        reason: "",
        bank_bin: "970436",
        bank_name: "Vietcombank",
        normalized_stk: "0011007300602",
      },
      {
        observation_id: "user_img:1:qr:0",
        source_id: "user_img:1",
        channel: "IMAGE",
        file_index: 1,
        qr_index: 0,
        payload_type: "WALLET_VIETQR",
        account_kind: "WALLET",
        decoded: true,
        crc_valid: true,
        status_code: "UNSUPPORTED_WALLET_IDENTIFIER",
        verification_status: "UNSUPPORTED",
        reason: "Đã đọc QR, chưa hỗ trợ đối chiếu định danh ví này.",
        bank_bin: "971025",
        provider_hint: "MoMo",
        masked_identifier: "Ví MoMo (định danh đã che)",
      },
    ],
    coverage: {
      completeness: "PARTIAL",
      qr_detected_count: 2,
      qr_distinct_target_count: 2,
      qr_verified_target_count: 1,
      qr_unverified_target_count: 0,
      qr_unprocessed_count: 1,
      url_requested_count: 0,
      url_processed_count: 0,
      url_partial_or_failed_count: 0,
      has_unprocessed_sources: true,
      summary_label: "Đã phát hiện 2 mã QR · 1 khớp danh mục · 1 chưa đối chiếu được",
      unprocessed_reasons: ["Đã đọc QR, chưa hỗ trợ đối chiếu định danh ví này."],
    },
  };

  const parsed = ScanVerifyResponseDtoSchema.safeParse(samplePayload);
  assert.equal(parsed.success, true);
});
