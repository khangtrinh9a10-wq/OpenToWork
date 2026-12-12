"use client";

import {
  AlertOctagon,
  AlertTriangle,
  Flag,
  HelpCircle,
  Info,
  RefreshCw,
  ShieldAlert,
  ShieldCheck,
} from "lucide-react";
import type { RiskStatus, ScanVerifyResponseDto } from "@/lib/schemas";
import {
  FLAG_LABELS,
  cn,
  formatIsoDateVi,
  normalizeViLabelKey,
  parseStructuredOcr,
} from "@/lib/utils";
import { DiffView } from "./DiffView";

interface ResultCardProps {
  result: ScanVerifyResponseDto;
  onRetry: () => void;
  onOpenReport: () => void;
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
    badgeLabel: "Rủi ro rất cao · Nghi tráo STK",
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
    badgeLabel: "Đáng ngờ · Cần kiểm tra kỹ",
    railClass: "border-l-[#b45309]",
    badgeClass: "bg-[#fffbeb] text-[#b45309] border-[#b45309]/25",
    icon: AlertTriangle,
  },
  UNVERIFIED: {
    badgeLabel: "Chưa có trong kho xác minh",
    railClass: "border-l-[#78716c]",
    badgeClass: "bg-[#f5f5f4] text-[#57534e] border-[#78716c]/25",
    icon: HelpCircle,
  },
  VERIFIED_OFFICIAL: {
    badgeLabel: "Khớp tài khoản niêm yết",
    railClass: "border-l-[#1d4ed8]",
    badgeClass: "bg-[#eff6ff] text-[#1d4ed8] border-[#1d4ed8]/25",
    icon: ShieldCheck,
  },
};

