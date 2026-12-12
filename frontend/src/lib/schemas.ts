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

export const AccountSourceSchema = z.enum(["QR", "TEXT", "OCR"]);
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
});
export type ExtractedAccountDto = z.infer<typeof ExtractedAccountDtoSchema>;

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
  }),
  observability: z.object({
    layer1_latency_ms: z.number(),
    total_latency_ms: z.number(),
    ai_enabled_requested: z.boolean(),
  }),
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
