# DonateGuard VN — OpenToWork

Hệ thống hỗ trợ xác minh thông tin kêu gọi quyên góp tại Việt Nam bằng đối chiếu cặp **(Ngân hàng – Số tài khoản)**, giải mã **VietQR**, **OCR tiếng Việt 2 tầng**, **pHash/dHash**, so khớp **Hybrid (`word_pair_v1` + `intfloat/multilingual-e5-small`)** và tư vấn/xác minh nguồn chính thống bằng **Gemini**.

---

## 1. Yêu cầu cài sẵn trên máy

Trước khi chạy dự án, máy cần cài đủ 4 công cụ sau:

| Công cụ | Phiên bản yêu cầu | Lệnh kiểm tra | Cài nhanh trên Windows (PowerShell) |
|---|---|---|---|
| **Python** | `3.12` (đã kiểm chứng trên `3.12.10`; cần `pip` & `venv`) | `python --version` | `winget install Python.Python.3.12` |
| **JDK** | `25` trở lên *(hoặc để `app.py` tự tải portable Temurin 25 vào cache)* | `java -version` | `winget install EclipseAdoptium.Temurin.25.JDK` |
| **Node.js & npm** | Node `>= 20` *(hoặc để `app.py` tự tải portable Node 22 LTS vào cache)* | `node -v` và `npm -v` | `winget install OpenJS.NodeJS.LTS` |
| **Git** | Bất kỳ | `git --version` | `winget install Git.Git` |

> **Phạm vi kiểm chứng nền tảng:**
> - **Windows 11 x64 (`Python 3.12.10`)**: **Đã kiểm thử thực tế** cả chế độ **GPU NVIDIA (`CUDAExecutionProvider`)** và **CPU (`DG_DEVICE=cpu`, bản clone sạch cô lập)**. Lưu ý `tesserocr==2.13.0` trong `requirements.txt` chỉ được ghim cho Windows Python `3.12`.
> - **Linux x86_64 & macOS Apple Silicon (`arm64`, `Python 3.12`)**: Launcher đã hỗ trợ `.venv/bin/python`, `chmod +x mvnw`, giải nén link nội bộ Node `bin/npm` an toàn, `npm ci`, và **đã kiểm tra wheel `onnxruntime==1.26.0` qua `pip install --dry-run` (`manylinux_2_28_x86_64`, `macosx_14_0_arm64`)**, nhưng **chưa chạy thử trên máy vật lý**; OCR dùng Tier-2 `RapidOCR`.
> - **macOS Intel (`x86_64`, `Python 3.12`)**: **Chưa hỗ trợ** với pin hiện tại — PyPI không có wheel `onnxruntime==1.26.0` cho `macosx_14_0_x86_64` (bản mới nhất trên PyPI là `1.23.2`, đã xác nhận bằng `pip install --dry-run --only-binary=:all:`). Launcher `app.py` sẽ báo rõ điều kiện này thay vì lỗi cài đặt mơ hồ.

---

## 2. Chạy nhanh toàn bộ dự án bằng 1 lệnh (`app.py`)

Từ thư mục gốc `OpenToWork/`, tệp [app.py](app.py) **chỉ sử dụng một môi trường Python duy nhất tại `OpenToWork/.venv`** (tự tạo `.venv` ở gốc và cài từ `requirements.txt` nếu chưa có; bỏ qua `ai/.venv` cũ hoặc venv ngoài repo), tự chọn ONNX Runtime **CUDA** (khi có NVIDIA tương thích và `DG_DEVICE=auto`) hoặc **CPU**, tự cài `frontend/node_modules` bằng `npm ci` nếu thiếu, tự tìm hoặc tải JDK 25 & Node 22 LTS vào cache người dùng (không truyền biến bí mật sang frontend) và khởi chạy đồng thời cả 3 dịch vụ (yêu cầu **DB test hợp lệ** cho Backend khi chạy full stack):

- **Frontend Next.js**: `http://localhost:3000`
- **Backend Java Spring Boot**: `http://127.0.0.1:8080`
- **AI Worker FastAPI (Swagger)**: `http://127.0.0.1:8000/docs`

### Windows (PowerShell)

```powershell
# 1. Clone repo về máy
git clone https://github.com/khangtrinh9a10-wq/OpenToWork.git
Set-Location OpenToWork

# 2. Tạo tệp .env ở thư mục gốc từ file mẫu
Copy-Item .env.example .env
# -> Mở .env và điền DATABASE_URL + GEMINI_API_KEY (xem Mục 3)

# 3. (Tùy chọn) Nếu muốn tự tạo .venv ở gốc trước khi chạy:
# python -m venv .venv
# .\.venv\Scripts\python.exe -m pip install -r requirements.txt

# 4. Chạy toàn bộ dự án (AI + Backend + Frontend)
python app.py
```

