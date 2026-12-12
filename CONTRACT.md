# DonateGuard VN — Hợp đồng dữ liệu liên module (`CONTRACT.md`)

Tài liệu hợp đồng dữ liệu chuẩn cho 3 vai trò: **AI Engineer (Long)** ↔ **Backend (Hào)** ↔ **Frontend (Huy)**.
Xem thêm quy ước làm việc tại [AGENTS.md](AGENTS.md) và hướng dẫn riêng của AI Worker tại [ai/README.md](ai/README.md).

---

## 1. Phân ranh trách nhiệm giữa 3 phía

| Thành phần | Chủ sở hữu | Trách nhiệm cốt lõi | Ràng buộc an toàn |
|---|---|---|---|
| **AI Worker (`ai/`)** | Long | Đọc VietQR (`zxing-cpp` + CRC-16 + TLV), OCR tiếng Việt (`tesserocr`), trích cặp `(ngân hàng, STK)`, tính độ tương đồng văn bản (`word_pair_v1`), gọi Gemini có kiểm soát (`use_ai`) và đối chiếu dữ liệu mẫu cục bộ. | Stateless theo request (trừ cache dấu vân bài công khai `ai/data/articles.sqlite3`). **Không** tự tải URL tùy ý từ người dùng. **Không** giữ quyết định cuối của hệ thống. |
| **Backend (`backend/`)** | Hào | Nhận link/nội dung từ Frontend, tải bài công khai từ domain cho phép, làm sạch/tách text + ảnh, gọi AI Worker qua HTTP nội bộ, đối chiếu với PostgreSQL chính thức và đưa ra phán quyết cuối cùng. | Chỉ Backend giữ khóa/credential dịch vụ công khai. **Không** ghi ảnh riêng, bệnh án, số tài khoản đầy đủ của người dùng hoặc API key vào log/fixture. |
| **Frontend (`frontend/`)** | Huy | Nhận input từ người dùng (văn bản, link, ảnh/QR), gọi Backend API, hiển thị trạng thái, bằng chứng QR/OCR, độ tương đồng (nếu có), cảnh báo và kiểm tra gợi ý. | Hiển thị đúng ngữ nghĩa từng trường. **Không** diễn giải `similarity.percent` là "xác suất lừa đảo", **không** diễn giải `MATCH` / `ai.status=OK` là bảo đảm an toàn tuyệt đối. |

---

## 2. Hợp đồng AI Worker HTTP API (Backend Hào → AI Worker Long)

- **Base URL nội bộ mặc định**: `http://127.0.0.1:8000`
- **Swagger UI**: `http://127.0.0.1:8000/docs`
- **Content-Type cho tất cả `POST`**: `multipart/form-data`
- **Header phản hồi**: `Cache-Control: no-store`
- **Giới hạn đầu vào**:
  - `text` / `redacted_text`: tối đa **12.000** ký tự
  - `qr_raw_payload`: tối đa **4.096** ký tự
  - Ảnh (`JPEG`, `PNG`, `WEBP`): tối đa **5 MiB** mỗi ảnh, tối đa **16.000.000 điểm ảnh** (`width * height`)
  - Số lượng ảnh: tối đa **3** ảnh lặp (`images`) cho `/v1/extract` và `/v1/analyze-ai`; **1** ảnh đơn (`image`) cho `/v1/check`

### 2.1. `GET /health`
- **Mục đích**: Health check nội bộ cho container/systemd/local dev.
- **Response `200 OK`**:
```json
{"status": "ok"}
```

### 2.2. `POST /v1/extract`
Dùng để trích xuất đặc trưng thô (STK từ chữ, tài khoản từ VietQR, OCR, chuẩn hóa và 2-grams) phục vụ Backend tự đối chiếu với PostgreSQL.

- **Form fields**:
  - `text` (`string`, optional, default `""`, max 12.000 chars)
  - `images` (`file[]`, optional, lặp tối đa 3 lần với cùng tên field `images`)
  - `qr_raw_payload` (`string`, optional, default `""`, max 4.096 chars)
  - `need_ocr` (`boolean`, optional, default `false` — tự động bật khi `text` rỗng)
