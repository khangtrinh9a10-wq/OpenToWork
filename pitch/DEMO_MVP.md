# DonateGuard VN — Tài liệu Demo MVP & Số liệu Thực nghiệm

- **Ngày ghi nhận:** 13/12/2026
- **Trạng thái mã nguồn:** Bản gốc `cbf3b02` trên nhánh `master` cộng tập sửa lỗi MVP cục bộ chưa commit (không tự động commit/push).
- **Môi trường kiểm thử thực tế:**
  - Hệ điều hành: Windows 11 (AMD64)
  - Runtime: Python `3.12.10` (`.venv` duy nhất tại gốc repo), OpenJDK `25.0.5.1` (Temurin), Node.js `v24.19.0`, npm `11.17.0`
  - GPU đo đạc: NVIDIA GeForce RTX 3060 Laptop GPU (`6144 MiB` VRAM, driver `566.07`)
  - Cơ sở dữ liệu kiểm thử: PostgreSQL `17.12.0` cục bộ nạp seed demo chuẩn (`10` whitelist hoạt động, `4` chiến dịch gồm `3 ACTIVE` + `1 CLOSED`, `0` báo cáo cộng đồng) — **không sử dụng DB production**.
  - Chế độ mặc định: Không yêu cầu Docker, không yêu cầu GPU và **không yêu cầu `GEMINI_API_KEY`** (`enable_ai=false` mặc định).

---

## 1. Dàn bài 5 Slide Trình bày

> **Nguyên tắc hiển thị trên slide:** Chỉ sử dụng ví dụ tổng hợp hoặc dữ liệu đã che tên cá nhân, số tài khoản (STK), mã QR thanh toán thật, token và tham số theo dõi (`fbclid`, `utm_*`). Không dùng ảnh chụp giao diện giả để minh họa kết quả đã chạy.