### macOS / Linux

```bash
git clone https://github.com/khangtrinh9a10-wq/OpenToWork.git
cd OpenToWork
cp .env.example .env
# -> Mở .env và điền DATABASE_URL + GEMINI_API_KEY (xem Mục 3)
python3 app.py
```

> **Lưu ý ở lần chạy đầu tiên:**
> - Máy cần có kết nối Internet để `app.py` cài [requirements.txt](requirements.txt) vào `OpenToWork/.venv`, chạy `npm ci` trong `frontend/` và tải mô hình `intfloat/multilingual-e5-small` về cache cục bộ. Từ lần chạy thứ 2 trở đi bỏ qua bước cài đặt và mở ngay.
> - Nếu muốn tự tạo và cài thủ công trước khi chạy: `python -m venv .venv` rồi `.\.venv\Scripts\python.exe -m pip install -r requirements.txt` trên Windows (hoặc `python3 -m venv .venv` rồi `./.venv/bin/python -m pip install -r requirements.txt` trên macOS/Linux; không cài vào Python hệ thống).
> - Nhấn **`Ctrl+C`** trong terminal để tắt sạch cả 3 dịch vụ.

### Các tùy chọn dòng lệnh của `app.py`

```powershell
python app.py --doctor        # Kiểm tra .venv, GPU/CPU OCR, JDK/Node & kiểm tra DB chỉ đọc (không in secret)
python app.py --only ai       # Chỉ chạy AI Worker (:8000)
python app.py --only ai --smoke  # Kiểm tra nhanh riêng AI Worker (không cần PostgreSQL)
python app.py --no-frontend   # Chỉ chạy AI (:8000) + Backend (:8080)
python app.py --smoke         # Bật cả 3 dịch vụ, kiểm tra E2E rồi tự tắt sạch tiến trình (cần DB test đã nạp bộ seed demo)
```

> **Lưu ý khi redirect stdout/stderr trên Windows PowerShell (`cp1258` / codepage cũ):** `app.py` tự cấu hình `errors="backslashreplace"` cho luồng log để không làm sập tiến trình đọc banner Next.js; nếu muốn giữ nguyên ký tự Unicode trong file log, đặt `$env:PYTHONUTF8 = "1"` trong phiên PowerShell trước khi chạy.

---

## 3. Cấu hình biến môi trường (`.env`) & Cơ sở dữ liệu PostgreSQL

Tệp mẫu được đặt tại [.env.example](.env.example). Sao chép thành `.env` ngay tại **thư mục gốc `OpenToWork/.env`** (đã được [.gitignore](.gitignore) chặn để không lộ lên GitHub).

> **Mẹo chạy nhanh với `app.py`:** Bạn chỉ cần điền **`DATABASE_URL`** (để dùng DB test PostgreSQL 17 cho full stack; **không cần Docker, không cần GPU và không cần `GEMINI_API_KEY`** để chạy luồng chính gồm đọc link Thiện Nguyện/báo chí, VietQR, OCR 2 tầng và đối chiếu PostgreSQL). Khi chạy qua `app.py`, hàm `load_root_env()` tự tách `DATABASE_URL` (giữ nguyên tham số SSL như `sslmode=require` và thêm `prepareThreshold=0`) thành `SUPABASE_DB_URL`, `SUPABASE_DB_USER`, `SUPABASE_DB_PASSWORD` cho Backend Java. Công tắc **"Phân tích ngữ cảnh bằng Gemini"** mặc định tắt (`enable_ai=false`).

### Khởi tạo PostgreSQL cho bản clone sạch (chỉ áp dụng cho DB test)

Backend sử dụng `spring.jpa.hibernate.ddl-auto=validate` nên **không tự tạo bảng**. Chọn đúng một trong hai hướng sau (tuyệt đối **không** tự seed vào DB sản xuất/DB thật):

1. **Dùng chung DB test của nhóm (khuyến nghị cho thành viên mới):**
   - Nhận `DATABASE_URL` đã được quản lý DB tạo bảng và nạp seed sẵn, dán vào `.env` ở gốc.
   - **Không** chạy lại `schema.sql` hay `seed.sql`; chạy `python app.py --doctor` để xác nhận `db.schema_ready = true` và `whitelist_count >= 10`, `campaign_count >= 4`.
