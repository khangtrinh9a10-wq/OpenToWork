# DonateGuard VN — Hợp đồng dữ liệu liên module (`CONTRACT.md`)

Tài liệu hợp đồng dữ liệu chuẩn cho 3 vai trò: **AI Engineer (Long)** ↔ **Backend (Hào)** ↔ **Frontend (Huy)**.
Xem thêm quy ước làm việc tại [AGENTS.md](AGENTS.md) và hướng dẫn riêng của AI Worker tại [ai/README.md](ai/README.md).

---

## 1. Phân ranh trách nhiệm giữa 3 phía

| Thành phần | Chủ sở hữu | Trách nhiệm cốt lõi | Ràng buộc an toàn |
|---|---|---|---|
| **AI Worker (`ai/`)** | Long | Đọc VietQR (`zxing-cpp` + CRC-16 + TLV), OCR tiếng Việt 2 tầng (`tesserocr` + fallback `rapidocr-onnxruntime`), trích cặp `(ngân hàng, STK)`, băm ảnh (`pHash`/`dHash`), so khớp Hybrid (`word_pair_v1` + `intfloat/multilingual-e5-small`), gọi Gemini (`use_ai`) và xác minh trên nguồn HTTPS chính thống. | Đọc DB dùng chung (`SELECT`) và chỉ tự `INSERT ... ON CONFLICT DO NOTHING` khi xác minh khớp tất đạt `(bank_bin, normalized_stk)` trên domain HTTPS chính thống allowlist. **Không** tự tải URL tùy ý từ người dùng. |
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
  - `qr_raw_payload`: tối đa **4.096** ký tự mỗi chuỗi; `/v1/extract` và `/v1/check` nhận trường lặp `qr_raw_payload` (tối đa **10** chuỗi ở Worker; Backend giới hạn **6** lần quét camera mỗi lượt)
  - Ảnh (`JPEG`, `PNG`, `WEBP`): tối đa **5 MiB** mỗi ảnh, tối đa **16.000.000 điểm ảnh** (`width * height`)
  - Số lượng ảnh: tối đa **3** ảnh lặp (`images`) mỗi request `/v1/extract` và `/v1/analyze-ai` (Backend tự chia lô tối đa 3 ảnh/lần khi cần giải mã nhiều ảnh QR bài viết, ví dụ các thẻ `.item-bank` của Quỹ Hy Vọng); **1** ảnh đơn (`image`) cho `/v1/check`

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
  - `qr_raw_payload` (`string[]`, optional, hỗ trợ trường multipart lặp và alias `qr_raw_payloads`, max 4.096 chars/chuỗi)
  - `need_ocr` (`boolean`, optional — tự động bật khi `text` rỗng nếu không truyền rõ `false`; luồng kiểm tra ảnh người dùng/bài viết thông thường của Backend truyền `need_ocr=true`, còn lô ảnh thuần QR từ thẻ ngân hàng có thể truyền `need_ocr=false`)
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
  "typed_stks": [
    {
      "bank_bin": "970436",
      "bank_name": "Vietcombank",
      "normalized_stk": "0011001932418"
    }
  ],
  "ocr_stks": [],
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
  "image_hashes": [{"phash": "8f37...", "dhash": "6c21..."}],
  "warnings": []
}
```
  - `qr_observations`: danh sách có cấu trúc cho từng lần phát hiện QR (kể cả khi chưa ánh xạ được tài khoản ngân hàng, không loại trùng trước khi trả), gồm `observation_id`, `source_id`, `channel` (`CAMERA_RAW` | `IMAGE`), `file_index`, `qr_index`, `payload_type` (`VIETQR_ACCOUNT` | `WALLET_VIETQR` | `VIETQR_OTHER` | `NON_PAYMENT_URL` | `NON_PAYMENT_TEXT` | `MALFORMED_EMV`), `account_kind` (`BANK_ACCOUNT` | `WALLET` | `UNKNOWN` | `NONE`), `decoded`, `crc_valid` (`boolean | null`), `status_code` (`PARSED_BANK_ACCOUNT` | `UNSUPPORTED_WALLET_IDENTIFIER` | `UNKNOWN_BIN` | `UNSUPPORTED_SERVICE_CODE` | `NON_PAYMENT_QR` | `INVALID_CRC` | `MALFORMED_VIETQR`), `reason`, `bank_bin`, `bank_name`, `provider_hint` (ví dụ `MoMo` với BIN `971025`), `service_code`, `normalized_stk`, `masked_identifier` (không bao giờ trả raw wallet ID hay payload thật), `target_key` (khóa đích mờ phục vụ đếm số đích duy nhất).
  - `ocr_extracted_text`: văn bản OCR gộp (tương thích ngược)
  - `ocr_pages` *(tùy chọn, tách theo từng ảnh để tránh ghép chéo giữa 2 ảnh)*: mảng `[{"file_index": 0, "text": "...", "ocr_unavailable": false, "ocr_stks": [...], "qr_results": [...], "qr_observations": [...]}]`
  - `normalized_text`: văn bản chuẩn hóa
  - `word_2grams`: danh sách 2-grams
  - `image_hashes`: `[{"file_index": 0, "phash_hex": "...", "dhash_hex": "...", "phash": "...", "dhash": "..."}]`
  - `warnings`: danh sách cảnh báo
- **Lưu ý tích hợp**:
  - Luôn giữ `normalized_stk` dưới dạng **chuỗi (`string`)**, bảo toàn toàn bộ số `0` ở đầu (`"0011001932418"`).
  - Không gộp BIN ví điện tử (ví dụ `971025` của MoMo) vào bảng ngân hàng `BANKS` và không xóa ký tự chữ khỏi định danh ví. Khi chưa hỗ trợ đối chiếu định danh ví, giữ `normalized_stk = null`, ghi rõ lý do trong `qr_observations`, và tuyệt đối không ghi định danh thật/payload vào log hay UI.
  - Nếu trích từ chữ mà chưa xác định được ngân hàng thì `bank_bin` và `bank_name` là `null`.
  - `text_stks` giữ tương thích ngược (gồm cả `typed_stks` và `ocr_stks`); trường mở rộng `typed_stks`, `ocr_stks` và `ocr_pages` tách nguồn văn bản người dùng gõ vs từng ảnh OCR để Backend và UI không trộn nguồn.
  - `qr_results` giữ tương thích ngược (chỉ chứa VietQR VND chuyển đến số tài khoản ngân hàng `53=704`, `58=VN`, `A000000727`, `QRIBFTTA`, CRC-16 hợp lệ). Backend phải xét cả `qr_observations` và `warnings` để chặn `VERIFIED_OFFICIAL` khi còn bất kỳ QR lỗi/chưa hỗ trợ/ví điện tử chưa đối chiếu được.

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
    "percent": 82.6,
    "url": "https://quyhyvong.com/ung-ho",
    "title": "Quỹ Hy vọng · Hướng dẫn đóng góp",
    "campaign_id": "hope",
    "method": "hybrid_word_pair_e5_v1",
    "lexical_percent": 73.4,
    "semantic_percent": 93.8,
    "checked": "2026-12-12"
  },
  "image_match": null,
  "official_discovery": null,
  "ms": 4.2
}
```
> Trường `ocr_text` (`string`) chỉ xuất hiện trong JSON khi OCR đọc được nội dung từ ảnh. Khi ca `UNVERIFIED` được kiểm tra với `use_ai=true`, `official_discovery` chứa `{"verified": bool, "source_url": ..., "source_title": ..., "publisher": ..., "matched_accounts": ..., "persisted_to_db": bool}`. `image_match` chứa kết quả so khớp `pHash`/`dHash` (`{"campaign_id", "campaign_title", "hash_type", "distance", "matched_hash"}`) nếu ảnh trùng với chiến dịch trong DB.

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
- Giá trị có thể là `null` nếu văn bản hoặc nguồn tham chiếu quá ngắn.
- Khi có giá trị: `percent` trong khoảng `0.0`–`100.0`, kèm `method`:
  - `word_pair_v1`: 70% độ bao phủ + 30% cosine nhị phân cặp từ (bỏ số và tên ngân hàng).
  - `multilingual_e5_small_v1`: cosine similarity từ mô hình `intfloat/multilingual-e5-small` (bắt ca viết lại/paraphrase).
  - `hybrid_word_pair_e5_v1`: kết hợp `0.55 * lexical_percent + 0.45 * semantic_percent` và trả thêm hai trường `lexical_percent`, `semantic_percent`.
