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
