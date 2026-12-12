-- Run once as the database owner, after schema.sql. No public review endpoint.
BEGIN;
CREATE SCHEMA IF NOT EXISTS dg_review;
REVOKE ALL ON SCHEMA dg_review FROM PUBLIC;

CREATE TABLE IF NOT EXISTS dg_review.banks (
    bin text PRIMARY KEY CHECK (bin ~ '^[0-9]{6}$'),
    name text NOT NULL UNIQUE
);
INSERT INTO dg_review.banks(bin,name) VALUES
    ('458761', 'HSBC'),
    ('546034', 'CAKE'),
    ('963388', 'Timo'),
    ('970400', 'Saigonbank'),
    ('970403', 'Sacombank'),
    ('970405', 'Agribank'),
    ('970406', 'DongABank'),
    ('970407', 'Techcombank'),
    ('970408', 'GPBank'),
    ('970409', 'BacABank'),
    ('970410', 'Standard Chartered'),
    ('970412', 'PVcomBank'),
    ('970414', 'OceanBank'),
    ('970415', 'VietinBank'),
    ('970416', 'ACB'),
    ('970418', 'BIDV'),
    ('970419', 'NCB'),
    ('970422', 'MB'),
    ('970423', 'TPBank'),
    ('970424', 'Shinhan Bank'),
    ('970425', 'ABBANK'),
    ('970426', 'MSB'),
    ('970427', 'VietABank'),
    ('970428', 'Nam A Bank'),
    ('970429', 'SCB'),
    ('970430', 'PGBank'),
    ('970431', 'Eximbank'),
    ('970432', 'VPBank'),
    ('970433', 'VietBank'),
    ('970434', 'Indovina Bank'),
    ('970436', 'Vietcombank'),
    ('970437', 'HDBank'),
    ('970438', 'BaoVietBank'),
    ('970439', 'PublicBank'),
    ('970440', 'SeABank'),
    ('970441', 'VIB'),
    ('970443', 'SHB'),
    ('970444', 'CBBank'),
    ('970446', 'Co-opBank'),
    ('970448', 'OCB'),
    ('970449', 'LPBank'),
    ('970452', 'KienLongBank'),
    ('970454', 'BVBank'),
    ('970457', 'Woori Bank'),
    ('970458', 'UOB')
ON CONFLICT (bin) DO NOTHING;

CREATE TABLE IF NOT EXISTS dg_review.requests (
    ticket uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    applicant_type text NOT NULL CHECK (applicant_type IN ('PERSONAL','ORGANIZATION')),
    organization_name text NOT NULL CHECK (length(btrim(organization_name)) BETWEEN 2 AND 180),
    account_holder text NOT NULL CHECK (length(btrim(account_holder)) BETWEEN 2 AND 150),
    bank_bin text NOT NULL REFERENCES dg_review.banks(bin),
    normalized_stk text NOT NULL CHECK (normalized_stk ~ '^[0-9]{4,19}$' AND normalized_stk !~ '^0+$'),
    source_url text NOT NULL CHECK (length(source_url)<=1000 AND source_url LIKE 'https://%'),
    publication_consent boolean NOT NULL CHECK (publication_consent),
    created_at timestamptz NOT NULL DEFAULT now(),
    status text NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING','APPROVED','REJECTED')),
    reviewed_at timestamptz,
    reviewer text,
    reason text,
    whitelist_id bigint REFERENCES public.official_whitelists(id),
    CHECK ((status='PENDING' AND reviewed_at IS NULL AND reviewer IS NULL AND reason IS NULL)
        OR (status<>'PENDING' AND reviewed_at IS NOT NULL AND reviewer IS NOT NULL
            AND length(btrim(reviewer)) BETWEEN 2 AND 60 AND reason IS NOT NULL AND length(btrim(reason)) BETWEEN 5 AND 500)),
    CHECK ((status='APPROVED')=(whitelist_id IS NOT NULL))
);
-- Only identical pending submissions are collapsed. A bogus submission must never
-- reserve a bank/account pair and block the legitimate owner.
CREATE UNIQUE INDEX IF NOT EXISTS dg_request_dedup ON dg_review.requests
    (bank_bin,normalized_stk,applicant_type,md5(organization_name),md5(account_holder),md5(source_url))
    WHERE status='PENDING';
CREATE INDEX IF NOT EXISTS dg_request_queue ON dg_review.requests(status,created_at);
ALTER TABLE dg_review.requests ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON ALL TABLES IN SCHEMA dg_review FROM PUBLIC;
DO $$
DECLARE role_name text;
BEGIN
    FOR role_name IN SELECT rolname FROM pg_roles WHERE rolname IN ('anon','authenticated','service_role') LOOP
        EXECUTE format('REVOKE ALL ON SCHEMA dg_review FROM %I',role_name);
        EXECUTE format('REVOKE ALL ON ALL TABLES IN SCHEMA dg_review FROM %I',role_name);
    END LOOP;
END $$;
COMMIT;
