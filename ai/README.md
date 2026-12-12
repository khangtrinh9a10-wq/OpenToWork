# DonateGuard AI worker

Dịch vụ Python nội bộ do Long phụ trách. Backend gửi chữ, ảnh hoặc payload QR. Worker trả bằng chứng để backend đối chiếu với kho chính thức của nhóm. Dữ liệu đi kèm chỉ dùng cho thử nghiệm.

## Chạy trên Windows với Python 3.12

Từ thư mục `ai/`, chạy trong PowerShell.

```powershell
python -m venv .venv
.\.venv\Scripts\python.exe -m pip install -r requirements.txt
.\.venv\Scripts\python.exe -m unittest discover -s tests -v
.\.venv\Scripts\python.exe -m uvicorn app.main:app --host 127.0.0.1 --port 8000 --no-access-log
```

Mở [Swagger](http://127.0.0.1:8000/docs) để thử. Môi trường khác Windows có thể cần cài thư viện hệ thống Tesseract và Leptonica cho `tesserocr`. Dữ liệu nhận dạng tiếng Việt nằm trong [app/tessdata](app/tessdata/) và lấy từ [tessdata_fast](https://github.com/tesseract-ocr/tessdata_fast) theo [Apache 2.0](app/tessdata/LICENSE).

## API cho backend

Các endpoint POST dùng multipart/form-data. Tối đa 12.000 ký tự văn bản, 4.096 ký tự QR thô và 5 MiB mỗi ảnh JPEG, PNG hoặc WebP, tối đa 16 triệu điểm ảnh. Không nhận link bài viết trực tiếp. Backend tải bài và ảnh theo chính sách truy cập của nhóm.

| Endpoint | Trường nhập | Kết quả |
|---|---|---|
| `GET /health` | Không có | `{"status":"ok"}` |
| `POST /v1/extract` | `text`, `qr_raw_payload`, `images` lặp tối đa 3 lần, `need_ocr` | `text_stks`, `qr_results`, `ocr_extracted_text`, `normalized_text`, `word_2grams`, `warnings` |
| `POST /v1/analyze-ai` | `redacted_text`, `images` tối đa 3, `need_ocr`, `use_ai` | `ai_status`, `ai.checks`, `ai.links`, `ocr_extracted_text`, `saved_articles`, `source_error`, `warnings` |
| `POST /v1/check` | `text`, `image` đơn, `qr_raw_payload`, `use_ai` | Kiểm tra tích hợp trên kho mẫu. Xem `status`, `qr_status`, `bank_mismatch`, `similarity`, `campaign`, `warnings` và `ai`. |

Ví dụ thử từ PowerShell khi worker đang chạy.

```powershell
curl.exe -s -F "text=STK 0011.00.1932418 VCB" http://127.0.0.1:8000/v1/extract
curl.exe -s -F "text=Quy Hy Vong - Anh sang hoc duong - STK 73007300602 TPBank" http://127.0.0.1:8000/v1/check
```

Mỗi phần tử của `text_stks` có dạng sau.

```json
{"bank_bin":"970436","bank_name":"Vietcombank","normalized_stk":"0011001932418"}
```

Nếu chưa biết ngân hàng thì hai trường ngân hàng là null. `qr_results` chỉ chứa tài khoản VietQR VND hợp lệ về cấu trúc, kèm `service_code=QRIBFTTA` và `crc_valid=true`. Luôn đọc `warnings` nếu danh sách trống. Khi không có chữ, extract và check tự chạy OCR trên ảnh. Nếu có cả hai, extract hỗ trợ `need_ocr=true` để đọc thêm. Lỗi đầu vào trả 400, 413 hoặc 422.

## Cách đọc kết quả

- `MATCH` là khớp dữ liệu mẫu. `DIFFERENT` là có cặp ngân hàng và STK ngoài hồ sơ. `CONFLICT` là QR lệch nội dung. `REVIEW` cần kiểm tra thêm. `UNVERIFIED` chưa gắn được với chiến dịch nào.
- Khi đủ ít nhất 10 cặp từ khác nhau mỗi bên, điểm so chữ kết hợp 70% độ bao phủ và 30% cosine nhị phân. `similarity.percent` nằm trong 0–100. Khi thiếu bằng chứng, `similarity` có thể null. Điểm này không phải xác suất lừa đảo.
- Kho mẫu có 8 hồ sơ công khai, 19 cặp ngân hàng–STK và 6 dấu vân văn bản. Nguồn và ngày kiểm tra nằm trong [campaigns.json](data/curated/campaigns.json). [Chỉ mục bài](data/inbox/articles.csv) lấy từ [Hội Chữ thập đỏ Việt Nam](https://redcross.org.vn/danh-sach-bai-viet), chỉ dùng để tìm bài liên quan. Không dùng kho mẫu để hướng dẫn chuyển tiền.

## Gemini tùy chọn

Tạo `.env` tại `ai/` theo `.env.example`, hoặc đặt biến môi trường `GEMINI_API_KEY` và `GEMINI_MODEL`. Chỉ bật `use_ai=true` cho nội dung công khai được phép chia sẻ. Mặc định tắt. Bộ lọc số và thông tin liên hệ có thể bỏ sót dữ liệu cá nhân. API có thể phát sinh phí.

Gemini chọn nguồn và từ khóa. Worker truy vấn bài đã công bố của Hội Chữ thập đỏ Việt Nam và Quỹ Hy vọng. Kết quả tự lưu gồm metadata và dấu vân văn bản trong `data/articles.sqlite3` trên máy chạy. Tài khoản nhận tiền không được thêm vào danh sách xác minh tự động. `NO_KEY`, `OFF`, `NO_TEXT`, `SKIPPED` và `UNAVAILABLE` cho biết vì sao không có gợi ý. `OK` chỉ xác nhận bước phân tích thành công.

Test mặc định sử dụng dữ liệu mô phỏng cho Gemini. Đặt `DG_TEST_IMAGE` trỏ tới ảnh thử TPBank của Quỹ Hy vọng nếu muốn chạy thêm ca OCR tùy chọn. Giữ ảnh riêng ngoài repo.