2. **Dựng PostgreSQL test trống mới (dành cho người quản lý DB / test cục bộ riêng):**
   - Người quản lý chạy đúng thứ tự **một lần** trên DB test trống:
     ```bash
     psql "$DATABASE_URL" -v ON_ERROR_STOP=1 -f backend/database/schema.sql
     psql "$DATABASE_URL" -v ON_ERROR_STOP=1 -f backend/database/account_requests.sql
     psql "$DATABASE_URL" -v ON_ERROR_STOP=1 -f backend/database/seed/seed.sql
     ```
   - Kiểm tra nhanh số dòng sau khi nạp (`10` dòng `official_whitelists` đang hoạt động và `4` dòng `verified_campaigns` cho bộ seed demo mà `python app.py --smoke` yêu cầu):
     ```sql
     SELECT count(*) AS active_whitelists FROM public.official_whitelists WHERE is_active = true;
     SELECT count(*) AS campaigns FROM public.verified_campaigns;
     ```

**Đề nghị thêm tài khoản.** Với DB đã có schema, quản trị viên chạy riêng [account_requests.sql](backend/database/account_requests.sql) một lần. Không nạp lại seed. Nút ở trang kiểm tra và danh mục chỉ gửi hồ sơ chờ duyệt. Máy được cấp quyền DB chạy `.venv\Scripts\python.exe backend/database/review_accounts.py` để duyệt. Xem [quy trình kiểm tra nguồn và bảo trợ](backend/database/ACCOUNT_REVIEW.md).

| Biến môi trường | Bắt buộc? | Giá trị mẫu / Ý nghĩa |
|---|---|---|
| `DATABASE_URL` | **Có** (nối Supabase dùng chung) | `postgresql://postgres.<project-ref>:<DB_PASSWORD>@aws-1-ap-northeast-1.pooler.supabase.com:5432/postgres?sslmode=require` |
| `GEMINI_API_KEY` | **Không (tùy chọn)** | Bỏ trống vẫn chạy đầy đủ luồng chính (URL, VietQR, OCR, PostgreSQL). Chỉ cần khi bật công tắc *"Phân tích ngữ cảnh bằng Gemini"*. |
| `GEMINI_MODEL` | Tùy chọn | Mặc định `gemini-3.1-flash-lite`. |
| `DG_OCR_ARENA_STRATEGY` | Tùy chọn | Mặc định `kSameAsRequested` (giảm phân mảnh VRAM BFCArena trên GPU). |
| `DG_OCR_DET_MEM_MB` / `DG_OCR_REC_MEM_MB` | Tùy chọn | Ghi đè hạn mức CUDA arena cho bộ phát hiện/nhận dạng chữ (mặc định tự chọn theo VRAM: `1024/1536` MiB trên GPU ≥ 5.5 GB, `768/1024` MiB trên GPU 4 GB). |
| `SUPABASE_DB_URL` | Chỉ khi chạy Backend **riêng** | `jdbc:postgresql://aws-1-ap-northeast-1.pooler.supabase.com:5432/postgres?prepareThreshold=0` *(tự sinh nếu chạy `app.py`)* |
| `SUPABASE_DB_USER` | Chỉ khi chạy Backend **riêng** | `postgres.<project-ref>` *(tự sinh nếu chạy `app.py`)* |
| `SUPABASE_DB_PASSWORD` | Chỉ khi chạy Backend **riêng** | `<DB_PASSWORD>` *(tự sinh nếu chạy `app.py`)* |
| `AI_WORKER_BASE_URL` | Mặc định sẵn | `http://127.0.0.1:8000` |
| `NEXT_PUBLIC_API_BASE_URL` | Mặc định sẵn | `http://localhost:8080` |
| `VITE_API_URL` | Mặc định sẵn | `http://localhost:8080` |
| `CORS_ALLOWED_ORIGINS` | Mặc định sẵn | `http://localhost:3000,http://127.0.0.1:3000` |
| `IP_HASH_SALT` | Tùy chọn | Chuỗi bất kỳ để băm ẩn danh IP (`donateguard-local-dev-salt` cho dev). |
| `DG_DEVICE` | Tùy chọn | Mặc định `auto` (tự bật CUDA cho RapidOCR nếu có GPU NVIDIA tương thích; dùng `cpu` để ép chạy CPU hoàn toàn). |
| `DG_OCR_DEVICE` | Tùy chọn | Mặc định `auto` (ghi đè riêng thiết bị cho RapidOCR: `auto`, `cpu` hoặc `cuda`). |
| `DG_EMBEDDING_DEVICE` | Tùy chọn | Mặc định `cpu` (giữ `multilingual-e5-small` trên CPU để tiết kiệm VRAM cho OCR). |
| `DG_OCR_CONCURRENCY` | Tùy chọn | Số tác vụ RapidOCR GPU chạy đồng thời (mặc định `1` trên CUDA / `2` trên CPU). |
| `DG_OCR_BATCH_SIZE` | Tùy chọn | Kích thước batch recognition của RapidOCR (mặc định `4` để tối ưu VRAM 6 GB). |