- **Quy tắc hiển thị**: Chỉ thể hiện là mức độ giống văn bản tham chiếu, tuyệt đối không ghi "tỷ lệ lừa đảo" hay "độ an toàn".

---

## 4. Hợp đồng Backend (Hào) ↔ Frontend (Huy)

1. **Luồng chuẩn**:
   - Frontend gửi `text`, trường lặp `url` (tùy chọn — tối đa **3** liên kết HTTPS duy nhất mỗi lượt, giữ alias `urls`, kèm `explicit_url_selection=true` để Backend không mở lại link đã bỏ chọn), trường lặp `qr_raw_payload` (tối đa **6** mã quét camera mỗi lượt, giữ alias `qr_raw_payloads`), `images` (tối đa **3** ảnh người dùng), và `enable_ai` (**mặc định `false`**, chỉ bật phân tích ngữ cảnh Gemini khi người dùng chọn công tắc) lên `POST /api/v1/scans/verify`. Backend bind bằng `HttpServletRequest.getParameterValues(...)` để giữ nguyên từng giá trị (không split theo dấu phẩy).
   - Backend chuẩn hóa và loại trùng biến thể tracking (`fbclid`, `utm_*`, `#fragment`), tải song song tối đa 2 trang trong deadline tổng (giữ đúng thứ tự nhập, giữ kết quả trang thành công nếu trang khác timeout), xác thực an toàn URL (SSRF, allowlist miền, IP công khai đã ghim, redirect), bóc tách dữ liệu cấu trúc (`thiennguyen.app/donate-target/{id}`, thẻ `.item-bank` của `quyhyvong.com/ung-ho`, hoặc bài báo HTML), gọi AI Worker theo từng nguồn độc lập (`/v1/extract` và chỉ gọi `/v1/analyze-ai` khi `enable_ai=true` + `UNVERIFIED` + đủ text), đối chiếu cặp chuỗi `(bank_bin, normalized_stk)` với PostgreSQL rồi trả JSON hợp nhất cho Frontend.
   - Quy tắc bao phủ: tuyệt đối không trả `VERIFIED_OFFICIAL` nếu còn mã QR chưa đối chiếu được (ví dụ ví MoMo `971025`, BIN lạ, QR sai CRC, QR ngoài chuẩn thanh toán), ảnh OCR bị lỗi hoặc liên kết xử lý `PARTIAL`/`FETCH_FAILED`. Nhiều chiến dịch/URL độc lập được đối chiếu nội bộ từng nguồn, không quy chụp mâu thuẫn chéo chỉ vì khác người nhận.
