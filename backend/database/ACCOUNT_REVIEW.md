# DonateGuard VN · Duyệt đề nghị thêm tài khoản

## Gửi hồ sơ

Tại trang kiểm tra hoặc Kho chính thống, chọn **Đề nghị thêm tài khoản**. Chọn cá nhân hoặc tổ chức, nhập tổ chức công bố, chủ tài khoản, ngân hàng, số tài khoản VND và đường dẫn công bố cụ thể (hỗ trợ trang chủ, Facebook, báo chí; tự chuẩn hóa sang HTTPS). Một tài khoản cho mỗi lần gửi. Chỉ gửi nếu được quyền công khai. Không gửi thông tin cá nhân khác, tài khoản có thời hạn, ảnh, OTP, sao kê hay giấy tờ.

Với cá nhân, bài của tổ chức bảo trợ phải nêu rõ tên người nhận, ngân hàng, tài khoản và quyền nhận tiền thay tổ chức. Nếu được duyệt, chính tên cá nhân và số tài khoản sẽ hiển thị công khai dưới tổ chức đó. Chưa có trang tự tra cứu trạng thái hồ sơ. Yêu cầu giống hệt đang chờ được gộp.

## Lần đầu thiết lập

Dùng tài khoản quản trị PostgreSQL chạy `backend/database/account_requests.sql` sau `schema.sql`. Với Supabase đã cập nhật, người dùng web không chạy SQL. Bảng riêng `dg_review.requests` bật RLS và không cấp quyền công khai. Bản demo dùng quyền chủ DB trên máy của nhóm. Chỉ giao thông tin kết nối và quyền truy cập máy cho người được phép duyệt. Không chia sẻ tệp .env.

Website dùng GET /api/v1/account-requests/banks để tải ngân hàng và POST /api/v1/account-requests để gửi JSON. Trường bắt buộc gồm applicant_type (PERSONAL hoặc ORGANIZATION), organization_name, account_holder, bank_bin, account_number, source_url và publication_consent=true. Kết quả HTTP 202 luôn là PENDING với hồ sơ hợp lệ kể cả gửi lặp. Không có API web để xem hồ sơ riêng hay duyệt. Nếu tự đặt reverse proxy, cho phép đúng hai tuyến mới, giới hạn POST JSON 16 KiB và 20 lượt mỗi phút mỗi IP như máy demo.

## Dành cho người duyệt

1. Trên máy Long, bấm **Duyet tai khoan** trong Desktop / DonateGuard Demo. Trên máy khác có quyền quản trị, từ thư mục dự án chạy `.venv\Scripts\python.exe backend/database/review_accounts.py` với Python có Tk, psycopg và python-dotenv. Dùng DATABASE_URL riêng cho máy quản trị. Cửa sổ hiển thị tối đa 200 mục chờ cũ nhất. Chọn một dòng. Không chiếu cửa sổ này khi demo công khai.
2. Độc lập xác minh website và tư cách của tổ chức. Không mở địa chỉ lạ chỉ vì người gửi kê khai. Kiểm tra lại đường dẫn cụ thể, tên chủ, ngân hàng, STK đầy đủ, VND và phạm vi nhận thường xuyên. Xác minh cả quyền đại diện và đồng ý công khai qua kênh riêng của tổ chức. Người khai là tổ chức nhưng dùng tài khoản cá nhân phải gửi lại theo loại cá nhân. Không duyệt trường hợp chỉ có quyền nhận trong một chiến dịch.
3. Ghi mã thành viên và lý do kèm bằng chứng tối thiểu. Không lưu bí mật hay số tài khoản vào phần lý do. Có thể từ chối ngay với hai trường này hoặc để chờ nếu cần đối chiếu thêm.
4. Để duyệt, điền mã tổ chức đã có trong official_whitelists (hoặc tạo mã mới viết hoa, số, gạch dưới), tên miền độc lập không kèm https:// hay đường dẫn, mã BIN 6 chữ số và STK từ nguồn đã xác thực. Bảng dg_review.banks có mã BIN. Giữ nguyên số 0 đầu. Xác nhận quyền nhận thường xuyên và riêng với cá nhân phải xác nhận công bố bảo trợ. Bấm **Duyệt và niêm yết** rồi xác nhận.
5. Chỉ khi giao dịch thành công mới có bản ghi official_whitelists. Hồ sơ được đánh dấu APPROVED, lưu thời điểm, lý do, tên người duyệt và ID tài khoản. Khi từ chối chỉ ghi REJECTED trong khu vực nội bộ. Hồ sơ trùng tài khoản cũ, có báo cáo chưa xử lý hoặc thuộc chiến dịch cần kiểm tra riêng. Không ghi đè dữ liệu cũ.
6. Làm mới Kho chính thống để kiểm tra. Bộ đối chiếu tự nạp lại khoảng mỗi phút. Khi cần thu hồi, liên hệ quản trị DB rà soát cả danh mục và verified_campaigns. Ứng dụng này không tự sửa quyền cũ.

Tên người duyệt là thông tin khai báo nội bộ. Quyền thực tế dựa trên máy Windows và quyền cơ sở dữ liệu. Bản demo chưa có đăng nhập riêng từng kiểm duyệt viên. Hồ sơ được giữ trong DB riêng kể cả sau khi từ chối. Nhóm cần quy định hạn lưu, phân quyền và xóa dữ liệu theo chính sách của mình trước khi mở rộng vận hành.
