"""Local-only account moderation for the team. No HTTP listener or client credentials."""

from __future__ import annotations

import os
import re
import tkinter as tk
from pathlib import Path
from tkinter import messagebox, ttk
from urllib.parse import urlsplit

import psycopg
from dotenv import dotenv_values
from psycopg.rows import dict_row

ROOT = Path(__file__).resolve().parents[2]
COLUMNS = """SELECT r.ticket, r.applicant_type, r.organization_name, r.account_holder,
                    r.bank_bin, b.name AS bank_name, r.normalized_stk, r.source_url, r.created_at
               FROM dg_review.requests r JOIN dg_review.banks b ON b.bin=r.bank_bin"""


def connect():
    url = os.environ.get("DATABASE_URL") or dotenv_values(
        ROOT / ".env", interpolate=False
    ).get("DATABASE_URL")
    if not url:
        raise ValueError("Thiếu DATABASE_URL của nhóm.")
    return psycopg.connect(
        url,
        connect_timeout=6,
        options="-c statement_timeout=8000",
        row_factory=dict_row,
    )


def pending(db):
    return db.execute(
        COLUMNS + " WHERE r.status='PENDING' ORDER BY r.created_at LIMIT 200"
    ).fetchall()


def _normalize_host(value: str) -> str:
    text = value.strip()
    if not text:
        return ""
    parsed = urlsplit(text if "://" in text else f"https://{text}")
    host = (parsed.hostname or "").lower()
    return host.removeprefix("www.")


def decide(
    db,
    ticket,
    reviewer,
    reason,
    approve,
    *,
    org_id="",
    bin_code="",
    number="",
    domain="",
    verified=False,
    sponsorship=False,
):
    """Call in a single transaction. Lock and re-read all submitted fields before publishing."""
    reviewer, reason = reviewer.strip(), reason.strip()
    if not 2 <= len(reviewer) <= 60 or not 5 <= len(reason) <= 500:
        raise ValueError("Cần tên người duyệt và lý do từ 5 đến 500 ký tự.")
    row = db.execute(
        COLUMNS
        + """ WHERE r.ticket=%s AND r.status='PENDING'
                                      AND r.publication_consent FOR UPDATE OF r""",
        (ticket,),
    ).fetchone()
    if not row:
        raise ValueError(
            "Hồ sơ đã được xử lý hoặc không còn trong hàng chờ. Hãy tải lại."
        )
    whitelist_id = None
    if approve:
        org_id = org_id.strip().upper()
        bin_code = bin_code.strip()
        number = re.sub(r"[\s.\-_]+", "", number)
        if not verified or (row["applicant_type"] == "PERSONAL" and not sponsorship):
            raise ValueError(
                "Phải xác nhận quyền nhận tiền và công bố bảo trợ nếu là cá nhân."
            )
        if not re.fullmatch("[A-Z0-9_]{2,64}", org_id):
            raise ValueError("Mã tổ chức cần 2–64 ký tự A–Z, số hoặc dấu gạch dưới.")
        if (bin_code, number) != (row["bank_bin"], row["normalized_stk"]):
            raise ValueError("Ngân hàng hoặc STK đối chiếu không trùng hồ sơ.")
        source = urlsplit(row["source_url"])
        source_host = _normalize_host(source.hostname or "")
        if (
            not source_host
            or _normalize_host(domain) != source_host
            or source.scheme != "https"
            or source.username is not None
            or source.port is not None
        ):
            raise ValueError(
                "Tên miền tự kiểm tra phải khớp chính xác nguồn HTTPS của hồ sơ."
            )
        # Serialize team decisions for the same organization, including concurrent first approvals.
        db.execute("SELECT pg_advisory_xact_lock(hashtext('dg_review_directory'))")
        if db.execute(
            """SELECT 1 FROM public.official_whitelists
            WHERE (organization_id=%s AND organization_name<>%s)
               OR (lower(organization_name)=lower(%s) AND organization_id<>%s)""",
            (org_id, row["organization_name"], row["organization_name"], org_id),
        ).fetchone():
            raise ValueError(
                "Mã hoặc tên tổ chức khác danh mục hiện có. Kiểm tra lại trước khi duyệt."
            )
        if db.execute(
            """SELECT 1 FROM public.reported_clones WHERE normalized_stk=%s
             AND (bank_bin IS NULL OR bank_bin=%s) AND review_status IN ('PENDING_REVIEW','CONFIRMED_SCAM')""",
            (number, bin_code),
        ).fetchone():
            raise ValueError("Tài khoản có báo cáo cần xử lý trước.")
        if db.execute(
            """SELECT 1 FROM public.verified_campaigns c,
                 LATERAL jsonb_array_elements(c.verified_accounts) a
                 WHERE a->>'bank_bin'=%s AND a->>'normalized_stk'=%s""",
            (bin_code, number),
        ).fetchone():
            raise ValueError(
                "Đã có trong một chiến dịch. Cần rà soát phạm vi riêng, không duyệt chung."
            )
        new = db.execute(
            """INSERT INTO public.official_whitelists
               (organization_id,organization_name,bank_bin,bank_name,normalized_stk,account_holder,source_url)
               VALUES (%s,%s,%s,%s,%s,%s,%s)
               ON CONFLICT (bank_bin, normalized_stk) DO NOTHING RETURNING id""",
            (
                org_id,
                row["organization_name"],
                bin_code,
                row["bank_name"],
                number,
                row["account_holder"],
                row["source_url"],
            ),
        ).fetchone()
        if not new:
            raise ValueError(
                "Tài khoản đã có trong hệ thống, kể cả mục đã tắt. Không ghi đè."
            )
        whitelist_id = new["id"]
    db.execute(
        """UPDATE dg_review.requests SET status=%s, reviewer=%s, reason=%s,
               reviewed_at=now(), whitelist_id=%s WHERE ticket=%s""",
        ("APPROVED" if approve else "REJECTED", reviewer, reason, whitelist_id, ticket),
    )
    return whitelist_id


