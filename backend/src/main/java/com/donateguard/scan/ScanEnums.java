package com.donateguard.scan;

public final class ScanEnums {

    private ScanEnums() {}

    public enum RiskStatus {
        HIGH_RISK_ACCOUNT_SWAP,
        HIGH_RISK,
        SUSPICIOUS,
        UNVERIFIED,
        VERIFIED_OFFICIAL
    }

    public enum AiStatus {
        SKIPPED_DETERMINISTIC_HIT,
        COMPLETED,
        DISABLED,
        UNAVAILABLE
    }

    public enum FlagCode {
        ACCOUNT_SWAP_DETECTED,
        QR_TEXT_ACCOUNT_MISMATCH,
        QR_CRC_INVALID,
        ORG_IMPERSONATION,
        CONFIRMED_SCAM_STK,
        IMAGE_MATCH_ONLY,
        COMMUNITY_FLAGGED,
        AI_CONTEXT_CONTRADICTION,
        OCR_FALLBACK_USED,
        CAMPAIGN_CLOSED
    }
}
