"use client";

import { useCallback, useEffect, useState } from "react";
import {
  AlertCircle,
  ExternalLink,
  Loader2,
  RefreshCw,
  Search,
} from "lucide-react";
import { AppHeader } from "@/components/AppHeader";
import { AccountRequestButton } from "@/components/AccountRequestButton";
import {
  ApiClientError,
  fetchCampaigns,
  fetchWhitelists,
} from "@/lib/api-client";
import type {
  OfficialWhitelistDto,
  VerifiedCampaignSummaryDto,
} from "@/lib/schemas";
import { cn, formatIsoDateVi, getSafeExternalUrl } from "@/lib/utils";

type DirectoryTab = "whitelists" | "campaigns";

export default function DirectoryPage() {
  const [tab, setTab] = useState<DirectoryTab>("whitelists");
  const [keyword, setKeyword] = useState("");
  const [submittedKeyword, setSubmittedKeyword] = useState("");

  const [whitelists, setWhitelists] = useState<OfficialWhitelistDto[]>([]);
  const [campaigns, setCampaigns] = useState<VerifiedCampaignSummaryDto[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  const loadData = useCallback(async (q: string) => {
    setLoading(true);
    setError(null);
    try {
      const [wl, camps] = await Promise.all([
        fetchWhitelists(q),
        fetchCampaigns(q),
      ]);
      setWhitelists(wl);
      setCampaigns(camps);
    } catch (err) {
      if (err instanceof ApiClientError) {
        setError(err.message);
      } else {
        setError("Không thể tải danh mục chính thống lúc này.");
      }
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    void loadData(submittedKeyword);
  }, [submittedKeyword, loadData]);

  function handleSearchSubmit(e: React.FormEvent) {
    e.preventDefault();
    setSubmittedKeyword(keyword);
  }

  return (
    <div className="min-h-dvh bg-[#f7f4ee] text-[#1f1b16]">
      <AppHeader />

      <main className="mx-auto max-w-3xl space-y-6 px-4 py-6 sm:px-6 sm:py-10">
        <div className="space-y-2">
          <h1 className="text-[24px] font-medium leading-tight tracking-tight text-[#1f1b16]">
            Kho tài khoản & chiến dịch chính thống
          </h1>
          <p className="text-[14px] leading-relaxed text-[#5e554a]">
            Tra cứu trực tiếp số tài khoản niêm yết của các tổ chức lớn và các chiến dịch thiện nguyện đã được xác minh nguồn gốc.
          </p>
        </div>

        <AccountRequestButton />

        {/* Thanh tìm kiếm + chuyển tab */}
        <div className="space-y-3 rounded-2xl border border-[#1f1b16]/10 bg-[#fdfbf7] p-4 sm:p-5">
          <form onSubmit={handleSearchSubmit} className="flex gap-2">
            <div className="relative flex-1">
              <Search
                className="pointer-events-none absolute left-3 top-1/2 h-4 w-4 -translate-y-1/2 text-[#7b7266]"
                strokeWidth={1.5}
              />
              <input
                type="search"
                value={keyword}
                onChange={(e) => setKeyword(e.target.value)}
                placeholder="Tìm tên tổ chức, chiến dịch hoặc số tài khoản"
                className="h-10 w-full rounded-lg border border-[#1f1b16]/15 bg-[#f7f4ee]/60 pl-9 pr-3 text-[14px] text-[#1f1b16] placeholder:text-[#7b7266] focus:border-[#1d4ed8] focus:bg-[#fdfbf7] focus:outline-none focus:ring-2 focus:ring-[#1d4ed8]/15"
              />
            </div>
            <button
              type="submit"
              className="inline-flex h-10 shrink-0 items-center rounded-lg bg-[#1d4ed8] px-4 text-[14px] font-medium text-[#fdfbf7] hover:bg-[#1e40af]"
            >
              Tìm kiếm
            </button>
          </form>

          <div className="flex items-center gap-2 border-t border-[#1f1b16]/10 pt-3">
            <button
              type="button"
              onClick={() => setTab("whitelists")}
              className={cn(
                "inline-flex h-9 items-center gap-2 rounded-lg px-3 text-[13px] font-medium transition-colors duration-150 ease-calm",
                tab === "whitelists"
                  ? "bg-[#efe9df] text-[#1f1b16]"
                  : "text-[#5e554a] hover:bg-[#efe9df]/50"
              )}
            >
              <span>Tài khoản tổ chức</span>
              <span className="font-mono text-[12px] text-[#7b7266] tabular-nums">
                {whitelists.length}
              </span>
            </button>

            <button
              type="button"
              onClick={() => setTab("campaigns")}
              className={cn(
                "inline-flex h-9 items-center gap-2 rounded-lg px-3 text-[13px] font-medium transition-colors duration-150 ease-calm",
                tab === "campaigns"
                  ? "bg-[#efe9df] text-[#1f1b16]"
                  : "text-[#5e554a] hover:bg-[#efe9df]/50"
              )}
            >
              <span>Chiến dịch gốc</span>
              <span className="font-mono text-[12px] text-[#7b7266] tabular-nums">
                {campaigns.length}
              </span>
            </button>
          </div>
        </div>

        {/* Loading */}
        {loading && (
          <div className="flex items-center gap-3 rounded-2xl border border-[#1f1b16]/10 bg-[#fdfbf7] p-6 text-[14px] text-[#5e554a]">
            <Loader2
              className="h-4 w-4 animate-spin text-[#1d4ed8]"
              strokeWidth={1.75}
            />
            <span>Đang tải dữ liệu chính thống...</span>
          </div>
        )}

        {/* Error */}
        {!loading && error && (
          <div
            role="alert"
            className="flex flex-col items-start justify-between gap-3 rounded-2xl border border-[#dc2626]/25 border-l-[3px] border-l-[#dc2626] bg-[#fef2f2] p-5 sm:flex-row sm:items-center"
          >
            <div className="flex items-start gap-2.5 text-[13px] text-[#991b1b]">
              <AlertCircle className="mt-0.5 h-4 w-4 shrink-0" strokeWidth={1.5} />
              <span>{error}</span>
            </div>
            <button
              type="button"
              onClick={() => void loadData(submittedKeyword)}
              className="inline-flex h-9 shrink-0 items-center gap-1.5 rounded-lg border border-[#dc2626]/30 bg-[#fdfbf7] px-3 text-[13px] font-medium text-[#991b1b] hover:bg-[#fee2e2]"
            >
              <RefreshCw className="h-3.5 w-3.5" strokeWidth={1.5} />
              <span>Thử lại</span>
            </button>
          </div>
        )}

        {/* Tab 1: Official Whitelists */}
        {!loading && !error && tab === "whitelists" && (
          <div className="space-y-3">
            {whitelists.length === 0 ? (
              <p className="rounded-2xl border border-[#1f1b16]/10 bg-[#fdfbf7] p-6 text-[14px] text-[#5e554a]">
                Không tìm thấy tài khoản tổ chức nào khớp từ khóa hiện tại.
              </p>
            ) : (
              whitelists.map((item) => {
                const safeUrl = getSafeExternalUrl(item.source_url);
                const verifiedDate = formatIsoDateVi(item.verified_at);
                return (
                  <article
                    key={item.id}
                    className="rounded-2xl border border-[#1f1b16]/10 border-l-[3px] border-l-[#1d4ed8] bg-[#fdfbf7] p-5"
                  >
                    <div className="flex flex-wrap items-start justify-between gap-2">
                      <div>
                        <h2 className="text-[15px] font-medium text-[#1f1b16]">
                          {item.organization_name}
                        </h2>
                        <p className="mt-0.5 text-[13px] text-[#5e554a]">
                          Chủ TK: {item.account_holder}
                        </p>
                      </div>
                      {verifiedDate && (
                        <span className="font-mono text-[12px] text-[#7b7266] tabular-nums">
                          Xác minh {verifiedDate}
                        </span>
                      )}
                    </div>

                    <div className="mt-3 flex flex-wrap items-center justify-between gap-3 rounded-xl border border-[#1f1b16]/10 bg-[#f7f4ee]/70 px-3.5 py-2.5">
                      <div>
                        <p className="text-[12px] text-[#7b7266]">
                          {item.bank_name}
                        </p>
                        <p className="font-mono text-[16px] font-semibold text-[#1f1b16] tabular-nums">
                          {item.normalized_stk}
                        </p>
                      </div>

                      {safeUrl && (
                        <a
                          href={safeUrl}
                          target="_blank"
                          rel="noopener noreferrer"
                          className="inline-flex items-center gap-1.5 text-[13px] font-medium text-[#1d4ed8] hover:underline"
                        >
                          <span>Nguồn công bố</span>
                          <ExternalLink className="h-3.5 w-3.5" strokeWidth={1.5} />
                        </a>
                      )}
                    </div>
                  </article>
                );
              })
            )}
          </div>
        )}

        {/* Tab 2: Verified Campaigns */}
        {!loading && !error && tab === "campaigns" && (
          <div className="space-y-3">
            {campaigns.length === 0 ? (
              <p className="rounded-2xl border border-[#1f1b16]/10 bg-[#fdfbf7] p-6 text-[14px] text-[#5e554a]">
                Không tìm thấy chiến dịch nào khớp từ khóa hiện tại.
              </p>
            ) : (
              campaigns.map((camp) => {
                const safeUrl = getSafeExternalUrl(camp.source_url);
                const verifiedDate = formatIsoDateVi(camp.verified_at);
                return (
                  <article
                    key={camp.id}
                    className="rounded-2xl border border-[#1f1b16]/10 bg-[#fdfbf7] p-5"
                  >
                    <div className="flex flex-wrap items-start justify-between gap-2">
                      <div>
                        <p className="text-[12px] text-[#7b7266]">
                          {camp.source_name}
                        </p>
                        <h2 className="mt-0.5 text-[16px] font-medium text-[#1f1b16]">
                          {camp.title}
                        </h2>
                      </div>
                      <span
                        className={cn(
                          "rounded-md border px-2 py-0.5 text-[12px] font-medium",
                          camp.status === "ACTIVE"
                            ? "border-[#1d4ed8]/25 bg-[#eff6ff] text-[#1d4ed8]"
                            : "border-[#1f1b16]/15 bg-[#efe9df] text-[#5e554a]"
                        )}
                      >
                        {camp.status === "ACTIVE" ? "Đang tiếp nhận" : "Đã kết thúc"}
                      </span>
                    </div>

                    <ul className="mt-3 grid grid-cols-1 gap-2 sm:grid-cols-2">
                      {camp.verified_accounts.map((acc, idx) => (
                        <li
                          key={`${acc.normalized_stk}-${idx}`}
                          className="rounded-xl border border-[#1f1b16]/10 bg-[#f7f4ee]/70 px-3.5 py-2.5"
                        >
                          <p className="text-[12px] text-[#7b7266]">
                            {acc.bank_name}
                          </p>
                          <p className="font-mono text-[15px] font-semibold text-[#1f1b16] tabular-nums">
                            {acc.normalized_stk}
                          </p>
                          <p className="mt-0.5 text-[12px] text-[#5e554a]">
                            {acc.account_holder}
                          </p>
                        </li>
                      ))}
                    </ul>

                    <div className="mt-3 flex flex-wrap items-center justify-between gap-2 text-[12px] text-[#7b7266]">
                      <span>
                        {verifiedDate ? `Cập nhật ${verifiedDate}` : ""}
                      </span>
                      {safeUrl && (
                        <a
                          href={safeUrl}
                          target="_blank"
                          rel="noopener noreferrer"
                          className="inline-flex items-center gap-1.5 text-[13px] font-medium text-[#1d4ed8] hover:underline"
                        >
                          <span>Mở bài gốc chính thống</span>
                          <ExternalLink className="h-3.5 w-3.5" strokeWidth={1.5} />
                        </a>
                      )}
                    </div>
                  </article>
                );
              })
            )}
          </div>
        )}
      </main>
    </div>
  );
}