export function ResultCard({
  result,
  onRetry,
  onOpenReport,
  isRetrying = false,
}: ResultCardProps) {
  const style = STATUS_STYLE[result.risk_status];
  const StatusIcon = style.icon;

  const safeExtractedAccounts = result.extracted_accounts.filter(
    (acc) => !(acc.source === "QR" && acc.qr_crc_valid === false)
  );
  const hasInvalidQrCrc = result.flags.includes("QR_CRC_INVALID");

  const verifiedAtRaw =
    result.diff_match?.verified_at ??
    safeExtractedAccounts.find((acc) => acc.verified_at)?.verified_at ??
    null;
  const verifiedAtFormatted = formatIsoDateVi(verifiedAtRaw);

  const canReport = result.risk_status !== "VERIFIED_OFFICIAL";
  const displayTitle =
    result.risk_status === "UNVERIFIED" ? "Chưa xác minh" : result.title;
  const structuredOcr = result.ai_analysis.ocr_extracted_text
    ? parseStructuredOcr(
        result.ai_analysis.ocr_extracted_text,
        safeExtractedAccounts
      )
    : null;
  const verifiedHolders = safeExtractedAccounts
    .filter((acc) => acc.is_verified && Boolean(acc.account_holder))
    .map((acc) => acc.account_holder as string);
  const ocrVsDirectoryNameDiffers = Boolean(
    structuredOcr &&
      !structuredOcr.isAmbiguousMultiSource &&
      structuredOcr.accountName &&
      verifiedHolders.length > 0 &&
      !verifiedHolders.some(
        (h) =>
          normalizeViLabelKey(h) ===
          normalizeViLabelKey(structuredOcr.accountName as string)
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
        {/* Phần 1: Nhãn trạng thái + Tiêu đề + Meta phiên quét */}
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

            <span className="font-mono text-[12px] text-[#7b7266] tabular-nums">
              L1 {result.observability.layer1_latency_ms}ms · Tổng{" "}
              {result.observability.total_latency_ms}ms
            </span>
          </div>

          <h2 className="text-[18px] font-medium leading-snug text-[#1f1b16] sm:text-[20px]">
            {displayTitle}
          </h2>

          {result.risk_status === "VERIFIED_OFFICIAL" && (
            <p className="text-[13px] text-[#1d4ed8]">
              {verifiedAtFormatted
                ? `Bản ghi xác minh ngày ${verifiedAtFormatted}. Luôn đối chiếu lại tên chủ tài khoản hiển thị trên ứng dụng ngân hàng trước khi xác nhận chuyển tiền.`
                : "Luôn đối chiếu lại tên chủ tài khoản hiển thị trên ứng dụng ngân hàng trước khi xác nhận chuyển tiền."}
            </p>
          )}
        </div>

        {/* Cảnh báo khi tầng AI tạm thời không phản hồi (chỉ hiện nút Thử lại khi retryable === true) */}
        {result.ai_analysis.ai_status === "UNAVAILABLE" && (
          <div className="flex flex-col items-start justify-between gap-3 rounded-xl border border-[#b45309]/25 bg-[#fffbeb] p-3.5 sm:flex-row sm:items-center">
            <div className="space-y-0.5">
              <p className="text-[13px] font-medium text-[#92400e]">
                Tầng phân tích ngữ cảnh AI đang tạm gián đoạn
              </p>
              <p className="text-[12px] text-[#78350f]">
                Kết quả bên dưới vẫn được đối chiếu độc lập bằng tầng xác định (Layer 1).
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

        {/* Phần 2: Lý do / Bằng chứng chi tiết */}
        <div className="space-y-3">
          <p className="text-[14px] leading-relaxed text-[#1f1b16]">
            {result.summary}
          </p>

          {result.flags.length > 0 && (
            <ul className="space-y-1.5">
              {result.flags.map((flag) => (
                <li
                  key={flag}
                  className="flex items-start gap-2 text-[13px] text-[#5e554a]"
                >
                  <span className="mt-1.5 h-1.5 w-1.5 shrink-0 rounded-full bg-[#7b7266]" />
                  <span>
                    {FLAG_LABELS[flag] || flag}{" "}
                    <span className="font-mono text-[11px] text-[#7b7266]">
                      ({flag})
                    </span>
                  </span>
                </li>
              ))}
            </ul>
          )}

          {hasInvalidQrCrc && (
            <div
              role="alert"
              className="rounded-xl border border-[#dc2626]/25 bg-[#fef2f2] p-3.5"
            >
              <p className="text-[13px] font-medium text-[#991b1b]">
                Mã QR bị lỗi hoặc sai checksum CRC-16
              </p>
              <p className="mt-1 text-[12px] leading-relaxed text-[#7f1d1d]">
                Hệ thống không thể xác minh toàn vẹn mã QR nên không xác nhận bài đăng và không hiển thị tài khoản từ mã QR hỏng. Hãy kiểm tra ảnh gốc hoặc tự đối chiếu nguồn chính thống.
              </p>
            </div>
          )}

          {result.warnings && result.warnings.length > 0 && (
            <div className="rounded-xl border border-[#b45309]/25 bg-[#fffbeb]/80 p-3.5">
              <p className="text-[12px] font-medium text-[#92400e]">
                Cảnh báo kỹ thuật khi trích xuất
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

          {result.ai_analysis.ocr_extracted_text && structuredOcr && (
            <div className="space-y-3 rounded-xl border border-[#1f1b16]/10 bg-[#f7f4ee]/60 p-4">
              <p className="text-[12px] font-medium text-[#5e554a]">
                Thông tin đọc được từ ảnh (OCR)
              </p>

              {structuredOcr.isAmbiguousMultiSource ? (
                <p className="rounded-lg border border-[#1f1b16]/10 bg-[#fdfbf7] px-3.5 py-2.5 text-[13px] text-[#5e554a]">
                  Phát hiện nhiều tài khoản hoặc nhiều ngân hàng trong nội dung OCR nên không gộp thành một thẻ đơn. Vui lòng xem danh sách bằng chứng bên dưới và văn bản OCR gốc.
                </p>
              ) : (
                <dl className="divide-y divide-[#1f1b16]/10 rounded-lg border border-[#1f1b16]/10 bg-[#fdfbf7] text-[13px]">
                  <div className="flex flex-col gap-0.5 px-3.5 py-2.5 sm:flex-row sm:items-center sm:justify-between sm:gap-4">
                    <dt className="text-[#7b7266]">Ngân hàng / Ví điện tử</dt>
                    <dd className="font-medium text-[#1f1b16]">
                      {structuredOcr.provider || "Chưa nhận diện rõ"}
                    </dd>
                  </div>
                  <div className="flex flex-col gap-0.5 px-3.5 py-2.5 sm:flex-row sm:items-center sm:justify-between sm:gap-4">
                    <dt className="text-[#7b7266]">Tên đọc từ ảnh</dt>
                    <dd className="font-medium text-[#1f1b16]">
                      {structuredOcr.accountName
                        ? `Tên đọc từ ảnh · ${structuredOcr.accountName}`
                        : "Chưa đọc được tên trong ảnh"}
                    </dd>
                  </div>
                  <div className="flex flex-col gap-0.5 px-3.5 py-2.5 sm:flex-row sm:items-center sm:justify-between sm:gap-4">
                    <dt className="text-[#7b7266]">Số tài khoản (OCR)</dt>
                    <dd className="break-all font-mono font-medium text-[#1f1b16] tabular-nums">
                      {structuredOcr.accountNumber || "Chưa đọc được số đầy đủ trong ảnh"}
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
                  Xem văn bản OCR gốc
                </summary>
                <p className="mt-2 whitespace-pre-wrap rounded-lg border border-[#1f1b16]/10 bg-[#fdfbf7] p-2.5 font-mono text-[12px] leading-relaxed text-[#5e554a]">
                  {result.ai_analysis.ocr_extracted_text}
                </p>
              </details>
            </div>
          )}
        </div>

        {/* Moment 1: DiffView đối chiếu 2 cột (responsive) */}
        {result.diff_match && <DiffView diff={result.diff_match} />}

        {/* Moment 2: Bảng chứng thực tài khoản đã bóc tách (thẻ dọc trên mobile, bảng trên >= sm) */}
        {safeExtractedAccounts.length > 0 && (
          <div className="space-y-2">
            <h3 className="text-[13px] font-medium text-[#5e554a]">
              Tài khoản bóc tách từ nội dung kiểm tra
            </h3>

            {/* Mobile (< 640px): Danh sách thẻ dọc không cắt số tài khoản */}
            <ul className="space-y-2 sm:hidden">
              {safeExtractedAccounts.map((acc, idx) => (
                <li
                  key={`mobile-${acc.normalized_stk}-${idx}`}
                  className="rounded-xl border border-[#1f1b16]/10 bg-[#f7f4ee]/60 p-3"
                >
                  <div className="flex items-center justify-between gap-2">
                    <span className="rounded-md border border-[#1f1b16]/10 bg-[#fdfbf7] px-2 py-0.5 font-mono text-[11px] text-[#5e554a]">
                      {acc.source}
                    </span>
                    <span className="text-[12px]">
                      {acc.is_verified ? (
                        <span className="font-medium text-[#1d4ed8]">
                          Khớp danh mục
                        </span>
                      ) : (
                        <span className="text-[#5e554a]">Chưa xác minh</span>
                      )}
                      {acc.source === "QR" && acc.qr_crc_valid === false && (
                        <span className="ml-1.5 font-medium text-[#dc2626]">
                          · Lỗi CRC
                        </span>
                      )}
                    </span>
                  </div>
                  <p className="mt-2 break-all font-mono text-[15px] font-semibold text-[#1f1b16] tabular-nums">
                    {acc.normalized_stk}
                  </p>
                  <p className="mt-0.5 text-[12px] text-[#5e554a]">
                    {acc.bank_name || "Chưa rõ ngân hàng"}
                    {acc.bank_bin ? (
                      <span className="ml-1 font-mono text-[11px] text-[#7b7266]">
                        ({acc.bank_bin})
                      </span>
                    ) : null}
                  </p>
                  {acc.is_verified && acc.account_holder ? (
                    <p className="mt-1 text-[12px] font-medium text-[#1d4ed8]">
                      Chủ tài khoản theo danh mục: {acc.account_holder}
                    </p>
                  ) : null}
                </li>
              ))}
            </ul>

            {/* Desktop / Tablet (>= 640px): Bảng 4 cột */}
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
                    <tr key={`desktop-${acc.normalized_stk}-${idx}`}>
                      <td className="px-3 py-2.5 font-mono text-[12px] text-[#5e554a]">
                        {acc.source}
                      </td>
                      <td className="px-3 py-2.5 text-[#1f1b16]">
                        <div>
                          {acc.bank_name || "Chưa rõ"}
                          {acc.bank_bin ? (
                            <span className="ml-1 font-mono text-[11px] text-[#7b7266]">
                              ({acc.bank_bin})
                            </span>
                          ) : null}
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
                            Khớp danh mục
                          </span>
                        ) : (
                          <span className="text-[#5e554a]">Chưa xác minh</span>
                        )}
                        {acc.source === "QR" && acc.qr_crc_valid === false && (
                          <span className="ml-1.5 font-medium text-[#dc2626]">
                            · Lỗi CRC
                          </span>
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
