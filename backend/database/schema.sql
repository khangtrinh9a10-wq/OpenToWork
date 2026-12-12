-- DonateGuard VN — PostgreSQL Schema (Supabase)
-- 4 core tables: official_whitelists, verified_campaigns, reported_clones, scan_audit_logs

CREATE TABLE IF NOT EXISTS official_whitelists (
    id                BIGSERIAL PRIMARY KEY,
    organization_id   VARCHAR(64)  NOT NULL,
    organization_name VARCHAR(255) NOT NULL,
    bank_bin          VARCHAR(10)  NOT NULL,
    bank_name         VARCHAR(100) NOT NULL,
    normalized_stk    VARCHAR(32)  NOT NULL,
    account_holder    VARCHAR(255) NOT NULL,
    source_url        TEXT         NOT NULL,
    verified_at       TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    is_active         BOOLEAN      NOT NULL DEFAULT TRUE,
    CONSTRAINT uq_official_whitelists_bank_stk UNIQUE (bank_bin, normalized_stk)
);

CREATE INDEX IF NOT EXISTS idx_official_whitelists_stk
    ON official_whitelists (normalized_stk)
    WHERE is_active = TRUE;

CREATE INDEX IF NOT EXISTS idx_official_whitelists_org
    ON official_whitelists (organization_id)
    WHERE is_active = TRUE;

CREATE TABLE IF NOT EXISTS verified_campaigns (
    id                 BIGSERIAL PRIMARY KEY,
    campaign_code      VARCHAR(64)  NOT NULL UNIQUE,
    title              VARCHAR(500) NOT NULL,
    normalized_content TEXT         NOT NULL,
    source_name        VARCHAR(150) NOT NULL,
    source_url         TEXT         NOT NULL,
    verified_accounts  JSONB        NOT NULL DEFAULT '[]'::jsonb,
    image_phashes      JSONB        NOT NULL DEFAULT '[]'::jsonb,
    image_dhashes      JSONB        NOT NULL DEFAULT '[]'::jsonb,
    verified_at        TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    status             VARCHAR(32)  NOT NULL DEFAULT 'ACTIVE',
    CONSTRAINT chk_verified_campaigns_status CHECK (status IN ('ACTIVE', 'CLOSED'))
);

CREATE INDEX IF NOT EXISTS idx_verified_campaigns_status
    ON verified_campaigns (status);

CREATE TABLE IF NOT EXISTS reported_clones (
    id                  BIGSERIAL PRIMARY KEY,
    bank_bin            VARCHAR(10),
    normalized_stk      VARCHAR(32) NOT NULL,
    suspect_url         TEXT,
    reason              TEXT        NOT NULL,
    reporter_ip_hash    VARCHAR(64) NOT NULL,
    matched_campaign_id BIGINT      REFERENCES verified_campaigns(id) ON DELETE SET NULL,
    review_status       VARCHAR(32) NOT NULL DEFAULT 'PENDING_REVIEW',
    created_at          TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_reported_clones_review_status
        CHECK (review_status IN ('PENDING_REVIEW', 'CONFIRMED_SCAM', 'REJECTED'))
);

CREATE INDEX IF NOT EXISTS idx_reported_clones_stk_status
    ON reported_clones (normalized_stk, review_status);

CREATE INDEX IF NOT EXISTS idx_reported_clones_stk_ip
    ON reported_clones (normalized_stk, reporter_ip_hash);

CREATE INDEX IF NOT EXISTS idx_reported_clones_matched_campaign
    ON reported_clones (matched_campaign_id)
    WHERE matched_campaign_id IS NOT NULL;

CREATE TABLE IF NOT EXISTS scan_audit_logs (
    id                    UUID        PRIMARY KEY,
    redacted_text_snippet TEXT,
    extracted_stks_masked JSONB       NOT NULL DEFAULT '[]'::jsonb,
    risk_status           VARCHAR(32) NOT NULL,
    flags                 JSONB       NOT NULL DEFAULT '[]'::jsonb,
    matched_campaign_id   BIGINT      REFERENCES verified_campaigns(id) ON DELETE SET NULL,
    ai_status             VARCHAR(32) NOT NULL,
    layer1_latency_ms     INTEGER     NOT NULL,
    total_latency_ms      INTEGER     NOT NULL,
    created_at            TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_scan_audit_logs_risk_status
        CHECK (risk_status IN (
            'HIGH_RISK_ACCOUNT_SWAP',
            'HIGH_RISK',
            'SUSPICIOUS',
            'UNVERIFIED',
            'VERIFIED_OFFICIAL'
        )),
    CONSTRAINT chk_scan_audit_logs_ai_status
        CHECK (ai_status IN (
            'SKIPPED_DETERMINISTIC_HIT',
            'COMPLETED',
            'DISABLED',
            'UNAVAILABLE'
        ))
);

CREATE INDEX IF NOT EXISTS idx_scan_audit_logs_created_at
    ON scan_audit_logs (created_at DESC);

CREATE INDEX IF NOT EXISTS idx_scan_audit_logs_matched_campaign
    ON scan_audit_logs (matched_campaign_id)
    WHERE matched_campaign_id IS NOT NULL;
