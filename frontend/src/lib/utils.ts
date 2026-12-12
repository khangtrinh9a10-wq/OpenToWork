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
  QR_TEXT_ACCOUNT_MISMATCH: "Số tài khoản trong mã QR khác văn bản bài đăng",
  QR_CRC_INVALID: "Mã QR bị lỗi hoặc sai mã kiểm tra",
  ORG_IMPERSONATION: "Nghi mạo danh tổ chức thiện nguyện",
  CONFIRMED_SCAM_STK: "Số tài khoản thuộc danh sách cảnh báo đã xác nhận",
  IMAGE_MATCH_ONLY: "Chỉ trùng hình ảnh với chiến dịch gốc",
  COMMUNITY_FLAGGED: "Số tài khoản có nhiều báo cáo nghi vấn từ cộng đồng",
  AI_CONTEXT_CONTRADICTION: "Phát hiện điểm bất nhất trong ngữ cảnh bài viết",
  OCR_FALLBACK_USED: "Đã đọc chữ từ ảnh đính kèm",
  CAMPAIGN_CLOSED: "Chiến dịch đã kết thúc tiếp nhận",
};

export const ACCOUNT_SOURCE_LABELS: Record<string, string> = {
  QR: "Mã QR",
  TEXT: "Nội dung bạn nhập",
  OCR: "Chữ đọc từ ảnh",
  ARTICLE_TEXT: "Nội dung trang web",
  ARTICLE_OCR: "Chữ đọc từ ảnh trên trang",
  ARTICLE_QR: "Mã QR trên trang",
  ARTICLE_STRUCTURED: "Thông tin tài khoản trên trang",
};

export const QR_PAYLOAD_TYPE_LABELS: Record<string, string> = {
  VIETQR_ACCOUNT: "Mã QR tài khoản ngân hàng",
  WALLET_VIETQR: "Mã QR ví điện tử",
  VIETQR_OTHER: "Mã QR thanh toán khác",
  NON_PAYMENT_URL: "Mã QR chứa liên kết web",
  NON_PAYMENT_TEXT: "Mã QR văn bản thường",
  MALFORMED_EMV: "Mã QR bị lỗi",
};

export const ADVISORY_CHECK_LABELS: Record<string, string> = {
  ORGANIZER: "Đơn vị đứng ra kêu gọi",
  DATES: "Thời hạn tiếp nhận",
  BENEFICIARY: "Người thụ hưởng / địa chỉ nhận",
  URGENCY: "Dấu hiệu thúc giục chuyển tiền gấp",
  LOCATION: "Địa điểm xảy ra sự việc",
};

export const AI_STATUS_LABELS = {
  SKIPPED_DETERMINISTIC_HIT: "Bỏ qua (Tầng xác định đã chốt)",
  COMPLETED: "Đã hoàn tất",
  DISABLED: "Đã tắt",
  UNAVAILABLE: "Tạm thời không phản hồi",
} as const;

const TRACKING_QUERY_KEYS =
  /^(?:fbclid|gclid|dclid|msclkid|mibextid|zarsrc|mc_cid|mc_eid|_ga|_gl|utm_[a-z0-9_]+)$/i;

export const MAX_SCAN_URLS = 3;
export const MAX_CAMERA_QR_COUNT = 6;

export interface NormalizedUrlItem {
  canonicalUrl: string;
  domain: string;
  displayPath: string;
  rawMatches: string[];
}

