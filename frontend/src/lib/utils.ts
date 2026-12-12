import { clsx, type ClassValue } from "clsx";
import { twMerge } from "tailwind-merge";
import type { FlagCode } from "./schemas";

export function cn(...inputs: ClassValue[]): string {
  return twMerge(clsx(inputs));
}

/**
 * Chỉ cho phép liên kết http:// hoặc https:// (chống XSS javascript: / data:)
 */
export function getSafeExternalUrl(rawUrl: string | null | undefined): string | null {
  if (!rawUrl) return null;
  try {
    const parsed = new URL(rawUrl.trim());
    if (parsed.protocol === "http:" || parsed.protocol === "https:") {
      return parsed.toString();
    }
    return null;
  } catch {
    return null;
  }
}

export function formatIsoDateVi(isoString: string | null | undefined): string | null {
  if (!isoString) return null;
  const date = new Date(isoString);
  if (Number.isNaN(date.getTime())) return null;
  return new Intl.DateTimeFormat("vi-VN", {
    day: "2-digit",
    month: "2-digit",
    year: "numeric",
  }).format(date);
}

export const FLAG_LABELS: Record<FlagCode, string> = {
  ACCOUNT_SWAP_DETECTED: "Khớp nội dung gốc nhưng lệch số tài khoản",
  QR_TEXT_ACCOUNT_MISMATCH: "Số tài khoản trong QR khác văn bản bài đăng",
  QR_CRC_INVALID: "Mã QR sai checksum CRC-16",
  ORG_IMPERSONATION: "Nghi mạo danh tổ chức thiện nguyện",
  CONFIRMED_SCAM_STK: "Số tài khoản thuộc danh sách cảnh báo đã xác nhận",
  IMAGE_MATCH_ONLY: "Chỉ trùng hình ảnh với chiến dịch gốc",
  COMMUNITY_FLAGGED: "Số tài khoản có nhiều báo cáo nghi vấn từ cộng đồng",
  AI_CONTEXT_CONTRADICTION: "Phát hiện mâu thuẫn ngữ cảnh từ tầng phân tích AI",
  OCR_FALLBACK_USED: "Đã đọc văn bản từ ảnh bằng OCR dự phòng",
};

export const AI_STATUS_LABELS = {
  SKIPPED_DETERMINISTIC_HIT: "Bỏ qua (Tầng xác định đã chốt)",
  COMPLETED: "Đã hoàn tất",
  DISABLED: "Đã tắt thủ công",
  UNAVAILABLE: "Tạm thời không phản hồi",
} as const;

export interface StructuredOcrInfo {
  provider: string | null;
  accountName: string | null;
  accountNumber: string | null;
}

const OCR_PROVIDER_PATTERNS: Array<{ label: string; pattern: RegExp }> = [
  { label: "MoMo", pattern: /\bm\s*o\s*m\s*o\b/i },
  { label: "ZaloPay", pattern: /\bzalo\s*pay\b/i },
  { label: "VNPay", pattern: /\bvn\s*pay\b/i },
  { label: "Viettel Money", pattern: /\bviettel\s*(?:money|pay)\b/i },
  { label: "ShopeePay", pattern: /\bshopee\s*pay\b/i },
  { label: "Vietcombank", pattern: /\b(?:vietcombank|vietcom\s*bank|vcb)\b/i },
  { label: "BIDV", pattern: /\bbidv\b/i },
  { label: "VietinBank", pattern: /\b(?:vietinbank|vietin\s*bank)\b/i },
  { label: "MB Bank", pattern: /\b(?:mb\s*bank|mbbank)\b/i },
  { label: "Agribank", pattern: /\b(?:agribank|agri\s*bank)\b/i },
  { label: "Techcombank", pattern: /\b(?:techcombank|tcb)\b/i },
  { label: "ACB", pattern: /\bacb\b/i },
  { label: "VPBank", pattern: /\b(?:vpbank|vp\s*bank)\b/i },
  { label: "TPBank", pattern: /\b(?:tpbank|tp\s*bank)\b/i },
  { label: "Sacombank", pattern: /\bsacombank\b/i },
  { label: "HDBank", pattern: /\b(?:hdbank|hd\s*bank)\b/i },
  { label: "VIB", pattern: /\bvib\b/i },
  { label: "SHB", pattern: /\bshb\b/i },
  { label: "OCB", pattern: /\bocb\b/i },
  { label: "MSB", pattern: /\bmsb\b/i },
  { label: "LPBank", pattern: /\b(?:lpbank|lienvietpostbank)\b/i },
  { label: "SeABank", pattern: /\b(?:seabank|sea\s*bank)\b/i },
  { label: "Eximbank", pattern: /\beximbank\b/i },
  { label: "Nam A Bank", pattern: /\b(?:nam\s*a\s*bank|namabank)\b/i },
  { label: "Saigonbank", pattern: /\bsaigonbank\b/i },
  { label: "Shinhan Bank", pattern: /\bshinhan\b/i },
  { label: "Timo", pattern: /\btimo\b/i },
  { label: "CAKE by VPBank", pattern: /\bcake\b/i },
];