2. **Các trường Backend trả về cho Frontend (`ScanVerifyResponse`)**:
   - `risk_status`, `title`, `summary`, `limitation_note`, `recommended_action`, `flags` (gồm cờ `CAMPAIGN_CLOSED` khi khớp chiến dịch `CLOSED`), `warnings`
   - `extracted_accounts`: tách rõ `source` (`QR`, `TEXT`, `OCR`, `ARTICLE_TEXT`, `ARTICLE_OCR`, `ARTICLE_QR`, `ARTICLE_STRUCTURED`), kèm `file_index`, `source_id`, `qr_index`, `source_url_index`, `organization_name` và `account_holder` chỉ khi khớp đúng cặp `(bank_bin, normalized_stk)` trong hồ sơ đã duyệt.
   - `qr_observations`: chi tiết từng mã QR đã phát hiện (`observation_id`, `source_id`, `channel`, `file_index`, `qr_index`, `source_url_index`, `payload_type`, `account_kind`, `crc_valid`, `status_code`, `verification_status`, `reason`, `bank_bin`, `bank_name`, `provider_hint`, `normalized_stk`, `masked_identifier`, `target_key`, `account_holder`).
   - `coverage`: tóm tắt độ bao phủ (`completeness`, `qr_detected_count`, `qr_distinct_target_count`, `qr_verified_target_count`, `qr_unverified_target_count`, `qr_unprocessed_count`, `url_requested_count`, `url_processed_count`, `url_partial_or_failed_count`, `has_unprocessed_sources`, `summary_label`, `unprocessed_reasons`).
   - `diff_match`: gồm thêm `campaign_status` (`ACTIVE` | `CLOSED`) để hiển thị cảnh báo chiến dịch đã kết thúc.
   - `ai_analysis`: `ai_status` (`SKIPPED_DETERMINISTIC_HIT` | `COMPLETED` | `DISABLED` | `UNAVAILABLE`), `retryable` (chỉ `true` với `UNAVAILABLE`), `ai_reason` (`COMPLETED` | `DISABLED` | `NOT_CONFIGURED` | `INSUFFICIENT_TEXT` | `DETERMINISTIC_HIT` | `TEMPORARY_ERROR`), `advisory_checks` (chỉ tham khảo), `advisory_links`, `ocr_extracted_text`, `ocr_pages` (theo từng ảnh, kèm `source_id`, `source_url_index`, `local_file_index`).
   - `source_article` *(tương thích ngược cho lượt đơn)* & `source_articles` *(mảng giữ đúng thứ tự nhập cho 1–3 liên kết)*: `fetch_status`, `domain`, `display_url` (đã bỏ tham số tracking), `title`, `fetched_at`, `completeness` (`COMPLETE` | `PARTIAL` | `NONE`), `target_amount`, `page_campaign_status`, `holder_name_from_text`, `holder_name_from_structured`, `evidence_consistent`, `evidence_summary`, `warnings`, `source_id`, `source_index`, `retryable`, `images_found_count`, `images_processed_count`, `images_skipped_count`, `unprocessed_reasons`.
   - `observability`: `layer1_latency_ms`, `total_latency_ms`, `ai_enabled_requested`.

