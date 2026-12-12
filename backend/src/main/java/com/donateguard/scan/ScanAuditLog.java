package com.donateguard.scan;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

@Entity
@Table(name = "scan_audit_logs")
@EntityListeners(AuditingEntityListener.class)
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ScanAuditLog {

    @Id
    @Column(name = "id", nullable = false)
    private UUID id;

    @Column(name = "redacted_text_snippet", columnDefinition = "TEXT")
    private String redactedTextSnippet;

    @Builder.Default
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "extracted_stks_masked", nullable = false, columnDefinition = "jsonb")
    private List<String> extractedStksMasked = new ArrayList<>();

    @Column(name = "risk_status", nullable = false, length = 32)
    private String riskStatus;

    @Builder.Default
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "flags", nullable = false, columnDefinition = "jsonb")
    private List<String> flags = new ArrayList<>();

    @Column(name = "matched_campaign_id")
    private Long matchedCampaignId;

    @Column(name = "ai_status", nullable = false, length = 32)
    private String aiStatus;

    @Column(name = "layer1_latency_ms", nullable = false)
    private Integer layer1LatencyMs;

    @Column(name = "total_latency_ms", nullable = false)
    private Integer totalLatencyMs;

    @CreatedDate
    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt;
}