const OCR_NOISE_NAME_RE =
  /\b(?:vietqr|vietor|napas|momo|zalopay|vnpay|viettel\s*money|shopeepay|vietcombank|vietinbank|techcombank|agribank|sacombank|eximbank|vpbank|tpbank|hdbank|mbbank|bidv|acb|shb|vib|ocb|msb|lpbank|seabank|saigonbank|shinhan|timo|cake|qr|stk|ibft)\b/i;

/**
 * Chuẩn hóa văn bản OCR thô (từ ảnh QR/chuyển khoản) sang 3 trường:
 * Ngân hàng / Ví điện tử, Tên tài khoản, Số tài khoản.
 */
export function parseStructuredOcr(
  rawOcrText: string,
  extractedAccounts?: Array<{
    source?: string;
    bank_name: string | null;
    normalized_stk: string;
    qr_crc_valid?: boolean | null;
  }>
): StructuredOcrInfo {
  const lines = rawOcrText
    .split(/\r?\n/)
    .map((line) => line.trim())
    .filter(Boolean);

  const ocrDigitsOnly = rawOcrText.replace(/\D/g, "");
  const ocrMatchedAccounts = (extractedAccounts ?? []).filter((acc) => {
    if (acc.qr_crc_valid === false) return false;
    if (acc.source === "OCR") return true;
    if (acc.source === "QR") return false;
    return Boolean(acc.normalized_stk && ocrDigitsOnly.includes(acc.normalized_stk));
  });

  const joinedWithSpaces = lines.join(" ");
  const mergedLines: string[] = [];
  for (let i = 0; i < lines.length; i += 1) {
    mergedLines.push(lines[i]);
    if (i + 1 < lines.length) {
      mergedLines.push(`${lines[i]}${lines[i + 1]}`);
      mergedLines.push(`${lines[i]} ${lines[i + 1]}`);
    }
  }
  const providerHaystack = `${joinedWithSpaces}\n${mergedLines.join("\n")}`;

  // 1. Ngân hàng / Ví điện tử (ưu tiên khớp từ ảnh OCR, fallback quét tên ngân hàng trong OCR)
  let provider: string | null =
    ocrMatchedAccounts.find((a) => a.bank_name)?.bank_name ?? null;
  if (!provider) {
    for (const item of OCR_PROVIDER_PATTERNS) {
      if (item.pattern.test(providerHaystack)) {
        provider = item.label;
        break;
      }
    }
  }

  // 2. Tên tài khoản
  let accountName: string | null = null;
  for (const line of lines) {
    const labeledMatch = line.match(
      /^(?:chủ\s*(?:tk|tài\s*khoản)|tên\s*(?:tk|tài\s*khoản)|người\s*(?:nhận|thụ\s*hưởng))\s*[:\-]\s*(.+)$/i
    );
    if (labeledMatch && labeledMatch[1].trim().length >= 3) {
      accountName = labeledMatch[1].trim();
      break;
    }
  }

  if (!accountName) {
    for (const line of lines) {
      if (/\d/.test(line) || line.includes("*")) continue;
      if (OCR_NOISE_NAME_RE.test(line)) continue;
      const cleaned = line.replace(/[^A-Za-zÀ-ỹ\s.-]/g, "").trim();
      const words = cleaned.split(/\s+/).filter(Boolean);
      const isAllCaps =
        cleaned === cleaned.toUpperCase() && /[A-ZÀ-Ỹ]/.test(cleaned);
      if (
        words.length >= 2 &&
        words.length <= 7 &&
        isAllCaps &&
        cleaned.length >= 5
      ) {
        accountName = cleaned;
        break;
      }
    }
  }

  // 3. Số tài khoản (ưu tiên tài khoản thực sự có trong văn bản OCR; fallback đọc chuỗi số/số đã che trong OCR)
  let accountNumber: string | null =
    ocrMatchedAccounts.find((a) => a.normalized_stk)?.normalized_stk ?? null;

  if (!accountNumber) {
    for (const line of lines) {
      const maskedMatch = line.match(/[*xX•]{3,}\s*\d{2,6}/);
      if (maskedMatch) {
        accountNumber = maskedMatch[0].replace(/\s+/g, "");
        break;
      }
    }
  }

  if (!accountNumber) {
    for (const line of lines) {
      if (/napas\s*247/i.test(line)) continue;
      const digitsMatch = line.match(/(?<!\d)(\d[\d\s.-]{3,20}\d)(?!\d)/);
      if (digitsMatch) {
        const digitsOnly = digitsMatch[1].replace(/\D/g, "");
        if (
          digitsOnly.length >= 4 &&
          digitsOnly.length <= 19 &&
          !/^(?:19|20)\d{2}$/.test(digitsOnly)
        ) {
          accountNumber = digitsOnly;
          break;
        }
      }
    }
  }

  return {
    provider,
    accountName,
    accountNumber,
  };
}