| Slide | Nội dung trọng tâm | Minh chứng sử dụng trên slide |
|---|---|---|
| **1. Vấn đề** | Người dùng thường nhận cùng lúc **nhiều link kêu gọi** và **nhiều mã QR** (trong bài đăng, nhiều ảnh chụp màn hình hoặc quét camera tại điểm quyên góp), lẫn cả mã QR ví điện tử hoặc QR hỏng/không phải thanh toán. Cần biết tài khoản nào đã khớp hồ sơ và nguồn nào còn chưa xử lý trước khi quyết định. | Ví dụ tổng hợp đã che dữ liệu: 1 bài viết kèm mục tiêu `50.000.000 VNĐ`, hotline `090****123`, thẻ ngân hàng và 2 mã QR (1 VietQR ngân hàng + 1 QR ví điện tử / QR lỗi CRC) — hệ thống tách riêng từng nguồn và tuyệt đối không gắn nhãn xanh nếu còn QR chưa xử lý. |
| **2. Cách hệ thống đọc thông tin** | Kiến trúc 2 tầng hỗ trợ đa đầu vào: **Tối đa 3 URL + Tối đa 6 QR camera + Tối đa 3 ảnh** → **Backend Java** (kiểm tra SSRF, tước tracking, khử trùng lặp URL, bóc `thiennguyen.app` & `quyhyvong.com/ung-ho`, chính sách bao phủ `coverage` & PostgreSQL) → **AI Worker Python** (tách từng `qr_observation`, phân loại VietQR / Ví MoMo `971025` / URL / hỏng CRC, OCR 2 tầng, pHash/dHash, `multilingual-e5-small`) → *(Tùy chọn)* **Gemini** khi bật công tắc. | Sơ đồ luồng đa QR / đa URL + [CONTRACT.md](../CONTRACT.md), nhấn mạnh 100% luồng đọc link, giải mã QR, OCR, đối chiếu PostgreSQL và chặn xanh giả chạy độc lập khi tắt Gemini. |
| **3. Demo đa liên kết & đa QR** | Nhập **2 liên kết** (`thiennguyen.app` có tracking + `https://quyhyvong.com/ung-ho`), **2 mã QR** (quét nối tiếp bằng camera hoặc nhiều ảnh/nhiều QR trong 1 ảnh) và **1 nguồn chưa hỗ trợ** (QR chứa liên kết web thông thường hoặc QR ví điện tử). UI người dùng cuối hiện nhãn thuần tiếng Việt (**Chưa thể xác minh**), checklist từng URL cho phép bỏ chọn sạch, từng thẻ mã QR đã che định danh gốc và banner bao phủ (`Đã đọc 2 trang, 1 trang còn thiếu dữ liệu`). | Kết quả tổng hợp đã che thông tin (`Tên chủ TK: [ĐÃ CHE]`, `Ví MoMo (định danh đã che)`, `display_url` sạch): Quỹ Hy Vọng hiển thị *"7 QR trùng thông tin trên thẻ. 1 thẻ chưa có QR để đối chiếu."* (không báo nhầm mâu thuẫn) và giữ trạng thái **Chưa thể xác minh** vì còn nguồn thiếu/chưa đối chiếu được. |
| **4. Ca mâu thuẫn, ví MoMo & chiến dịch đã đóng** | Chạy đối chứng với dữ liệu tổng hợp: (a) Tráo STK trong QR hoặc giữa các nguồn → **Cảnh báo tráo số tài khoản** / **Rủi ro cao** (kể cả khi kèm URL lỗi/không hỗ trợ); (b) QR ví MoMo (`971025`, mã chữ-số tới `19` ký tự) tách riêng khỏi ngân hàng, hiện nhãn *"Tên đọc từ ảnh · chưa xác minh"*; (c) Chiến dịch đã kết thúc hiển thị banner cảnh báo rõ ràng kể cả khi gửi kèm nhiều URL không hỗ trợ; (d) QR hỏng mã kiểm tra báo **Đáng ngờ · Cần thận trọng**. | Bảng đối chứng tổng hợp (`0000000001` vs `0000000002`, định danh ví `M****9`), chỉ rõ cơ chế không rò tên từ OCR, payload hay ID gốc vào DB audit và nguyên tắc cô lập mâu thuẫn theo từng nguồn. |
| **5. Kết quả thực nghiệm & Giới hạn** | Tổng hợp **16 nhóm kiểm thử (`Q01–Q08`, `U01–U08`)**, các bản vá **P0/P1/P2** chốt ngày `13/12/2026`, unit/build/lint toàn repo, E2E Chrome + camera ảo + PostgreSQL `17.12.0`, độ trễ `p50`/`p95` trên CPU & RTX 3060, và nêu trung thực giới hạn hiện tại. *(Lưu ý: tỷ lệ pass test kỹ thuật **không** đồng nghĩa độ chính xác phát hiện lừa đảo ngoài thực tế.)* | Bảng số liệu thực nghiệm tại Mục 2 và danh sách giới hạn tại Mục 4 dưới đây. |

---

## 2. Số liệu Kiểm thử & Đo lường Thực tế

### 2.1. Kết quả các bộ kiểm thử đơn vị, build và tích hợp

