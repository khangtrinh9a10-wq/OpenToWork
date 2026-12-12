import { z } from "zod";

export const RiskStatusSchema = z.enum([
  "HIGH_RISK_ACCOUNT_SWAP",
  "HIGH_RISK",
  "SUSPICIOUS",
  "UNVERIFIED",
  "VERIFIED_OFFICIAL",
]);
export type RiskStatus = z.infer<typeof RiskStatusSchema>;

export const AiStatusSchema = z.enum([
  "SKIPPED_DETERMINISTIC_HIT",
  "COMPLETED",
  "DISABLED",
  "UNAVAILABLE",
]);
export type AiStatus = z.infer<typeof AiStatusSchema>;

export const AccountSourceSchema = z.enum([
  "QR",
  "TEXT",
  "OCR",
  "ARTICLE_TEXT",
  "ARTICLE_OCR",
  "ARTICLE_QR",
  "ARTICLE_STRUCTURED",
]);
export type AccountSource = z.infer<typeof AccountSourceSchema>;

export const FlagCodeSchema = z.enum([
  "ACCOUNT_SWAP_DETECTED",
  "QR_TEXT_ACCOUNT_MISMATCH",
  "QR_CRC_INVALID",
  "ORG_IMPERSONATION",
  "CONFIRMED_SCAM_STK",
  "IMAGE_MATCH_ONLY",
  "COMMUNITY_FLAGGED",
  "AI_CONTEXT_CONTRADICTION",
  "OCR_FALLBACK_USED",
  "CAMPAIGN_CLOSED",
]);
export type FlagCode = z.infer<typeof FlagCodeSchema>;

export const ExtractedAccountDtoSchema = z.object({
  source: AccountSourceSchema,
  bank_bin: z.string().nullable(),
  bank_name: z.string().nullable(),
  normalized_stk: z.string(),
  is_verified: z.boolean(),
  verified_at: z.string().nullable().optional(),
  qr_crc_valid: z.boolean().nullable(),
  account_holder: z.string().nullable().optional(),
  file_index: z.number().nullable().optional(),
  source_id: z.string().nullable().optional(),
  qr_index: z.number().nullable().optional(),
  source_url_index: z.number().nullable().optional(),
  organization_name: z.string().nullable().optional(),
});
export type ExtractedAccountDto = z.infer<typeof ExtractedAccountDtoSchema>;

export const QrObservationDtoSchema = z.object({
  observation_id: z.string(),
  source_id: z.string(),
  channel: z.string(),
  file_index: z.number().nullable().optional(),
  qr_index: z.number().nullable().optional(),
  source_url_index: z.number().nullable().optional(),
  payload_type: z.string(),
  account_kind: z.string(),
  decoded: z.boolean(),
  crc_valid: z.boolean().nullable().optional(),
  status_code: z.string(),
  verification_status: z.string(),
  reason: z.string().nullable().optional(),
  bank_bin: z.string().nullable().optional(),
  bank_name: z.string().nullable().optional(),
  provider_hint: z.string().nullable().optional(),
  service_code: z.string().nullable().optional(),
  normalized_stk: z.string().nullable().optional(),
  masked_identifier: z.string().nullable().optional(),
  target_key: z.string().nullable().optional(),
  account_holder: z.string().nullable().optional(),
});
export type QrObservationDto = z.infer<typeof QrObservationDtoSchema>;

export const ScanCoverageDtoSchema = z.object({
  completeness: z.enum(["COMPLETE", "PARTIAL", "NONE"]),
  qr_detected_count: z.number(),
  qr_distinct_target_count: z.number(),
  qr_verified_target_count: z.number(),
  qr_unverified_target_count: z.number(),
  qr_unprocessed_count: z.number(),
  url_requested_count: z.number(),
  url_processed_count: z.number(),
  url_partial_or_failed_count: z.number(),
  has_unprocessed_sources: z.boolean(),
  summary_label: z.string(),
  unprocessed_reasons: z.array(z.string()).optional(),
});
export type ScanCoverageDto = z.infer<typeof ScanCoverageDtoSchema>;

export const OfficialAccountDtoSchema = z.object({
  bank_bin: z.string(),
  bank_name: z.string(),
  normalized_stk: z.string(),
  account_holder: z.string(),
});
export type OfficialAccountDto = z.infer<typeof OfficialAccountDtoSchema>;

export const SuspectAccountDtoSchema = z.object({
  bank_bin: z.string().nullable(),
  bank_name: z.string().nullable(),
  normalized_stk: z.string(),
});
export type SuspectAccountDto = z.infer<typeof SuspectAccountDtoSchema>;

export const DiffMatchDtoSchema = z.object({
  campaign_id: z.number(),
  campaign_code: z.string(),
  original_title: z.string(),
  source_name: z.string(),
  source_url: z.string(),
  verified_at: z.string(),
  campaign_status: z.enum(["ACTIVE", "CLOSED"]).nullable().optional(),
  text_containment_score: z.number().nullable(),
  tfidf_cosine_score: z.number().nullable(),
  image_min_hamming: z.number().nullable(),
  official_accounts: z.array(OfficialAccountDtoSchema),
  suspect_accounts: z.array(SuspectAccountDtoSchema),
});
export type DiffMatchDto = z.infer<typeof DiffMatchDtoSchema>;

