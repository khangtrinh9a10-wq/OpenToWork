# DonateGuard VN — OpenToWork

Hệ thống hỗ trợ xác minh thông tin kêu gọi quyên góp tại Việt Nam bằng đối chiếu cặp **(Ngân hàng – Số tài khoản)**, giải mã **VietQR**, **OCR tiếng Việt 2 tầng**, **pHash/dHash**, so khớp **Hybrid (`word_pair_v1` + `intfloat/multilingual-e5-small`)** và tư vấn/xác minh nguồn chính thống bằng **Gemini**.

---

## 1. Kiến trúc luồng xử lý

```text
[Frontend (frontend/ - Huy)]
        │  Gửi text / link / ảnh QR
        ▼
[Backend (backend/ - Hào)]
        │  Tải bài công khai hợp lệ, che dữ liệu nhạy cảm, đối chiếu PostgreSQL
        ▼
[AI Worker (ai/ - Long)]  ──►  VietQR (zxing-cpp) + OCR 2 tầng + pHash/dHash + E5 + Gemini
```

---

## 2. Cấu trúc thư mục dự án

```text
OpenToWork/
├── ai/                    # Dịch vụ AI Worker (FastAPI, OCR, VietQR, Hybrid E5, Gemini) — Long
├── backend/               # Backend API (Java/Spring) & PostgreSQL schema/seed — Hào
│   └── database/
├── frontend/              # Giao diện người dùng (Next.js PWA) — Huy
├── AGENTS.md              # Quy ước phân quyền & quy trình làm việc nhóm
├── CONTRACT.md            # Hợp đồng dữ liệu chuẩn giữa AI ↔ Backend ↔ Frontend & Supabase
├── README.md              # Hướng dẫn tổng quan và khởi chạy đa nền tảng
├── requirements.txt       # Thư viện Python runtime dùng chung ở gốc (chỉ cần cài file này để chạy)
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

## 4. Chạy nhanh AI Worker trên mọi máy (Windows / macOS / Linux)

Người dùng trên máy mới **chỉ cần Python 3.10–3.12 và tệp `requirements.txt` ở gốc** là chạy được ngay (không bắt buộc có `.env`, mặc định tự dùng kho mẫu cục bộ + fallback offline an toàn):

### Windows (PowerShell)
```powershell
git clone https://github.com/khangtrinh9a10-wq/OpenToWork.git
Set-Location OpenToWork

py -3.12 -m venv ai\.venv
.\ai\.venv\Scripts\python.exe -m pip install -r requirements.txt
.\ai\.venv\Scripts\python.exe ai\run.py
```

### macOS / Linux (bash/zsh)
```bash
git clone https://github.com/khangtrinh9a10-wq/OpenToWork.git
cd OpenToWork

python3 -m venv ai/.venv
ai/.venv/bin/python -m pip install -r requirements.txt
ai/.venv/bin/python ai/run.py
```

Mở trình duyệt tới Swagger UI: **http://127.0.0.1:8000/docs**

> **Ghi chú đa nền tảng**: Trên Windows Python 3.12, `tesserocr` dùng wheel dựng sẵn làm OCR tầng 1 kết hợp `rapidocr-onnxruntime` tầng 2. Trên macOS/Linux (hoặc Python phiên bản khác), `requirements.txt` tự bỏ qua `tesserocr` để không cần cài thư viện C hệ thống và dùng trực tiếp `rapidocr-onnxruntime`.

### Tùy chọn: Kết nối Supabase dùng chung & Gemini
1. Tạo `.env` ở gốc từ mẫu và điền `DATABASE_URL` / `GEMINI_API_KEY`:
   ```powershell
   Copy-Item .env.example .env
   ```
2. (Tùy chọn) Tải trước model `intfloat/multilingual-e5-small` vào cache cục bộ (tự fallback sang mirror kèm kiểm tra SHA-256 nếu HuggingFace giới hạn tốc độ):
   ```powershell
   Set-Location ai; .\.venv\Scripts\python.exe -m app.embeddings
   ```
3. (Tùy chọn) Đồng bộ dữ liệu quỹ chính thống từ `ai/data/curated/campaigns.json` vào Supabase (`ON CONFLICT DO NOTHING`):
   ```powershell
   .\ai\.venv\Scripts\python.exe ai\scripts\seed_supabase.py
   ```

---

## 5. Kiểm thử & Chất lượng mã (Dev)

```powershell
Set-Location ai
.\.venv\Scripts\python.exe -m pip install -r ..\requirements-dev.txt
.\.venv\Scripts\python.exe -m ruff check app tests scripts run.py
.\.venv\Scripts\python.exe -m unittest discover -s tests -v
.\.venv\Scripts\python.exe -m pytest -q
```
*(Có thể chạy `pytest` trực tiếp từ thư mục gốc: `.\ai\.venv\Scripts\python.exe -m pytest -q ai/tests`.)*

---

## 6. Tài liệu tham chiếu quan trọng
- [CONTRACT.md](CONTRACT.md) — Hợp đồng dữ liệu, HTTP API, enum trạng thái và kết nối Supabase PostgreSQL
- [AGENTS.md](AGENTS.md) — Quy ước quyền ghi, phối hợp nhóm và kỷ luật commit
- [ai/README.md](ai/README.md) — Chi tiết kỹ thuật nội bộ của AI Worker
- [ai/AGENTS.md](ai/AGENTS.md) — Quy ước coding & danh sách Skills cho AI Engineer
