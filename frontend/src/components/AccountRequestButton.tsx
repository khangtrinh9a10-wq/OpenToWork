"use client";

import { useEffect, useRef, useState } from "react";
import { Building2, Clock3, PlusCircle, UserRound, X } from "lucide-react";
import { ApiClientError, fetchRequestBanks, submitAccountRequest } from "@/lib/api-client";

type Kind = "PERSONAL" | "ORGANIZATION";
const control = "mt-1 block w-full min-w-0 rounded-lg border border-[#1f1b16]/20 bg-white px-3 py-2.5 text-base font-normal text-[#1f1b16] focus:border-blue-700 focus:outline-none focus:ring-2 focus:ring-blue-100 sm:text-sm";
const action = "rounded-lg bg-[#1d4ed8] px-5 py-2.5 text-sm font-medium text-white hover:bg-blue-800 disabled:opacity-50";

export function AccountRequestButton() {
  const [open, setOpen] = useState(false);
  return (
    <div>
      <button type="button" aria-haspopup="dialog" onClick={() => setOpen(true)}
        className="inline-flex items-center gap-2 rounded-lg border border-blue-700/20 bg-blue-50 px-3 py-2 text-sm font-medium text-blue-800 hover:bg-blue-100">
        <PlusCircle className="h-4 w-4" aria-hidden /> Đề nghị thêm tài khoản
      </button>
      {open && <RequestDialog close={() => setOpen(false)} />}
    </div>
  );
}

