import { z } from "zod";
import { compressImageForUpload } from "./image-compress";
import {
  ErrorResponseDtoSchema,
  OfficialWhitelistDtoSchema,
  ReportResponseDtoSchema,
  ScanVerifyResponseDtoSchema,
  VerifiedCampaignSummaryDtoSchema,
  type CreateReportRequestDto,
  type OfficialWhitelistDto,
  type ReportResponseDto,
  type ScanVerifyResponseDto,
  type VerifiedCampaignSummaryDto,
} from "./schemas";

const REQUEST_TIMEOUT_MS = 25_000;
const RETRYABLE_GET_STATUSES = new Set([502, 503, 504]);

export class ApiClientError extends Error {
  public readonly statusCode: number | null;
  public readonly errorCode: string;
  public readonly retryable: boolean;

  constructor(params: {
    message: string;
    statusCode: number | null;
    errorCode: string;
    retryable: boolean;
  }) {
    super(params.message);
    this.name = "ApiClientError";
    this.statusCode = params.statusCode;
    this.errorCode = params.errorCode;
    this.retryable = params.retryable;
  }
}

function getApiBaseUrl(): string {
  const isServer = typeof window === "undefined";
  const raw = isServer
    ? process.env.INTERNAL_API_BASE_URL || process.env.NEXT_PUBLIC_API_BASE_URL
    : process.env.NEXT_PUBLIC_API_BASE_URL;

  const base = (raw || "http://localhost:8080").trim();
  return base.replace(/\/+$/, "");
}

async function parseJsonSafe(res: Response): Promise<unknown | null> {
  const contentType = res.headers.get("content-type") || "";
  if (!contentType.toLowerCase().includes("application/json")) {
    return null;
  }
  try {
    return await res.json();
  } catch {
    return null;
  }
}

async function fetchWithTimeout(
  url: string,
  init: RequestInit,
  timeoutMs = REQUEST_TIMEOUT_MS,
  externalSignal?: AbortSignal
): Promise<Response> {
  const controller = new AbortController();
  let timedOut = false;
  const timer = setTimeout(() => {
    timedOut = true;
    controller.abort();
  }, timeoutMs);

  const onExternalAbort = () => controller.abort();
  if (externalSignal) {
    if (externalSignal.aborted) {
      clearTimeout(timer);
      throw new ApiClientError({
        message: "Yêu cầu kiểm tra trước đó đã được hủy.",
        statusCode: null,
        errorCode: "REQUEST_ABORTED",
        retryable: false,
      });
    }
    externalSignal.addEventListener("abort", onExternalAbort, { once: true });
  }

  try {
    return await fetch(url, {
      ...init,
      signal: controller.signal,
    });
  } catch (err) {
    if (externalSignal?.aborted) {
      throw new ApiClientError({
        message: "Yêu cầu kiểm tra trước đó đã được hủy.",
        statusCode: null,
        errorCode: "REQUEST_ABORTED",
        retryable: false,
      });
    }
    if (timedOut || (err instanceof DOMException && err.name === "AbortError")) {
      throw new ApiClientError({
        message: "Kết nối quá thời gian chờ (25 giây). Vui lòng kiểm tra mạng và thử lại.",
        statusCode: null,
        errorCode: "CLIENT_TIMEOUT",
        retryable: true,
      });
    }
    throw new ApiClientError({
      message: "Không thể kết nối đến máy chủ kiểm tra. Vui lòng thử lại sau.",
      statusCode: null,
      errorCode: "NETWORK_ERROR",
      retryable: true,
    });
  } finally {
    clearTimeout(timer);
    if (externalSignal) {
      externalSignal.removeEventListener("abort", onExternalAbort);
    }
  }
}

async function handleApiResponse<T>(
  res: Response,
  schema: z.ZodType<T>
): Promise<T> {
  const json = await parseJsonSafe(res);

  if (!res.ok) {
    const parsedError = ErrorResponseDtoSchema.safeParse(json);
    if (parsedError.success) {
      throw new ApiClientError({
        message: parsedError.data.message,
        statusCode: res.status,
        errorCode: parsedError.data.error_code,
        retryable: parsedError.data.retryable,
      });
    }

    if (res.status === 413) {
      throw new ApiClientError({
        message: "Dung lượng ảnh vượt quá giới hạn cho phép của máy chủ.",
        statusCode: 413,
        errorCode: "PAYLOAD_TOO_LARGE",
        retryable: false,
      });
    }

    if (res.status === 429) {
      throw new ApiClientError({
        message: "Bạn thao tác quá nhanh. Vui lòng đợi một phút rồi thử lại.",
        statusCode: 429,
        errorCode: "RATE_LIMITED",
        retryable: true,
      });
    }

    throw new ApiClientError({
      message: `Máy chủ trả về lỗi không hợp lệ (HTTP ${res.status}).`,
      statusCode: res.status,
      errorCode: `HTTP_${res.status}`,
      retryable: res.status >= 500,
    });
  }

  if (json === null) {
    throw new ApiClientError({
      message: "Phản hồi từ máy chủ không đúng định dạng JSON.",
      statusCode: res.status,
      errorCode: "INVALID_CONTENT_TYPE",
      retryable: true,
    });
  }

  const parsed = schema.safeParse(json);
  if (!parsed.success) {
    throw new ApiClientError({
      message: "Dữ liệu phản hồi từ máy chủ không khớp chuẩn hợp đồng API.",
      statusCode: res.status,
      errorCode: "SCHEMA_VALIDATION_FAILED",
      retryable: false,
    });
  }

  return parsed.data;
}