- **Response `200 OK`**:
```json
{
  "text_stks": [
    {
      "bank_bin": "970436",
      "bank_name": "Vietcombank",
      "normalized_stk": "0011001932418"
    }
  ],
  "qr_results": [
    {
      "bank_bin": "970422",
      "bank_name": "MB",
      "normalized_stk": "0000000000",
      "crc_valid": true,
      "service_code": "QRIBFTTA"
    }
  ],
  "ocr_extracted_text": null,
  "normalized_text": "stk 0011 00 1932418 vcb",
  "word_2grams": ["stk 0011", "0011 00", "00 1932418", "1932418 vcb"],
  "warnings": []
}
```
- **Lưu ý tích hợp**:
  - Luôn giữ `normalized_stk` dưới dạng **chuỗi (`string`)**, bảo toàn toàn bộ số `0` ở đầu (`"0011001932418"`).
  - Nếu trích từ chữ mà chưa xác định được ngân hàng thì `bank_bin` và `bank_name` là `null`.
  - `qr_results` chỉ chứa VietQR VND chuyển đến số tài khoản (`53=704`, `58=VN`, `A000000727`, `QRIBFTTA`, CRC-16 hợp lệ). Luôn đọc `warnings` khi `qr_results` rỗng.

### 2.3. `POST /v1/analyze-ai`
Dùng khi Backend đã xác định ca cần hỗ trợ kiểm tra ngữ cảnh công khai qua Gemini và tìm bài viết liên quan từ nguồn chính thức (`redcross.org.vn`, `quyhyvong.com`).

- **Form fields**:
  - `redacted_text` (`string`, optional, default `""`, max 12.000 chars — Backend ưu tiên che dữ liệu nhạy cảm trước khi gửi)
  - `images` (`file[]`, optional, tối đa 3)
  - `need_ocr` (`boolean`, optional, default `false`)
  - `use_ai` (`boolean`, optional, default `false`)
- **Response `200 OK`**:
```json
{
  "ai_status": "OK",
  "ai": {
    "status": "OK",
    "links": [
      {
        "url": "https://redcross.org.vn/...",
        "published": "2026-01-20",
        "label": "..."
      }
    ],
    "checks": ["ORGANIZER", "BENEFICIARY", "LOCATION"]
  },
  "saved_articles": [],
  "source_error": false,
  "ocr_extracted_text": null,
  "warnings": []
}
```

### 2.4. `POST /v1/check`
Endpoint kiểm tra tích hợp một lần trên kho mẫu nội bộ của AI Worker (`ai/data/curated/campaigns.json`, `ai/data/curated/fingerprints.json`).

- **Form fields**:
  - `text` (`string`, optional, default `""`, max 12.000 chars)
  - `image` (`file`, optional, **field đơn `image`**, không phải `images`)
  - `qr_raw_payload` (`string`, optional, default `""`, max 4.096 chars)
  - `use_ai` (`boolean`, optional, default `false`)
- **Response `200 OK`** (trích các trường chính):
```json
{
  "status": "MATCH",
  "qr_status": "NOT_READ",
  "campaign": {
    "id": "hope",
    "organization_id": "hope",
    "title": "Quỹ Hy vọng · Hướng dẫn đóng góp",
    "org": "Quỹ Hy vọng",
    "source": "https://quyhyvong.com/ung-ho",
    "accounts": [["TPBank", "73007300602"]]
  },
  "terms": ["Quỹ Hy vọng", "Ánh sáng học đường"],
  "text_accounts": [["TPBank", "73007300602"]],
  "qr_accounts": [],
  "bank_mismatch": false,
  "warnings": [],
  "references": [],
  "ai_status": "SKIPPED",
  "ai": {"status": "SKIPPED", "links": [], "checks": []},
  "saved_articles": [],
  "source_error": false,
  "similarity": {
    "percent": 73.4,
    "url": "https://quyhyvong.com/ung-ho",
    "title": "Quỹ Hy vọng · Hướng dẫn đóng góp",
    "campaign_id": "hope",
    "method": "word_pair_v1",
    "checked": "2026-12-12"
  },
  "ms": 4.2
}
```
> Trường `ocr_text` (`string`) chỉ xuất hiện trong JSON khi OCR đọc được nội dung từ ảnh.

