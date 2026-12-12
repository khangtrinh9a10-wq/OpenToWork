"use client";

import { useState } from "react";
import { CheckCircle2, Loader2, X } from "lucide-react";
import { ApiClientError, submitCommunityReport } from "@/lib/api-client";

interface ReportModalProps {
  open: boolean;
  onClose: () => void;
  defaultStk?: string;
  defaultBankBin?: string | null;
  matchedCampaignId?: number | null;
}

export function ReportModal({
  open,
  onClose,
  defaultStk = "",
  defaultBankBin = null,
  matchedCampaignId = null,
}: ReportModalProps) {
  const [normalizedStk, setNormalizedStk] = useState(defaultStk);
  const [bankBin, setBankBin] = useState(defaultBankBin || "");
  const [suspectUrl, setSuspectUrl] = useState("");
  const [reason, setReason] = useState("");
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [successMessage, setSuccessMessage] = useState<string | null>(null);

  if (!open) return null;

  async function handleSubmit(e: React.FormEvent) {
    e.preventDefault();
    setError(null);
    setSuccessMessage(null);

    const cleanedStk = normalizedStk.replace(/[\s.-]/g, "");
    if (!cleanedStk || cleanedStk.length < 4) {
      setError("Vui lòng nhập số tài khoản nghi vấn hợp lệ.");
      return;
    }
    if (reason.trim().length < 10) {
      setError("Vui lòng mô tả lý do nghi vấn tối thiểu 10 ký tự.");
      return;
    }

    setSubmitting(true);
    try {
      const res = await submitCommunityReport({
        bank_bin: bankBin.trim() || null,
        normalized_stk: cleanedStk,
        suspect_url: suspectUrl.trim() || null,
        reason: reason.trim(),
        matched_campaign_id: matchedCampaignId,
      });
      setSuccessMessage(
        res.message || "Đã ghi nhận báo cáo vào hàng đợi kiểm duyệt cộng đồng."
      );
    } catch (err) {
      if (err instanceof ApiClientError) {
        if (err.statusCode === 409) {
          setError(
            err.message ||
              "Số tài khoản này thuộc danh mục tổ chức/chiến dịch chính thống nên không thể báo cáo."
          );
        } else {
          setError(err.message);
        }
      } else {
        setError("Không thể gửi báo cáo lúc này. Vui lòng thử lại sau.");
      }
    } finally {
      setSubmitting(false);
    }
  }

  return (
    <div
      className="fixed inset-0 z-50 flex items-end justify-center bg-[#1f1b16]/50 p-4 sm:items-center"
      role="dialog"
      aria-modal="true"
      aria-labelledby="report-modal-title"
    >
      <div className="w-full max-w-md rounded-2xl border border-[#1f1b16]/10 bg-[#fdfbf7] p-5 shadow-lg">
        <div className="flex items-center justify-between gap-4 pb-4">
          <div>
            <h2
              id="report-modal-title"
              className="text-[16px] font-medium text-[#1f1b16]"
            >
              Báo cáo số tài khoản nghi vấn
            </h2>
            <p className="mt-0.5 text-[13px] text-[#5e554a]">
              Hệ thống tự động bảo vệ tài khoản chính thống khỏi báo cáo sai lệch
            </p>
          </div>
          <button
            type="button"
            onClick={onClose}
            aria-label="Đóng biểu mẫu báo cáo"
            className="flex h-9 w-9 items-center justify-center rounded-lg border border-[#1f1b16]/10 text-[#5e554a] hover:bg-[#efe9df] hover:text-[#1f1b16]"
          >
            <X className="h-4 w-4" strokeWidth={1.5} />
          </button>
        </div>

        {successMessage ? (
          <div className="space-y-4 rounded-xl border border-[#1d4ed8]/20 bg-[#eff6ff] p-4">
            <div className="flex items-start gap-2.5 text-[14px] text-[#1f1b16]">
              <CheckCircle2
                className="mt-0.5 h-5 w-5 shrink-0 text-[#1d4ed8]"
                strokeWidth={1.5}
              />
              <p>{successMessage}</p>
            </div>
            <button
              type="button"
              onClick={onClose}
              className="inline-flex h-10 w-full items-center justify-center rounded-lg bg-[#1d4ed8] text-[14px] font-medium text-[#fdfbf7] hover:bg-[#1e40af]"
            >
              Đóng
            </button>
          </div>
        ) : (
          <form onSubmit={handleSubmit} className="space-y-3.5">
            <div className="space-y-1.5">
              <label
                htmlFor="report-stk"
                className="text-[13px] font-medium text-[#1f1b16]"
              >
                Số tài khoản nghi vấn
              </label>
              <input
                id="report-stk"
                type="text"
                required
                value={normalizedStk}
                onChange={(e) => setNormalizedStk(e.target.value)}
                placeholder="VD: 0987654321"
                className="h-10 w-full rounded-lg border border-[#1f1b16]/15 bg-[#f7f4ee]/60 px-3 font-mono text-[14px] text-[#1f1b16] focus:border-[#1d4ed8] focus:bg-[#fdfbf7] focus:outline-none focus:ring-2 focus:ring-[#1d4ed8]/15"
              />
            </div>

            <div className="space-y-1.5">
              <label
                htmlFor="report-bin"
                className="text-[13px] font-medium text-[#1f1b16]"
              >
                Mã BIN ngân hàng (không bắt buộc)
              </label>
              <input
                id="report-bin"
                type="text"
                value={bankBin}
                onChange={(e) => setBankBin(e.target.value)}
                placeholder="VD: 970422 (MB Bank)"
                className="h-10 w-full rounded-lg border border-[#1f1b16]/15 bg-[#f7f4ee]/60 px-3 font-mono text-[14px] text-[#1f1b16] focus:border-[#1d4ed8] focus:bg-[#fdfbf7] focus:outline-none focus:ring-2 focus:ring-[#1d4ed8]/15"
              />
            </div>

            <div className="space-y-1.5">
              <label
                htmlFor="report-url"
                className="text-[13px] font-medium text-[#1f1b16]"
              >
                Đường dẫn bài đăng nghi vấn (không bắt buộc)
              </label>
              <input
                id="report-url"
                type="url"
                value={suspectUrl}
                onChange={(e) => setSuspectUrl(e.target.value)}
                placeholder="https://facebook.com/..."
                className="h-10 w-full rounded-lg border border-[#1f1b16]/15 bg-[#f7f4ee]/60 px-3 text-[14px] text-[#1f1b16] focus:border-[#1d4ed8] focus:bg-[#fdfbf7] focus:outline-none focus:ring-2 focus:ring-[#1d4ed8]/15"
              />
            </div>

            <div className="space-y-1.5">
              <label
                htmlFor="report-reason"
                className="text-[13px] font-medium text-[#1f1b16]"
              >
                Lý do nghi vấn
              </label>
              <textarea
                id="report-reason"
                rows={3}
                required
                value={reason}
                onChange={(e) => setReason(e.target.value)}
                placeholder="Mô tả ngắn dấu hiệu bất thường (không nhập SĐT hay CCCD cá nhân)..."
                className="w-full rounded-lg border border-[#1f1b16]/15 bg-[#f7f4ee]/60 px-3 py-2 text-[14px] text-[#1f1b16] focus:border-[#1d4ed8] focus:bg-[#fdfbf7] focus:outline-none focus:ring-2 focus:ring-[#1d4ed8]/15"
              />
            </div>

            {error && (
              <p
                role="alert"
                className="rounded-lg border border-[#dc2626]/25 bg-[#fef2f2] px-3 py-2 text-[13px] text-[#991b1b]"
              >
                {error}
              </p>
            )}

            <div className="flex items-center justify-end gap-2 pt-2">
              <button
                type="button"
                onClick={onClose}
                className="inline-flex h-10 items-center rounded-lg border border-[#1f1b16]/15 px-4 text-[14px] font-medium text-[#5e554a] hover:bg-[#efe9df]"
              >
                Hủy
              </button>
              <button
                type="submit"
                disabled={submitting}
                className="inline-flex h-10 items-center gap-2 rounded-lg bg-[#1d4ed8] px-4 text-[14px] font-medium text-[#fdfbf7] hover:bg-[#1e40af] disabled:opacity-50"
              >
                {submitting && (
                  <Loader2 className="h-4 w-4 animate-spin" strokeWidth={1.75} />
                )}
                <span>Gửi báo cáo</span>
              </button>
            </div>
          </form>
        )}
      </div>
    </div>
  );
}
