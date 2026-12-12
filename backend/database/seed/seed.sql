-- DonateGuard VN — Initial Verified Seed Data
-- Idempotent seed based on verified Vietnamese public charity accounts

INSERT INTO official_whitelists (
    organization_id, organization_name, bank_bin, bank_name,
    normalized_stk, account_holder, source_url, verified_at, is_active
) VALUES
    ('MTTQ_VN', 'Ủy ban Trung ương MTTQ Việt Nam', '970436', 'Vietcombank',
     '0011001932418', 'MAT TRAN TO QUOC VIET NAM - BAN CUU TRO TRUNG UONG',
     'https://m.mattran.org.vn/hoat-dong/thong-tin-cap-nhat-so-tai-khoan-tiep-nhan-ung-ho-dong-bao-bi-thiet-hai-do-con-bao-so-3-gay-ra-cua-ban-cuu-tro-trung-uong-56939.html',
     '2026-12-12T00:00:00Z', TRUE),
    ('MTTQ_VN', 'Ủy ban Trung ương MTTQ Việt Nam', '970418', 'BIDV',
     '1200979797', 'MAT TRAN TO QUOC VIET NAM - BAN CUU TRO TRUNG UONG',
     'https://m.mattran.org.vn/hoat-dong/thong-tin-cap-nhat-so-tai-khoan-tiep-nhan-ung-ho-dong-bao-bi-thiet-hai-do-con-bao-so-3-gay-ra-cua-ban-cuu-tro-trung-uong-56939.html',
     '2026-12-12T00:00:00Z', TRUE),
    ('MTTQ_VN', 'Ủy ban Trung ương MTTQ Việt Nam', '970415', 'VietinBank',
     '111602391111', 'MAT TRAN TO QUOC VIET NAM - BAN CUU TRO TRUNG UONG',
     'https://m.mattran.org.vn/hoat-dong/thong-tin-cap-nhat-so-tai-khoan-tiep-nhan-ung-ho-dong-bao-bi-thiet-hai-do-con-bao-so-3-gay-ra-cua-ban-cuu-tro-trung-uong-56939.html',
     '2026-12-12T00:00:00Z', TRUE),
    ('REDCROSS_VN', 'Hội Chữ thập đỏ Việt Nam', '970422', 'MB Bank',
     '2022', 'HOI CHU THAP DO VIET NAM',
     'https://redcross.org.vn/hon-1253-ty-dong-ung-ho-nhan-dan-cuba.html',
     '2026-12-12T00:00:00Z', TRUE),
    ('REDCROSS_VN', 'Hội Chữ thập đỏ Việt Nam', '970405', 'Agribank',
     '1240202005348', 'TRUNG UONG HOI CHU THAP DO VIET NAM',
     'https://redcross.org.vn/hoi-chu-thap-do-viet-nam-trao-tang-200-000-usd-ho-tro-nguoi-dan-tho-nhi-ky-va-xy-ri-va-tiep-nhan-ung-ho-dot-2.html',
     '2026-12-12T00:00:00Z', TRUE),
    ('HOPE_VN', 'Quỹ Hy vọng', '970436', 'Vietcombank',
     '0011007300602', 'QUY HY VONG',
     'https://quyhyvong.com/ung-ho',
     '2026-12-12T00:00:00Z', TRUE),
    ('HOPE_VN', 'Quỹ Hy vọng', '970423', 'TPBank',
     '73007300602', 'QUY HY VONG',
     'https://quyhyvong.com/ung-ho',
     '2026-12-12T00:00:00Z', TRUE),
    ('HOPE_VN', 'Quỹ Hy vọng', '970422', 'MB Bank',
     '1304', 'QUY HY VONG',
     'https://quyhyvong.com/ung-ho',
     '2026-12-12T00:00:00Z', TRUE),
    ('SAIGON_CHILDREN', 'Saigon Children''s Charity CIO', '970441', 'VIB',
     '601704060507595', 'SAIGON CHILDRENS CHARITY CIO',
     'https://banktransfer.saigonchildren.com/transfer',
     '2026-12-12T00:00:00Z', TRUE),
    ('UNICEF_VN', 'UNICEF Việt Nam', '970410', 'Standard Chartered',
     '90154278802', 'UNICEF VIET NAM',
     'https://www.unicef.org/vietnam/vi/unicef-ho-tro-khan-cap-bao-yagi-viet-nam',
     '2026-12-12T00:00:00Z', TRUE)
ON CONFLICT (bank_bin, normalized_stk) DO NOTHING;

