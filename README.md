# DonateGuard VN — OpenToWork

Hệ thống hỗ trợ xác minh thông tin kêu gọi quyên góp tại Việt Nam bằng đối chiếu cặp **(Ngân hàng – Số tài khoản)**, giải mã **VietQR**, **OCR tiếng Việt**, so khớp văn bản tham chiếu và tư vấn kiểm tra ngữ cảnh công khai bằng **Gemini**.

---

## 1. Kiến trúc luồng xử lý

```text
[Frontend (frontend/ - Huy)]
        │  Gửi text / link / ảnh QR
        ▼
[Backend (backend/ - Hào)]
        │  Tải bài công khai hợp lệ, che dữ liệu nhạy cảm, đối chiếu PostgreSQL
        ▼
[AI Worker (ai/ - Long)]  ──►  VietQR (zxing-cpp) + OCR (tesserocr) + Similarity + Gemini
```

---

## 2. Cấu trúc thư mục dự án

```text
OpenToWork/
├── ai/                    # Dịch vụ AI Worker (FastAPI, OCR, VietQR, Similarity, Gemini) — Long
├── backend/               # Backend API & PostgreSQL migrations — Hào
│   └── database/
├── frontend/              # Giao diện người dùng / PWA — Huy
├── AGENTS.md              # Quy ước phân quyền & quy trình làm việc nhóm
├── CONTRACT.md            # Hợp đồng dữ liệu chuẩn giữa AI ↔ Backend ↔ Frontend
├── README.md              # Hướng dẫn tổng quan và khởi chạy dự án
├── requirements.txt       # Thư viện Python runtime dùng chung ở gốc (dễ cài & cập nhật)
├── requirements-dev.txt   # Thư viện dev (pytest, ruff) kế thừa từ requirements.txt
├── .env.example           # Mẫu biến môi trường cho toàn team
└── .gitignore             # Chặn .env, .venv, SQLite, __pycache__, node_modules, HANDOFF.md
```

---

## 3. Phân công thành viên Hackathon

| Thành viên | Vai trò | Phạm vi chính |
|---|---|---|
| **Long** | Trưởng nhóm / AI Engineer | `ai/**`, `requirements*.txt`, `CONTRACT.md`, điều phối kiến trúc chung |
| **Hào** | Backend Engineer | `backend/**`, `backend/database/**`, `contracts/**`, `api-spec.md` |
| **Huy** | Frontend Engineer | `frontend/**`, `pitch/**` |
| **Khang** | Infra / QA / Data | `infra/**`, `.github/workflows/**`, `data/**`, `tools/**`, `tests/e2e/**` |

---

## 4. Hướng dẫn cài đặt & chạy nhanh (Windows, Python 3.12 x64)

### Bước 1: Chuẩn bị file môi trường ở gốc
```powershell
Copy-Item .env.example .env
```
Điền các biến cần thiết vào `.env` ở gốc (chẳng hạn `GEMINI_API_KEY` nếu bật `use_ai=true`). Tệp `.env` đã được `.gitignore` loại trừ — **tuyệt đối không commit khóa API lên GitHub**.

### Bước 2: Cài thư viện Python dùng chung từ gốc
Mọi thành viên có thể cài nhanh từ `requirements.txt` (hoặc `requirements-dev.txt` để chạy lint/test) tại thư mục gốc hoặc trong môi trường ảo riêng của từng service.

Ví dụ với **AI Worker (`ai/`)**:
```powershell
Set-Location ai
py -3.12 -m venv .venv
.\.venv\Scripts\python.exe -m pip install -r ..\requirements-dev.txt
.\.venv\Scripts\python.exe -m pip check
```

### Bước 3: Chạy AI Worker & kiểm tra Swagger
Từ thư mục `ai/`:
```powershell
.\.venv\Scripts\python.exe -m uvicorn app.main:app --host 127.0.0.1 --port 8000 --no-access-log
```
Mở trình duyệt tới: **http://127.0.0.1:8000/docs**

### Bước 4: Chạy kiểm thử & lint của AI Worker
Từ thư mục `ai/`:
```powershell
.\.venv\Scripts\python.exe -m ruff check app tests
.\.venv\Scripts\python.exe -m unittest discover -s tests -v
.\.venv\Scripts\python.exe -m pytest -q
```

### Bước 5: Cài đặt & chạy Frontend (`frontend/`, Node.js >= 20)
Từ thư mục `frontend/`:
```powershell
if (-not (Test-Path .env.local)) { Copy-Item .env.example .env.local }
npm ci
npm run dev
```
Mở trình duyệt tới: **http://localhost:3000**

- **Biến môi trường (`frontend/.env.local`):** `NEXT_PUBLIC_API_BASE_URL` (mặc định `http://localhost:8080`, deploy Vercel trỏ về HTTPS Railway của Backend) và `INTERNAL_API_BASE_URL` (tùy chọn trong Docker, tự fallback về `NEXT_PUBLIC_API_BASE_URL`).
- **Kiểm thử & build Frontend:**
  ```powershell
  npm run typecheck
  npm run build
  ```
- **Thư viện Frontend:** Khóa chuẩn tại `frontend/package.json` & `frontend/package-lock.json` (kèm bản liệt kê text tham chiếu tại `frontend/requirements.txt`).
- **Các tuyến chính & ràng buộc hiển thị:** `/` (kiểm tra văn bản ≤ 12.000 ký tự, ≤ 3 ảnh ≤ 5MB, quét QR camera + 4 mẫu thử gọi API thật), `/directory` (tra cứu tài khoản tổ chức & chiến dịch `ACTIVE`/`CLOSED`), `/share-target` (Android PWA Web Share Target qua `public/sw.js`). Luôn giữ số `0` đầu cho `normalized_stk`, hiển thị rõ `warnings`, OCR, `limitation_note`, và không hiển thị `"An toàn 100%"` (chi tiết tại [CONTRACT.md](CONTRACT.md)).

### Backend
- `backend/`: đang được Hào triển khai trong `backend/` (xem hợp đồng gọi AI Worker tại [CONTRACT.md](CONTRACT.md)).

---

## 5. Tài liệu tham chiếu quan trọng
- [CONTRACT.md](CONTRACT.md) — Hợp đồng dữ liệu, HTTP API, enum trạng thái và đầu việc liên module
- [AGENTS.md](AGENTS.md) — Quy ước quyền ghi, phối hợp nhóm và kỷ luật commit
- [ai/README.md](ai/README.md) — Chi tiết kỹ thuật nội bộ của AI Worker
- [ai/AGENTS.md](ai/AGENTS.md) — Quy ước coding & danh sách Skills cho AI Engineer
