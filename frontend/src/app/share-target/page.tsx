"use client";

import Link from "next/link";
import { useSearchParams } from "next/navigation";
import { Suspense, useCallback, useEffect, useState } from "react";
import { AlertCircle, ArrowLeft, Loader2, RefreshCw } from "lucide-react";
import { AppHeader } from "@/components/AppHeader";
import { useObservability } from "@/components/ObservabilityProvider";
import { ReportModal } from "@/components/ReportModal";
import { ResultCard } from "@/components/ResultCard";
import { ApiClientError, verifyScan } from "@/lib/api-client";
import type { ScanVerifyResponseDto } from "@/lib/schemas";
import { consumeSharedPayload, type SharedPayload } from "@/lib/share-store";
import {
  MAX_SCAN_URLS,
  extractNormalizedUrls,
  stripUrlsFromCaption,
} from "@/lib/utils";

function ShareTargetContent() {
  const searchParams = useSearchParams();
  const isShared = searchParams.get("shared") === "1";

  const { enableAi, setLastResult } = useObservability();
  const [payload, setPayload] = useState<SharedPayload | null>(null);
  const [status, setStatus] = useState<"LOADING" | "SUCCESS" | "ERROR" | "EMPTY">(
    "LOADING"
  );
  const [result, setResult] = useState<ScanVerifyResponseDto | null>(null);
  const [errorMessage, setErrorMessage] = useState<string | null>(null);
  const [reportOpen, setReportOpen] = useState(false);

  const runSharedVerify = useCallback(async (shared: SharedPayload) => {
    const rawJoined = [shared.title, shared.text, shared.url]
      .map((s) => s.trim())
      .filter(Boolean)
      .join("\n");
    const detectedUrls = extractNormalizedUrls(rawJoined)
      .slice(0, MAX_SCAN_URLS)
      .map((u) => u.canonicalUrl);
    const cleanedText = stripUrlsFromCaption(
      [shared.title, shared.text].map((s) => s.trim()).filter(Boolean).join("\n")
    );

    if (!cleanedText && detectedUrls.length === 0 && shared.images.length === 0) {
      setStatus("EMPTY");
      return;
    }

    setStatus("LOADING");
    setErrorMessage(null);
    try {
      const data = await verifyScan({
        text: cleanedText || undefined,
        urls: detectedUrls,
        explicitUrlSelection: true,
        images: shared.images,
        enableAi,
      });
      setResult(data);
      setLastResult(data);
      setStatus("SUCCESS");
    } catch (err) {
      if (err instanceof ApiClientError) {
        setErrorMessage(err.message);
      } else {
        setErrorMessage("Không thể kiểm tra nội dung vừa chia sẻ. Vui lòng thử lại.");
      }
      setStatus("ERROR");
    }
  }, [enableAi, setLastResult]);

  useEffect(() => {
    let active = true;

    async function hydrate() {
      if (!isShared) {
        // Fallback cho trường hợp chia sẻ GET query params (title/text/url)
        const qTitle = searchParams.get("title") || "";
        const qText = searchParams.get("text") || "";
        const qUrl = searchParams.get("url") || "";
        if (qTitle || qText || qUrl) {
          const fallbackPayload: SharedPayload = {
            title: qTitle,
            text: qText,
            url: qUrl,
            images: [],
          };
          if (!active) return;
          setPayload(fallbackPayload);
          await runSharedVerify(fallbackPayload);
          return;
        }
        if (active) setStatus("EMPTY");
        return;
      }

      const stored = await consumeSharedPayload();
      if (!active) return;
      if (!stored) {
        setStatus("EMPTY");
        return;
      }
      setPayload(stored);
      await runSharedVerify(stored);
    }

    void hydrate();
    return () => {
      active = false;
    };
  }, [isShared, searchParams, runSharedVerify]);

  const defaultReportAccount =
    result?.diff_match?.suspect_accounts[0] ??
    result?.extracted_accounts.find((a) => !a.is_verified) ??
    result?.extracted_accounts[0];

  return (
    <main className="mx-auto max-w-3xl space-y-6 px-4 py-6 sm:px-6 sm:py-10">
      <div className="flex items-center justify-between gap-4">
        <div className="space-y-1">
          <h1 className="text-[22px] font-medium text-[#1f1b16]">
            Kiểm tra nội dung chia sẻ nhanh
          </h1>
          <p className="text-[13px] text-[#5e554a]">
            Kiểm tra nhanh nội dung được chia sẻ từ Facebook, Zalo hoặc trình duyệt
          </p>
        </div>
        <Link
          href="/"
          className="inline-flex h-9 shrink-0 items-center gap-1.5 rounded-lg border border-[#1f1b16]/15 bg-[#fdfbf7] px-3 text-[13px] font-medium text-[#1f1b16] hover:bg-[#efe9df]"
        >
          <ArrowLeft className="h-4 w-4 text-[#7b7266]" strokeWidth={1.5} />
          <span>Về trang chính</span>
        </Link>
      </div>

      {status === "LOADING" && (
        <section className="rounded-2xl border border-[#1f1b16]/10 bg-[#fdfbf7] p-6">
          <div className="flex items-center gap-3">
            <Loader2
              className="h-5 w-5 animate-spin text-[#1d4ed8]"
              strokeWidth={1.75}
            />
            <p className="text-[14px] text-[#1f1b16]">
              Đang đọc nội dung chia sẻ và đối chiếu nguồn chính thống...
            </p>
          </div>
        </section>
      )}

      {status === "EMPTY" && (
        <section className="space-y-3 rounded-2xl border border-[#1f1b16]/10 bg-[#fdfbf7] p-6">
          <p className="text-[14px] font-medium text-[#1f1b16]">
            Chưa có dữ liệu chia sẻ nào đang chờ xử lý
          </p>
          <p className="text-[13px] leading-relaxed text-[#5e554a]">
            Để dùng tính năng này trên Android Chrome, cài đặt DonateGuard VN lên màn hình chính, sau đó chọn Chia sẻ từ bài đăng Facebook/Zalo và chọn DonateGuard VN.
          </p>
          <Link
            href="/"
            className="inline-flex h-10 items-center rounded-lg bg-[#1d4ed8] px-4 text-[13px] font-medium text-[#fdfbf7] hover:bg-[#1e40af]"
          >
            Nhập hoặc tải ảnh thủ công
          </Link>
        </section>
      )}

      {status === "ERROR" && (
        <section
          role="alert"
          className="rounded-2xl border border-[#dc2626]/25 border-l-[3px] border-l-[#dc2626] bg-[#fef2f2] p-5"
        >
          <div className="flex flex-col items-start justify-between gap-3 sm:flex-row sm:items-center">
            <div className="flex items-start gap-2.5">
              <AlertCircle
                className="mt-0.5 h-5 w-5 shrink-0 text-[#dc2626]"
                strokeWidth={1.5}
              />
              <p className="text-[13px] text-[#991b1b]">{errorMessage}</p>
            </div>
            {payload && (
              <button
                type="button"
                onClick={() => void runSharedVerify(payload)}
                className="inline-flex h-9 items-center gap-1.5 rounded-lg border border-[#dc2626]/30 bg-[#fdfbf7] px-3 text-[13px] font-medium text-[#991b1b] hover:bg-[#fee2e2]"
              >
                <RefreshCw className="h-3.5 w-3.5" strokeWidth={1.5} />
                <span>Thử lại</span>
              </button>
            )}
          </div>
        </section>
      )}

      {status === "SUCCESS" && result && (
        <ResultCard
          result={result}
          onRetry={() => {
            if (payload) void runSharedVerify(payload);
          }}
          onOpenReport={() => setReportOpen(true)}
        />
      )}

      <ReportModal
        key={`${result?.scan_id ?? "share"}-${reportOpen ? "open" : "closed"}`}
        open={reportOpen}
        onClose={() => setReportOpen(false)}
        defaultStk={defaultReportAccount?.normalized_stk ?? ""}
        defaultBankBin={defaultReportAccount?.bank_bin ?? null}
        matchedCampaignId={result?.diff_match?.campaign_id ?? null}
      />
    </main>
  );
}

export default function ShareTargetPage() {
  return (
    <div className="min-h-dvh bg-[#f7f4ee] text-[#1f1b16]">
      <AppHeader />
      <Suspense
        fallback={
          <main className="mx-auto max-w-3xl px-4 py-10 text-[14px] text-[#5e554a]">
            Đang tải dữ liệu chia sẻ...
          </main>
        }
      >
        <ShareTargetContent />
      </Suspense>
    </div>
  );
}