---

## 5. Hợp đồng truy xuất Database chung (Supabase PostgreSQL — Long ↔ Hào)

Cơ sở dữ liệu PostgreSQL 17 dùng chung giữa **AI Worker (Long)** và **Backend (Hào)** được lưu trữ trên Supabase (`public` schema).

### 5.1. Kết nối, Pooler & An toàn
- **Chuỗi kết nối mẫu (Supabase Shared Session Pooler, port `5432`, SSL bắt buộc)**:
  ```text
  DATABASE_URL=postgresql://postgres.<project-ref>:<DB_PASSWORD>@aws-1-ap-northeast-1.pooler.supabase.com:5432/postgres?sslmode=require
  ```
- **Quy tắc bảo mật**:
  - `DATABASE_URL` chứa mật khẩu thật **chỉ** đặt trong `.env` ở gốc (đã được `.gitignore` loại trừ) hoặc Secret Manager khi deploy. Tuyệt đối không commit, không đưa vào fixture/log hay tài liệu.
- **Tham số pool & timeout khuyến nghị (`psycopg` 3.x)**:
  - `connect_timeout=3` (giây), `options="-c statement_timeout=3000"` (3.000 ms).
  - Giới hạn kết nối nhỏ vì dùng Shared Pooler: tối đa `max_size <= 5` cho AI Worker (`ai/`) và `<= 10` cho Backend (`backend/`).
  - Nếu về sau chuyển sang Transaction Pooler (port `6543`), bắt buộc tắt prepared statements (`prepare_threshold=None` trong `psycopg`).

### 5.2. Ma trận phân quyền truy xuất bảng (`public`)