INSERT INTO verified_campaigns (
    campaign_code, title, normalized_content, source_name, source_url,
    verified_accounts, image_phashes, image_dhashes, verified_at, status
) VALUES
    (
        'CAMP_2026_001',
        'Cứu trợ đồng bào bị thiệt hại do cơn bão số 3 (Yagi)',
        'uy ban trung uong mat tran to quoc viet nam ban van dong cuu tro trung uong keu goi ung ho dong bao bi thiet hai do con bao so 3 yagi gay ra moi dong gop xin chuyen ve tai khoan chinh thuc tai vietcombank bidv vietinbank',
        'Ủy ban Trung ương MTTQ Việt Nam',
        'https://m.mattran.org.vn/hoat-dong/thong-tin-cap-nhat-so-tai-khoan-tiep-nhan-ung-ho-dong-bao-bi-thiet-hai-do-con-bao-so-3-gay-ra-cua-ban-cuu-tro-trung-uong-56939.html',
        '[
          {"bank_bin":"970436","bank_name":"Vietcombank","normalized_stk":"0011001932418","account_holder":"MAT TRAN TO QUOC VIET NAM - BAN CUU TRO TRUNG UONG"},
          {"bank_bin":"970418","bank_name":"BIDV","normalized_stk":"1200979797","account_holder":"MAT TRAN TO QUOC VIET NAM - BAN CUU TRO TRUNG UONG"},
          {"bank_bin":"970415","bank_name":"VietinBank","normalized_stk":"111602391111","account_holder":"MAT TRAN TO QUOC VIET NAM - BAN CUU TRO TRUNG UONG"}
        ]'::jsonb,
        '[]'::jsonb, '[]'::jsonb, '2026-12-12T00:00:00Z', 'ACTIVE'
    ),
    (
        'CAMP_2026_002',
        '65 năm nghĩa tình Việt Nam – Cuba (Hội Chữ thập đỏ Việt Nam)',
        'hoi chu thap do viet nam phat dong chuong trinh van dong ung ho nhan dan cuba nhan ky niem 65 nam nghia tinh viet nam cuba tiep nhan dong gop qua tai khoan thien nguyen 2022 tai ngan hang quan doi mb bank',
        'Hội Chữ thập đỏ Việt Nam',
        'https://redcross.org.vn/hon-1253-ty-dong-ung-ho-nhan-dan-cuba.html',
        '[
          {"bank_bin":"970422","bank_name":"MB Bank","normalized_stk":"2022","account_holder":"HOI CHU THAP DO VIET NAM"}
        ]'::jsonb,
        '[]'::jsonb, '[]'::jsonb, '2026-12-12T00:00:00Z', 'CLOSED'
    ),
    (
        'CAMP_2026_003',
        'Quỹ cả nước chung tay xóa nhà tạm, nhà dột nát cho hộ nghèo',
        'quy ca nuoc chung tay xoa nha tam nha dot nat cho ho ngheo ho can ngheo do bo tai chinh va bao dien tu chinh phu cong khai tai khoan tiep nhan ung ho tai bidv vietcombank vietinbank agribank',
        'Báo Điện tử Chính phủ',
        'https://baochinhphu.vn/thong-tin-tai-khoan-tiep-nhan-ung-ho-quy-ca-nuoc-chung-tay-xoa-nha-tam-nha-dot-nat-cho-ho-ngheo-ho-can-ngheo-102240916171711537.htm',
        '[
          {"bank_bin":"970418","bank_name":"BIDV","normalized_stk":"9990016666","account_holder":"QUY XOA NHA TAM NHA DOT NAT"},
          {"bank_bin":"970436","bank_name":"Vietcombank","normalized_stk":"1110005678","account_holder":"QUY XOA NHA TAM NHA DOT NAT"},
          {"bank_bin":"970415","bank_name":"VietinBank","normalized_stk":"119113888888","account_holder":"QUY XOA NHA TAM NHA DOT NAT"},
          {"bank_bin":"970405","bank_name":"Agribank","normalized_stk":"1260202023759","account_holder":"QUY XOA NHA TAM NHA DOT NAT"}
        ]'::jsonb,
        '[]'::jsonb, '[]'::jsonb, '2026-12-12T00:00:00Z', 'ACTIVE'
    ),
    (
        'CAMP_2026_004',
        'Quỹ Hy vọng — Chương trình Ánh sáng học đường',
        'quy hy vong hope foundation keu goi cong dong chung tay dong gop cho chuong trinh anh sang hoc duong xay truong xay cau cho tre em vung cao chuyen khoan ung ho vao tai khoan chinh thuc cua quy hy vong',
        'Quỹ Hy vọng',
        'https://quyhyvong.com/ung-ho',
        '[
          {"bank_bin":"970436","bank_name":"Vietcombank","normalized_stk":"0011007300602","account_holder":"QUY HY VONG"},
          {"bank_bin":"970423","bank_name":"TPBank","normalized_stk":"73007300602","account_holder":"QUY HY VONG"},
          {"bank_bin":"970407","bank_name":"Techcombank","normalized_stk":"19132103682686","account_holder":"QUY HY VONG"},
          {"bank_bin":"970403","bank_name":"Sacombank","normalized_stk":"020058823385","account_holder":"QUY HY VONG"},
          {"bank_bin":"970422","bank_name":"MB Bank","normalized_stk":"1304","account_holder":"QUY HY VONG"},
          {"bank_bin":"970418","bank_name":"BIDV","normalized_stk":"4278680868","account_holder":"QUY HY VONG"},
          {"bank_bin":"970405","bank_name":"Agribank","normalized_stk":"1500201104186","account_holder":"QUY HY VONG"}
        ]'::jsonb,
        '[]'::jsonb, '[]'::jsonb, '2026-12-12T00:00:00Z', 'ACTIVE'
    )
ON CONFLICT (campaign_code) DO NOTHING;
