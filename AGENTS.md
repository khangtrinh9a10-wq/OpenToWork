# DonateGuard VN — Quy ước làm việc nhóm

Áp dụng từ gốc repo OpenToWork. Mỗi agent làm việc thay cho một thành viên. **Chỉ ghi vào phần của người đang giao việc.**

## Quyền theo đường dẫn

| Chủ sở hữu | Phạm vi ghi | Trách nhiệm |
|---|---|---|
| **Long** *(Trưởng nhóm / AI Engineer)* | `ai/**`, `requirements.txt`, `requirements-dev.txt`, `CONTRACT.md`, và cập nhật khung gốc (`README.md`, `.gitignore`, `.env.example`, `AGENTS.md`) khi thống nhất cấu trúc nhóm | Python, FastAPI nội bộ, OCR 2 tầng, VietQR, trích STK, Hybrid Similarity (`multilingual-e5-small`), pHash/dHash, Gemini, truy xuất DB theo hợp đồng, thư viện dùng chung ở gốc và test của worker |
| **Huy** | `frontend/**`, `pitch/**` | Giao diện, PWA, nhập liệu, hiển thị bằng chứng và trình bày |
| **Hào** | `backend/**` gồm `backend/database/**`, `contracts/**`, `api-spec.md` | API ứng dụng, lấy bài từ link, điều phối worker, quyết định rủi ro, PostgreSQL và migration |
| **Khang** | `infra/**`, `.github/workflows/**`, `data/**`, `tools/**`, `tests/e2e/**`, phối hợp bảo trì `README.md`, `.gitignore`, `.env.example` ở gốc | Cấu hình triển khai, CI, dữ liệu dùng chung, kiểm thử tích hợp và hướng dẫn chạy |

Các đường dẫn tương đối tính từ gốc repo. Ví dụ `ai/data/` thuộc Long và `data/` ở gốc thuộc Khang. Các thư mục chưa tồn tại chỉ tạo khi nhiệm vụ thực sự cần đến. Tệp `AGENTS.md` ở gốc chỉ thay đổi khi trưởng nhóm hoặc cả nhóm yêu cầu cập nhật quy ước. Tệp chưa phân công mặc định chỉ đọc.

## Trước khi sửa

1. Xác định người đang giao việc từ phiên làm việc. Nếu chưa rõ, hỏi lại trước khi ghi. Không tự nhận thêm vai trò để sửa phần của đồng đội.
2. Đọc hướng dẫn trong thư mục liên quan ([ai/AGENTS.md](ai/AGENTS.md) cho Long), chạy `git status --short --branch` và kiểm tra những tệp dự định thay đổi. Bảo toàn thay đổi có sẵn.
3. Có thể đọc mã và hợp đồng API của đồng đội. Không đọc khóa, dữ liệu riêng hoặc tệp môi trường của họ. Không sửa, tạo, xóa, đổi tên, di chuyển, định dạng, sinh mã hay thay quyền trên tệp của người khác. Quy tắc này cũng áp dụng cho lockfile, migration, ảnh, test và kết quả sinh tự động.

## Phối hợp khi thay đổi liên module

- Hoàn thành phần thuộc quyền của mình. Nếu cần đồng đội sửa, ghi rõ người nhận, đường dẫn, thay đổi đề xuất, mẫu đầu vào/đầu ra đã ẩn dữ liệu riêng và cách kiểm thử. Không sửa hộ kể cả khi chỉ cần một dòng.
- Hợp đồng dữ liệu liên module được công bố tại [CONTRACT.md](CONTRACT.md) và chi tiết dịch vụ AI tại [ai/README.md](ai/README.md). Hào quản lý API công khai và đồng bộ `contracts/`. Trao đổi trước khi đổi trường, kiểu dữ liệu, trạng thái hoặc giới hạn tệp. Huy hiển thị đúng ý nghĩa từng trường. Khang kiểm tra toàn luồng bằng dữ liệu thử.
- Backend xử lý liên kết công khai và chuyển văn bản, ảnh hoặc chuỗi QR cho worker. Chỉ máy chủ giữ khóa dịch vụ. Không ghi dữ liệu bệnh án, ảnh riêng, toàn bộ số tài khoản của người dùng hoặc khóa vào log và fixture.
- So sánh cặp mã ngân hàng và STK dưới dạng chuỗi, giữ số 0 đầu. Một tổ chức có thể có nhiều tài khoản hợp lệ. Điểm giống chữ, CRC và gợi ý AI đều không đủ để kết luận lừa đảo hoặc bảo đảm an toàn.
- Tách bài đã thu thập khỏi quyền nhận tiền đã được duyệt. Nếu thiếu hồ sơ và không có tín hiệu mâu thuẫn, dùng `UNVERIFIED`. Hào chịu trách nhiệm cho quyết định cuối của ứng dụng.

## Chạy, kiểm thử và bàn giao

- Các thư viện Python dùng chung được quản lý tập trung tại [requirements.txt](requirements.txt) và [requirements-dev.txt](requirements-dev.txt) ở gốc repo; cấu hình môi trường mẫu tại [.env.example](.env.example) và tệp bí mật cục bộ đặt ở `.env` ở gốc (đã được `.gitignore` loại trừ).
- Long dùng Python trong môi trường ảo duy nhất ở thư mục gốc `.venv` (`OpenToWork/.venv`, cài từ `requirements-dev.txt`; nếu đứng trong `ai/`, gọi `..\.venv\Scripts\python.exe` trên Windows hoặc `../.venv/bin/python` trên macOS/Linux). Không tạo `ai/.venv`. Chạy `..\.venv\Scripts\python.exe -m pip check`, `..\.venv\Scripts\python.exe -m ruff check app tests scripts run.py ..\app.py`, `..\.venv\Scripts\python.exe -m unittest discover -s tests -v`, `..\.venv\Scripts\python.exe -m pytest -q` và `..\.venv\Scripts\python.exe run.py`.
- Huy chạy script của frontend theo lockfile tại `frontend/`. Hào dùng công cụ build của backend tại `backend/` và PostgreSQL thử nghiệm. Khang cấu hình runtime trực tiếp cho từng dịch vụ và chạy test tích hợp trong môi trường riêng.
- Giới hạn formatter, test và lệnh tạo tệp trong module sở hữu. Không dùng database thật để chạy test. Giữ tài liệu bàn giao cá nhân (`HANDOFF.md`), tệp `.env`, thư mục môi trường ảo, bộ nhớ đệm, ảnh người dùng và bí mật bên ngoài commit.
- Trước khi commit, xem `git status --short`, `git diff --stat` và `git diff --cached --name-only`. Stage từng đường dẫn cụ thể. Không dùng `git add .`, không hoàn tác thay đổi của đồng đội và không force-push.
- Báo chính xác nội dung đã thay đổi, kiểm thử đã chạy, giới hạn và đầu việc cần người khác tiếp nhận.
