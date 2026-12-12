"use client";

import {
  AlertOctagon,
  AlertTriangle,
  ExternalLink,
  Flag,
  Globe,
  HelpCircle,
  Info,
  RefreshCw,
  ShieldAlert,
  ShieldCheck,
} from "lucide-react";
import type {
  ExtractedAccountDto,
  RiskStatus,
  ScanVerifyResponseDto,
  SourceArticleDto,
} from "@/lib/schemas";
import {
  ACCOUNT_SOURCE_LABELS,
  ADVISORY_CHECK_LABELS,
  FLAG_LABELS,
  QR_PAYLOAD_TYPE_LABELS,
  cn,
  formatIsoDateVi,
  formatVndAmount,
  getSafeExternalUrl,
  normalizeViLabelKey,
  parseStructuredOcr,
} from "@/lib/utils";
import { DiffView } from "./DiffView";

interface ResultCardProps {
  result: ScanVerifyResponseDto;
  onRetry: () => void;
  onRetryUrl?: (url: string) => void;
  onOpenReport: () => void;
  onFocusManualInput?: () => void;
  isRetrying?: boolean;
}

const STATUS_STYLE: Record<
  RiskStatus,
  {
    badgeLabel: string;
    railClass: string;
    badgeClass: string;
    icon: typeof ShieldCheck;
  }
> = {
  HIGH_RISK_ACCOUNT_SWAP: {
    badgeLabel: "Cảnh báo tráo số tài khoản",
    railClass: "border-l-[#991b1b]",
    badgeClass: "bg-[#fef2f2] text-[#991b1b] border-[#991b1b]/25",
    icon: AlertOctagon,
  },
  HIGH_RISK: {
    badgeLabel: "Rủi ro cao",
    railClass: "border-l-[#dc2626]",
    badgeClass: "bg-[#fef2f2] text-[#dc2626] border-[#dc2626]/25",
    icon: ShieldAlert,
  },
  SUSPICIOUS: {
    badgeLabel: "Đáng ngờ · Cần thận trọng",
    railClass: "border-l-[#b45309]",
    badgeClass: "bg-[#fffbeb] text-[#b45309] border-[#b45309]/25",
    icon: AlertTriangle,
  },
  UNVERIFIED: {
    badgeLabel: "Chưa thể xác minh",
    railClass: "border-l-[#78716c]",
    badgeClass: "bg-[#f5f5f4] text-[#57534e] border-[#78716c]/25",
    icon: HelpCircle,
  },
  VERIFIED_OFFICIAL: {
    badgeLabel: "Đã xác minh chính thức",
    railClass: "border-l-[#1d4ed8]",
    badgeClass: "bg-[#eff6ff] text-[#1d4ed8] border-[#1d4ed8]/25",
    icon: ShieldCheck,
  },
};

const FETCH_STATUS_META: Record<
  SourceArticleDto["fetch_status"],
  { label: string; className: string }
> = {
  SUCCESS: {
    label: "Đã đọc đầy đủ",
    className: "border-[#1d4ed8]/25 bg-[#eff6ff] text-[#1d4ed8]",
  },
  PARTIAL: {
    label: "Thiếu một phần dữ liệu",
    className: "border-[#b45309]/25 bg-[#fffbeb] text-[#92400e]",
  },
  NO_ACCOUNT_FOUND: {
    label: "Không thấy số tài khoản",
    className: "border-[#78716c]/25 bg-[#f5f5f4] text-[#57534e]",
  },
  UNSUPPORTED_DOMAIN: {
    label: "Chưa hỗ trợ trang này",
    className: "border-[#b45309]/25 bg-[#fffbeb] text-[#92400e]",
  },
  BLOCKED_UNSAFE_URL: {
    label: "Liên kết không an toàn",
    className: "border-[#dc2626]/25 bg-[#fef2f2] text-[#991b1b]",
  },
  FETCH_FAILED: {
    label: "Không truy cập được",
    className: "border-[#dc2626]/25 bg-[#fef2f2] text-[#991b1b]",
  },
};

interface GroupedArticlePair {
  key: string;
  bankName: string | null;
  bankBin: string | null;
  normalizedStk: string;
  isVerified: boolean;
  items: ExtractedAccountDto[];
}

function groupArticleAccounts(
  accounts: ExtractedAccountDto[]
): GroupedArticlePair[] {
  const map = new Map<string, GroupedArticlePair>();
  for (const acc of accounts) {
    const key = `${acc.bank_bin ?? ""}|${acc.normalized_stk}`;
    const existing = map.get(key);
    if (existing) {
      existing.items.push(acc);
      existing.isVerified = existing.isVerified || acc.is_verified;
    } else {
      map.set(key, {
        key,
        bankName: acc.bank_name,
        bankBin: acc.bank_bin,
        normalizedStk: acc.normalized_stk,
        isVerified: acc.is_verified,
        items: [acc],
      });
    }
  }
  return Array.from(map.values());
}

function formatQrSourceLocation(obs: {
  channel: string;
  file_index?: number | null;
  qr_index?: number | null;
  source_url_index?: number | null;
}): string {
  const qrNum = (obs.qr_index ?? 0) + 1;
  if (obs.source_url_index != null) {
    const urlNum = obs.source_url_index + 1;
    if (obs.file_index != null) {
      return `Liên kết #${urlNum} · Ảnh #${obs.file_index + 1} · QR #${qrNum}`;
    }
    return `Liên kết #${urlNum} · Mã QR #${qrNum}`;
  }
  if (obs.channel === "CAMERA_RAW") {
    return `Camera · Quét #${qrNum}`;
  }
  if (obs.file_index != null) {
    return `Ảnh #${obs.file_index + 1} · QR #${qrNum}`;
  }
  return `Mã QR #${qrNum}`;
}

