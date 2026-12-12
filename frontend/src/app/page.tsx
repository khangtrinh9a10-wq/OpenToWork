"use client";

import { useRef, useState } from "react";
import { AlertCircle, Loader2, RefreshCw } from "lucide-react";
import { AppHeader } from "@/components/AppHeader";
import { AccountRequestButton } from "@/components/AccountRequestButton";
import { useObservability } from "@/components/ObservabilityProvider";
import { ReportModal } from "@/components/ReportModal";
import { ResultCard } from "@/components/ResultCard";
import { ScanForm, type ScannedQrItem } from "@/components/ScanForm";
import { ApiClientError, verifyScan } from "@/lib/api-client";
import type { ScanVerifyResponseDto } from "@/lib/schemas";
import {
  MAX_CAMERA_QR_COUNT,
  extractNormalizedUrls,
  stripUrlsFromCaption,
} from "@/lib/utils";

type UiState = "IDLE" | "LOADING" | "SUCCESS" | "ERROR";

function createScannedQrItem(payload: string): ScannedQrItem {
  const id =
    typeof crypto !== "undefined" && typeof crypto.randomUUID === "function"
      ? crypto.randomUUID()
      : `qr-${Date.now()}-${Math.random().toString(36).slice(2, 8)}`;
  const now = new Date();
  const hh = String(now.getHours()).padStart(2, "0");
  const mm = String(now.getMinutes()).padStart(2, "0");
  const ss = String(now.getSeconds()).padStart(2, "0");
  return {
    id,
    payload,
    scannedAtLabel: `${hh}:${mm}:${ss}`,
  };
}