export function extractUrlsFromText(raw: string): string[] {
  if (!raw || !raw.trim()) return [];
  const matches = raw.match(/https?:\/\/[^\s<>"'()]+/gi) ?? [];
  const cleaned: string[] = [];
  for (const m of matches) {
    const trimmed = m.replace(/[),.;!?]+$/, "");
    if (trimmed && !cleaned.includes(trimmed)) {
      cleaned.push(trimmed);
    }
  }
  return cleaned;
}

export function normalizeUrlForDedupe(rawUrl: string): string | null {
  const trimmed = rawUrl.trim().replace(/[),.;!?"'\]>]+$/, "");
  if (!trimmed) return null;
  try {
    const parsed = new URL(trimmed);
    if (parsed.protocol !== "https:" && parsed.protocol !== "http:") {
      return null;
    }
    parsed.hash = "";
    const host = parsed.hostname.toLowerCase();
    if (host === "thiennguyen.app" && /^\/donate-target\/[0-9]+\/?$/.test(parsed.pathname)) {
      parsed.pathname = parsed.pathname.replace(/\/+$/, "");
      parsed.search = "";
      return parsed.toString();
    }
    const kept = new URLSearchParams();
    for (const [k, v] of parsed.searchParams.entries()) {
      if (!TRACKING_QUERY_KEYS.test(k)) {
        kept.append(k, v);
      }
    }
    const qs = kept.toString();
    parsed.search = qs ? `?${qs}` : "";
    return parsed.toString();
  } catch {
    return null;
  }
}

export function extractNormalizedUrls(raw: string): NormalizedUrlItem[] {
  const rawMatches = extractUrlsFromText(raw);
  const byCanonical = new Map<string, NormalizedUrlItem>();
  for (const rawMatch of rawMatches) {
    const canonicalUrl = normalizeUrlForDedupe(rawMatch);
    if (!canonicalUrl) continue;
    const existing = byCanonical.get(canonicalUrl);
    if (existing) {
      if (!existing.rawMatches.includes(rawMatch)) {
        existing.rawMatches.push(rawMatch);
      }
      continue;
    }
    try {
      const parsed = new URL(canonicalUrl);
      const pathAndQuery = `${parsed.pathname || "/"}${parsed.search || ""}`;
      byCanonical.set(canonicalUrl, {
        canonicalUrl,
        domain: parsed.hostname.toLowerCase(),
        displayPath: pathAndQuery.length > 64 ? `${pathAndQuery.slice(0, 61)}...` : pathAndQuery,
        rawMatches: [rawMatch],
      });
    } catch {
      // ignore invalid URL
    }
  }
  return Array.from(byCanonical.values());
}

export function stripUrlsFromCaption(raw: string): string {
  if (!raw || !raw.trim()) return "";
  return raw
    .replace(/https?:\/\/[^\s<>"'()]+/gi, " ")
    .replace(/[ \t]+/g, " ")
    .replace(/\n{3,}/g, "\n\n")
    .trim();
}

export function isStandaloneUrlText(raw: string): boolean {
  const trimmed = raw.trim();
  if (!trimmed || /\s/.test(trimmed)) return false;
  const urls = extractUrlsFromText(trimmed);
  return urls.length === 1 && urls[0] === trimmed;
}

export function getUrlDomain(rawUrl: string): string | null {
  try {
    const parsed = new URL(rawUrl.trim());
    if (parsed.protocol !== "https:" && parsed.protocol !== "http:") return null;
    return parsed.hostname.toLowerCase();
  } catch {
    return null;
  }
}

export function stripTrackingParamsForPreview(rawUrl: string): string {
  try {
    const parsed = new URL(rawUrl.trim());
    parsed.hash = "";
    const host = parsed.hostname.toLowerCase();
    if (host === "thiennguyen.app" && /^\/donate-target\/[0-9]+\/?$/.test(parsed.pathname)) {
      parsed.search = "";
      return parsed.toString();
    }
    const kept = new URLSearchParams();
    for (const [k, v] of parsed.searchParams.entries()) {
      if (!TRACKING_QUERY_KEYS.test(k)) {
        kept.append(k, v);
      }
    }
    const qs = kept.toString();
    parsed.search = qs ? `?${qs}` : "";
    return parsed.toString();
  } catch {
    return rawUrl.trim();
  }
}

export function formatVndAmount(amount: number): string {
  return `${new Intl.NumberFormat("vi-VN").format(amount)} VNĐ`;
}

export interface StructuredOcrInfo {
  provider: string | null;
  accountName: string | null;
  accountNameUnverified?: boolean;
  accountNumber: string | null;
  isAmbiguousMultiSource: boolean;
}

export interface StructuredOcrOptions {
  qrObservationsForPage?: Array<{
    account_kind?: string;
    provider_hint?: string | null;
    status_code?: string;
  }>;
}

export function normalizeViLabelKey(raw: string): string {
  return raw
    .normalize("NFD")
    .replace(/[\u0300-\u036f]/g, "")
    .replace(/[đĐ]/g, "d")
    .toLowerCase()
    .replace(/\s+/g, " ")
    .trim();
}

const OCR_PROVIDER_PATTERNS: Array<{ label: string; pattern: RegExp }> = [
  { label: "CAKE by VPBank", pattern: /\bcake(?:\s+by\s+vpbank)?\b/i },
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
];

const CLEAN_HOLDER_LABEL_KEYS = new Set([
  "ten chu tai khoan",
  "ten chu tk",
  "chu tai khoan",
  "chu tk",
  "ten tai khoan",
  "ten tk",
  "nguoi thu huong",
  "nguoi nhan",
  "don vi thu huong",
]);

const NARROW_OCR_HOLDER_LABEL_KEYS = new Set([
  "ten ch tk",
  "ten chu t k",
  "ten ch tai khoan",
  "chu t k",
  "ch tk",
]);

const STK_LABEL_KEYS = new Set([
  "stk",
  "so tk",
  "so tai khoan",
  "tai khoan",
  "so hieu tai khoan",
]);

const NON_STK_LINE_RE =
  /(?:hotline|ho\s*tro|lien\s*he|sdt|so\s*dien\s*thoai|dien\s*thoai|zalo|tel\b|fax\b|napas\s*247|ngay\b|thang\b|nam\b|\b\d{1,2}[/-]\d{1,2}[/-]\d{2,4}\b|\b(?:trieu|ty|nghin|vnd|dong)\b)/i;

const HOLDER_NOISE_VALUE_RE =
  /^(?:vietqr|napas|napas\s*247|chuyen\s*khoan|thong\s*tin\s*chuyen\s*khoan|noi\s*dung\s*chuyen\s*khoan)$/i;

const MOMO_UNLABELED_NAME_BLOCKLIST_RE =
  /\b(?:momo|vi\s*momo|nhan\s*tien|chuyen\s*tien|quet\s*ma|vietqr|napas|hotline|ho\s*tro|lien\s*he|luu\s*anh|chia\s*se|thong\s*tin|tai\s*khoan|ung\s*ho|quyen\s*gop|tu\s*thien|dong\s*gop|mien\s*phi|an\s*toan|bao\s*mat|thanh\s*toan|ma\s*qr|qr\s*code|ngan\s*hang|vietcombank|mb\s*bank|mbbank|tpbank|bidv|agribank|techcombank|sacombank|acb|vpbank|vib|zalopay|vnpay)\b/i;

function isValidMomoAdjacentNameCandidate(line: string): boolean {
  const trimmed = line.trim();
  if (trimmed.length < 4 || trimmed.length > 60) return false;
  if (/\d|[*xX•:：/\\@#$%&+=?!]/.test(trimmed)) return false;
  if (!/^[A-Za-zÀ-ỹĐđ\s.-]+$/.test(trimmed)) return false;
  const words = trimmed.split(/\s+/).filter(Boolean);
  if (words.length < 2 || words.length > 6) return false;
  const norm = normalizeViLabelKey(trimmed);
  if (
    !norm ||
    HOLDER_NOISE_VALUE_RE.test(norm) ||
    MOMO_UNLABELED_NAME_BLOCKLIST_RE.test(norm) ||
    CLEAN_HOLDER_LABEL_KEYS.has(norm) ||
    NARROW_OCR_HOLDER_LABEL_KEYS.has(norm) ||
    STK_LABEL_KEYS.has(norm)
  ) {
    return false;
  }
  return true;
}

function splitLabelAndValue(line: string): { rawLabel: string; rawValue: string } | null {
  const colonIdx = line.search(/[:：]/);
  if (colonIdx > 0) {
    return {
      rawLabel: line.slice(0, colonIdx),
      rawValue: line.slice(colonIdx + 1).trim(),
    };
  }
  const dashMatch = line.match(/^(.+?)\s+[-–]\s+(.*)$/);
  if (dashMatch) {
    return {
      rawLabel: dashMatch[1],
      rawValue: dashMatch[2].trim(),
    };
  }
  return null;
}

function isHolderLabelKey(labelKey: string, hasBankingContext: boolean): boolean {
  if (CLEAN_HOLDER_LABEL_KEYS.has(labelKey)) return true;
  if (hasBankingContext && NARROW_OCR_HOLDER_LABEL_KEYS.has(labelKey)) return true;
  return false;
}

function isValidHolderValue(val: string): boolean {
  const trimmed = val.trim();
  if (trimmed.length < 3 || /\d/.test(trimmed) || /[*xX•]{2,}/.test(trimmed)) {
    return false;
  }
  const norm = normalizeViLabelKey(trimmed);
  if (!norm || HOLDER_NOISE_VALUE_RE.test(norm)) {
    return false;
  }
  // Reject values that are themselves another label
  if (
    CLEAN_HOLDER_LABEL_KEYS.has(norm) ||
    NARROW_OCR_HOLDER_LABEL_KEYS.has(norm) ||
    STK_LABEL_KEYS.has(norm)
  ) {
    return false;
  }
  return true;
}

/**
 * Chuẩn hóa văn bản OCR thô sang 3 trường tách biệt với QR/danh mục:
 * Ngân hàng / Ví điện tử, Tên đọc từ ảnh, Số tài khoản OCR (giữ số che dạng 001****602).
 * Không bao giờ lấy tên từ tiêu đề viết hoa hay ghép chéo từ nhiều ảnh/tài khoản.
 */
export function parseStructuredOcr(
  rawOcrText: string,
  extractedAccounts?: Array<{
    source?: string;
    bank_name: string | null;
    normalized_stk: string;
    qr_crc_valid?: boolean | null;
  }>,
  options?: StructuredOcrOptions
): StructuredOcrInfo {
  const lines = rawOcrText
    .split(/\r?\n/)
    .map((line) => line.trim())
    .filter(Boolean);

  const ocrDigitsOnly = rawOcrText.replace(/\D/g, "");
  const ocrOnlyAccounts = (extractedAccounts ?? []).filter((acc) => {
    if (acc.qr_crc_valid === false) return false;
    return acc.source === "OCR" && Boolean(acc.normalized_stk && ocrDigitsOnly.includes(acc.normalized_stk));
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

  // Phát hiện tất cả ngân hàng/ví có mặt trong văn bản OCR (tránh trùng CAKE by VPBank với VPBank)
  const detectedProviders: string[] = [];
  let remainingHaystack = providerHaystack;
  for (const item of OCR_PROVIDER_PATTERNS) {
    if (item.pattern.test(remainingHaystack)) {
      if (!detectedProviders.includes(item.label)) {
        detectedProviders.push(item.label);
      }
      remainingHaystack = remainingHaystack.replace(
        new RegExp(item.pattern.source, "gi"),
        " "
      );
    }
  }

  const normalizedAll = normalizeViLabelKey(joinedWithSpaces);
  const hasBankingContext =
    detectedProviders.length > 0 ||
    /\b(?:vietqr|napas|stk|so tk|so tai khoan|tai khoan|chuyen khoan|ngan hang)\b/.test(
      normalizedAll
    );

  // 1. Ngân hàng / Ví điện tử (từ văn bản OCR hoặc tài khoản source=OCR, chuẩn hóa bí danh như MB vs MB Bank)
  const ocrAccountBanks = Array.from(
    new Set(ocrOnlyAccounts.map((a) => a.bank_name).filter((b): b is string => Boolean(b)))
  );
  const canonicalProviderKey = (name: string): string => {
    const norm = normalizeViLabelKey(name);
    if (norm === "mb bank" || norm === "mbbank" || norm === "mb") return "mb";
    if (norm === "cake by vpbank" || norm === "cake") return "cake";
    return norm.replace(/\s+/g, "");
  };
  const distinctProviders = new Set(
    [...detectedProviders, ...ocrAccountBanks].map(canonicalProviderKey)
  );
  const provider: string | null =
    ocrAccountBanks[0] ?? detectedProviders[0] ?? null;

  // 2. Tên đọc từ ảnh (chỉ lấy theo nhãn rõ ràng hoặc biến thể lỗi OCR hẹp có ngữ cảnh ngân hàng)
  const foundHolders: string[] = [];
  for (let i = 0; i < lines.length; i += 1) {
    const parts = splitLabelAndValue(lines[i]);
    if (!parts) continue;
    const labelKey = normalizeViLabelKey(parts.rawLabel);
    if (!isHolderLabelKey(labelKey, hasBankingContext)) continue;

    let candidate = parts.rawValue;
    if (!candidate && i + 1 < lines.length) {
      const nextLine = lines[i + 1];
      if (!splitLabelAndValue(nextLine)) {
        candidate = nextLine;
      }
    }
    if (candidate && isValidHolderValue(candidate)) {
      const trimmed = candidate.trim();
      if (!foundHolders.some((h) => normalizeViLabelKey(h) === normalizeViLabelKey(trimmed))) {
        foundHolders.push(trimmed);
      }
    }
  }
  const accountName: string | null = foundHolders[0] ?? null;

  // 3. Số tài khoản từ OCR (ưu tiên giữ tiền tố/hậu tố che như 001****602, hoặc STK có nhãn trong ảnh / source=OCR)
  const foundStks: string[] = [];
  const maskedLineIndices: number[] = [];
  for (const acc of ocrOnlyAccounts) {
    if (acc.normalized_stk && !foundStks.includes(acc.normalized_stk)) {
      foundStks.push(acc.normalized_stk);
    }
  }

  for (let i = 0; i < lines.length; i += 1) {
    const line = lines[i];
    const normLine = normalizeViLabelKey(line);
    if (NON_STK_LINE_RE.test(normLine)) continue;

    const maskedMatch = line.match(
      /(?:\b\d{1,8}[*xX•]{2,}\d{1,8}\b|[*xX•]{3,}\d{2,8}\b|\b\d{2,4}[*xX•]{2,}\b)/
    );
    if (maskedMatch) {
      const cleanedMasked = maskedMatch[0].replace(/\s+/g, "");
      if (!foundStks.includes(cleanedMasked)) {
        foundStks.push(cleanedMasked);
      }
      maskedLineIndices.push(i);
      continue;
    }

    const parts = splitLabelAndValue(line);
    if (!parts) continue;
    const labelKey = normalizeViLabelKey(parts.rawLabel);
    if (!STK_LABEL_KEYS.has(labelKey)) continue;

    const valSource =
      parts.rawValue || (i + 1 < lines.length && !splitLabelAndValue(lines[i + 1]) ? lines[i + 1] : "");
    const valNorm = normalizeViLabelKey(valSource);
    if (!valSource || NON_STK_LINE_RE.test(valNorm)) continue;

    const maskedInVal = valSource.match(
      /(?:\b\d{1,8}[*xX•]{2,}\d{1,8}\b|[*xX•]{3,}\d{2,8}\b)/
    );
    if (maskedInVal) {
      const cleanedMasked = maskedInVal[0].replace(/\s+/g, "");
      if (!foundStks.includes(cleanedMasked)) {
        foundStks.push(cleanedMasked);
      }
      continue;
    }

    const digitsMatch = valSource.match(/(?<!\d)(\d[\d\s.-]{2,22}\d)(?!\d)/);
    if (digitsMatch) {
      const digitsOnly = digitsMatch[1].replace(/\D/g, "");
      if (digitsOnly.length >= 4 && digitsOnly.length <= 19) {
        if (!foundStks.includes(digitsOnly)) {
          foundStks.push(digitsOnly);
        }
      }
    }
  }

  const accountNumber: string | null = foundStks[0] ?? null;
  const qrObsForPage = options?.qrObservationsForPage ?? [];
  const hasSingleMoMoQr =
    qrObsForPage.length === 1 &&
    qrObsForPage[0].account_kind === "WALLET" &&
    normalizeViLabelKey(qrObsForPage[0].provider_hint ?? "") === "momo";
  const hasNoConflictingBank =
    distinctProviders.size === 0 ||
    (distinctProviders.size === 1 && distinctProviders.has("momo"));
  const hasSingleMoMoEvidence =
    hasNoConflictingBank &&
    (distinctProviders.has("momo") || hasSingleMoMoQr) &&
    qrObsForPage.length <= 1;

  let resolvedAccountName = accountName;
  let accountNameUnverified = false;
  const isAmbiguousMultiSource =
    distinctProviders.size >= 2 || foundStks.length >= 2 || foundHolders.length >= 2;

  if (
    !resolvedAccountName &&
    !isAmbiguousMultiSource &&
    hasSingleMoMoEvidence &&
    maskedLineIndices.length === 1 &&
    foundStks.length === 1
  ) {
    const maskedIdx = maskedLineIndices[0];
    if (maskedIdx > 0) {
      const adjacentLine = lines[maskedIdx - 1];
      if (!splitLabelAndValue(adjacentLine) && isValidMomoAdjacentNameCandidate(adjacentLine)) {
        resolvedAccountName = adjacentLine.trim();
        accountNameUnverified = true;
      }
    }
  }

  const effectiveProvider =
    provider ?? (hasSingleMoMoQr ? "MoMo" : null);

  return {
    provider: isAmbiguousMultiSource ? null : effectiveProvider,
    accountName: isAmbiguousMultiSource ? null : resolvedAccountName,
    accountNameUnverified: isAmbiguousMultiSource ? false : accountNameUnverified,
    accountNumber: isAmbiguousMultiSource ? null : accountNumber,
    isAmbiguousMultiSource,
  };
}
