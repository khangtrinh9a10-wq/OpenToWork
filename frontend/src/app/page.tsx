"use client";

import { useState } from "react";
import { AlertCircle, Loader2, RefreshCw } from "lucide-react";
import { AppHeader } from "@/components/AppHeader";
import { useObservability } from "@/components/ObservabilityProvider";
import { ReportModal } from "@/components/ReportModal";
import { ResultCard } from "@/components/ResultCard";
import { ScanForm } from "@/components/ScanForm";
import { ApiClientError, verifyScan } from "@/lib/api-client";
import type { ScanSample } from "@/lib/samples";
import type { ScanVerifyResponseDto } from "@/lib/schemas";

type UiState = "IDLE" | "LOADING" | "SUCCESS" | "ERROR";

export default function HomePage() {
  const { enableAi, setLastResult } = useObservability();

  const [text, setText] = useState("");
  const [qrRawPayload, setQrRawPayload] = useState("");
  const [images, setImages] = useState<File[]>([]);

  const [uiState, setUiState] = useState<UiState>("IDLE");
  const [result, setResult] = useState<ScanVerifyResponseDto | null>(null);
  const [errorInfo, setErrorInfo] = useState<{
    message: string;
    code: string;
    retryable: boolean;
  } | null>(null);

  const [reportOpen, setReportOpen] = useState(false);

  async function runVerify(override?: {
    text?: string;
    qrRawPayload?: string;
    images?: File[];
    enableAi?: boolean;
  }) {
    const nextText = override?.text !== undefined ? override.text : text;
    const nextQr =
      override?.qrRawPayload !== undefined
        ? override.qrRawPayload
        : qrRawPayload;
    const nextImages =
      override?.images !== undefined ? override.images : images;
    const nextEnableAi =
      override?.enableAi !== undefined ? override.enableAi : enableAi;

    setUiState("LOADING");
    setErrorInfo(null);

    try {
      const data = await verifyScan({
        text: nextText,
        qrRawPayload: nextQr,
        images: nextImages,
        enableAi: nextEnableAi,
      });
      setResult(data);
      setLastResult(data);
      setUiState("SUCCESS");
    } catch (err) {
      if (err instanceof ApiClientError) {
        setErrorInfo({
          message: err.message,
          code: err.errorCode,
          retryable: err.retryable,
        });
      } else {
        setErrorInfo({
          message: "Đã xảy ra lỗi không xác định khi kiểm tra. Vui lòng thử lại.",
          code: "UNKNOWN_ERROR",
          retryable: true,
        });
      }
      setUiState("ERROR");
    }
  }

  function handleSelectSample(sample: ScanSample) {
    setText(sample.text);
    setQrRawPayload(sample.qrRawPayload ?? "");
    setImages([]);
    void runVerify({
      text: sample.text,
      qrRawPayload: sample.qrRawPayload ?? "",
      images: [],
      enableAi,
    });
  }

  function handleReset() {
    setText("");
    setQrRawPayload("");
    setImages([]);
    setResult(null);
    setLastResult(null);
    setErrorInfo(null);
    setUiState("IDLE");
  }

  const defaultReportAccount =
    result?.diff_match?.suspect_accounts[0] ??
    result?.extracted_accounts.find((a) => !a.is_verified) ??
    result?.extracted_accounts[0];

  return (
    <div className="min-h-dvh bg-[#f7f4ee] text-[#1f1b16]">
      <AppHeader />

      <main className="mx-auto max-w-3xl space-y-6 px-4 py-6 sm:px-6 sm:py-10">
        {/* Phần đầu trang gọn gàng, rõ ràng, không dùng khẩu hiệu cường điệu */}
        <div className="space-y-2">
          <h1 className="text-[24px] font-medium leading-tight tracking-tight text-[#1f1b16] sm:text-[28px]">
            Đối chiếu bài kêu gọi từ thiện trước khi chuyển khoản
          </h1>
          <p className="max-w-2xl text-[14px] leading-relaxed text-[#5e554a] sm:text-[15px]">
            Dán nội dung bài đăng, tải ảnh poster hoặc quét mã QR để đối chiếu số tài khoản ngân hàng với danh sách công bố chính thống từ MTTQ, Hội Chữ thập đỏ và báo chí.
          </p>
        </div>

        <ScanForm
          text={text}
          onTextChange={setText}
          qrRawPayload={qrRawPayload}
          onQrRawPayloadChange={setQrRawPayload}
          images={images}
          onImagesChange={setImages}
          isLoading={uiState === "LOADING"}
          onSubmit={() => void runVerify()}
          onSelectSample={handleSelectSample}
          onReset={handleReset}
        />

        {/* Trạng thái LOADING */}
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
                  Đang bóc tách tài khoản và đối chiếu nguồn chính thống
                </p>
                <p className="text-[13px] text-[#5e554a]">
                  Tầng xác định đang kiểm tra VietQR, số tài khoản, độ tương đồng nội dung và dấu vân tay ảnh.
                </p>
              </div>
            </div>
          </section>
        )}

        {/* Trạng thái ERROR */}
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
                  <p className="font-mono text-[11px] text-[#991b1b]/80">
                    Mã lỗi: {errorInfo.code}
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

        {/* Trạng thái SUCCESS */}
        {uiState === "SUCCESS" && result && (
          <ResultCard
            result={result}
            onRetry={() => void runVerify()}
            onOpenReport={() => setReportOpen(true)}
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
