package com.donateguard.report;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.OffsetDateTime;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

@Entity
@Table(name = "reported_clones")
@EntityListeners(AuditingEntityListener.class)
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ReportedClone {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "bank_bin", length = 10)
    private String bankBin;

    @Column(name = "normalized_stk", nullable = false, length = 32)
    private String normalizedStk;

    @Column(name = "suspect_url", columnDefinition = "TEXT")
    private String suspectUrl;

    @Column(name = "reason", nullable = false, columnDefinition = "TEXT")
    private String reason;

    @Column(name = "reporter_ip_hash", nullable = false, length = 64)
    private String reporterIpHash;

    @Column(name = "matched_campaign_id")
    private Long matchedCampaignId;

    @Builder.Default
    @Column(name = "review_status", nullable = false, length = 32)
    private String reviewStatus = "PENDING_REVIEW";

    @CreatedDate
    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt;
}