function RequestDialog({ close }: { close: () => void }) {
  const ref = useRef<HTMLDialogElement>(null);
  const [kind, setKind] = useState<Kind>("ORGANIZATION");
  const [banks, setBanks] = useState<{ name: string; bin: string }[]>([]);
  const [retry, setRetry] = useState(0);
  const [failed, setFailed] = useState(false);
  const [error, setError] = useState("");
  const [saving, setSaving] = useState(false);
  const [sent, setSent] = useState(false);
  const personal = kind === "PERSONAL";

  useEffect(() => {
    const node = ref.current!;
    node.showModal();
    const previous = document.body.style.overflow;
    document.body.style.overflow = "hidden";
    return () => {
      node.close();
      document.body.style.overflow = previous;
    };
  }, []);

  useEffect(() => {
    let current = true;
    setFailed(false);
    fetchRequestBanks().then(data => { if (current) setBanks(data); })
      .catch(() => { if (current) setFailed(true); });
    return () => { current = false; };
  }, [retry]);

  async function submit(e: React.FormEvent<HTMLFormElement>) {
    e.preventDefault();
    if (saving || !banks.length) return;
    const data = new FormData(e.currentTarget);
    const field = (key: string) => String(data.get(key) ?? "").trim();
    const rawUrl = field("source_url");
    const normalizedUrl = !rawUrl
      ? ""
      : /^http:\/\//i.test(rawUrl)
        ? `https://${rawUrl.slice(7)}`
        : /^https:\/\//i.test(rawUrl)
          ? `https://${rawUrl.slice(8)}`
          : /^[a-z][a-z0-9+.-]*:/i.test(rawUrl)
            ? rawUrl
            : `https://${rawUrl}`;
    setError("");
    setSaving(true);
    try {
      await submitAccountRequest({
        applicant_type: kind,
        organization_name: field("organization_name"),
        account_holder: field("account_holder"),
        bank_bin: field("bank_bin"),
        account_number: field("account_number").replace(/[\s.\-_]+/g, ""),
        source_url: normalizedUrl,
        publication_consent: data.has("consent"),
      });
      setSent(true);
      ref.current?.scrollTo(0, 0);
    } catch (err) {
      setError(err instanceof ApiClientError ? err.message : "Không gửi được đề nghị. Hãy thử lại sau.");
    } finally {
      setSaving(false);
    }
  }

  return (
    <dialog ref={ref} aria-labelledby="request-title" onCancel={e => { e.preventDefault(); if (!saving) close(); }}
      className="fixed m-auto max-h-[92dvh] w-[calc(100%-1.5rem)] max-w-[550px] overscroll-contain rounded-2xl bg-[#fdfbf7] p-5 text-[#1f1b16] shadow-2xl backdrop:bg-slate-950/50 sm:p-7">
      <div className="flex items-start justify-between gap-3">
        <h2 id="request-title" className="text-xl font-semibold">{sent ? "Đã gửi đề nghị" : "Đề nghị thêm tài khoản"}</h2>
        <button type="button" aria-label="Đóng" disabled={saving} onClick={close} className="rounded-md p-1 hover:bg-black/5"><X size={20} /></button>
      </div>
      {sent ? (
        <div role="status" className="mt-5 space-y-4 text-sm">
          <p className="flex items-center gap-2 font-medium text-blue-800"><Clock3 size={18}/> Chờ nhóm DonateGuard xét duyệt</p>
          <p>Hồ sơ chưa xuất hiện trong danh mục. Nhóm sẽ đối chiếu công bố của tổ chức và quyền nhận tiền trước khi niêm yết. Bạn có thể tra cứu trong Kho chính thống sau khi được duyệt.</p>
          <button className={action} onClick={close}>Hoàn tất</button>
        </div>
      ) : (
        <form autoComplete="off" onSubmit={submit} className="mt-3 space-y-3 text-sm">
          <p className="leading-relaxed text-[#5e554a]">Chỉ gửi tài khoản VND tiếp nhận quyên góp thường xuyên. Nhóm DonateGuard sẽ kiểm tra trước khi công khai.</p>
          <fieldset disabled={saving} className="min-w-0 space-y-3 font-medium">
            <legend className="sr-only">Người đề nghị</legend>
            <div className="grid grid-cols-2 gap-2">
              {(["ORGANIZATION", "PERSONAL"] as const).map(k => {
                const Icon = k === "PERSONAL" ? UserRound : Building2;
                return <button key={k} type="button" aria-pressed={kind===k}
                  onClick={() => { setKind(k); setError(""); }}
                  className={`flex items-center justify-center gap-2 rounded-lg border py-2.5 ${kind===k ? "border-blue-600 bg-blue-50 text-blue-800" : "border-black/15 bg-white"}`}>
                  <Icon size={17}/>{k==="PERSONAL" ? "Cá nhân" : "Tổ chức"}
                </button>;
              })}
            </div>
            {personal && <p className="rounded-lg bg-amber-50 p-3 font-normal text-amber-900">Tổ chức bảo trợ phải công bố rõ tên bạn, tài khoản và quyền nhận tiền thay tổ chức. Sau khi duyệt, tài khoản sẽ được niêm yết dưới tên tổ chức bảo trợ.</p>}
            <label className="block" key={kind}>{personal ? "Tên tổ chức bảo trợ" : "Tên tổ chức"}
              <input className={control} name="organization_name" required minLength={2} maxLength={180} placeholder="Tên đầy đủ trên trang công bố"/>
            </label>
            <label className="block">Tên chủ tài khoản
              <input name="account_holder" className={control} required minLength={2} maxLength={150} placeholder="Tên thụ hưởng theo ngân hàng" />
            </label>
            <div className="grid min-w-0 gap-3 sm:grid-cols-2">
              <label className="min-w-0">Ngân hàng
                <select required name="bank_bin" className={control} disabled={!banks.length} defaultValue="">
                  <option disabled value="">{banks.length ? "Chọn ngân hàng" : failed ? "Chưa tải được" : "Đang tải…"}</option>
                  {banks.map(b => <option key={b.bin} value={b.bin}>{b.name}</option>)}
                </select>
              </label>
              <label className="min-w-0">Số tài khoản
                <input className={control} name="account_number" required inputMode="numeric" maxLength={28} pattern="[0-9 .\-_]{4,28}" title="Nhập 4 đến 19 chữ số (có thể dùng khoảng trắng, dấu gạch ngang hoặc dấu chấm)" placeholder="Giữ nguyên số 0 đầu" />
              </label>
            </div>
            {failed && <div role="alert" className="text-red-800">Không tải được ngân hàng. <button type="button" className="underline" onClick={() => setRetry(n=>n+1)}>Thử lại</button></div>}
            <label className="block">Link công bố của tổ chức
              <input type="text" inputMode="url" name="source_url" className={control} placeholder="https://… hoặc facebook.com/…" required maxLength={1000}/>
            </label>
            <p className="text-xs font-normal leading-relaxed text-[#5e554a]">Dán đường dẫn trang web hoặc bài viết công bố tài khoản (hỗ trợ trang chủ, Facebook, báo chí…). Không gửi OTP, CCCD hay sao kê.</p>
            <label key={"consent-"+kind} className="flex items-start gap-2.5 rounded-lg bg-[#f3efe7] p-3 font-normal leading-relaxed">
              <input type="checkbox" required name="consent" className="mt-1 h-4 w-4 shrink-0 accent-blue-700"/>
              <span>Tôi có quyền gửi thông tin này và đồng ý công khai tên tổ chức, chủ tài khoản, ngân hàng, số tài khoản và link nguồn sau khi được duyệt.</span>
            </label>
          </fieldset>
          {error && <p role="alert" className="text-red-700">{error}</p>}
          <div className="flex items-center justify-end gap-4 pt-1">
            <button type="button" disabled={saving} onClick={close}>Hủy</button>
            <button type="submit" className={action} disabled={saving || !banks.length}>{saving ? "Đang gửi…" : "Gửi đề nghị"}</button>
          </div>
        </form>
      )}
    </dialog>
  );
}
