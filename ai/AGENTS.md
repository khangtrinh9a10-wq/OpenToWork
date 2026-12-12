# AGENTS.md — Hướng dẫn cho AI Engineer (`ai/**`)

Tệp này bổ sung quy tắc làm việc chuyên biệt cho module `ai/` (thuộc **Long**), kế thừa toàn bộ quy ước nhóm trong [AGENTS.md gốc](../AGENTS.md).

## 1. Phạm vi và kỷ luật tệp

- **Chỉ ghi vào phạm vi được phân công**: Tuân thủ bảng quyền đường dẫn trong [AGENTS.md gốc](../AGENTS.md) (Long phụ trách `ai/**`, `requirements*.txt`, `CONTRACT.md` và điều phối các tệp gốc dùng chung; không tự ý sửa `backend/**` hay `frontend/**`).
- **Không commit bí mật hoặc dữ liệu riêng**:
  - Tuyệt đối không đưa `.env` (ở gốc hoặc `ai/.env`), khóa `GEMINI_API_KEY`, ảnh người dùng (`DG_TEST_IMAGE`), `.venv/` (ở gốc hoặc `ai/.venv/` cũ), `ai/data/articles.sqlite3` hoặc `HANDOFF.md` lên Git.
  - Trước mỗi lần commit, kiểm tra `git status --short`, `git diff --cached --name-only` và xác nhận `git check-ignore -v .env`.

## 2. Bất biến kỹ thuật của DonateGuard AI

1. **STK và mã ngân hàng luôn là chuỗi**: Giữ nguyên số `0` ở đầu (ví dụ `"0011007300602"`). Một tổ chức có thể có nhiều tài khoản hợp lệ.
2. **QR và OCR là hai bằng chứng độc lập**: Không bao giờ thay thế kết quả giải mã QR (`zxing-cpp` + CRC-16 + TLV) bằng văn bản OCR (`tesserocr`).
3. **AI không tự nâng cấp kết luận**: `assistant.py` chỉ chạy cho ca `UNVERIFIED` khi `use_ai=true`, phải qua `redact()` trước khi gửi ra ngoài, và mọi đầu ra từ Gemini đều phải qua `Advice` Pydantic schema (không nhận số tài khoản hay URL tự sinh từ model).
4. **Không tự động đánh giá an toàn/lừa đảo**: Điểm `similarity` (`word_pair_v1`), CRC hợp lệ và gợi ý Gemini đều không đủ để kết luận lừa đảo hoặc bảo đảm an toàn.
5. **Không phá vỡ hợp đồng API & DB**: Mọi thay đổi schema đầu vào/đầu ra ở `ai/app/main.py` hoặc truy xuất Supabase dùng chung (`official_whitelists`, `verified_campaigns`) phải tuân thủ [CONTRACT.md](../CONTRACT.md) — AI Worker đọc theo cặp chuỗi `(bank_bin, normalized_stk)`, chỉ được phép `INSERT ... ON CONFLICT DO NOTHING` vào `verified_campaigns`/`official_whitelists` khi đã xác minh khớp chính xác tài khoản trên domain HTTPS chính thống allowlist, và tuyệt đối không dùng DB thật trong unit test.

## 3. Bộ Skills khuyến nghị khi code trong `ai/`

Sử dụng các Global Skills đã cài sẵn (tự động điều phối qua `/intelligent-skill-router`) theo từng giai đoạn:

| Giai đoạn | Skill chính | Khi nào dùng trong `ai/` |
|---|---|---|
| **Điều phối & Lập kế hoạch** | `intelligent-skill-router`, `brainstorming`, `writing-plans`, `executing-plans`, `checkpoint-resume` | Phân tách task nhiều bước (thêm model, sửa pipeline OCR/QR, nâng cấp API), thiết kế kiến trúc trước khi code. |
| **Chất lượng mã Python** | `python-code-style`, `python-anti-patterns`, `code-review-excellence`, main skill `ponytail` | Viết code Python sạch, tránh anti-pattern, giữ hàm ngắn, không lặp logic, review diff trước khi hoàn tất. |
| **Hiệu năng & Bộ nhớ** | `python-performance-optimization`, `memory-optimization` | Tối ưu tốc độ xử lý ảnh Pillow / `tesserocr` / `zxing-cpp`, tránh phình RAM với ảnh gần ngưỡng 16 MP. |
| **Kiểm thử & Gỡ lỗi** | `test-driven-development`, `python-testing-patterns`, `systematic-debugging` | Viết test `unittest`/`pytest` với fixture tổng hợp & mock `httpx.post` trước khi sửa bug nhận diện STK/QR/OCR. |
| **Đánh giá & Thí nghiệm AI** | `experiment-design`, `scientific-writing`, `professional-report-writer` | Thiết kế thí nghiệm đo độ chính xác OCR/similarity, tách tập chỉnh ngưỡng và tập đánh giá, viết báo cáo kỹ thuật. |
| **Bảo mật & Nghiệm thu** | `security-requirement-extraction`, `threat-mitigation-mapping`, `verification-before-completion`, `qa-gate` | Kiểm tra che dữ liệu cá nhân (`redact`), rà soát SSRF/timeout/limit và bắt buộc chạy đủ test/lint trước khi báo xong. |

## 4. Lệnh kiểm tra chuẩn trước khi bàn giao

Môi trường Python duy nhất của dự án nằm ở thư mục gốc `D:\OpenToWork\.venv` (không tạo hoặc dùng `ai/.venv`). Chạy từ thư mục `D:\OpenToWork\ai`:

```powershell
..\.venv\Scripts\python.exe -m pip check
..\.venv\Scripts\python.exe -m ruff check app tests scripts run.py ..\app.py
..\.venv\Scripts\python.exe -m unittest discover -s tests -v
..\.venv\Scripts\python.exe -m pytest -q
```

Chạy server cục bộ hoặc kiểm tra môi trường từ gốc repo `D:\OpenToWork` (nhớ **tắt tiến trình chạy thử ngay sau khi kiểm tra xong** để không để sót server chạy ngầm):

```powershell
# Kiểm tra thiết bị GPU/CPU, ORT providers và môi trường (không in secret)
python app.py --doctor

# Chạy riêng AI Worker ở port 8000 (từ ai/)
..\.venv\Scripts\python.exe run.py
```