export default function HomePage() {
  const { enableAi, setLastResult } = useObservability();
  const textInputRef = useRef<HTMLTextAreaElement | null>(null);
  const requestSeqRef = useRef(0);
  const abortControllerRef = useRef<AbortController | null>(null);

  const [text, setText] = useState("");
  const [deselectedUrls, setDeselectedUrls] = useState<Set<string>>(new Set());
  const [scannedQrs, setScannedQrs] = useState<ScannedQrItem[]>([]);
  const [images, setImages] = useState<File[]>([]);

  const [uiState, setUiState] = useState<UiState>("IDLE");
  const [loadingHasUrl, setLoadingHasUrl] = useState(false);
  const [result, setResult] = useState<ScanVerifyResponseDto | null>(null);
  const [errorInfo, setErrorInfo] = useState<{
    message: string;
    code: string;
    retryable: boolean;
  } | null>(null);

  const [reportOpen, setReportOpen] = useState(false);

  function handleTextChange(nextText: string) {
    setText(nextText);
    const currentUrls = new Set(
      extractNormalizedUrls(nextText).map((u) => u.canonicalUrl)
    );
    setDeselectedUrls((prev) => {
      if (prev.size === 0) return prev;
      const pruned = new Set<string>();
      for (const u of prev) {
        if (currentUrls.has(u)) {
          pruned.add(u);
        }
      }
      return pruned;
    });
  }

  function handleToggleUrlSelection(canonicalUrl: string) {
    setDeselectedUrls((prev) => {
      const next = new Set(prev);
      if (next.has(canonicalUrl)) {
        next.delete(canonicalUrl);
      } else {
        next.add(canonicalUrl);
      }
      return next;
    });
  }

  function handleAddScannedQr(payload: string) {
    const trimmed = payload.trim();
    if (!trimmed) return;
    setScannedQrs((prev) => {
      if (prev.length >= MAX_CAMERA_QR_COUNT) {
        return prev;
      }
      return [...prev, createScannedQrItem(trimmed)];
    });
  }

  function handleRemoveScannedQr(id: string) {
    setScannedQrs((prev) => prev.filter((q) => q.id !== id));
  }

  function handleClearScannedQrs() {
    setScannedQrs([]);
  }

  async function runVerify(override?: {
    text?: string;
    urls?: string[];
    qrRawPayloads?: string[];
    images?: File[];
    enableAi?: boolean;
  }) {
    const rawText = override?.text !== undefined ? override.text : text;
    const detected = extractNormalizedUrls(rawText);
    const nextUrls =
      override?.urls !== undefined
        ? override.urls
        : detected
            .filter((u) => !deselectedUrls.has(u.canonicalUrl))
            .map((u) => u.canonicalUrl);
    const nextText =
      override?.urls !== undefined ? rawText : stripUrlsFromCaption(rawText);
    const nextQrs =
      override?.qrRawPayloads !== undefined
        ? override.qrRawPayloads
        : scannedQrs.map((q) => q.payload);
    const nextImages =
      override?.images !== undefined ? override.images : images;
    const nextEnableAi =
      override?.enableAi !== undefined ? override.enableAi : enableAi;

    abortControllerRef.current?.abort();
    const controller = new AbortController();
    abortControllerRef.current = controller;
    const seq = ++requestSeqRef.current;

    setLoadingHasUrl(nextUrls.length > 0);
    setUiState("LOADING");
    setErrorInfo(null);

    try {
      const data = await verifyScan({
        text: nextText,
        urls: nextUrls,
        explicitUrlSelection: true,
        qrRawPayloads: nextQrs,
        images: nextImages,
        enableAi: nextEnableAi,
        signal: controller.signal,
      });
      if (seq !== requestSeqRef.current) return;
      setResult(data);
      setLastResult(data);
      setUiState("SUCCESS");
    } catch (err) {
      if (seq !== requestSeqRef.current) return;
      if (err instanceof ApiClientError && err.errorCode === "REQUEST_ABORTED") {
        return;
      }
      if (err instanceof ApiClientError) {
        setErrorInfo({
          message: err.message,
          code: err.errorCode,
          retryable: err.retryable,
        });
      } else {
        setErrorInfo({
          message:
            "Đã xảy ra lỗi không xác định khi kiểm tra. Vui lòng thử lại.",
          code: "UNKNOWN_ERROR",
          retryable: true,
        });
      }
      setUiState("ERROR");
    }
  }

  function handleReset() {
    abortControllerRef.current?.abort();
    requestSeqRef.current += 1;
    setText("");
    setDeselectedUrls(new Set());
    setScannedQrs([]);
    setImages([]);
    setResult(null);
    setLastResult(null);
    setErrorInfo(null);
    setUiState("IDLE");
  }

  function handleFocusManualInput() {
    textInputRef.current?.focus();
    textInputRef.current?.scrollIntoView({
      behavior: "smooth",
      block: "center",
    });
  }

  const defaultReportAccount =
    result?.diff_match?.suspect_accounts[0] ??
    result?.extracted_accounts.find((a) => !a.is_verified) ??
    result?.extracted_accounts[0];

  return (
    <div className="min-h-dvh bg-[#f7f4ee] text-[#1f1b16]">
      <AppHeader />

      <main className="mx-auto max-w-3xl space-y-6 px-4 py-6 sm:px-6 sm:py-10">
        <div className="space-y-2">
          <h1 className="text-[24px] font-medium leading-tight tracking-tight text-[#1f1b16] sm:text-[28px]">
            Đối chiếu bài kêu gọi từ thiện trước khi chuyển khoản
          </h1>
          <p className="max-w-2xl text-[14px] leading-relaxed text-[#5e554a] sm:text-[15px]">
            Dán nội dung bài đăng, tối đa 3 liên kết chiến dịch công khai, tải
            ảnh poster hoặc quét nhiều mã QR để đối chiếu số tài khoản ngân hàng
            với danh sách công bố chính thống.
          </p>
        </div>

        <AccountRequestButton />

        <ScanForm
          text={text}
          onTextChange={handleTextChange}
          deselectedUrls={deselectedUrls}
          onToggleUrlSelection={handleToggleUrlSelection}
          scannedQrs={scannedQrs}
          onAddScannedQr={handleAddScannedQr}
          onRemoveScannedQr={handleRemoveScannedQr}
          onClearScannedQrs={handleClearScannedQrs}
          images={images}
          onImagesChange={setImages}
          isLoading={uiState === "LOADING"}
          isUrlLoading={loadingHasUrl}
          textInputRef={textInputRef}
          onSubmit={() => void runVerify()}
          onReset={handleReset}
        />

        {uiState === "LOADING" && (
          <section
            aria-live="polite"
            className="rounded-2xl border border-[#1f1b16]/10 bg-[#fdfbf7] p-5"
          >
            <div className="flex items-start gap-3">
              <Loader2
                className="mt-0.5 h-5 w-5 shrink-0 animate-spin text-[#1d4ed8]"
                strokeWidth={1.75}
              />
              <div className="space-y-1">
                <p className="text-[14px] font-medium text-[#1f1b16]">
                  {loadingHasUrl
                    ? "Đang đọc nội dung trang công khai và đối chiếu bằng chứng"
                    : "Đang bóc tách tài khoản và đối chiếu nguồn chính thống"}
                </p>
                <p className="text-[13px] text-[#5e554a]">
                  Hệ thống đang kiểm tra mã QR, số tài khoản và đối chiếu với danh sách công bố chính thống.
                </p>
              </div>
            </div>
          </section>
        )}

        {uiState === "ERROR" && errorInfo && (
          <section
            role="alert"
            className="rounded-2xl border border-[#dc2626]/25 border-l-[3px] border-l-[#dc2626] bg-[#fef2f2] p-5"
          >
            <div className="flex flex-col items-start justify-between gap-4 sm:flex-row sm:items-center">
              <div className="flex items-start gap-3">
                <AlertCircle
                  className="mt-0.5 h-5 w-5 shrink-0 text-[#dc2626]"
                  strokeWidth={1.5}
                />
                <div className="space-y-1">
                  <p className="text-[14px] font-medium text-[#991b1b]">
                    Không thể hoàn tất kiểm tra
                  </p>
                  <p className="text-[13px] leading-relaxed text-[#7f1d1d]">
                    {errorInfo.message}
                  </p>
                </div>
              </div>

              {errorInfo.retryable && (
                <button
                  type="button"
                  onClick={() => void runVerify()}
                  className="inline-flex h-10 shrink-0 items-center gap-2 rounded-lg border border-[#dc2626]/30 bg-[#fdfbf7] px-3.5 text-[13px] font-medium text-[#991b1b] transition-colors duration-150 ease-calm hover:bg-[#fee2e2]"
                >
                  <RefreshCw className="h-4 w-4" strokeWidth={1.5} />
                  <span>Thử lại</span>
                </button>
              )}
            </div>
          </section>
        )}

        {uiState === "SUCCESS" && result && (
          <ResultCard
            result={result}
            onRetry={() => void runVerify()}
            onRetryUrl={(failedUrl) =>
              void runVerify({
                text: "",
                urls: [failedUrl],
                qrRawPayloads: [],
                images: [],
                enableAi,
              })
            }
            onOpenReport={() => setReportOpen(true)}
            onFocusManualInput={handleFocusManualInput}
          />
        )}
      </main>

      <ReportModal
        key={`${result?.scan_id ?? "none"}-${reportOpen ? "open" : "closed"}`}
        open={reportOpen}
        onClose={() => setReportOpen(false)}
        defaultStk={defaultReportAccount?.normalized_stk ?? ""}
        defaultBankBin={defaultReportAccount?.bank_bin ?? null}
        matchedCampaignId={result?.diff_match?.campaign_id ?? null}
      />
    </div>
  );
}