| Hạng mục | Lệnh / Cách đo | Kết quả đo được | Ghi chú |
|---|---|---|---|
| **AI Worker (`ai/`)** — `pip check` & `ruff` | `..\.venv\Scripts\python.exe -m pip check` và `ruff check app tests scripts run.py ..\app.py` | **Đạt** (`0` lỗi dependency, `0` lỗi lint) | Kiểm tra cả [app.py](../app.py) |
| **AI Worker (`ai/`)** — `unittest` & `pytest` | `..\.venv\Scripts\python.exe -m pytest -q` (cùng bộ với `unittest`) | **110 passed, 1 skipped, 90 subtests passed** | Gồm [test_multi_qr_wallet.py](../ai/tests/test_multi_qr_wallet.py) (`Q01–Q05`); `test_real_image` cần `DG_TEST_IMAGE` riêng |
| **Backend (`backend/`)** — Maven test (H2) | `.\mvnw.cmd test` (JDK `25.0.5.1`) | **Trước sửa: 43/43 pass** → **Sau sửa P0/P1/P2: 49/49 pass** (`0` fail/error/skip) | Bổ sung test đỏ → xanh cho P0, Quỹ Hy Vọng thiếu 1 QR vs lệch QR, `CLOSED` đa URL, PII OCR/tên giả và đếm P2 |
| **Frontend (`frontend/`)** | `npm ci`, `npm run lint`, `npm run typecheck`, `npm test`, `npm run build` | **Đạt toàn bộ** (`7/7` test pass, `0` lỗi, **`0` warning ESLint**, build Production OK) | Đã loại bỏ nút `Kỹ thuật`, ngăn kéo debug và `4` nút mẫu thử khỏi UI người dùng; Việt hóa 100% nhãn |
| **Kiểm thử E2E P0/P1/P2 & 16 nhóm (`Q01–Q08`, `U01–U08`)** | Stack đầy đủ `:8000` (CUDA RTX 3060) + `:8080` + `:3000` + PG `17.12.0` | **Đạt toàn bộ** (`P0` giữ **Rủi ro cao** khi thêm `example.org` ở cả 2 thứ tự; Quỹ Hy Vọng live `7/7` QR khớp thẻ + `"7 QR trùng... 1 thẻ chưa có QR..."`; `CLOSED` đa URL; `2` QR hỏng CRC = `0` đích nhận; `2` lượt ví MoMo = `2` lượt / `1` đích) | Đọc live `https://quyhyvong.com/ung-ho` & `https://thiennguyen.app/donate-target/2119811529900609536` |
| **Giao diện Chrome thật (Desktop `1440x900` & Mobile `390x844`)** | Chromium thật trên `http://localhost:3000` + luồng camera ảo `.y4m` | **Đạt trọn bộ 6 kiểm tra UI** (không còn phần test/developer trên giao diện, nhãn `Chưa thể xác minh`/`Đã xác minh chính thức`/`Rủi ro cao`, camera nối tiếp A+B & xóa A chỉ gửi B, Mobile `390x844` `overflow=false`) | Đã xác minh trên Mobile `390x844` cả ca P0 và banner `Đã đọc 2 trang, 1 trang còn thiếu dữ liệu` |
| **Kiểm toán trường dữ liệu PG17 (`scan_audit_logs`)** | Truy vấn trực tiếp PostgreSQL `17.12.0` (`n=14` bản ghi sau bản vá cuối, có ảnh MoMo mang tên giả `TRAN MINH GIA LAP`) | **`0` bản ghi** chứa tên cá nhân giả từ OCR, định danh ví thô (`MOMO9A8B7C6D5E4F3G2`), payload VietQR gốc (`000201010212...`) hay STK đầy đủ trong `redacted_text_snippet` và `extracted_stks_masked` | Không lưu đoạn chữ OCR/cào trang vào `redacted_text_snippet`; phân bố `ai_status`: `DISABLED=7`, `SKIPPED_DETERMINISTIC_HIT=7` |
| **Cài đặt từ bản clone sạch** (`clean_clone_test`) | Copy mã nguồn sạch (không `.venv`, `node_modules`, `target`) + PostgreSQL `17.12.0` tạm, CPU, không key | **`--smoke` exit `0`** (`259.24 s`); **`--doctor` exit `0`** (`5.72 s`); **`app.py` UP** (`23.02 s`) | Chạy trước đợt hoàn thiện UI/P0-P2; đã kiểm chứng lại build & toàn bộ test sau sửa đổi cuối |

### 2.2. Độ trễ thực tế (`p50` / `p95`) theo thành phần và cỡ mẫu

| Luồng đo | Thiết bị / Điều kiện | Cỡ mẫu (`n`) | Cold (`ms`) | Warm `min` (`ms`) | Warm `p50` (`ms`) | Warm `p95` (`ms`) | VRAM đỉnh (`MiB`) | `fallback_count` |
|---|---|---|---|---|---|---|---|---|
| **Hỗn hợp đa-QR & MoMo OCR (`/v1/extract`, `cpu`)** | CPU (`CPUExecutionProvider`) — poster VCB, MoMo, lưới 2-QR | `30` | `545.6` | `174.3` | `419.5` | `451.2` | `0` | `0` |
| **Hỗn hợp đa-QR & MoMo OCR (`/v1/extract`, `cuda`)** | RTX 3060 Laptop — poster VCB, MoMo, lưới 2-QR | `30` | `662.8` | `164.9` | `299.5` | `323.3` | `651` | `0` |
| **Chuỗi 44 yêu cầu OCR/QR (`cuda`)** — có `H1–H7` QR thật | RTX 3060 Laptop (`det=1024 / rec=1536 MiB`, vòng 1 & 2 trên `/v1/extract` ấm) | `88` (`2` vòng) | — | — | `296` / `302` | `1255` / `1235.4` | — | `0` (`44/44` mỗi vòng, CUDA `44/44`) |
| **Chuỗi 44 yêu cầu OCR/QR (`cpu`)** — có `H1–H7` QR thật | CPU (`CPUExecutionProvider`) | `44` (`1` vòng) | `436.6` | — | `418.3` | `1979.2` | `0` | `0` (`44/44` HTTP 200, QR `14/14`) |
| **Thiện Nguyện trực tiếp** (`/api/v1/scans/verify`, gồm tải HTTPS) | CPU, không Gemini key | `1` cold + `4` warm | `579.9` | `228.0` | `256.5` | `326.2` | — | — |