### 2.5. Mã lỗi HTTP chuẩn của AI Worker
| HTTP Status | Nguyên nhân |
|---|---|
| `400 Bad Request` | Thiếu toàn bộ đầu vào (`text`, `images`/`image`, `qr_raw_payload` đều rỗng), định dạng ảnh không hỗ trợ (chỉ nhận JPEG/PNG/WebP), hoặc ảnh vượt 16 triệu điểm ảnh. |
| `413 Content Too Large` | Gửi hơn 3 ảnh ở `/v1/extract` hoặc `/v1/analyze-ai`, hoặc dung lượng 1 ảnh vượt 5 MiB. |
| `422 Unprocessable Entity` | Sai kiểu dữ liệu form hoặc `text`/`redacted_text` vượt 12.000 ký tự, `qr_raw_payload` vượt 4.096 ký tự. |

---

## 3. Bảng định nghĩa Enum & Ý nghĩa hiển thị

### 3.1. `status` (kết luận so khớp của Worker)
| Giá trị | Ý nghĩa kỹ thuật | Hướng dẫn hiển thị cho Frontend (Huy) |
|---|---|---|
| `MATCH` | Khớp chiến dịch và cặp `(ngân hàng, STK)` có trong hồ sơ của chiến dịch đó, không có cảnh báo. | Hiển thị nhãn "Khớp dữ liệu tham chiếu", kèm nguồn `campaign.source` và danh sách tài khoản hợp lệ. |
| `DIFFERENT` | Gắn được chiến dịch nhưng có cặp `(ngân hàng, STK)` không nằm trong danh sách tài khoản của chiến dịch đó. | Cảnh báo rõ sự sai khác; nếu `bank_mismatch=true`, nhấn mạnh trùng STK nhưng khác mã ngân hàng (BIN) và khuyến cáo tạm dừng chuyển tiền để xác minh. |
| `CONFLICT` | Tài khoản đọc từ văn bản và tài khoản giải mã từ VietQR mâu thuẫn với nhau. | Cảnh báo ưu tiên cao: chữ và ảnh QR không trùng tài khoản. |
| `REVIEW` | Thiếu thông tin ngân hàng bên cạnh STK, có nhiều chiến dịch trong cùng bài, thiếu STK, hoặc khớp theo độ tương đồng cao (`>= 85%`) nhưng thiếu từ khóa neo. | Yêu cầu người dùng tự đối chiếu kỹ lại `warnings`, `ocr_text` và `campaign.source`. |
| `UNVERIFIED` | Chưa gắn được với chiến dịch nào và không có mâu thuẫn nội bộ. | **Không** gán nhãn lừa đảo và **không** gán nhãn an toàn; hiển thị trạng thái "Chưa xác minh được từ kho dữ liệu" + gợi ý `ai.checks` / `ai.links` nếu có. |

### 3.2. `qr_status`
| Giá trị | Ý nghĩa |
|---|---|
| `NOT_READ` | Không có ảnh QR/payload hoặc không giải mã được VietQR hợp lệ. |
| `CONFLICT` | Đọc được QR nhưng mâu thuẫn với tài khoản trong văn bản (`status == "CONFLICT"`). |
| `NO_CAMPAIGN` | Đọc được VietQR hợp lệ nhưng chưa xác định được chiến dịch để đối chiếu. |
| `NOT_LISTED` | Xác định được chiến dịch nhưng tài khoản QR không có trong `campaign.accounts`. |
| `LISTED` | Toàn bộ tài khoản QR đọc được đều nằm trong `campaign.accounts`. |

### 3.3. `ai_status` và `ai.checks`
- `ai_status`:
  - `OK`: Gemini trả gợi ý hợp lệ (`checks`, `links` từ nguồn tin cậy). **Không bao giờ** tự nâng hạng `UNVERIFIED` lên `MATCH`.
  - `OFF`: Yêu cầu đặt `use_ai=false` (mặc định).
  - `NO_KEY`: Máy chủ chưa cấu hình `GEMINI_API_KEY`.
  - `NO_TEXT`: Nội dung sau khi che dữ liệu nhạy cảm (`redact`) ngắn hơn 15 ký tự.
  - `SKIPPED`: Đã có kết quả khác `UNVERIFIED` nên không gọi Gemini.
  - `UNAVAILABLE`: Lỗi mạng, timeout (12s), quota (429) hoặc output từ model không vượt qua kiểm định Pydantic schema.
