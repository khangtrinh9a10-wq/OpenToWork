"use client";

import { AlertTriangle, CheckCircle2, ExternalLink } from "lucide-react";
import type { DiffMatchDto } from "@/lib/schemas";
import { formatIsoDateVi, getSafeExternalUrl } from "@/lib/utils";

interface DiffViewProps {
  diff: DiffMatchDto;
}

export function DiffView({ diff }: DiffViewProps) {
  const safeSourceUrl = getSafeExternalUrl(diff.source_url);
  const verifiedDate = formatIsoDateVi(diff.verified_at);

  return (
    <div className="space-y-3 rounded-xl border border-[#1f1b16]/10 bg-[#f7f4ee]/70 p-4">
      <div className="flex flex-wrap items-start justify-between gap-2">
        <div className="space-y-0.5">
          <h3 className="text-[14px] font-medium text-[#1f1b16]">
            Đối chiếu với chiến dịch gốc đã xác minh
          </h3>
          <p className="text-[13px] text-[#5e554a]">
            {diff.original_title} · {diff.source_name}
            {verifiedDate ? ` (cập nhật ${verifiedDate})` : ""}
          </p>
          {diff.campaign_status === "CLOSED" && (
            <p className="mt-1 inline-block rounded-md border border-[#b45309]/25 bg-[#fffbeb] px-2 py-0.5 text-[12px] font-medium text-[#92400e]">
              Chiến dịch gốc đã kết thúc tiếp nhận — kiểm tra kỹ trước khi chuyển khoản
            </p>
          )}
        </div>

        {/* Các chỉ số đối chiếu định lượng */}
        <div className="flex flex-wrap items-center gap-2 font-mono text-[12px] text-[#5e554a] tabular-nums">
          {diff.text_containment_score !== null && (
            <span className="rounded-md border border-[#1f1b16]/10 bg-[#fdfbf7] px-2 py-0.5">
              Khớp chữ {(diff.text_containment_score * 100).toFixed(0)}%
            </span>
          )}
          {diff.tfidf_cosine_score !== null && (
            <span className="rounded-md border border-[#1f1b16]/10 bg-[#fdfbf7] px-2 py-0.5">
              TF-IDF {(diff.tfidf_cosine_score * 100).toFixed(0)}%
            </span>
          )}
          {diff.image_min_hamming !== null && (
            <span className="rounded-md border border-[#1f1b16]/10 bg-[#fdfbf7] px-2 py-0.5">
              Ảnh Hamming {diff.image_min_hamming}
            </span>
          )}
        </div>
      </div>

      {/* Responsive 1 cột trên 375px, 2 cột trên >=640px để không vỡ STK 14-16 số */}
      <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
        {/* Cột 1: Tài khoản xuất hiện trong bài kiểm tra (nghi vấn) */}
        <div className="rounded-xl border border-[#991b1b]/25 bg-[#fef2f2] p-3.5">
          <div className="flex items-center gap-2 text-[13px] font-medium text-[#991b1b]">
            <AlertTriangle className="h-4 w-4 shrink-0" strokeWidth={1.5} />
            <span>Tài khoản trong bài bạn kiểm tra</span>
          </div>

          {diff.suspect_accounts.length > 0 ? (
            <ul className="mt-2.5 space-y-2">
              {diff.suspect_accounts.map((acc, idx) => (
                <li
                  key={`${acc.normalized_stk}-${idx}`}
                  className="rounded-lg border border-[#991b1b]/20 bg-[#fdfbf7] px-3 py-2"
                >
                  <p className="text-[12px] text-[#5e554a]">
                    {acc.bank_name || "Chưa rõ ngân hàng"}
                    {acc.bank_bin ? ` · BIN ${acc.bank_bin}` : ""}
                  </p>
                  <p className="mt-0.5 break-all font-mono text-[15px] font-semibold text-[#991b1b] tabular-nums">
                    {acc.normalized_stk}
                  </p>
                </li>
              ))}
            </ul>
          ) : (
            <p className="mt-2.5 text-[13px] text-[#5e554a]">
              Không phát hiện số tài khoản lạ so với danh sách gốc.
            </p>
          )}
        </div>

        {/* Cột 2: Tài khoản niêm yết từ chiến dịch gốc */}
        <div className="rounded-xl border border-[#1d4ed8]/20 bg-[#eff6ff]/70 p-3.5">
          <div className="flex items-center gap-2 text-[13px] font-medium text-[#1d4ed8]">
            <CheckCircle2 className="h-4 w-4 shrink-0" strokeWidth={1.5} />
            <span>Tài khoản gốc đã niêm yết</span>
          </div>

          {diff.official_accounts.length > 0 ? (
            <ul className="mt-2.5 space-y-2">
              {diff.official_accounts.map((acc, idx) => (
                <li
                  key={`${acc.normalized_stk}-${idx}`}
                  className="rounded-lg border border-[#1d4ed8]/15 bg-[#fdfbf7] px-3 py-2"
                >
                  <p className="text-[12px] text-[#5e554a]">
                    {acc.bank_name} · BIN {acc.bank_bin}
                  </p>
                  <p className="mt-0.5 break-all font-mono text-[15px] font-semibold text-[#1f1b16] tabular-nums">
                    {acc.normalized_stk}
                  </p>
                  <p className="mt-0.5 text-[12px] text-[#5e554a]">
                    Chủ TK: {acc.account_holder}
                  </p>
                </li>
              ))}
            </ul>
          ) : (
            <p className="mt-2.5 text-[13px] text-[#5e554a]">
              Chưa có số tài khoản niêm yết cho bản ghi này.
            </p>
          )}
        </div>
      </div>

      {safeSourceUrl && (
        <div className="pt-1">
          <a
            href={safeSourceUrl}
            target="_blank"
            rel="noopener noreferrer"
            className="inline-flex h-10 items-center gap-2 rounded-lg border border-[#1d4ed8]/25 bg-[#fdfbf7] px-3.5 text-[13px] font-medium text-[#1d4ed8] transition-colors duration-150 ease-calm hover:bg-[#eff6ff] focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#1d4ed8]"
          >
            <ExternalLink className="h-4 w-4" strokeWidth={1.5} />
            <span>Mở bài gốc chính thống</span>
          </a>
        </div>
      )}
    </div>
  );
}