> Liên kết kiểm thử liên quan trong repo: [ai/tests/test_multi_qr_wallet.py](../ai/tests/test_multi_qr_wallet.py), [ai/tests/test_mvp_final.py](../ai/tests/test_mvp_final.py), [backend MultiQrCoveragePolicyTest.java](../backend/src/test/java/com/donateguard/scan/MultiQrCoveragePolicyTest.java), [backend MultiUrlAndQuyHyVongTest.java](../backend/src/test/java/com/donateguard/url/MultiUrlAndQuyHyVongTest.java), [frontend multi-input.test.ts](../frontend/src/lib/multi-input.test.ts), [frontend ocr-parser.test.ts](../frontend/src/lib/ocr-parser.test.ts).

---

## 3. Kịch bản nói Demo trong 90 giây & Dự phòng Ngoại tuyến

### Kịch bản 90 giây (2 liên kết + 2 mã QR + 1 nguồn chưa hỗ trợ, dùng ví dụ tổng hợp/đã che)
- **0–15 giây:** *"Một bài kêu gọi ngoài đời thường có nhiều link kèm tham số theo dõi, nhiều mã QR trong ảnh hoặc tại điểm quyên góp, lẫn cả QR ví điện tử hoặc QR chứa link web thường. DonateGuard kiểm tra tất cả cùng lúc và tuyệt đối không gắn nhãn Đã xác minh chính thức nếu còn nguồn thiếu dữ liệu hoặc chưa đối chiếu được."*
- **15–40 giây (2 liên kết công khai):** Dán cùng lúc **2 URL công khai** (ví dụ link chiến dịch `thiennguyen.app/donate-target/<id>` kèm `fbclid`/`utm_*` và `https://quyhyvong.com/ung-ho`). Chỉ vào danh sách liên kết tự động tước tracking bên dưới ô nhập liệu và thử bỏ chọn 1 liên kết hoặc xóa trắng để chứng minh giao diện không giữ liên kết cũ.
- **40–65 giây (2 mã QR + 1 nguồn chưa hỗ trợ):** Bấm **"Quét QR bằng camera"** (hoặc tải ảnh chứa nhiều mã QR) để đưa vào **2 mã QR tổng hợp** — ví dụ 1 mã QR tài khoản ngân hàng trong danh mục và 1 mã QR **ví MoMo (`971025`)** đã che định danh ví — kèm **1 nguồn chưa hỗ trợ** là **mã QR chứa liên kết web thông thường** (cho kết quả **`Chưa thể xác minh`**). *(Lưu ý khi thuyết trình: phân biệt rõ QR liên kết web cho **`Chưa thể xác minh`** khác với ca đối chứng QR hỏng mã kiểm tra sẽ bật cảnh báo **`Đáng ngờ · Cần thận trọng`**).* Bấm **"Kiểm tra ngay"**.
- **65–82 giây (Giải thích banner bao phủ & Quỹ Hy Vọng):** Chỉ vào banner bao phủ hiển thị tách bạch **số lượt QR**, **số đích nhận duy nhất**, số nguồn chưa đối chiếu được và tổng hợp trang (`"Đã đọc 2 trang, 1 trang còn thiếu dữ liệu"`), cùng dòng tóm tắt trên Quỹ Hy Vọng (*"7 QR trùng thông tin trên thẻ. 1 thẻ chưa có QR để đối chiếu."* — không báo nhầm mâu thuẫn). Nhấn mạnh: dù có QR ngân hàng đã xác minh, kết luận chung vẫn là **`Chưa thể xác minh`** vì còn QR ví hoặc nguồn thiếu dữ liệu; tên cá nhân từ ảnh và định danh ví thô không bị lưu thô vào nhật ký kiểm tra.
- **82–90 giây (Chốt hạ ca đối chứng & giới hạn):** Có thể dán thêm văn bản đối chứng chiến dịch đã kết thúc tiếp nhận (giữ đúng cảnh báo kể cả khi kèm liên kết chưa hỗ trợ) hoặc tình huống lệch STK (**Rủi ro cao**); kết lại minh bạch về danh mục xác minh và phạm vi tên miền HTTPS.