- `ai.checks` (tối đa 3 mục): `ORGANIZER` (đơn vị đứng ra), `DATES` (thời hạn), `BENEFICIARY` (người nhận), `URGENCY` (thúc giục chuyển gấp), `LOCATION` (địa điểm).

### 3.4. `similarity`
- Giá trị có thể là `null` nếu văn bản hoặc nguồn tham chiếu có ít hơn 10 cặp từ khác nhau (`word_pair_v1`).
- Khi có giá trị: `percent` trong khoảng `0.0`–`100.0` (70% độ bao phủ + 30% cosine nhị phân, bỏ số và tên ngân hàng).
- **Quy tắc hiển thị**: Chỉ thể hiện là mức độ giống văn bản tham chiếu, tuyệt đối không ghi "tỷ lệ lừa đảo" hay "độ an toàn".

---

## 4. Hợp đồng Backend (Hào) ↔ Frontend (Huy)

1. **Luồng chuẩn**:
   - Frontend gửi `text`, `url` (nếu có), hoặc file ảnh lên Backend (`POST /api/verify` hoặc endpoint do Hào định nghĩa).
   - Backend tải nội dung từ `url` công khai (nếu hợp lệ), tạo payload `multipart/form-data` gọi AI Worker (`/v1/extract` + `/v1/analyze-ai` hoặc `/v1/check`), đối chiếu STK/BIN (so sánh chuỗi, giữ số `0` đầu) với PostgreSQL chính thức, rồi trả JSON hợp nhất cho Frontend.
2. **Các trường Backend nên chuyển tiếp cho Frontend**:
   - `status`, `qr_status`, `bank_mismatch`, `warnings`
   - `text_accounts` / `text_stks`, `qr_accounts` / `qr_results`
   - `ocr_text` (hoặc `ocr_extracted_text`) để người dùng đối chiếu khi ảnh mờ/lẫn logo
   - `campaign` (`id`, `title`, `org`, `source`, `accounts`) nếu có
   - `similarity` (`percent`, `url`, `title`, `method`, `checked`) hoặc `null`
   - `ai` (`status`, `checks`, `links`), `source_error`

---

## 5. Đề xuất Phase 2 (Bản nháp — chưa hiệu lực)

Các trường từng được nhắc trong tài liệu ý tưởng như `pHash`, `dHash`, `amount` (số tiền từ VietQR tag `54`), và trường suy luận mâu thuẫn chi tiết **chưa có trong hợp đồng hiện tại** của AI Worker. Mọi bổ sung mới cần Long và Hào thống nhất trước khi sửa mã.

---

## 6. Đầu việc bàn giao cho đồng đội

- **Hào (`backend/`, `contracts/`, `api-spec.md`)**:
  - Đồng bộ schema Section 2 và Section 3 vào `backend/` và `contracts/` khi triển khai API công khai.
  - Xác nhận đúng tên field multipart: `/v1/extract` dùng `images` (lặp tối đa 3), `/v1/check` dùng `image` (đơn).
  - Thực thi che dữ liệu cá nhân (`redacted_text`) ở Backend trước khi gọi `/v1/analyze-ai` với `use_ai=true`.
- **Huy (`frontend/`)**:
  - Render `normalized_stk` nguyên chuỗi (giữ số `0` đầu), tách biệt rõ bằng chứng từ chữ/OCR và bằng chứng từ VietQR, hiển thị đầy đủ `warnings` và disclaimer không phải khuyến nghị chuyển tiền.
- **Khang (`infra/`, `tests/e2e/`, QA)**:
  - Cấu hình biến môi trường từ `.env.example` ở gốc và viết kiểm thử tích hợp/E2E dựa trên các ca mẫu trong `ai/tests/`.
