# DonateGuard AI Worker (`ai/`)

Dịch vụ Python / FastAPI nội bộ do **Long (AI Engineer)** phụ trách trong hệ thống **DonateGuard VN**.
Worker tiếp nhận văn bản, ảnh hoặc chuỗi QR từ Backend để trích xuất tài khoản ngân hàng, giải mã VietQR, chạy OCR tiếng Việt 2 tầng, băm ảnh `pHash`/`dHash`, so khớp Hybrid (`word_pair_v1` + `intfloat/multilingual-e5-small`), tư vấn Gemini và xác minh bài mới trên nguồn HTTPS chính thống.

> Tài liệu liên quan:
> - Hướng dẫn & cấu trúc toàn repo: [README.md gốc](../README.md)
> - Quy ước nhóm toàn repo: [AGENTS.md](../AGENTS.md)
> - Quy ước & danh sách Skills cho AI Engineer: [ai/AGENTS.md](AGENTS.md)
> - Hợp đồng dữ liệu AI ↔ Backend ↔ Frontend & Supabase: [CONTRACT.md](../CONTRACT.md)

---

## 1. Kiến trúc thư mục `ai/`

```text
ai/
├── app/
│   ├── main.py            # FastAPI endpoints (/health, /ready, /v1/extract, /v1/analyze-ai, /v1/check)
│   ├── engine.py          # Chuẩn hóa tiếng Việt, trích STK, bảng NAPAS BIN, giải mã VietQR (CRC-16/TLV), phân tích đối chiếu
│   ├── ocr.py             # OCR tiếng Việt 2 tầng: tesserocr (tầng 1) + RapidOCR CUDA/CPU (tầng 2 fallback)
│   ├── image_hash.py      # Băm ảnh pHash/dHash và đối chiếu khoảng cách Hamming với verified_campaigns
│   ├── embeddings.py      # Vector ngữ nghĩa bằng intfloat/multilingual-e5-small (hỗ trợ mirror SHA-256 fallback)
│   ├── similarity.py      # Hybrid similarity: word_pair_v1 + intfloat/multilingual-e5-small
│   ├── db_store.py        # Đọc Supabase (official_whitelists, verified_campaigns) & tự lưu bài chính thống đã xác minh
│   ├── assistant.py       # Che dữ liệu nhạy cảm (redact) và gọi Gemini có kiểm soát schema Pydantic
│   ├── discovery.py       # Tra cứu & xác minh bài công bố trên nguồn HTTPS chính thống allowlist
│   ├── article_store.py   # Cache SQLite cục bộ dấu vân bài công khai (data/articles.sqlite3)
│   └── tessdata/          # Dữ liệu ngôn ngữ vie.traineddata (Apache 2.0)
├── data/
│   ├── curated/           # Kho mẫu thử nghiệm (campaigns.json, fingerprints.json)
│   └── inbox/             # Chỉ mục bài báo tham khảo (articles.csv)
├── scripts/
│   ├── benchmark_ai.py    # Script benchmark hiệu năng, VRAM 9 mốc & ORT profiling
│   └── seed_supabase.py   # Đồng bộ dữ liệu quỹ chính thống từ campaigns.json vào Supabase (idempotent)
├── tests/                 # Bộ kiểm thử đơn vị & luồng tích hợp (kèm conftest.py chạy từ mọi thư mục)
├── run.py                 # Entrypoint đa nền tảng (chạy được từ gốc repo lẫn trong ai/)
├── PERFORMANCE.md         # Báo cáo đo hiệu năng CPU/GPU, VRAM & ORT profiling
├── AGENTS.md              # Quy ước & danh sách Antigravity Skills cho AI Engineer
└── README.md              # Tài liệu hướng dẫn chi tiết cho AI Worker
```

> Lưu ý: `requirements.txt`, `requirements-dev.txt`, `.env.example`, `.gitignore` và `CONTRACT.md` được đặt tại **thư mục gốc repo** (`../`) để cả team dễ dàng cài đặt và đồng bộ.

---

## 2. Cài đặt & chạy nhanh bằng môi trường gốc (`OpenToWork/.venv`)

Từ thư mục gốc repo `OpenToWork/` (Windows PowerShell):

