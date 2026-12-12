-- DonateGuard VN, reviewed 2026-12-13. Run after schema.sql. Append only.
-- The two sources below are the organizations' own bank transfer instructions.
-- Separate general donations, dedicated programs and local branches. No individual donors.
-- Nâng Bước Tuổi Thơ lists both VND and USD. Check the currency on the source page.
BEGIN;
CREATE TEMP TABLE dg_org_programs (
    code text PRIMARY KEY, org_id text, org_name text, holder text,
    title text, normalized_content text, source_url text
) ON COMMIT DROP;
INSERT INTO dg_org_programs VALUES
    ('AUTO_3979198AD79C', 'BONG_SEN', 'Quỹ Từ thiện Bông Sen', 'QUY TU THIEN BONG SEN', 'Đóng góp chung cho Quỹ Từ thiện Bông Sen', 'dong gop chung cho quy tu thien bong sen', 'https://quybongsen.org/huong-dan-dong-gop'),
    ('AUTO_91F2B628BA60', 'BONG_SEN', 'Quỹ Từ thiện Bông Sen', 'QUY TU THIEN BONG SEN', 'Quỹ Từ thiện Bông Sen – Phở Cho Mọi Người', 'quy tu thien bong sen pho cho moi nguoi', 'https://quybongsen.org/huong-dan-dong-gop'),
    ('AUTO_4C3C692E0668', 'BONG_SEN', 'Quỹ Từ thiện Bông Sen', 'QUY TU THIEN BONG SEN', 'Quỹ Từ thiện Bông Sen – Quán Nụ Cười 1, 2, 4, 6 và 9', 'quy tu thien bong sen quan nu cuoi 1 2 4 6 va 9 quan nu cuoi 1 quan nu cuoi 2 quan nu cuoi 4 quan nu cuoi 6 quan nu cuoi 9', 'https://quybongsen.org/huong-dan-dong-gop'),
    ('AUTO_C4FE4D39EB13', 'BONG_SEN', 'Quỹ Từ thiện Bông Sen', 'QUY TU THIEN BONG SEN', 'Quỹ Từ thiện Bông Sen – Hệ thống quán Yên Vui', 'quy tu thien bong sen he thong quan yen vui quan yen vui thanh khe da nang quan yen vui mai linh quang tri quan yen vui pleiku gia lai quan yen vui vinh nghe an quan yen vui ninh kieu can tho quan yen vui dong da ha noi quan yen vui long xuyen an giang quan yen vui nha trang khanh hoa quan yen vui ben ngu hue', 'https://quybongsen.org/huong-dan-dong-gop'),
    ('AUTO_7AC8CDC38B24', 'BONG_SEN', 'Quỹ Từ thiện Bông Sen', 'QUY TU THIEN BONG SEN', 'Quỹ Từ thiện Bông Sen – Nụ Cười 3 – Em Đến Trường', 'quy tu thien bong sen nu cuoi 3 em den truong', 'https://quybongsen.org/huong-dan-dong-gop'),
    ('AUTO_5F7E96CEF120', 'NANG_BUOC_TUOI_THO', 'Quỹ Từ Thiện Nâng Bước Tuổi Thơ', 'QUY TU THIEN NANG BUOC TUOI THO', 'Quỹ Từ Thiện Nâng Bước Tuổi Thơ – Góp một bàn tay cho nhiều cuộc đời nhỏ', 'quy tu thien nang buoc tuoi tho gop mot ban tay cho nhieu cuoc doi nho', 'https://nangbuoctuoitho.org/quyen-gop/');