def main():
    root = tk.Tk()
    root.title("DonateGuard VN  •  Duyệt tài khoản nội bộ")
    root.geometry("890x725")
    root.minsize(680, 540)
    root.option_add("*Font", "{Segoe UI} 10")
    frame = ttk.Frame(root, padding=16)
    frame.pack(fill="both", expand=True)
    frame.columnconfigure(1, weight=1)
    frame.rowconfigure(1, weight=1)
    title = ttk.Label(frame, text="Hồ sơ chờ duyệt", font=("Segoe UI", 15, "bold"))
    title.grid(row=0, column=0, sticky="w")
    tree = ttk.Treeview(
        frame,
        columns=("date", "kind", "org", "number"),
        show="headings",
        height=5,
        selectmode="browse",
    )
    for key, label, width in zip(
        tree["columns"],
        ["Ngày gửi", "Loại", "Tổ chức công bố", "Ngân hàng / STK"],
        [110, 90, 320, 160],
    ):
        tree.heading(key, text=label)
        tree.column(key, width=width, minwidth=60)
    tree.grid(row=1, column=0, columnspan=2, sticky="nsew", pady=8)
    scroll = ttk.Scrollbar(frame, command=tree.yview)
    scroll.grid(row=1, column=2, sticky="ns")
    tree.configure(yscrollcommand=scroll.set)
    detail = tk.Text(
        frame,
        height=6,
        wrap="word",
        background="#f2f6fb",
        padx=8,
        pady=6,
        state="disabled",
    )
    detail.grid(row=2, column=0, columnspan=2, sticky="ew")
    ttk.Label(
        frame,
        text="Nguồn do người gửi khai. Hãy tự tìm trang của tổ chức và đối chiếu độc lập. Không mở link lạ.",
        foreground="#92400e",
        wraplength=620,
    ).grid(row=3, column=0, columnspan=2, sticky="w", pady=5)
    labels = [
        "Người duyệt",
        "Lý do / bằng chứng",
        "Mã tổ chức (VD QUY_DEMO)",
        "Tên miền đã xác thực",
        "BIN đối chiếu (6 số)",
        "STK đối chiếu",
    ]
    inputs = []
    for index, label in enumerate(labels, 4):
        ttk.Label(frame, text=label).grid(row=index, column=0, sticky="w", padx=(0, 12))
        var = tk.StringVar()
        ttk.Entry(frame, textvariable=var).grid(
            row=index, column=1, sticky="ew", pady=2
        )
        inputs.append(var)
    confirmed = tk.BooleanVar()
    sponsored = tk.BooleanVar()
    ttk.Checkbutton(
        frame,
        variable=confirmed,
        text="Đã xác thực nguồn, chủ tài khoản, loại tiền VND và quyền nhận thường xuyên.",
    ).grid(row=10, columnspan=2, sticky="w", pady=3)
    sponsor = ttk.Checkbutton(
        frame,
        variable=sponsored,
        text="Tổ chức bảo trợ công bố rõ cá nhân này được nhận tiền thay tổ chức.",
    )
    sponsor.grid(row=11, columnspan=2, sticky="w")
    bar = ttk.Frame(frame)
    bar.grid(row=12, columnspan=2, sticky="e", pady=(10, 0))
    items = {}

    def selected():
        return items.get(next(iter(tree.selection()), None))

    def show(_event=None):
        for field in inputs[1:]:
            field.set("")
        confirmed.set(False)
        sponsored.set(False)
        r = selected()
        text = "Chọn một hồ sơ để xem thông tin. Chỉ dùng trên máy của người có quyền duyệt."
        sponsor.state(["disabled"])
        if r:
            if r["applicant_type"] == "PERSONAL":
                sponsor.state(["!disabled"])
            inputs[3].set(urlsplit(r["source_url"]).hostname or "")
            inputs[4].set(r["bank_bin"])
            inputs[5].set(r["normalized_stk"])
            text = (
                f"Tổ chức công bố   {r['organization_name']}\nChủ tài khoản   {r['account_holder']}\n"
                f"{r['bank_name']}   ·   BIN {r['bank_bin']}   ·   STK {r['normalized_stk']}\n"
                f"Nguồn khai báo   {r['source_url']}"
            )
        detail.configure(state="normal")
        detail.delete("1.0", "end")
        detail.insert("1.0", text)
        detail.configure(state="disabled")

    def refresh():
        try:
            with connect() as db:
                records = pending(db)
        except (psycopg.Error, ValueError):
            messagebox.showerror(
                "DonateGuard",
                "Không tải được hồ sơ. Kiểm tra mạng, quyền DB và migration.",
            )
            return
        tree.delete(*tree.get_children())
        items.clear()
        for r in records:
            key = tree.insert(
                "",
                "end",
                values=(
                    r["created_at"].astimezone().strftime("%d/%m/%Y"),
                    "Cá nhân" if r["applicant_type"] == "PERSONAL" else "Tổ chức",
                    r["organization_name"],
                    r["bank_name"] + " •••" + r["normalized_stk"][-2:],
                ),
            )
            items[key] = r
        title.configure(
            text=f"Chờ duyệt ({len(records)}{'+' if len(records) == 200 else ''})"
        )
        show()

    def process(approve):
        r = selected()
        if not r:
            messagebox.showinfo("DonateGuard", "Hãy chọn hồ sơ.")
            return
        reviewer, reason, org, domain, bank, number = [v.get().strip() for v in inputs]
        text = (
            "Duyệt và công khai tên chủ tài khoản, ngân hàng, STK và nguồn"
            if approve
            else "Từ chối hồ sơ"
        )
        if not messagebox.askyesno(
            "Xác nhận quyết định",
            f"{text} cho {r['organization_name']} · đuôi {r['normalized_stk'][-2:]}?",
            default="no",
        ):
            return
        try:
            with connect() as db:
                decide(
                    db,
                    r["ticket"],
                    reviewer,
                    reason,
                    approve,
                    org_id=org,
                    domain=domain,
                    bin_code=bank,
                    number=number,
                    verified=confirmed.get(),
                    sponsorship=sponsored.get(),
                )
        except ValueError as exc:
            messagebox.showwarning("Chưa lưu", str(exc))
            return
        except psycopg.Error:
            messagebox.showerror(
                "Chưa xác nhận được kết quả", "Tải lại danh sách trước khi thử lại."
            )
            return
        refresh()
        messagebox.showinfo(
            "DonateGuard",
            "Đã niêm yết. Bộ đối chiếu sẽ tự nạp lại sau khoảng một phút."
            if approve
            else "Đã từ chối. Không thêm vào danh mục.",
        )

    tree.bind("<<TreeviewSelect>>", show)
    ttk.Button(frame, text="Tải lại danh sách", command=refresh).grid(
        row=0, column=1, sticky="e"
    )
    ttk.Button(bar, text="Từ chối", command=lambda: process(False)).pack(
        side="left", padx=8
    )
    ttk.Button(bar, text="Duyệt và niêm yết", command=lambda: process(True)).pack(
        side="left"
    )
    refresh()
    root.mainloop()


if __name__ == "__main__":
    main()
