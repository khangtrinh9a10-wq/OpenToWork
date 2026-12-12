export interface ScanSample {
  id: string;
  label: string;
  scenario: string;
  text: string;
  qrRawPayload?: string;
}

/**
 * 4 bộ INPUT thật đối chiếu trực tiếp với kho dữ liệu chiến dịch chính thống.
 * Khi bấm chọn, ứng dụng gửi request thật tới POST /api/v1/scans/verify (không trả mock response).
 */
export const SCAN_SAMPLES: ScanSample[] = [
  {
    id: "account-swap",
    label: "Mẫu 1 · Nghi tráo STK",
    scenario: "Bài cứu trợ bão số 3 (Yagi) bị thay số tài khoản cá nhân",
    text: "Khẩn thiết kêu gọi ủng hộ đồng bào bị thiệt hại do cơn bão số 3 (Yagi) năm 2024 theo lời kêu gọi của Ban Cứu trợ Trung ương - Ủy ban Trung ương Mặt trận Tổ quốc Việt Nam. Mọi đóng góp xin chuyển nhanh về tài khoản MB Bank: 0987654321 - Nội dung: Ung ho bao so 3.",
  },
  {
    id: "hard-negative",
    label: "Mẫu 2 · Nhiều STK hợp lệ",
    scenario: "Cùng tổ chức MTTQ có nhiều tài khoản chính thống (Hard Negative)",
    text: "Thông báo cập nhật số tài khoản tiếp nhận ủng hộ đồng bào bị thiệt hại do cơn bão số 3 (Yagi) của Ban Vận động cứu trợ Trung ương - MTTQ Việt Nam: Vietcombank 0011001932418 hoặc BIDV 1200979797.",
  },
  {
    id: "verified-official",
    label: "Mẫu 3 · Chiến dịch chính thống",
    scenario: "Chương trình 65 năm nghĩa tình Việt Nam - Cuba (Hội Chữ thập đỏ)",
    text: "Hưởng ứng chương trình 65 năm nghĩa tình Việt Nam – Cuba do Hội Chữ thập đỏ Việt Nam phát động. Ủng hộ trực tiếp qua Ngân hàng Quân đội (MB Bank), số tài khoản 2022.",
  },
  {
    id: "out-of-db",
    label: "Mẫu 4 · Ngoài kho dữ liệu",
    scenario: "Bài kêu gọi cá nhân chưa có trong danh mục xác minh",
    text: "Xin nhờ cộng đồng hỗ trợ em Nguyễn Văn Hùng, sinh viên năm 2 tại Thủ Đức vừa gặp tai nạn giao thông cần chi phí phẫu thuật gấp. Mọi tấm lòng xin gửi về Techcombank 19038844221019, xin cảm ơn.",
  },
];