| Bảng hiện có | Chủ sở hữu DDL & CRUD | Quyền của Backend (Hào) | Quyền của AI Worker (Long) |
|---|---|---|---|
| `public.official_whitelists` | Hào (`backend/database/`) | Đọc + Ghi (quản trị whitelist chính thức) | **Đọc (`SELECT` `is_active = true`)** + chỉ được **`INSERT ... ON CONFLICT DO NOTHING`** khi bài/QR mới được xác minh khớp chính xác `(bank_bin, normalized_stk)` trên domain HTTPS chính thống allowlist |
| `public.verified_campaigns` | Hào (`backend/database/`) | Đọc + Ghi (quản trị chiến dịch & hash ảnh) | **Đọc (`SELECT` `ACTIVE`/`CLOSED`)** + chỉ được **`INSERT ... ON CONFLICT DO NOTHING`** (`status='ACTIVE'`, `campaign_code='AUTO_...'`) khi xác minh thành công từ nguồn chính thống allowlist |
| `public.reported_clones` | Hào (`backend/database/`) | Đọc + Ghi (nhận báo cáo trùng/giả mạo) | **Không đọc, không ghi** (Backend tự truy vấn và quyết định rủi ro; tránh AI chạm `reporter_ip_hash`) |
| `public.scan_audit_logs` | Hào (`backend/database/`) | Đọc + Ghi (ghi log mỗi lần quét đã che dữ liệu) | **Không đọc, không ghi** |

> Nguyên tắc cốt lõi: AI Worker (`ai/`) tuyệt đối **không** thực thi `UPDATE / DELETE` hoặc DDL (`CREATE / ALTER / DROP`) lên 4 bảng trên, và **không** tự ghi vào DB từ nội dung người dùng chưa khớp xác thực trên các domain HTTPS chính thống (`redcross.org.vn`, `quyhyvong.com`, `mattran.org.vn`, `m.mattran.org.vn`, `baochinhphu.vn`).

### 5.3. Đặc tả schema thực tế trên Supabase

#### A. `public.official_whitelists` (danh sách cặp Ngân hàng – STK chính thức)
| Cột | Kiểu | Nullable / Default | Ghi chú & Ràng buộc |
|---|---|---|---|
| `id` | `bigint` | `NOT NULL`, `nextval(...)` | `PRIMARY KEY` |
| `organization_id` | `character varying` | `NOT NULL` | Mã tổ chức chuẩn (vd `"MTTQ_VN"`); partial index `idx_official_whitelists_org` (`WHERE is_active = true`) |
| `organization_name` | `character varying` | `NOT NULL` | Tên tổ chức (vd `"Ủy ban Trung ương MTTQ Việt Nam"`) |
| `bank_bin` | `character varying` | `NOT NULL` | Mã BIN NAPAS 6 số dạng chuỗi (vd `"970436"`) |
| `bank_name` | `character varying` | `NOT NULL` | Tên ngân hàng hiển thị |
| `normalized_stk` | `character varying` | `NOT NULL` | **Bắt buộc giữ số `0` đầu** (vd `"0011001932418"`); partial index `idx_official_whitelists_stk` (`WHERE is_active = true`) |
| `account_holder` | `character varying` | `NOT NULL` | Tên chủ tài khoản chính thức |
| `source_url` | `text` | `NOT NULL` | URL công bố chính thức |
| `verified_at` | `timestamp with time zone` | `NOT NULL`, `now()` | Thời điểm xác minh |
| `is_active` | `boolean` | `NOT NULL`, `true` | Chỉ đối chiếu khi `is_active = true` |
- **Unique constraint**: `uq_official_whitelists_bank_stk (bank_bin, normalized_stk)`.

#### B. `public.verified_campaigns` (chiến dịch đã xác minh)
| Cột | Kiểu | Nullable / Default | Ghi chú & Ràng buộc |
|---|---|---|---|
| `id` | `bigint` | `NOT NULL`, `nextval(...)` | `PRIMARY KEY` |
| `campaign_code` | `character varying` | `NOT NULL` | `UNIQUE` (`verified_campaigns_campaign_code_key`, vd `"CAMP_2026_001"`) |
| `title` | `character varying` | `NOT NULL` | Tiêu đề chiến dịch |
| `normalized_content` | `text` | `NOT NULL` | Văn bản đã chuẩn hóa dùng để so khớp nội dung |
| `source_name` | `character varying` | `NOT NULL` | Tên đơn vị/nguồn công bố |
| `source_url` | `text` | `NOT NULL` | URL nguồn chính thức |
| `verified_accounts` | `jsonb` | `NOT NULL`, `'[]'::jsonb` | Mảng object `[{"bank_bin", "bank_name", "account_holder", "normalized_stk"}]` |
| `image_phashes` | `jsonb` | `NOT NULL`, `'[]'::jsonb` | Danh sách pHash ảnh chiến dịch (nếu có) |
| `image_dhashes` | `jsonb` | `NOT NULL`, `'[]'::jsonb` | Danh sách dHash ảnh chiến dịch (nếu có) |
| `verified_at` | `timestamp with time zone` | `NOT NULL`, `now()` | Thời điểm xác minh |
| `status` | `character varying` | `NOT NULL`, `'ACTIVE'` | Index `idx_verified_campaigns_status` (vd `'ACTIVE'`, `'CLOSED'`) |