---

## 4. Kiến trúc luồng xử lý & cấu trúc thư mục

```text
[Frontend (frontend/ - Next.js :3000)]
        │  Gửi text / link / ảnh QR
        ▼
[Backend (backend/ - Spring Boot :8080)]
        │  Che dữ liệu nhạy cảm, đối chiếu Supabase PostgreSQL, ghi scan_audit_logs
        ▼
[AI Worker (ai/ - FastAPI :8000)]  ──►  VietQR + OCR 2 tầng + pHash/dHash + E5 + Gemini
```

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

## 5. Chạy riêng lẻ từng module & kiểm thử

### Chạy riêng AI Worker (`ai/`, cổng `8000`)

```powershell
python -m venv .venv
.\.venv\Scripts\python.exe -m pip install -r requirements.txt
.\.venv\Scripts\python.exe ai\run.py
```

### Kiểm thử từng phần

```powershell
# AI Worker (lint + unittest + pytest)
Set-Location ai
..\.venv\Scripts\python.exe -m pip install -r ..\requirements-dev.txt
..\.venv\Scripts\python.exe -m ruff check app tests scripts run.py ..\app.py
..\.venv\Scripts\python.exe -m unittest discover -s tests -v
..\.venv\Scripts\python.exe -m pytest -q

# Backend Java (JDK 25)
Set-Location ..\backend
.\mvnw.cmd test

# Frontend TypeScript & ESLint
Set-Location ..\frontend
npm ci
npm run lint
npm run typecheck
npm test
npm run build
```

---

## 6. Xử lý lỗi thường gặp

- **Báo cổng `3000`, `8000` hoặc `8080` đang bận**: Tắt tiến trình cũ đang chiếm cổng (Ctrl+C ở terminal cũ hoặc kiểm tra bằng `Get-NetTCPConnection -LocalPort 3000,8000,8080 -State Listen` trên Windows) rồi chạy lại `python app.py`.
- **Không tìm thấy JDK 25**: Cài Eclipse Temurin JDK 25 (`winget install EclipseAdoptium.Temurin.25.JDK`) rồi mở **terminal mới** để nhận biến `PATH` / `JAVA_HOME`.
- **Lần đầu chạy chờ tải lâu**: `app.py` đang tạo `.venv`, cài [requirements.txt](requirements.txt), cài `frontend/node_modules` và tải trọng số `intfloat/multilingual-e5-small`. Đợi lệnh tải xong hoàn toàn rồi mới mở `http://localhost:3000`.
- **Mới thêm tài khoản lên Supabase nhưng UI chưa nhận**: Backend giữ RAM cache whitelist/chiến dịch trong `CampaignCacheService`. Hãy khởi động lại `python app.py` để Backend tải bản snapshot mới nhất từ Supabase.
- **Lớp Gemini báo `UNAVAILABLE` dù có `GEMINI_API_KEY`**: Có thể do giới hạn tần suất (rate limit) của free-tier hoặc mạng chặn tới `generativelanguage.googleapis.com`; các tính năng đối chiếu deterministic (VietQR, OCR, Supabase) vẫn chạy bình thường.
- **Ép chạy CPU khi gặp sự cố GPU/driver trên máy NVIDIA**: Đặt `DG_DEVICE=cpu` (hoặc `DG_OCR_DEVICE=cpu`) trong `.env` rồi chạy lại `python app.py`.

---

## 7. Tài liệu tham chiếu quan trọng

- [CONTRACT.md](CONTRACT.md) — Hợp đồng dữ liệu, HTTP API, enum trạng thái và kết nối Supabase PostgreSQL
- [AGENTS.md](AGENTS.md) — Quy ước quyền ghi, phối hợp nhóm và kỷ luật commit
- [ai/README.md](ai/README.md) — Chi tiết kỹ thuật nội bộ của AI Worker
- [ai/PERFORMANCE.md](ai/PERFORMANCE.md) — Báo cáo đo hiệu năng CPU/GPU, VRAM 9 mốc & ORT profiling
- [ai/AGENTS.md](ai/AGENTS.md) — Quy ước coding & danh sách Skills cho AI Engineer