export const AiReferenceLinkDtoSchema = z.object({
  url: z.string(),
  published: z.string().nullable().optional(),
  label: z.string().nullable().optional(),
});
export type AiReferenceLinkDto = z.infer<typeof AiReferenceLinkDtoSchema>;

export const OcrPageDtoSchema = z.object({
  file_index: z.number(),
  text: z.string(),
  ocr_unavailable: z.boolean().nullable().optional(),
  source_id: z.string().nullable().optional(),
  source_url_index: z.number().nullable().optional(),
  local_file_index: z.number().nullable().optional(),
});
export type OcrPageDto = z.infer<typeof OcrPageDtoSchema>;

export const SourceArticleDtoSchema = z.object({
  fetch_status: z.enum([
    "SUCCESS",
    "PARTIAL",
    "NO_ACCOUNT_FOUND",
    "UNSUPPORTED_DOMAIN",
    "BLOCKED_UNSAFE_URL",
    "FETCH_FAILED",
  ]),
  domain: z.string().nullable().optional(),
  display_url: z.string().nullable().optional(),
  title: z.string().nullable().optional(),
  fetched_at: z.string().nullable().optional(),
  completeness: z.enum(["COMPLETE", "PARTIAL", "NONE"]).nullable().optional(),
  target_amount: z.number().nullable().optional(),
  page_campaign_status: z.string().nullable().optional(),
  holder_name_from_text: z.string().nullable().optional(),
  holder_name_from_structured: z.string().nullable().optional(),
  evidence_consistent: z.boolean().nullable().optional(),
  evidence_summary: z.string().nullable().optional(),
  warnings: z.array(z.string()).optional(),
  source_id: z.string().nullable().optional(),
  source_index: z.number().nullable().optional(),
  retryable: z.boolean().nullable().optional(),
  images_found_count: z.number().nullable().optional(),
  images_processed_count: z.number().nullable().optional(),
  images_skipped_count: z.number().nullable().optional(),
  unprocessed_reasons: z.array(z.string()).optional(),
});
export type SourceArticleDto = z.infer<typeof SourceArticleDtoSchema>;

export const ScanVerifyResponseDtoSchema = z.object({
  scan_id: z.string(),
  risk_status: RiskStatusSchema,
  title: z.string(),
  summary: z.string(),
  limitation_note: z.string(),
  recommended_action: z.string(),
  flags: z.array(FlagCodeSchema),
  warnings: z.array(z.string()).optional(),
  extracted_accounts: z.array(ExtractedAccountDtoSchema),
  diff_match: DiffMatchDtoSchema.nullable(),
  ai_analysis: z.object({
    ai_status: AiStatusSchema,
    retryable: z.boolean(),
    ocr_extracted_text: z.string().nullable(),
    context_reasoning: z.string().nullable(),
    ai_reason: z.string().nullable().optional(),
    advisory_checks: z.array(z.string()).optional(),
    advisory_links: z.array(AiReferenceLinkDtoSchema).optional(),
    ocr_pages: z.array(OcrPageDtoSchema).optional(),
  }),
  observability: z.object({
    layer1_latency_ms: z.number(),
    total_latency_ms: z.number(),
    ai_enabled_requested: z.boolean(),
  }),
  source_article: SourceArticleDtoSchema.nullable().optional(),
  source_articles: z.array(SourceArticleDtoSchema).optional(),
  qr_observations: z.array(QrObservationDtoSchema).optional(),
  coverage: ScanCoverageDtoSchema.nullable().optional(),
});
export type ScanVerifyResponseDto = z.infer<typeof ScanVerifyResponseDtoSchema>;

export const OfficialWhitelistDtoSchema = z.object({
  id: z.number(),
  organization_id: z.string(),
  organization_name: z.string(),
  bank_bin: z.string(),
  bank_name: z.string(),
  normalized_stk: z.string(),
  account_holder: z.string(),
  source_url: z.string(),
  verified_at: z.string(),
});
export type OfficialWhitelistDto = z.infer<typeof OfficialWhitelistDtoSchema>;

export const VerifiedCampaignSummaryDtoSchema = z.object({
  id: z.number(),
  campaign_code: z.string(),
  title: z.string(),
  source_name: z.string(),
  source_url: z.string(),
  verified_accounts: z.array(OfficialAccountDtoSchema),
  verified_at: z.string(),
  status: z.enum(["ACTIVE", "CLOSED"]),
});
export type VerifiedCampaignSummaryDto = z.infer<
  typeof VerifiedCampaignSummaryDtoSchema
>;

export const ReportResponseDtoSchema = z.object({
  id: z.number(),
  review_status: z.enum(["PENDING_REVIEW", "CONFIRMED_SCAM", "REJECTED"]),
  message: z.string(),
  created_at: z.string(),
});
export type ReportResponseDto = z.infer<typeof ReportResponseDtoSchema>;

export const ErrorResponseDtoSchema = z.object({
  status: z.literal("error").optional(),
  error_code: z.string(),
  message: z.string(),
  retryable: z.boolean(),
  timestamp: z.string().optional(),
});
export type ErrorResponseDto = z.infer<typeof ErrorResponseDtoSchema>;

export interface CreateReportRequestDto {
  bank_bin: string | null;
  normalized_stk: string;
  suspect_url: string | null;
  reason: string;
  matched_campaign_id: number | null;
}
