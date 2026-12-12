# DonateGuard Frontend (`frontend/`)

Ứng dụng **Mobile-First PWA** (Next.js App Router + TypeScript + Tailwind CSS) do **Huy (Frontend Engineer)** phụ trách trong hệ thống **DonateGuard VN**.
Frontend tiếp nhận văn bản, ảnh poster/QR, quét Camera QR trực tiếp hoặc chia sẻ nhanh từ Android (Web Share Target), gửi tới Backend API (`backend/`) và hiển thị bằng chứng đối chiếu tài khoản, độ tương đồng văn bản, trạng thái chiến dịch và bảng kỹ thuật.

> Tài liệu liên quan:
> - Hướng dẫn & cấu trúc toàn repo: [README.md gốc](../README.md)
> - Quy ước nhóm toàn repo: [AGENTS.md](../AGENTS.md)
> - Hợp đồng dữ liệu AI ↔ Backend ↔ Frontend: [CONTRACT.md](../CONTRACT.md)

---

## 1. Kiến trúc thư mục `frontend/`

```text
frontend/
├── public/
│   ├── manifest.json           # Cấu hình PWA + icons (192, 512) + Android Web Share Target (POST)
│   ├── sw.js                   # Service Worker chặn POST /share-target -> Cache -> 303 redirect
│   └── icons/                  # icon-192.png, icon-512.png
├── src/
│   ├── app/
│   │   ├── layout.tsx          # Metadata PWA, font Be Vietnam Pro + JetBrains Mono, ObservabilityProvider
│   │   ├── page.tsx            # Trang kiểm tra chính (ScanForm, ResultCard, ReportModal)
│   │   ├── directory/page.tsx  # Tra cứu kho tài khoản tổ chức & chiến dịch gốc (ACTIVE / CLOSED)
│   │   └── share-target/page.tsx # Nhận dữ liệu chia sẻ nhanh từ Android Chrome (?shared=1)
│   ├── components/
│   │   ├── AppHeader.tsx       # Thanh điều hướng cố định (Kiểm tra, Kho chính thống, Kỹ thuật)
│   │   ├── ScanForm.tsx        # Nhập text (≤12.000 ký tự), 1 vùng ảnh (≤3 ảnh, ≤5MB), Camera QR, 4 mẫu thử thật
│   │   ├── QrCameraModal.tsx   # Giải mã QR trực tiếp trên trình duyệt (html5-qrcode) + fallback tải ảnh
│   │   ├── ResultCard.tsx      # 5 trạng thái chuẩn, bảng tài khoản bóc tách, OCR, warnings, nút Thử lại
│   │   ├── DiffView.tsx        # Đối chiếu 2 cột responsive (STK nghi vấn vs STK gốc + nguồn bài gốc)
│   │   ├── ReportModal.tsx     # Gửi báo cáo cộng đồng (POST /api/v1/reports, xử lý 409 Conflict)
│   │   ├── ObservabilityDrawer.tsx # Công tắc bật/tắt tầng AI (enable_ai), độ trễ Layer 1/Total, flags
│   │   └── ObservabilityProvider.tsx # Trạng thái bảng kỹ thuật dùng chung trên mọi tab
│   └── lib/
│       ├── api-client.ts       # Fetch + AbortController (15s) + content-type guard + retry GET + Zod
│       ├── schemas.ts          # Zod schemas khớp hợp đồng JSON snake_case
│       ├── image-compress.ts   # Validate JPEG/PNG/WebP ≤5MB & nén ảnh <canvas> (max 1280px)
│       ├── samples.ts          # 4 bộ input thật đối chiếu kho mẫu (gửi API thật, không mock)
│       ├── share-store.ts      # Đọc payload chia sẻ từ Cache Storage của Service Worker
│       └── utils.ts            # Lọc link http/https chống XSS, định dạng ngày & nhãn cờ
├── package.json                # Khai báo dependencies & scripts chuẩn của Node.js
├── package-lock.json           # Khóa phiên bản cài đặt đồng bộ cho cả nhóm
├── requirements.txt            # Danh sách text tham chiếu các package & phiên bản đang khóa
├── .env.example                # Mẫu biến môi trường cho Frontend
└── README.md                   # Tài liệu hướng dẫn chi tiết cho Frontend
```

---

## 2. Cài đặt & chạy nhanh (Windows, Node.js >= 20)

Mở PowerShell tại thư mục `OpenToWork\frontend`:

```powershell
# 1. Tạo tệp biến môi trường cục bộ từ mẫu (không commit .env.local lên Git)
if (-not (Test-Path .env.local)) { Copy-Item .env.example .env.local }

# 2. Cài đúng phiên bản thư viện theo package-lock.json
npm ci

# 3. Khởi chạy server phát triển tại cổng 3000
npm run dev
```

Mở trình duyệt tới: **http://localhost:3000**

Biến môi trường trong `.env.local`:
- `NEXT_PUBLIC_API_BASE_URL`: URL Backend (mặc định `http://localhost:8080`, khi deploy Vercel trỏ về HTTPS của Railway).
- `INTERNAL_API_BASE_URL`: URL nội bộ trong Docker (tùy chọn, tự fallback về `NEXT_PUBLIC_API_BASE_URL`).

---

## 3. Kiểm thử & Chất lượng mã nguồn

Từ `OpenToWork\frontend`:

```powershell
# Kiểm tra kiểu TypeScript nghiêm ngặt
npm run typecheck

# Build bản production (kiểm tra prerender & bundle)
npm run build
```

---

## 4. Hợp đồng hiển thị & Ràng buộc an toàn (theo `CONTRACT.md`)

- **Bảo toàn số `0` đầu:** Toàn bộ `normalized_stk` được render nguyên chuỗi với font `JetBrains Mono` + `tabular-nums`.
- **Tách bạch bằng chứng:** Hiển thị rõ nguồn trích xuất (`QR`, `TEXT`, `OCR`), văn bản OCR (khi có), danh sách `warnings`, và đối chiếu 2 cột `DiffView`.
- **Phân biệt trạng thái chiến dịch:** Hiển thị rõ nhãn `Đang tiếp nhận` (`ACTIVE`) và cảnh báo khi chiến dịch đã kết thúc (`CLOSED`).
- **Không diễn giải quá mức:** Không hiển thị `"An toàn 100%"`, không gọi độ tương đồng văn bản là "tỷ lệ lừa đảo", luôn hiển thị `limitation_note` và khuyến nghị đối chiếu tên chủ tài khoản trên ứng dụng ngân hàng.
- **Bảo mật đường dẫn:** Mọi `source_url` đều được lọc chỉ cho phép `http://` hoặc `https://` kèm `rel="noopener noreferrer"`.