#### C. `public.reported_clones` & `public.scan_audit_logs` (thuộc riêng Backend Hào)
- `public.reported_clones`: `id (bigint PK)`, `bank_bin (varchar NULL)`, `normalized_stk (varchar NOT NULL)`, `suspect_url (text NULL)`, `reason (text NOT NULL)`, `reporter_ip_hash (varchar NOT NULL)`, `matched_campaign_id (bigint NULL FK -> verified_campaigns.id)`, `review_status (varchar NOT NULL DEFAULT 'PENDING_REVIEW')`, `created_at (timestamptz NOT NULL DEFAULT now())`.
- `public.scan_audit_logs`: `id (uuid PK)`, `redacted_text_snippet (text NULL)`, `extracted_stks_masked (jsonb NOT NULL DEFAULT '[]'::jsonb)`, `risk_status (varchar NOT NULL)`, `flags (jsonb NOT NULL DEFAULT '[]'::jsonb)`, `matched_campaign_id (bigint NULL FK -> verified_campaigns.id)`, `ai_status (varchar NOT NULL)`, `layer1_latency_ms (integer NOT NULL)`, `total_latency_ms (integer NOT NULL)`, `created_at (timestamptz NOT NULL DEFAULT now())`.
  - **Quy tắc riêng tư**: chỉ lưu snippet đã che dữ liệu nhạy cảm và STK đã mask (`extracted_stks_masked`), tuyệt đối không ghi ảnh riêng hay bệnh án người dùng.

### 5.4. Quy tắc khớp khóa chuẩn giữa AI (`ai/`) và Database (`backend/`)

1. **Khóa đối chiếu bắt buộc là cặp chuỗi `(bank_bin, normalized_stk)`**:
   - Luôn giữ nguyên số `0` ở đầu của `normalized_stk` (ví dụ `"0011001932418"`).
   - **Không đối chiếu theo `bank_name`**: trong dữ liệu thực tế có thể khác cách đặt tên (ví dụ DB lưu `"MB Bank"` còn AI Worker chuẩn hóa `"MB"`), trong khi mã NAPAS `bank_bin` (`"970422"`) là duy nhất và đồng nhất.
2. **Xác định `bank_mismatch`**:
   - Nếu `normalized_stk` trùng với một dòng `is_active = true` trong `official_whitelists` nhưng `bank_bin` trích từ bài/QR khác `bank_bin` của dòng đó → gắn cờ `bank_mismatch = true` và khuyến cáo tạm dừng chuyển tiền để xác minh.
3. **Trạng thái chiến dịch (`status = 'CLOSED'`)**:
   - Chiến dịch đã đóng (`CLOSED`) vẫn có thể giữ để nhận diện chiến dịch lịch sử, nhưng Backend cần cảnh báo rõ thời hạn chiến dịch đã kết thúc khi trả kết quả cho Frontend.

### 5.5. Mẫu truy vấn SQL Read-Only chuẩn cho AI Worker (`ai/`)

Tất cả truy vấn bắt buộc dùng parameterized query (`%s`), không nối chuỗi SQL:

```sql
-- 1) Tra cứu cặp (bank_bin, normalized_stk) hoặc kiểm tra trùng STK khác BIN
SELECT id, organization_id, organization_name, bank_bin, bank_name,
       normalized_stk, account_holder, source_url, verified_at
FROM public.official_whitelists
WHERE is_active = true
  AND normalized_stk = %s;

-- 2) Tải danh sách chiến dịch đã xác minh để so khớp nội dung & tài khoản
SELECT id, campaign_code, title, normalized_content, source_name,
       source_url, verified_accounts, image_phashes, image_dhashes,
       verified_at, status
FROM public.verified_campaigns
WHERE status IN ('ACTIVE', 'CLOSED')
ORDER BY id;
```