async function fetchGetWithSingleRetry<T>(
  path: string,
  schema: z.ZodType<T>
): Promise<T> {
  const url = `${getApiBaseUrl()}${path}`;
  let lastError: unknown;

  for (let attempt = 0; attempt < 2; attempt += 1) {
    try {
      const res = await fetchWithTimeout(url, {
        method: "GET",
        headers: { Accept: "application/json" },
        cache: "no-store",
      });

      if (!res.ok && RETRYABLE_GET_STATUSES.has(res.status) && attempt === 0) {
        await new Promise((r) => setTimeout(r, 400));
        continue;
      }

      return await handleApiResponse(res, schema);
    } catch (err) {
      lastError = err;
      const isNetworkRetryable =
        err instanceof ApiClientError &&
        (err.errorCode === "NETWORK_ERROR" || err.errorCode === "CLIENT_TIMEOUT");
      if (isNetworkRetryable && attempt === 0) {
        await new Promise((r) => setTimeout(r, 400));
        continue;
      }
      throw err;
    }
  }

  throw lastError;
}

export interface VerifyScanInput {
  text?: string;
  url?: string;
  urls?: string[];
  qrRawPayload?: string;
  qrRawPayloads?: string[];
  explicitUrlSelection?: boolean;
  images?: File[];
  enableAi?: boolean;
  signal?: AbortSignal;
}

/**
 * POST /api/v1/scans/verify (KHÔNG auto-retry vì ghi audit log / không idempotent)
 */
export async function verifyScan(
  input: VerifyScanInput
): Promise<ScanVerifyResponseDto> {
  const trimmedText = input.text?.trim() || "";
  const urlList = (
    input.urls !== undefined
      ? input.urls
      : input.url?.trim()
        ? [input.url.trim()]
        : []
  )
    .map((u) => u.trim())
    .filter(Boolean);
  const qrList = (
    input.qrRawPayloads !== undefined
      ? input.qrRawPayloads
      : input.qrRawPayload?.trim()
        ? [input.qrRawPayload.trim()]
        : []
  )
    .map((q) => q.trim())
    .filter(Boolean);
  const rawImages = input.images ?? [];

  if (
    !trimmedText &&
    urlList.length === 0 &&
    qrList.length === 0 &&
    rawImages.length === 0
  ) {
    throw new ApiClientError({
      message: "Vui lòng dán nội dung, liên kết, quét mã QR hoặc tải lên ít nhất 1 hình ảnh.",
      statusCode: 400,
      errorCode: "INVALID_INPUT",
      retryable: false,
    });
  }

  const compressedImages = await Promise.all(
    rawImages.slice(0, 3).map((file) => compressImageForUpload(file))
  );

  const formData = new FormData();
  if (trimmedText) {
    formData.append("text", trimmedText);
  }
  for (const url of urlList) {
    formData.append("url", url);
  }
  if (input.explicitUrlSelection) {
    formData.append("explicit_url_selection", "true");
  }
  for (const qr of qrList) {
    formData.append("qr_raw_payload", qr);
  }
  for (const file of compressedImages) {
    // Khớp @RequestParam("images") MultipartFile[] của Spring Boot (không dùng images[])
    formData.append("images", file, file.name);
  }
  formData.append("enable_ai", input.enableAi === true ? "true" : "false");

  const res = await fetchWithTimeout(
    `${getApiBaseUrl()}/api/v1/scans/verify`,
    {
      method: "POST",
      body: formData,
    },
    REQUEST_TIMEOUT_MS,
    input.signal
  );

  return handleApiResponse(res, ScanVerifyResponseDtoSchema);
}

/**
 * GET /api/v1/whitelists?q={keyword} (có retry tối đa 1 lần cho lỗi mạng/502-504)
 */
export async function fetchWhitelists(
  keyword?: string
): Promise<OfficialWhitelistDto[]> {
  const query = keyword?.trim()
    ? `?q=${encodeURIComponent(keyword.trim())}`
    : "";
  return fetchGetWithSingleRetry(
    `/api/v1/whitelists${query}`,
    z.array(OfficialWhitelistDtoSchema)
  );
}

/**
 * GET /api/v1/campaigns?q={keyword} (có retry tối đa 1 lần cho lỗi mạng/502-504)
 */
export async function fetchCampaigns(
  keyword?: string
): Promise<VerifiedCampaignSummaryDto[]> {
  const query = keyword?.trim()
    ? `?q=${encodeURIComponent(keyword.trim())}`
    : "";
  return fetchGetWithSingleRetry(
    `/api/v1/campaigns${query}`,
    z.array(VerifiedCampaignSummaryDtoSchema)
  );
}

/**
 * POST /api/v1/reports (KHÔNG auto-retry vì không idempotent; xử lý 409 Conflict)
 */
export async function submitCommunityReport(
  payload: CreateReportRequestDto
): Promise<ReportResponseDto> {
  const res = await fetchWithTimeout(`${getApiBaseUrl()}/api/v1/reports`, {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      Accept: "application/json",
    },
    body: JSON.stringify(payload),
  });

  return handleApiResponse(res, ReportResponseDtoSchema);
}

export async function fetchRequestBanks() {
  return fetchGetWithSingleRetry(
    "/api/v1/account-requests/banks",
    z.array(z.object({ bin: z.string().regex(/^\d{6}$/), name: z.string() })).min(1)
  );
}

export async function submitAccountRequest(payload: {
  applicant_type: "PERSONAL" | "ORGANIZATION";
  organization_name: string;
  account_holder: string;
  bank_bin: string;
  account_number: string;
  source_url: string;
  publication_consent: boolean;
}) {
  const res = await fetchWithTimeout(`${getApiBaseUrl()}/api/v1/account-requests`, {
    method: "POST",
    headers: { "Content-Type": "application/json", Accept: "application/json" },
    body: JSON.stringify(payload),
  });
  return handleApiResponse(res, z.object({ status: z.literal("PENDING"), message: z.string() }));
}
