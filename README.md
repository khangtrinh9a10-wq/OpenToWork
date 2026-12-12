# DonateGuard VN — OpenToWork

Hệ thống hỗ trợ xác minh thông tin kêu gọi quyên góp tại Việt Nam bằng đối chiếu cặp **(Ngân hàng – Số tài khoản)**, giải mã **VietQR**, **OCR tiếng Việt 2 tầng**, **pHash/dHash**, so khớp **Hybrid (`word_pair_v1` + `intfloat/multilingual-e5-small`)** và tư vấn/xác minh nguồn chính thống bằng **Gemini**.

---

## 1. Chạy toàn bộ dự án chỉ bằng 1 lệnh (`app.py`)

Từ thư mục gốc `OpenToWork/`, tệp [app.py](app.py) sẽ tự nạp `.env` (nếu có), tự khởi tạo `ai/.venv` / `frontend/node_modules` khi thiếu, tự tìm JDK 25 và khởi chạy đồng thời cả 3 dịch vụ:
- **Frontend Next.js**: `http://localhost:3000`
- **Backend Java Spring Boot**: `http://127.0.0.1:8080`
- **AI Worker FastAPI (Swagger)**: `http://127.0.0.1:8000/docs`

### Windows (PowerShell)
```powershell
git clone https://github.com/khangtrinh9a10-wq/OpenToWork.git
Set-Location OpenToWork

# Chuẩn bị biến môi trường (tùy chọn cho Gemini & Supabase dùng chung)
Copy-Item .env.example .env

# Chạy toàn bộ dự án (AI + Backend + Frontend)
python app.py
```

### Tùy chọn dòng lệnh của `app.py`
```powershell
python app.py --only ai       # Chỉ chạy AI Worker (:8000)
python app.py --no-frontend   # Chỉ chạy AI + Backend
python app.py --smoke         # Chạy toàn bộ, kiểm tra E2E rồi tự tắt sạch
```

> **Yêu cầu môi trường**:
> - **AI Worker**: Python 3.10–3.12 (chỉ cần `requirements.txt` ở gốc; dùng `.\ai\.venv\Scripts\python.exe app.py` nếu máy đã có `ai/.venv`).
> - **Backend**: JDK 25 (`winget install EclipseAdoptium.Temurin.25.JDK`).
> - **Frontend**: Node.js >= 20 & npm.

---

## 2. Kiến trúc luồng xử lý

```text
[Frontend (frontend/ - Next.js :3000)]
        │  Gửi text / link / ảnh QR
        ▼
[Backend (backend/ - Spring Boot :8080)]
        │  Che dữ liệu nhạy cảm, đối chiếu Supabase PostgreSQL, ghi scan_audit_logs
        ▼
[AI Worker (ai/ - FastAPI :8000)]  ──►  VietQR + OCR 2 tầng + pHash/dHash + E5 + Gemini
```

---

## 3. Cấu trúc thư mục dự án

```text
OpenToWork/
├── app.py                 # Bộ khởi chạy chung toàn bộ dự án (AI + Backend + Frontend)
├── ai/                    # Dịch vụ AI Worker (FastAPI, OCR, VietQR, Hybrid E5, Gemini)
├── backend/               # Backend API (Java 25 / Spring Boot) & PostgreSQL schema/seed
│   └── database/
├── frontend/              # Giao diện người dùng (Next.js PWA)
├── AGENTS.md              # Quy ước phân quyền & quy trình làm việc nhóm
├── CONTRACT.md            # Hợp đồng dữ liệu chuẩn giữa AI ↔ Backend ↔ Frontend & Supabase
├── README.md              # Hướng dẫn tổng quan và khởi chạy đa nền tảng
├── requirements.txt       # Thư viện Python runtime dùng chung ở gốc
├── requirements-dev.txt   # Thư viện dev (pytest, ruff) kế thừa từ requirements.txt
├── .env.example           # Mẫu biến môi trường cho toàn team
└── .gitignore             # Chặn .env, .venv, SQLite, __pycache__, node_modules, HANDOFF.md
```

---

## 4. Chạy riêng lẻ từng module (khi phát triển độc lập)

### AI Worker (`ai/`, cổng `8000`)
```powershell
py -3.12 -m venv ai\.venv
.\ai\.venv\Scripts\python.exe -m pip install -r requirements.txt
.\ai\.venv\Scripts\python.exe ai\run.py
```

### Kiểm thử từng phần
```powershell
# AI Worker (lint + unittest + pytest)
Set-Location ai
.\.venv\Scripts\python.exe -m pip install -r ..\requirements-dev.txt
.\.venv\Scripts\python.exe -m ruff check app tests scripts run.py ..\app.py
.\.venv\Scripts\python.exe -m unittest discover -s tests -v
.\.venv\Scripts\python.exe -m pytest -q

# Backend Java (JDK 25)
Set-Location ..\backend
.\mvnw.cmd test

# Frontend TypeScript
Set-Location ..\frontend
npm run typecheck
```

---

## 5. Tài liệu tham chiếu quan trọng
- [CONTRACT.md](CONTRACT.md) — Hợp đồng dữ liệu, HTTP API, enum trạng thái và kết nối Supabase PostgreSQL
- [AGENTS.md](AGENTS.md) — Quy ước quyền ghi, phối hợp nhóm và kỷ luật commit
- [ai/README.md](ai/README.md) — Chi tiết kỹ thuật nội bộ của AI Worker
- [ai/AGENTS.md](ai/AGENTS.md) — Quy ước coding & danh sách Skills cho AI Engineer