### Phương án dự phòng khi mất mạng hoặc trang nguồn thay đổi cấu trúc
- Tuyệt đối **không** trình bày bản phát lại ngoại tuyến như một lượt quét trực tiếp từ Internet.
- Nếu hội trường mất Internet hoặc trang đích (`thiennguyen.app`, `quyhyvong.com`) gián đoạn:
  1. Dán trực tiếp **văn bản tổng hợp** và tải **bộ ảnh QR tổng hợp** đã chuẩn bị sẵn tại máy vào ô nhập liệu chính (chỉ cần AI Worker + Backend + PostgreSQL cục bộ, không cần Internet ngoài) để demo đủ 4 trạng thái bằng tiếng Việt: cảnh báo tráo STK, nhiều STK chính thống, chiến dịch đã kết thúc tiếp nhận, và **Chưa thể xác minh**.
  2. Nếu trình bày ca đối chiếu URL bằng bản chụp kết quả ngoại tuyến, gắn nhãn rõ **"Dữ liệu mô phỏng (ngoại tuyến)"** trên slide hoặc bản trình chiếu và nói rõ đây là dữ liệu thử nghiệm nội bộ.

---

## 4. Các giới hạn còn lại của MVP

1. **Phạm vi đọc URL công khai:** Chỉ hỗ trợ danh sách miền HTTPS được phê duyệt trong cấu hình Backend (`app.url-reader.allowed-page-hosts`) và không truy cập bài đăng yêu cầu đăng nhập, CAPTCHA, paywall hoặc trang render hoàn toàn bằng JavaScript phía client.
2. **Phạm vi kiểm chứng phần cứng/hệ điều hành & camera:** Đã kiểm thử thực tế trọn luồng trên Windows 11 x64 (`CUDA` RTX 3060 Laptop và `DG_DEVICE=cpu`) và luồng camera trên Chromium với luồng video tổng hợp `.y4m`; **chưa chạy thử trực tiếp trên máy vật lý Linux x86_64, macOS Apple Silicon, máy CPU không có GPU NVIDIA hoặc camera phần cứng điện thoại thật trong phòng tối/góc nghiêng**. Máy macOS Intel (`x86_64`, Python 3.12) không được hỗ trợ bởi pin `onnxruntime==1.26.0`.
3. **Danh mục đối chiếu & định danh ví:** Nhãn **`Đã xác minh chính thức`** phụ thuộc vào các tài khoản/chiến dịch đã được đội ngũ thẩm định nạp vào PostgreSQL; định danh ví điện tử (`MoMo 971025`) hiện được bóc tách, phân biệt với STK ngân hàng và che an toàn dưới dạng **`Chưa thể xác minh`** nếu chưa có hồ sơ chính thức gắn nhãn trong danh mục duyệt.
4. **Cài đặt bản clone sạch & công cụ phát triển:** Giao diện người dùng cuối đã ẩn toàn bộ bảng kỹ thuật, mã lỗi nội bộ và các nút mẫu thử; kiểm thử `clean_clone_test` (`--smoke`/`--doctor`/`app.py`) được chạy trước đợt tinh gọn UI/bản vá P0–P2 cuối, sau khi sửa đã chạy lại trọn bộ test đơn vị/tích hợp Backend (`49/49`), AI (`110` pass) và Frontend (`lint`, `typecheck`, `7/7`, `build`), đồng thời chưa thử nghiệm trực tiếp có `GEMINI_API_KEY` thật.
