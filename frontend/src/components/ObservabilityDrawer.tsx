"use client";

import { Cpu, X } from "lucide-react";
import type { ScanVerifyResponseDto } from "@/lib/schemas";
import { AI_STATUS_LABELS, cn } from "@/lib/utils";

interface ObservabilityDrawerProps {
  open: boolean;
  onClose: () => void;
  enableAi: boolean;
  onToggleAi: (enabled: boolean) => void;
  result: ScanVerifyResponseDto | null;
}

export function ObservabilityDrawer({
  open,
  onClose,
  enableAi,
  onToggleAi,
  result,
}: ObservabilityDrawerProps) {
  if (!open) return null;

  return (
    <div
      className="fixed inset-0 z-50 flex justify-end bg-[#1f1b16]/45"
      role="dialog"
      aria-modal="true"
      aria-labelledby="obs-drawer-title"
    >
      <div className="flex h-full w-full max-w-sm flex-col border-l border-[#1f1b16]/10 bg-[#fdfbf7] shadow-xl">
        <div className="flex items-center justify-between border-b border-[#1f1b16]/10 px-5 py-4">
          <div className="flex items-center gap-2">
            <Cpu className="h-4 w-4 text-[#5e554a]" strokeWidth={1.5} />
            <h2
              id="obs-drawer-title"
              className="text-[15px] font-medium text-[#1f1b16]"
            >
              Bảng kỹ thuật & Kiểm chứng AI
            </h2>
          </div>
          <button
            type="button"
            onClick={onClose}
            aria-label="Đóng bảng kỹ thuật"
            className="flex h-8 w-8 items-center justify-center rounded-lg text-[#5e554a] hover:bg-[#efe9df] hover:text-[#1f1b16]"
          >
            <X className="h-4 w-4" strokeWidth={1.5} />
          </button>
        </div>

        <div className="flex-1 space-y-5 overflow-y-auto p-5">
          {/* Công tắc bật/tắt tầng AI (Gate 1 live test) */}
          <div className="rounded-xl border border-[#1f1b16]/10 bg-[#f7f4ee] p-4">
            <div className="flex items-start justify-between gap-4">
              <div>
                <p className="text-[14px] font-medium text-[#1f1b16]">
                  Phân tích ngữ cảnh bằng Gemini
                </p>
                <p className="mt-1 text-[12px] leading-relaxed text-[#5e554a]">
                  Mặc định tắt (<code className="font-mono">enable_ai=false</code>). OCR, giải mã VietQR, đọc bài báo công khai và đối chiếu danh mục PostgreSQL luôn chạy độc lập.
                </p>
              </div>
              <button
                type="button"
                role="switch"
                aria-label="Bật hoặc tắt phân tích ngữ cảnh bằng Gemini"
                aria-checked={enableAi}
                onClick={() => onToggleAi(!enableAi)}
                className={cn(
                  "relative inline-flex h-6 w-11 shrink-0 cursor-pointer rounded-full border border-transparent transition-colors duration-150 ease-calm focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#1d4ed8]",
                  enableAi ? "bg-[#1d4ed8]" : "bg-[#7b7266]/45"
                )}
              >
                <span
                  className={cn(
                    "pointer-events-none inline-block h-5 w-5 transform rounded-full bg-[#fdfbf7] shadow-sm transition-transform duration-150 ease-calm",
                    enableAi ? "translate-x-5" : "translate-x-0"
                  )}
                />
              </button>
            </div>
          </div>

          {/* Thông số phiên quét gần nhất */}
          <div className="space-y-3">
            <h3 className="text-[13px] font-medium text-[#5e554a]">
              Thông số phiên kiểm tra gần nhất
            </h3>

            {result ? (
              <dl className="divide-y divide-[#1f1b16]/10 rounded-xl border border-[#1f1b16]/10 bg-[#fdfbf7] text-[13px]">
                <div className="flex items-center justify-between gap-2 px-3.5 py-2.5">
                  <dt className="text-[#7b7266]">Mã phiên</dt>
                  <dd className="max-w-[180px] truncate font-mono text-[12px] text-[#1f1b16]">
                    {result.scan_id}
                  </dd>
                </div>
                <div className="flex items-center justify-between gap-2 px-3.5 py-2.5">
                  <dt className="text-[#7b7266]">Trạng thái AI</dt>
                  <dd className="text-right font-mono text-[12px] text-[#1f1b16]">
                    {result.ai_analysis.ai_status}
                  </dd>
                </div>
                <div className="flex items-center justify-between gap-2 px-3.5 py-2.5">
                  <dt className="text-[#7b7266]">Diễn giải AI</dt>
                  <dd className="text-right text-[12px] text-[#5e554a]">
                    {AI_STATUS_LABELS[result.ai_analysis.ai_status]}
                  </dd>
                </div>
                <div className="flex items-center justify-between gap-2 px-3.5 py-2.5">
                  <dt className="text-[#7b7266]">Độ trễ Layer 1</dt>
                  <dd className="font-mono text-[13px] text-[#1f1b16] tabular-nums">
                    {result.observability.layer1_latency_ms} ms
                  </dd>
                </div>
                <div className="flex items-center justify-between gap-2 px-3.5 py-2.5">
                  <dt className="text-[#7b7266]">Tổng thời gian</dt>
                  <dd className="font-mono text-[13px] text-[#1f1b16] tabular-nums">
                    {result.observability.total_latency_ms} ms
                  </dd>
                </div>
                <div className="flex items-center justify-between gap-2 px-3.5 py-2.5">
                  <dt className="text-[#7b7266]">Yêu cầu AI</dt>
                  <dd className="font-mono text-[12px] text-[#1f1b16]">
                    {String(result.observability.ai_enabled_requested)}
                  </dd>
                </div>
                <div className="px-3.5 py-2.5">
                  <dt className="text-[#7b7266]">Cờ tín hiệu (flags)</dt>
                  <dd className="mt-1.5 flex flex-wrap gap-1.5">
                    {result.flags.length > 0 ? (
                      result.flags.map((flag) => (
                        <span
                          key={flag}
                          className="rounded-md border border-[#1f1b16]/10 bg-[#f7f4ee] px-2 py-0.5 font-mono text-[11px] text-[#1f1b16]"
                        >
                          {flag}
                        </span>
                      ))
                    ) : (
                      <span className="font-mono text-[12px] text-[#7b7266]">
                        []
                      </span>
                    )}
                  </dd>
                </div>
              </dl>
            ) : (
              <p className="rounded-xl border border-[#1f1b16]/10 bg-[#f7f4ee]/60 p-4 text-[13px] text-[#7b7266]">
                Chưa có phiên kiểm tra nào trong phiên làm việc này.
              </p>
            )}
          </div>
        </div>
      </div>
    </div>
  );
}