### 5.6. Cache bài báo tự khám phá (`ai_discovered_articles`) & Quy tắc Fallback / Test
- Hiện tại schema `public` chưa có bảng riêng cho dấu vân bài báo công khai do Gemini tự tìm (`redcross.org.vn`, `quyhyvong.com`); AI Worker vẫn lưu cục bộ tại `ai/data/articles.sqlite3`.
- Nếu triển khai nhiều instance cần đồng bộ cache bài công khai, Hào có thể bổ sung migration bảng `public.ai_discovered_articles` (`url TEXT PK, publisher TEXT NOT NULL, title TEXT NOT NULL, published_date DATE NOT NULL, checked_date DATE NOT NULL, method TEXT NOT NULL DEFAULT 'word_pair_v1', signature JSONB NOT NULL`) tách biệt hoàn toàn khỏi `official_whitelists` và `verified_campaigns`.
- **Fallback khi mất kết nối DB**: nếu `DATABASE_URL` trống hoặc Supabase tạm thời gián đoạn, AI Worker tự fallback về kho mẫu `ai/data/curated/` và cache SQLite cục bộ — không làm sập endpoint `/v1/extract` và `/v1/check`.
- **Kiểm thử tự động**: `unittest` và `pytest` tuyệt đối **không** kết nối vào Supabase thật (luôn dùng fixture/mock hoặc SQLite tạm).

---

## 6. Đề xuất Phase 2 (Bản nháp — chưa hiệu lực)

`image_hashes` (`/v1/extract`) và `image_match` (`/v1/check`) đã được AI Worker tích hợp để đối chiếu `image_phashes`/`image_dhashes` trong `public.verified_campaigns`. Các trường còn lại như `amount` (VietQR tag `54`) và trường suy luận mâu thuẫn chi tiết **chưa có trong hợp đồng hiện tại** — Long và Hào cần thống nhất trước khi mở rộng thêm.

---

## 7. Đầu việc bàn giao cho đồng đội

- **Hào (`backend/`, `backend/database/`, `contracts/`, `api-spec.md`)**:
  - Lưu script migration SQL khớp 4 bảng hiện có vào `backend/database/` để cả nhóm theo dõi phiên bản.
  - Đồng bộ chuẩn khóa `(bank_bin, normalized_stk)` dạng chuỗi và schema Section 2–5 vào `contracts/` và `api-spec.md`.
  - Xác nhận đúng tên field multipart: `/v1/extract` dùng `images` (lặp tối đa 3) và đặt `need_ocr=true` khi có ảnh để không bỏ sót STK trong ảnh (tránh chạy OCR lặp ở Pass 2), `/v1/check` dùng `image` (đơn); che dữ liệu cá nhân (`redacted_text`) trước khi gọi `/v1/analyze-ai`.
  - Xử lý `warnings` từ `/v1/extract`: phân biệt `"CRC-16"` (`QR_CRC_INVALID`) với `"Không đọc được QR"`, không kết luận `VERIFIED_OFFICIAL` khi gặp `"OCR chưa sẵn sàng"` hoặc `"CRC-16"`, và kiểm tra toàn bộ cặp QR còn dư trong `hasQrTextMismatch`.
- **Huy (`frontend/`)**:
  - Render `normalized_stk` nguyên chuỗi (giữ số `0` đầu), phân biệt chiến dịch `ACTIVE` vs `CLOSED`, tách biệt bằng chứng chữ/OCR và VietQR, hiển thị đầy đủ `warnings`.
- **Khang (`infra/`, `tests/e2e/`, QA)**:
  - Cấu hình biến môi trường từ `.env.example` ở gốc (bảo mật `DATABASE_URL`, `GEMINI_API_KEY`) và viết kiểm thử tích hợp/E2E dùng môi trường thử nghiệm riêng (không ghi vào dữ liệu thật trên Supabase).