CREATE TEMP TABLE dg_org_accounts (
    code text REFERENCES dg_org_programs(code), bin text, bank text, stk text,
    PRIMARY KEY (bin, stk)
) ON COMMIT DROP;
INSERT INTO dg_org_accounts VALUES
    ('AUTO_3979198AD79C', '970436', 'Vietcombank', '0371000481127'),
    ('AUTO_3979198AD79C', '970416', 'ACB', '508317'),
    ('AUTO_91F2B628BA60', '970436', 'Vietcombank', '0371000481131'),
    ('AUTO_4C3C692E0668', '970416', 'ACB', '508338'),
    ('AUTO_4C3C692E0668', '970416', 'ACB', '508368'),
    ('AUTO_4C3C692E0668', '970431', 'Eximbank', '221080689000074'),
    ('AUTO_4C3C692E0668', '970416', 'ACB', '508388'),
    ('AUTO_4C3C692E0668', '970431', 'Eximbank', '221080689000075'),
    ('AUTO_C4FE4D39EB13', '970431', 'Eximbank', '221080689000076'),
    ('AUTO_C4FE4D39EB13', '970431', 'Eximbank', '221080689000077'),
    ('AUTO_C4FE4D39EB13', '970431', 'Eximbank', '221080689000078'),
    ('AUTO_C4FE4D39EB13', '970431', 'Eximbank', '221080689000079'),
    ('AUTO_C4FE4D39EB13', '970431', 'Eximbank', '221080689000080'),
    ('AUTO_C4FE4D39EB13', '970431', 'Eximbank', '221080689000081'),
    ('AUTO_C4FE4D39EB13', '970431', 'Eximbank', '221080689000084'),
    ('AUTO_C4FE4D39EB13', '970431', 'Eximbank', '100046021'),
    ('AUTO_C4FE4D39EB13', '970431', 'Eximbank', '100242364'),
    ('AUTO_7AC8CDC38B24', '970431', 'Eximbank', '221080689000033'),
    ('AUTO_5F7E96CEF120', '970416', 'ACB', '4516681668'),
    ('AUTO_5F7E96CEF120', '970416', 'ACB', '5616681668');

INSERT INTO public.official_whitelists
    (organization_id, organization_name, bank_bin, bank_name, normalized_stk,
     account_holder, source_url, is_active)
SELECT p.org_id, p.org_name, a.bin, a.bank, a.stk, p.holder, p.source_url, true
FROM dg_org_programs p JOIN dg_org_accounts a USING (code)
ON CONFLICT (bank_bin, normalized_stk) DO NOTHING;

-- Do not attach an existing, disabled or differently owned account to a program.
DO $$
BEGIN
    IF EXISTS (
        SELECT 1 FROM dg_org_accounts a JOIN dg_org_programs p USING (code)
        LEFT JOIN public.official_whitelists w
          ON w.bank_bin = a.bin AND w.normalized_stk = a.stk
        WHERE w.is_active IS NOT TRUE OR w.organization_id IS DISTINCT FROM p.org_id
           OR w.account_holder IS DISTINCT FROM p.holder
    ) THEN
        RAISE EXCEPTION 'Account ownership or activation conflict. No changes applied.';
    END IF;
END $$;

INSERT INTO public.verified_campaigns
    (campaign_code, title, normalized_content, source_name, source_url, verified_accounts, status)
SELECT p.code, p.title, p.normalized_content, p.org_name, p.source_url,
       jsonb_agg(jsonb_build_object('bank_bin', a.bin, 'bank_name', a.bank,
           'normalized_stk', a.stk, 'account_holder', p.holder) ORDER BY a.bin, a.stk), 'ACTIVE'
FROM dg_org_programs p JOIN dg_org_accounts a USING (code)
GROUP BY p.code
ON CONFLICT (campaign_code) DO NOTHING;

DO $$
BEGIN
    IF EXISTS (
        SELECT 1 FROM dg_org_programs p
        LEFT JOIN public.verified_campaigns c ON c.campaign_code = p.code
        WHERE c.source_url IS DISTINCT FROM p.source_url OR c.title IS DISTINCT FROM p.title
           OR c.status IS DISTINCT FROM 'ACTIVE'
           OR jsonb_array_length(c.verified_accounts) <> (SELECT count(*) FROM dg_org_accounts a WHERE a.code = p.code)
           OR EXISTS (SELECT 1 FROM dg_org_accounts a WHERE a.code = p.code
               AND NOT c.verified_accounts @> jsonb_build_array(jsonb_build_object(
                   'bank_bin', a.bin, 'normalized_stk', a.stk, 'account_holder', p.holder)))
    ) THEN
        RAISE EXCEPTION 'Campaign conflict. No changes applied.';
    END IF;
END $$;
COMMIT;