```powershell
# 1. Tạo môi trường ảo duy nhất ở gốc (hoặc để python app.py tự tạo & cấu hình CUDA/CPU)
py -3.12 -m venv .venv
.\.venv\Scripts\python.exe -m pip install -r requirements.txt
.\.venv\Scripts\python.exe -m pip check

# 2. Chạy riêng AI Worker ngay (hoạt động cả khi chưa có .env hoặc thiếu GEMINI_API_KEY)
.\.venv\Scripts\python.exe ai\run.py

# Hoặc ép chạy CPU hoàn toàn:
$env:DG_DEVICE = "cpu"; .\.venv\Scripts\python.exe ai\run.py
```

Hoặc trên macOS / Linux:

```bash
python3 -m venv .venv
./.venv/bin/python -m pip install -r requirements.txt
./.venv/bin/python ai/run.py
```

Mở Swagger UI để kiểm thử trực quan: **http://127.0.0.1:8000/docs** (hoặc kiểm tra readiness GPU/CPU tại `/ready`).

### Tùy chọn: Nạp `.env`, pre-cache model E5 & seed Supabase
- Sao chép `..\.env.example` thành `..\.env` để bật `DATABASE_URL` và `GEMINI_API_KEY`.
- Pre-cache model `intfloat/multilingual-e5-small`:
  `..\.venv\Scripts\python.exe -m app.embeddings` (từ `ai/`)
- Đồng bộ dữ liệu chính thống từ `ai/data/curated/campaigns.json` vào Supabase:
  `..\.venv\Scripts\python.exe scripts\seed_supabase.py` (từ `ai/`)

---

## 3. Kiểm thử & Chất lượng mã nguồn

Từ `D:\OpenToWork\ai` (cần cài `..\requirements-dev.txt` vào `OpenToWork/.venv`):

```powershell
..\.venv\Scripts\python.exe -m pip check
..\.venv\Scripts\python.exe -m ruff check app tests scripts run.py ..\app.py
..\.venv\Scripts\python.exe -m unittest discover -s tests -v
..\.venv\Scripts\python.exe -m pytest -q
```

- Test mặc định dùng fixture tổng hợp, mock Gemini/Supabase và chạy hoàn toàn offline.
- Để chạy thêm ca OCR ảnh chụp thực tế (`test_real_image`), đặt biến môi trường `DG_TEST_IMAGE` trỏ tới ảnh nằm **ngoài repo**.

---

## 4. Thử nhanh các API chính bằng PowerShell

Chi tiết đầy đủ về schema, giới hạn, enum, DB Supabase và mã lỗi xem tại [CONTRACT.md](../CONTRACT.md).

```powershell
# Health check
curl.exe -s http://127.0.0.1:8000/health

# Trích xuất STK & pHash/dHash từ văn bản/ảnh
curl.exe -s -F "text=STK 0011.00.1932418 VCB" http://127.0.0.1:8000/v1/extract

# Kiểm tra tích hợp đối chiếu kho mẫu / Supabase (MATCH)
curl.exe -s -F "text=Quy Hy Vong - Anh sang hoc duong - STK 73007300602 TPBank" http://127.0.0.1:8000/v1/check

# Kiểm tra ca mới với Gemini + tự xác minh nguồn chính thống (khi đã đặt GEMINI_API_KEY trong .env ở gốc)
curl.exe -s -F "text=Chung tay ho tro dong bao mien Trung khac phuc hau qua bao lu." -F "use_ai=true" http://127.0.0.1:8000/v1/check
```

---

## 5. Cấu hình tùy chọn & Bảo mật

- Biến môi trường trong `.env` ở gốc (hỗ trợ override cục bộ bằng `ai/.env` nếu cần):
  - `GEMINI_API_KEY`: API key Gemini Developer API (`https://generativelanguage.googleapis.com/v1beta`).
  - `GEMINI_MODEL`: mặc định `gemini-3.1-flash-lite`.
  - `DATABASE_URL`: chuỗi kết nối Supabase Session Pooler (`sslmode=require`).
- Chỉ bật `use_ai=true` cho **nội dung công khai được phép chia sẻ**. Bộ lọc `redact()` loại bỏ URL, email, số điện thoại, số CCCD/STK nhưng vẫn có thể sót tên riêng hoặc chi tiết nhạy cảm trong văn xuôi.
- **Không bao giờ** commit `.env`, khóa API, mật khẩu DB, `.venv/`, `data/articles.sqlite3`, ảnh người dùng hoặc `HANDOFF.md` lên GitHub.
