# DonateGuard AI Worker (`ai/`)

Dịch vụ Python / FastAPI nội bộ do **Long (AI Engineer)** phụ trách trong hệ thống **DonateGuard VN**.
Worker tiếp nhận văn bản, ảnh hoặc chuỗi QR từ Backend để trích xuất tài khoản ngân hàng, giải mã VietQR, chạy OCR tiếng Việt cục bộ, so khớp văn bản tham chiếu và tư vấn kiểm tra qua Gemini khi được phép.

> Tài liệu liên quan:
> - Hướng dẫn & cấu trúc toàn repo: [README.md gốc](../README.md)
> - Quy ước nhóm toàn repo: [AGENTS.md](../AGENTS.md)
> - Quy ước & danh sách Skills cho AI Engineer: [ai/AGENTS.md](AGENTS.md)
> - Hợp đồng dữ liệu AI ↔ Backend ↔ Frontend: [CONTRACT.md](../CONTRACT.md)

---

## 1. Kiến trúc thư mục `ai/`

```text
ai/
├── app/
│   ├── main.py            # FastAPI endpoints (/health, /v1/extract, /v1/analyze-ai, /v1/check)
│   ├── engine.py          # Chuẩn hóa tiếng Việt, trích STK, bảng NAPAS BIN, giải mã VietQR (CRC-16/TLV), phân tích đối chiếu
│   ├── ocr.py             # OCR tiếng Việt 2 tầng: tesserocr (tầng 1) + rapidocr-onnxruntime (tầng 2 fallback)
│   ├── image_hash.py      # Băm ảnh pHash/dHash và đối chiếu khoảng cách Hamming với verified_campaigns
│   ├── embeddings.py      # Vector ngữ nghĩa bằng intfloat/multilingual-e5-small
│   ├── similarity.py      # Hybrid similarity: word_pair_v1 + intfloat/multilingual-e5-small
│   ├── db_store.py        # Đọc Supabase (official_whitelists, verified_campaigns) & tự lưu bài chính thống đã xác minh
│   ├── assistant.py       # Che dữ liệu nhạy cảm (redact) và gọi Gemini có kiểm soát schema Pydantic
│   ├── discovery.py       # Tra cứu & xác minh bài công bố trên nguồn HTTPS chính thống allowlist
│   ├── article_store.py   # Cache SQLite cục bộ dấu vân bài công khai (data/articles.sqlite3)
│   └── tessdata/          # Dữ liệu ngôn ngữ vie.traineddata (Apache 2.0)
├── data/
│   ├── curated/           # Kho mẫu thử nghiệm (campaigns.json, fingerprints.json)
│   └── inbox/             # Chỉ mục bài báo tham khảo (articles.csv)
├── tests/                 # Bộ kiểm thử đơn vị & luồng tích hợp
├── AGENTS.md              # Quy ước & danh sách Antigravity Skills cho AI Engineer
└── README.md              # Tài liệu hướng dẫn chi tiết cho AI Worker
```

> Lưu ý: `requirements.txt`, `requirements-dev.txt`, `.env.example`, `.gitignore` và `CONTRACT.md` được đặt tại **thư mục gốc repo** (`../`) để cả team dễ dàng cài đặt và đồng bộ.

---

## 2. Cài đặt & chạy nhanh (Windows, Python 3.12 x64)

Mở PowerShell tại `D:\OpenToWork\ai`:

```powershell
# 1. Tạo môi trường ảo riêng cho ai/
py -3.12 -m venv .venv

# 2. Cài thư viện dùng chung từ thư mục gốc (hoặc ..\requirements.txt cho runtime)
.\.venv\Scripts\python.exe -m pip install -r ..\requirements-dev.txt
.\.venv\Scripts\python.exe -m pip check

# 3. (Tùy chọn) Tạo tệp .env ở thư mục gốc từ mẫu nếu chưa có
if (-not (Test-Path ..\.env)) { Copy-Item ..\.env.example ..\.env }
# Điền GEMINI_API_KEY vào ..\.env nếu muốn bật use_ai=true (tệp .env đã được .gitignore loại trừ)
```

Khởi chạy server FastAPI tại cổng `8000`:

```powershell
.\.venv\Scripts\python.exe -m uvicorn app.main:app --host 127.0.0.1 --port 8000 --no-access-log
```

Mở Swagger UI để kiểm thử trực quan: **http://127.0.0.1:8000/docs**

> **Lưu ý cho Linux/macOS/Docker**: cần cài đặt thêm thư viện hệ thống Tesseract và Leptonica trước khi cài `tesserocr`.

---

## 3. Kiểm thử & Chất lượng mã nguồn

Từ `D:\OpenToWork\ai`:

```powershell
# Lint với ruff
.\.venv\Scripts\python.exe -m ruff check app tests

# Chạy toàn bộ unit test (unittest hoặc pytest)
.\.venv\Scripts\python.exe -m unittest discover -s tests -v
.\.venv\Scripts\python.exe -m pytest -q
```

- Test mặc định sử dụng fixture tổng hợp và mock cho Gemini nên không gọi mạng thật.
- Để chạy thêm ca OCR ảnh chụp thực tế (`test_real_image`), đặt biến môi trường `DG_TEST_IMAGE` trỏ tới ảnh nằm **ngoài repo**.

---

## 4. Thử nhanh các API chính bằng PowerShell

Chi tiết đầy đủ về schema, giới hạn, enum và mã lỗi xem tại [CONTRACT.md](../CONTRACT.md).

```powershell
# Health check
curl.exe -s http://127.0.0.1:8000/health

# Trích xuất STK từ văn bản
curl.exe -s -F "text=STK 0011.00.1932418 VCB" http://127.0.0.1:8000/v1/extract

# Kiểm tra tích hợp đối chiếu kho mẫu (MATCH)
curl.exe -s -F "text=Quy Hy Vong - Anh sang hoc duong - STK 73007300602 TPBank" http://127.0.0.1:8000/v1/check

# Kiểm tra ca chưa có chiến dịch với Gemini (khi đã đặt GEMINI_API_KEY trong .env ở gốc)
curl.exe -s -F "text=Chung tay ho tro dong bao mien Trung khac phuc hau qua bao lu." -F "use_ai=true" http://127.0.0.1:8000/v1/check
```

---

## 5. Cấu hình Gemini tùy chọn & Bảo mật

- Biến môi trường trong `.env` ở gốc (hỗ trợ override cục bộ bằng `ai/.env` nếu cần):
  - `GEMINI_API_KEY`: API key Gemini Developer API (`https://generativelanguage.googleapis.com/v1beta`).
  - `GEMINI_MODEL`: mặc định `gemini-3.1-flash-lite`.
- Chỉ bật `use_ai=true` cho **nội dung công khai được phép chia sẻ**. Bộ lọc `redact()` loại bỏ URL, email, số điện thoại, số CCCD/STK nhưng vẫn có thể sót tên riêng hoặc chi tiết nhạy cảm trong văn xuôi.
- **Không bao giờ** commit `.env`, khóa API, `.venv/`, `data/articles.sqlite3`, ảnh người dùng hoặc `HANDOFF.md` lên GitHub.