const QR_OBS_BADGE: Record<string, { label: string; className: string }> = {
  VERIFIED_MATCH: {
    label: "Đã xác minh chính thức",
    className: "border-[#1d4ed8]/25 bg-[#eff6ff] text-[#1d4ed8]",
  },
  UNVERIFIED_ACCOUNT: {
    label: "Chưa thể xác minh",
    className: "border-[#78716c]/25 bg-[#f5f5f4] text-[#57534e]",
  },
  UNSUPPORTED: {
    label: "Chưa hỗ trợ đối chiếu",
    className: "border-[#b45309]/30 bg-[#fffbeb] text-[#92400e]",
  },
  INVALID: {
    label: "Mã QR không hợp lệ",
    className: "border-[#dc2626]/25 bg-[#fef2f2] text-[#991b1b]",
  },
};

export function ResultCard({
  result,
  onRetry,
  onRetryUrl,
  onOpenReport,
  onFocusManualInput,
  isRetrying = false,
}: ResultCardProps) {
  const style = STATUS_STYLE[result.risk_status];
  const StatusIcon = style.icon;

  const safeExtractedAccounts = result.extracted_accounts.filter(
    (acc) => !(acc.source.endsWith("QR") && acc.qr_crc_valid === false)
  );
  const hasInvalidQrCrc = result.flags.includes("QR_CRC_INVALID");
  const isCampaignClosed =
    result.diff_match?.campaign_status === "CLOSED" ||
    result.flags.includes("CAMPAIGN_CLOSED");

  const verifiedAtRaw =
    result.diff_match?.verified_at ??
    safeExtractedAccounts.find((acc) => acc.verified_at)?.verified_at ??
    null;
  const verifiedAtFormatted = formatIsoDateVi(verifiedAtRaw);

  const canReport = result.risk_status !== "VERIFIED_OFFICIAL";
  const sourceArticles: SourceArticleDto[] =
    result.source_articles && result.source_articles.length > 0
      ? result.source_articles
      : result.source_article
        ? [result.source_article]
        : [];
  const qrObservations = result.qr_observations ?? [];
  const coverage = result.coverage ?? null;

  const displayTitle =
    result.risk_status === "UNVERIFIED" && sourceArticles.length === 0 && !coverage?.has_unprocessed_sources
      ? "Chưa thể xác minh"
      : result.title;

  const visibleFlags = result.flags.filter((f) => f !== "OCR_FALLBACK_USED");

  const ocrPages = result.ai_analysis.ocr_pages ?? [];
  const hasMultiOcrPages = ocrPages.length > 1;
  const singleOcrText =
    ocrPages.length === 1
      ? ocrPages[0].text
      : !hasMultiOcrPages
        ? result.ai_analysis.ocr_extracted_text
        : null;
  const singlePageQrObs = qrObservations.filter(
    (obs) => obs.source_url_index == null && (obs.file_index == null || obs.file_index === 0)
  );
  const singleStructuredOcr = singleOcrText
    ? parseStructuredOcr(
        singleOcrText,
        safeExtractedAccounts.filter(
          (a) => a.file_index == null || a.file_index === 0
        ),
        { qrObservationsForPage: singlePageQrObs }
      )
    : null;

  const verifiedHolders = safeExtractedAccounts
    .filter((acc) => acc.is_verified && Boolean(acc.account_holder))
    .map((acc) => acc.account_holder as string);
  const ocrVsDirectoryNameDiffers = Boolean(
    singleStructuredOcr &&
      !singleStructuredOcr.isAmbiguousMultiSource &&
      singleStructuredOcr.accountName &&
      verifiedHolders.length > 0 &&
      !verifiedHolders.some(
        (h) =>
          normalizeViLabelKey(h) ===
          normalizeViLabelKey(singleStructuredOcr.accountName as string)
      )
  );

  return (
    <section
      aria-label="Kết quả kiểm tra"
      className={cn(
        "rounded-2xl border border-[#1f1b16]/10 border-l-[3px] bg-[#fdfbf7] p-5 shadow-[0_1px_2px_rgba(31,27,22,0.04)] sm:p-6",
        style.railClass
      )}
    >
      <div className="space-y-5">
        {/* Phần 1: Nhãn trạng thái + Tiêu đề */}
        <div className="space-y-2.5">
          <div className="flex flex-wrap items-center justify-between gap-2">
            <span
              className={cn(
                "inline-flex items-center gap-1.5 rounded-md border px-2.5 py-1 text-[12px] font-medium",
                style.badgeClass
              )}
            >
              <StatusIcon className="h-3.5 w-3.5" strokeWidth={1.75} />
              <span>{style.badgeLabel}</span>
            </span>
          </div>

          <h2 className="text-[18px] font-medium leading-snug text-[#1f1b16] sm:text-[20px]">
            {displayTitle}
          </h2>

          {isCampaignClosed && (
            <div
              role="alert"
              className="rounded-xl border border-[#b45309]/35 bg-[#fffbeb] p-3.5"
            >
              <p className="text-[13px] font-semibold text-[#92400e]">
                Chiến dịch đã kết thúc tiếp nhận
              </p>
              <p className="mt-1 text-[12px] leading-relaxed text-[#78350f]">
                Tài khoản khớp hồ sơ chiến dịch lịch sử trong kho dữ liệu, nhưng chiến dịch này đã kết thúc tiếp nhận. Vui lòng xác nhận lại thông báo mới của đơn vị tiếp nhận trước khi chuyển khoản.
              </p>
            </div>
          )}

          {result.risk_status === "VERIFIED_OFFICIAL" && !isCampaignClosed && (
            <p className="text-[13px] text-[#1d4ed8]">
              {verifiedAtFormatted
                ? `Bản ghi xác minh ngày ${verifiedAtFormatted}. Luôn đối chiếu lại tên chủ tài khoản hiển thị trên ứng dụng ngân hàng trước khi xác nhận chuyển tiền.`
                : "Luôn đối chiếu lại tên chủ tài khoản hiển thị trên ứng dụng ngân hàng trước khi xác nhận chuyển tiền."}
            </p>
          )}

          {coverage &&
            coverage.summary_label &&
            (coverage.qr_detected_count > 0 ||
              coverage.url_requested_count > 1 ||
              coverage.has_unprocessed_sources) && (
              <div
                className={cn(
                  "rounded-xl border px-3.5 py-2.5 text-[13px]",
                  coverage.has_unprocessed_sources
                    ? "border-[#b45309]/30 bg-[#fffbeb] text-[#92400e]"
                    : "border-[#1f1b16]/15 bg-[#f7f4ee] text-[#1f1b16]"
                )}
              >
                <p className="font-medium">{coverage.summary_label}</p>
                {coverage.has_unprocessed_sources &&
                  coverage.unprocessed_reasons &&
                  coverage.unprocessed_reasons.length > 0 && (
                    <ul className="mt-1 space-y-0.5 text-[12px]">
                      {coverage.unprocessed_reasons.map((reason, rIdx) => (
                        <li key={`${reason}-${rIdx}`}>• {reason}</li>
                      ))}
                    </ul>
                  )}
              </div>
            )}
        </div>

        {/* Trạng thái Gemini (P1-9 & Section 3): chỉ hiện nút Thử lại khi retryable === true */}
        {result.ai_analysis.ai_status === "UNAVAILABLE" && (
          <div className="flex flex-col items-start justify-between gap-3 rounded-xl border border-[#b45309]/25 bg-[#fffbeb] p-3.5 sm:flex-row sm:items-center">
            <div className="space-y-0.5">
              <p className="text-[13px] font-medium text-[#92400e]">
                Phân tích ngữ cảnh bổ sung đang tạm gián đoạn
              </p>
              <p className="text-[12px] text-[#78350f]">
                Kết quả bên dưới vẫn được đối chiếu độc lập bởi hệ thống tự động.
              </p>
            </div>
            {result.ai_analysis.retryable && (
              <button
                type="button"
                disabled={isRetrying}
                onClick={onRetry}
                className="inline-flex h-9 shrink-0 items-center gap-1.5 rounded-lg border border-[#b45309]/30 bg-[#fdfbf7] px-3 text-[13px] font-medium text-[#92400e] transition-colors duration-150 ease-calm hover:bg-[#fef3c7] disabled:opacity-50"
              >
                <RefreshCw
                  className={cn("h-3.5 w-3.5", isRetrying && "animate-spin")}
                  strokeWidth={1.5}
                />
                <span>Thử lại</span>
              </button>
            )}
          </div>
        )}

        {/* Danh sách chi tiết từng lần phát hiện mã QR (theo nguồn, vị trí, cách đọc và lý do) */}
        {qrObservations.length > 0 && (
          <div className="space-y-2.5 rounded-xl border border-[#1f1b16]/15 bg-[#f7f4ee]/60 p-4">
            <div className="flex flex-wrap items-center justify-between gap-2">
              <p className="text-[13px] font-medium text-[#1f1b16]">
                Chi tiết từng mã QR đã phát hiện ({qrObservations.length})
              </p>
              {coverage && coverage.qr_distinct_target_count > 0 && (
                <span className="font-mono text-[11px] text-[#7b7266]">
                  {coverage.qr_distinct_target_count} đích nhận riêng biệt
                </span>
              )}
            </div>
            <div className="grid grid-cols-1 gap-2 sm:grid-cols-2">
              {qrObservations.map((obs) => {
                const badge = QR_OBS_BADGE[obs.verification_status] ?? {
                  label: obs.verification_status,
                  className: "border-[#78716c]/25 bg-[#f5f5f4] text-[#57534e]",
                };
                return (
                  <div
                    key={obs.observation_id}
                    className="space-y-1.5 rounded-lg border border-[#1f1b16]/10 bg-[#fdfbf7] p-3"
                  >
                    <div className="flex flex-wrap items-center justify-between gap-1.5">
                      <span className="font-mono text-[11px] font-medium text-[#5e554a]">
                        {formatQrSourceLocation(obs)}
                      </span>
                      <span
                        className={cn(
                          "rounded-md border px-2 py-0.5 text-[11px] font-medium",
                          badge.className
                        )}
                      >
                        {badge.label}
                      </span>
                    </div>
                    {obs.normalized_stk ? (
                      <div>
                        <p className="text-[12px] text-[#5e554a]">
                          {obs.bank_name || obs.provider_hint || "Ngân hàng"}
                        </p>
                        <p className="font-mono text-[14px] font-semibold text-[#1f1b16] tabular-nums">
                          {obs.normalized_stk}
                        </p>
                        {obs.account_holder && (
                          <p className="text-[11px] font-medium text-[#1d4ed8]">
                            Chủ tài khoản theo danh mục: {obs.account_holder}
                          </p>
                        )}
                      </div>
                    ) : (
                      <div>
                        <p className="text-[12px] font-medium text-[#1f1b16]">
                          {obs.masked_identifier ||
                            obs.provider_hint ||
                            QR_PAYLOAD_TYPE_LABELS[obs.payload_type] ||
                            "Mã QR khác"}
                        </p>
                        {obs.reason && (
                          <p className="mt-0.5 text-[12px] leading-snug text-[#5e554a]">
                            {obs.reason}
                          </p>
                        )}
                      </div>
                    )}
                  </div>
                );
              })}
            </div>
          </div>
        )}

        {/* Thẻ kết quả đọc từng liên kết công khai (giữ đúng thứ tự nhập) */}
        {sourceArticles.map((article, articleIdx) => {
          const articleUrlIndex = article.source_index ?? articleIdx;
          const perArticleAccounts = safeExtractedAccounts.filter(
            (a) =>
              a.source.startsWith("ARTICLE_") &&
              (a.source_url_index == null ||
                a.source_url_index === articleUrlIndex)
          );
          const groupedArticlePairs = groupArticleAccounts(perArticleAccounts);
          const safeArticleUrl = getSafeExternalUrl(article.display_url);
          const articleFetchedAt = formatIsoDateVi(article.fetched_at);
          const articleNeedsManualFallback = Boolean(
            article.fetch_status === "FETCH_FAILED" ||
              article.fetch_status === "BLOCKED_UNSAFE_URL" ||
              article.fetch_status === "UNSUPPORTED_DOMAIN" ||
              (article.fetch_status === "PARTIAL" &&
                perArticleAccounts.length === 0)
          );

          return (
            <div
              key={article.source_id || `article-${articleIdx}`}
              className="space-y-3 rounded-xl border border-[#1f1b16]/15 bg-[#f7f4ee]/70 p-4"
            >
              <div className="flex flex-wrap items-center justify-between gap-2">
                <div className="flex flex-wrap items-center gap-2">
                  <Globe className="h-4 w-4 text-[#1d4ed8]" strokeWidth={1.5} />
                  <span className="text-[13px] font-medium text-[#1f1b16]">
                    {sourceArticles.length > 1
                      ? `Liên kết #${articleUrlIndex + 1} · Bằng chứng từ trang công khai`
                      : "Bằng chứng đọc từ liên kết công khai"}
                  </span>
                  {article.domain && (
                    <span className="rounded-md border border-[#1f1b16]/10 bg-[#fdfbf7] px-2 py-0.5 font-mono text-[11px] text-[#5e554a]">
                      {article.domain}
                    </span>
                  )}
                </div>

                <span
                  className={cn(
                    "rounded-md border px-2 py-0.5 text-[11px] font-medium",
                    FETCH_STATUS_META[article.fetch_status].className
                  )}
                >
                  {FETCH_STATUS_META[article.fetch_status].label}
                </span>
              </div>

              {safeArticleUrl && (
                <div className="flex flex-wrap items-center justify-between gap-2 text-[12px] text-[#5e554a]">
                  <a
                    href={safeArticleUrl}
                    target="_blank"
                    rel="noopener noreferrer"
                    className="inline-flex min-w-0 max-w-full items-center gap-1.5 break-all font-mono text-[12px] text-[#1d4ed8] hover:underline"
                  >
                    <ExternalLink
                      className="h-3.5 w-3.5 shrink-0"
                      strokeWidth={1.5}
                    />
                    <span className="break-all">{safeArticleUrl}</span>
                  </a>
                  <div className="flex items-center gap-2">
                    {article.images_found_count != null &&
                      article.images_found_count > 0 && (
                        <span className="font-mono text-[11px] text-[#7b7266]">
                          Ảnh QR: {article.images_processed_count ?? 0}/
                          {article.images_found_count}
                        </span>
                      )}
                    {articleFetchedAt && (
                      <span className="shrink-0 font-mono text-[11px] text-[#7b7266]">
                        Đọc ngày {articleFetchedAt}
                      </span>
                    )}
                  </div>
                </div>
              )}

              {(article.title || article.target_amount != null) && (
                <dl className="divide-y divide-[#1f1b16]/10 rounded-lg border border-[#1f1b16]/10 bg-[#fdfbf7] text-[13px]">
                  {article.title && (
                    <div className="flex flex-col gap-0.5 px-3.5 py-2.5 sm:flex-row sm:items-center sm:justify-between sm:gap-4">
                      <dt className="shrink-0 text-[#7b7266]">
                        Chiến dịch / Tiêu đề
                      </dt>
                      <dd className="font-medium text-[#1f1b16] sm:text-right">
                        {article.title}
                      </dd>
                    </div>
                  )}
                  {article.target_amount != null && (
                    <div className="flex flex-col gap-0.5 px-3.5 py-2.5 sm:flex-row sm:items-center sm:justify-between sm:gap-4">
                      <dt className="shrink-0 text-[#7b7266]">
                        Mục tiêu kêu gọi
                      </dt>
                      <dd className="font-mono font-semibold text-[#1f1b16] tabular-nums sm:text-right">
                        {formatVndAmount(article.target_amount)}
                      </dd>
                    </div>
                  )}
                  {article.holder_name_from_text && (
                    <div className="flex flex-col gap-0.5 px-3.5 py-2.5 sm:flex-row sm:items-center sm:justify-between sm:gap-4">
                      <dt className="shrink-0 text-[#7b7266]">
                        Tên đọc từ hướng dẫn trên trang
                      </dt>
                      <dd className="font-medium text-[#1f1b16] sm:text-right">
                        {article.holder_name_from_text}
                      </dd>
                    </div>
                  )}
                  {article.holder_name_from_structured &&
                    normalizeViLabelKey(article.holder_name_from_structured) !==
                      normalizeViLabelKey(
                        article.holder_name_from_text ?? ""
                      ) && (
                      <div className="flex flex-col gap-0.5 px-3.5 py-2.5 sm:flex-row sm:items-center sm:justify-between sm:gap-4">
                        <dt className="shrink-0 text-[#7b7266]">
                          Tên trong dữ liệu tài khoản trang
                        </dt>
                        <dd className="font-medium text-[#1f1b16] sm:text-right">
                          {article.holder_name_from_structured}
                        </dd>
                      </div>
                    )}
                </dl>
              )}

              {/* Tóm tắt bằng chứng tài khoản trên trang (gộp khi trùng cặp, tách riêng khi mâu thuẫn) */}
              {groupedArticlePairs.length > 0 && (
                <div className="space-y-2">
                  {article.evidence_consistent === false && (
                    <p className="rounded-lg border border-[#dc2626]/25 bg-[#fef2f2] px-3 py-2 text-[12px] font-medium text-[#991b1b]">
                      Các nguồn thông tin chuyển khoản trên trang không khớp nhau — không tự hợp nhất.
                    </p>
                  )}

                  {groupedArticlePairs.map((group) => (
                    <div
                      key={group.key}
                      className="rounded-lg border border-[#1f1b16]/10 bg-[#fdfbf7] px-3.5 py-2.5"
                    >
                      <div className="flex flex-wrap items-center justify-between gap-2">
                        <div>
                          <p className="text-[12px] text-[#5e554a]">
                            {group.bankName || "Chưa rõ ngân hàng"}
                          </p>
                          <p className="mt-0.5 break-all font-mono text-[15px] font-semibold text-[#1f1b16] tabular-nums">
                            {group.normalizedStk}
                          </p>
                        </div>
                        <span
                          className={cn(
                            "rounded-md border px-2 py-0.5 text-[11px] font-medium",
                            group.isVerified
                              ? "border-[#1d4ed8]/25 bg-[#eff6ff] text-[#1d4ed8]"
                              : "border-[#78716c]/25 bg-[#f5f5f4] text-[#57534e]"
                          )}
                        >
                          {group.isVerified
                            ? "Đã xác minh"
                            : "Chưa thể xác minh"}
                        </span>
                      </div>

                      {group.items.length > 1 && (
                        <details className="mt-2 text-[12px] text-[#5e554a]">
                          <summary className="cursor-pointer font-medium text-[#1d4ed8] hover:underline">
                            Xem chi tiết theo nguồn ({group.items.length} nguồn trên trang)
                          </summary>
                          <ul className="mt-1.5 space-y-1 border-t border-[#1f1b16]/10 pt-1.5">
                            {group.items.map((item, i) => (
                              <li
                                key={`${item.source}-${i}`}
                                className="flex items-center justify-between gap-2"
                              >
                                <span>
                                  {ACCOUNT_SOURCE_LABELS[item.source] ||
                                    item.source}
                                </span>
                                <span className="font-mono text-[11px] text-[#7b7266]">
                                  {item.bank_name || "Chưa rõ"} ·{" "}
                                  {item.normalized_stk}
                                </span>
                              </li>
                            ))}
                          </ul>
                        </details>
                      )}
                    </div>
                  ))}

                  <div className="space-y-1 rounded-lg border border-[#1f1b16]/10 bg-[#fdfbf7] px-3.5 py-2.5 text-[12px]">
                    {article.evidence_consistent === true && (
                      <p className="font-medium text-[#1f1b16]">
                        • {article.evidence_summary || "Thông tin chuyển khoản trên trang trùng khớp"}
                      </p>
                    )}
                    {article.evidence_consistent == null && article.evidence_summary && (
                      <p className="font-medium text-[#92400e]">
                        • {article.evidence_summary}
                      </p>
                    )}
                    {perArticleAccounts.every((a) => !a.is_verified) && (
                      <p className="text-[#5e554a]">
                        • Chưa thể xác minh trong danh mục của DonateGuard
                      </p>
                    )}
                  </div>
                </div>
              )}

              {article.warnings && article.warnings.length > 0 && (
                <ul className="space-y-1 rounded-lg border border-[#b45309]/20 bg-[#fffbeb]/80 px-3 py-2 text-[12px] text-[#78350f]">
                  {article.warnings.map((w, wIdx) => (
                    <li key={`${w}-${wIdx}`}>• {w}</li>
                  ))}
                </ul>
              )}

              <div className="flex flex-wrap gap-2">
                {article.retryable && onRetryUrl && safeArticleUrl && (
                  <button
                    type="button"
                    disabled={isRetrying}
                    onClick={() => onRetryUrl(safeArticleUrl)}
                    className="inline-flex h-9 items-center gap-1.5 rounded-lg border border-[#b45309]/30 bg-[#fdfbf7] px-3 text-[12px] font-medium text-[#92400e] hover:bg-[#fef3c7] disabled:opacity-50"
                  >
                    <RefreshCw className="h-3.5 w-3.5" strokeWidth={1.5} />
                    <span>Thử lại liên kết này</span>
                  </button>
                )}

                {articleNeedsManualFallback && onFocusManualInput && (
                  <button
                    type="button"
                    onClick={onFocusManualInput}
                    className="inline-flex h-9 items-center gap-1.5 rounded-lg border border-[#1d4ed8]/30 bg-[#fdfbf7] px-3 text-[12px] font-medium text-[#1d4ed8] hover:bg-[#eff6ff]"
                  >
                    <span>Dán nội dung hoặc tải ảnh thủ công</span>
                  </button>
                )}
              </div>
            </div>
          );
        })}

        {/* Phần 2: Lý do / Bằng chứng chi tiết */}
        <div className="space-y-3">
          <p className="text-[14px] leading-relaxed text-[#1f1b16]">
            {result.summary}
          </p>

          {visibleFlags.length > 0 && (
            <ul className="space-y-1.5">
              {visibleFlags.map((flag) => (
                <li
                  key={flag}
                  className="flex items-start gap-2 text-[13px] text-[#5e554a]"
                >
                  <span className="mt-1.5 h-1.5 w-1.5 shrink-0 rounded-full bg-[#7b7266]" />
                  <span>{FLAG_LABELS[flag] || "Cần lưu ý khi kiểm tra"}</span>
                </li>
              ))}
            </ul>
          )}

          {result.ai_analysis.advisory_checks &&
            result.ai_analysis.advisory_checks.length > 0 && (
              <div className="rounded-xl border border-[#1f1b16]/10 bg-[#f7f4ee] p-3.5">
                <p className="text-[12px] font-medium text-[#5e554a]">
                  Gợi ý điểm cần tự rà soát thêm
                </p>
                <ul className="mt-1.5 space-y-1 text-[12px] text-[#1f1b16]">
                  {result.ai_analysis.advisory_checks.map((chk) => (
                    <li key={chk}>• {ADVISORY_CHECK_LABELS[chk] || chk}</li>
                  ))}
                </ul>
              </div>
            )}

          {hasInvalidQrCrc && (
            <div
              role="alert"
              className="rounded-xl border border-[#dc2626]/25 bg-[#fef2f2] p-3.5"
            >
              <p className="text-[13px] font-medium text-[#991b1b]">
                Mã QR bị lỗi hoặc sai mã kiểm tra
              </p>
              <p className="mt-1 text-[12px] leading-relaxed text-[#7f1d1d]">
                Hệ thống không thể xác minh toàn vẹn mã QR nên chưa xác nhận bài đăng và không hiển thị tài khoản từ mã QR hỏng. Hãy kiểm tra ảnh gốc hoặc tự đối chiếu nguồn chính thống.
              </p>
            </div>
          )}

          {result.warnings && result.warnings.length > 0 && (
            <div className="rounded-xl border border-[#b45309]/25 bg-[#fffbeb]/80 p-3.5">
              <p className="text-[12px] font-medium text-[#92400e]">
                Lưu ý khi kiểm tra
              </p>
              <ul className="mt-1.5 space-y-1 text-[13px] text-[#78350f]">
                {result.warnings.map((warning, idx) => (
                  <li key={`${warning}-${idx}`} className="flex items-start gap-2">
                    <span className="mt-1.5 h-1.5 w-1.5 shrink-0 rounded-full bg-[#b45309]" />
                    <span>{warning}</span>
                  </li>
                ))}
              </ul>
            </div>
          )}

          {/* P0-5: Khi có nhiều ảnh (ocr_pages > 1), hiển thị tách biệt từng ảnh, KHÔNG ghép thẻ chéo */}
          {hasMultiOcrPages && (
            <div className="space-y-3 rounded-xl border border-[#1f1b16]/10 bg-[#f7f4ee]/60 p-4">
              <div className="space-y-0.5">
                <p className="text-[12px] font-medium text-[#5e554a]">
                  Chữ đọc được theo từng ảnh (không ghép chéo giữa các ảnh)
                </p>
                <p className="text-[11px] text-[#7b7266]">
                  Mỗi ảnh được bóc tách và hiển thị độc lập để tránh ghép nhầm tên chủ tài khoản từ ảnh này với số tài khoản ở ảnh khác.
                </p>
              </div>

              <div className="space-y-2.5">
                {ocrPages.map((page) => {
                  const pageAccounts = safeExtractedAccounts.filter(
                    (a) => a.file_index === page.file_index
                  );
                  const pageQrObs = qrObservations.filter(
                    (obs) => obs.file_index === page.file_index
                  );
                  const parsed = page.text.trim()
                    ? parseStructuredOcr(page.text, pageAccounts, {
                        qrObservationsForPage: pageQrObs,
                      })
                    : null;
                  return (
                    <div
                      key={`ocr-page-${page.file_index}`}
                      className="space-y-2 rounded-lg border border-[#1f1b16]/10 bg-[#fdfbf7] p-3"
                    >
                      <div className="flex items-center justify-between gap-2">
                        <span className="font-mono text-[12px] font-medium text-[#1f1b16]">
                          {page.source_url_index != null
                            ? `Liên kết #${page.source_url_index + 1} · Ảnh #${(page.local_file_index ?? page.file_index) + 1}`
                            : `Ảnh #${page.file_index + 1}`}
                        </span>
                        {page.ocr_unavailable && (
                          <span className="text-[11px] font-medium text-[#b45309]">
                            Chưa đọc được chữ từ ảnh này
                          </span>
                        )}
                      </div>
                      {parsed && !parsed.isAmbiguousMultiSource ? (
                        <dl className="divide-y divide-[#1f1b16]/10 text-[12px]">
                          <div className="flex justify-between gap-3 py-1">
                            <dt className="text-[#7b7266]">Ngân hàng / Ví</dt>
                            <dd className="font-medium text-[#1f1b16]">
                              {parsed.provider || "Chưa rõ"}
                            </dd>
                          </div>
                          <div className="flex justify-between gap-3 py-1">
                            <dt className="text-[#7b7266]">Tên đọc từ ảnh</dt>
                            <dd className="font-medium text-[#1f1b16]">
                              {parsed.accountName
                                ? parsed.accountNameUnverified
                                  ? `Tên đọc từ ảnh · chưa xác minh (${parsed.accountName})`
                                  : parsed.accountName
                                : "Không có"}
                            </dd>
                          </div>
                          <div className="flex justify-between gap-3 py-1">
                            <dt className="text-[#7b7266]">STK / Mã che đọc từ ảnh</dt>
                            <dd className="font-mono font-medium text-[#1f1b16]">
                              {parsed.accountNumber || "Không có"}
                            </dd>
                          </div>
                        </dl>
                      ) : !page.text.trim() ? (
                        <p className="text-[12px] text-[#7b7266]">
                          Không có chữ đọc được trong ảnh này.
                        </p>
                      ) : null}

                      {page.text.trim() && (
                        <details className="text-[11px] text-[#7b7266]">
                          <summary className="cursor-pointer hover:text-[#1f1b16]">
                            Toàn bộ chữ đọc từ ảnh (Ảnh #{page.file_index + 1})
                          </summary>
                          <p className="mt-1.5 whitespace-pre-wrap rounded border border-[#1f1b16]/10 bg-[#f7f4ee] p-2 font-mono text-[11px] text-[#5e554a]">
                            {page.text}
                          </p>
                        </details>
                      )}
                    </div>
                  );
                })}
              </div>
            </div>
          )}

          {/* 1 ảnh đơn hoặc fallback tương thích ngược */}
          {!hasMultiOcrPages && singleOcrText && singleStructuredOcr && (
            <div className="space-y-3 rounded-xl border border-[#1f1b16]/10 bg-[#f7f4ee]/60 p-4">
              <p className="text-[12px] font-medium text-[#5e554a]">
                Thông tin đọc được từ ảnh
              </p>

              {singleStructuredOcr.isAmbiguousMultiSource ? (
                <p className="rounded-lg border border-[#1f1b16]/10 bg-[#fdfbf7] px-3.5 py-2.5 text-[13px] text-[#5e554a]">
                  Phát hiện nhiều tài khoản hoặc nhiều ngân hàng trong ảnh nên không gộp thành một thẻ đơn. Vui lòng xem danh sách bằng chứng bên dưới.
                </p>
              ) : (
                <dl className="divide-y divide-[#1f1b16]/10 rounded-lg border border-[#1f1b16]/10 bg-[#fdfbf7] text-[13px]">
                  <div className="flex flex-col gap-0.5 px-3.5 py-2.5 sm:flex-row sm:items-center sm:justify-between sm:gap-4">
                    <dt className="text-[#7b7266]">Ngân hàng / Ví điện tử</dt>
                    <dd className="font-medium text-[#1f1b16]">
                      {singleStructuredOcr.provider || "Chưa nhận diện rõ"}
                    </dd>
                  </div>
                  <div className="flex flex-col gap-0.5 px-3.5 py-2.5 sm:flex-row sm:items-center sm:justify-between sm:gap-4">
                    <dt className="text-[#7b7266]">Tên đọc từ ảnh</dt>
                    <dd className="font-medium text-[#1f1b16]">
                      {singleStructuredOcr.accountName
                        ? singleStructuredOcr.accountNameUnverified
                          ? `Tên đọc từ ảnh · chưa xác minh (${singleStructuredOcr.accountName})`
                          : `Tên đọc từ ảnh · ${singleStructuredOcr.accountName}`
                        : "Chưa đọc được tên trong ảnh"}
                    </dd>
                  </div>
                  <div className="flex flex-col gap-0.5 px-3.5 py-2.5 sm:flex-row sm:items-center sm:justify-between sm:gap-4">
                    <dt className="text-[#7b7266]">Số tài khoản đọc từ ảnh</dt>
                    <dd className="break-all font-mono font-medium text-[#1f1b16] tabular-nums">
                      {singleStructuredOcr.accountNumber ||
                        "Chưa đọc được số đầy đủ trong ảnh"}
                    </dd>
                  </div>
                </dl>
              )}

              {ocrVsDirectoryNameDiffers && (
                <p className="rounded-lg border border-[#b45309]/25 bg-[#fffbeb] px-3 py-2 text-[12px] text-[#92400e]">
                  Tên đọc từ ảnh khác với chủ tài khoản trong danh mục — hãy đối chiếu trực tiếp trước khi chuyển tiền.
                </p>
              )}

              <details className="text-[12px] text-[#7b7266]">
                <summary className="cursor-pointer hover:text-[#1f1b16]">
                  Xem toàn bộ chữ đọc từ ảnh
                </summary>
                <p className="mt-2 whitespace-pre-wrap rounded-lg border border-[#1f1b16]/10 bg-[#fdfbf7] p-2.5 font-mono text-[12px] leading-relaxed text-[#5e554a]">
                  {singleOcrText}
                </p>
              </details>
            </div>
          )}
        </div>

        {/* Moment 1: DiffView đối chiếu 2 cột (responsive) */}
        {result.diff_match && <DiffView diff={result.diff_match} />}

        {/* Moment 2: Bảng chứng thực tài khoản đã bóc tách */}
        {safeExtractedAccounts.length > 0 && (
          <div className="space-y-2">
            <h3 className="text-[13px] font-medium text-[#5e554a]">
              Tài khoản bóc tách từ nội dung kiểm tra
            </h3>

            {/* Mobile (< 640px) */}
            <ul className="space-y-2 sm:hidden">
              {safeExtractedAccounts.map((acc, idx) => (
                <li
                  key={`mobile-${acc.source}-${acc.normalized_stk}-${idx}`}
                  className="rounded-xl border border-[#1f1b16]/10 bg-[#f7f4ee]/60 p-3"
                >
                  <div className="flex flex-wrap items-center justify-between gap-2">
                    <div className="flex items-center gap-1.5">
                      <span className="rounded-md border border-[#1f1b16]/10 bg-[#fdfbf7] px-2 py-0.5 font-mono text-[11px] text-[#5e554a]">
                        {ACCOUNT_SOURCE_LABELS[acc.source] || acc.source}
                      </span>
                      {acc.file_index != null && (
                        <span className="rounded border border-[#1f1b16]/10 bg-[#fdfbf7] px-1.5 py-0.5 font-mono text-[10px] text-[#7b7266]">
                          Ảnh #{acc.file_index + 1}
                        </span>
                      )}
                    </div>
                    <span className="text-[12px]">
                      {acc.is_verified ? (
                        <span className="font-medium text-[#1d4ed8]">
                          Đã xác minh
                        </span>
                      ) : (
                        <span className="text-[#5e554a]">Chưa thể xác minh</span>
                      )}
                    </span>
                  </div>
                  <p className="mt-2 break-all font-mono text-[15px] font-semibold text-[#1f1b16] tabular-nums">
                    {acc.normalized_stk}
                  </p>
                  <p className="mt-0.5 text-[12px] text-[#5e554a]">
                    {acc.bank_name || "Chưa rõ ngân hàng"}
                  </p>
                  {acc.is_verified && acc.account_holder ? (
                    <p className="mt-1 text-[12px] font-medium text-[#1d4ed8]">
                      Chủ tài khoản theo danh mục: {acc.account_holder}
                    </p>
                  ) : null}
                </li>
              ))}
            </ul>

            {/* Desktop / Tablet (>= 640px) */}
            <div className="hidden overflow-x-auto rounded-xl border border-[#1f1b16]/10 sm:block">
              <table className="w-full border-collapse text-left text-[13px]">
                <thead>
                  <tr className="border-b border-[#1f1b16]/10 bg-[#f7f4ee] text-[12px] text-[#7b7266]">
                    <th className="px-3 py-2 font-medium">Nguồn</th>
                    <th className="px-3 py-2 font-medium">Ngân hàng</th>
                    <th className="px-3 py-2 font-medium">Số tài khoản</th>
                    <th className="px-3 py-2 font-medium">Trạng thái</th>
                  </tr>
                </thead>
                <tbody className="divide-y divide-[#1f1b16]/10 bg-[#fdfbf7]">
                  {safeExtractedAccounts.map((acc, idx) => (
                    <tr key={`desktop-${acc.source}-${acc.normalized_stk}-${idx}`}>
                      <td className="px-3 py-2.5 text-[12px] text-[#5e554a]">
                        <span className="font-medium">
                          {ACCOUNT_SOURCE_LABELS[acc.source] || acc.source}
                        </span>
                        {acc.file_index != null && (
                          <span className="ml-1.5 rounded border border-[#1f1b16]/10 bg-[#f7f4ee] px-1.5 py-0.5 font-mono text-[10px] text-[#7b7266]">
                            Ảnh #{acc.file_index + 1}
                          </span>
                        )}
                      </td>
                      <td className="px-3 py-2.5 text-[#1f1b16]">
                        <div>
                          {acc.bank_name || "Chưa rõ"}
                        </div>
                        {acc.is_verified && acc.account_holder ? (
                          <div className="mt-0.5 text-[11px] text-[#1d4ed8]">
                            Chủ tài khoản theo danh mục: {acc.account_holder}
                          </div>
                        ) : null}
                      </td>
                      <td className="px-3 py-2.5 font-mono font-medium text-[#1f1b16] tabular-nums">
                        {acc.normalized_stk}
                      </td>
                      <td className="px-3 py-2.5 text-[12px]">
                        {acc.is_verified ? (
                          <span className="font-medium text-[#1d4ed8]">
                            Đã xác minh
                          </span>
                        ) : (
                          <span className="text-[#5e554a]">Chưa thể xác minh</span>
                        )}
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          </div>
        )}

        {/* Phần 4: Hành động an toàn tiếp theo */}
        <div className="rounded-xl border border-[#1f1b16]/10 bg-[#efe9df]/65 p-4">
          <p className="text-[12px] font-medium text-[#5e554a]">
            Hành động an toàn tiếp theo
          </p>
          {result.risk_status === "UNVERIFIED" ? (
            <ul className="mt-2 space-y-1.5 text-[14px] leading-relaxed text-[#1f1b16]">
              <li className="flex items-start gap-2">
                <span className="mt-2 h-1.5 w-1.5 shrink-0 rounded-full bg-[#5e554a]" />
                <span>
                  Tự xác minh nhân thân người kêu gọi, liên hệ trực tiếp đến tổ chức từ thiện hoặc chính quyền địa phương tại đó trước khi ủng hộ.
                </span>
              </li>
              <li className="flex items-start gap-2">
                <span className="mt-2 h-1.5 w-1.5 shrink-0 rounded-full bg-[#5e554a]" />
                <span>
                  Chỉ chuyển khoản qua các kênh chính thống, tài khoản thiện nguyện minh bạch đã được xác thực.
                </span>
              </li>
              <li className="flex items-start gap-2">
                <span className="mt-2 h-1.5 w-1.5 shrink-0 rounded-full bg-[#5e554a]" />
                <span>
                  Tuyệt đối không bấm vào đường link lạ hoặc cung cấp mã OTP, thông tin bảo mật ngân hàng.
                </span>
              </li>
            </ul>
          ) : (
            <p className="mt-1 text-[14px] leading-relaxed text-[#1f1b16]">
              {result.recommended_action}
            </p>
          )}
        </div>

        {/* Phần 3: Giới hạn kết quả (limitation_note) + Nút báo cáo cộng đồng */}
        <div className="flex flex-col items-start justify-between gap-3 border-t border-[#1f1b16]/10 pt-4 sm:flex-row sm:items-center">
          <div className="flex items-start gap-2 text-[12px] leading-relaxed text-[#7b7266]">
            <Info className="mt-0.5 h-4 w-4 shrink-0" strokeWidth={1.5} />
            <span>{result.limitation_note}</span>
          </div>

          {canReport && (
            <button
              type="button"
              onClick={onOpenReport}
              className="inline-flex h-9 shrink-0 items-center gap-1.5 rounded-lg border border-[#1f1b16]/15 bg-[#fdfbf7] px-3 text-[13px] font-medium text-[#1f1b16] transition-colors duration-150 ease-calm hover:bg-[#efe9df]"
            >
              <Flag className="h-3.5 w-3.5 text-[#7b7266]" strokeWidth={1.5} />
              <span>Báo cáo STK nghi vấn</span>
            </button>
          )}
        </div>
      </div>
    </section>
  );
}
