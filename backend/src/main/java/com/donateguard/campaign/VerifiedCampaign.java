package com.donateguard.campaign;

import com.donateguard.campaign.CampaignDto.VerifiedAccountJson;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "verified_campaigns")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class VerifiedCampaign {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "campaign_code", nullable = false, unique = true, length = 64)
    private String campaignCode;

    @Column(name = "title", nullable = false, length = 500)
    private String title;

    @Column(name = "normalized_content", nullable = false, columnDefinition = "TEXT")
    private String normalizedContent;

    @Column(name = "source_name", nullable = false, length = 150)
    private String sourceName;

    @Column(name = "source_url", nullable = false, columnDefinition = "TEXT")
    private String sourceUrl;

    @Builder.Default
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "verified_accounts", nullable = false, columnDefinition = "jsonb")
    private List<VerifiedAccountJson> verifiedAccounts = new ArrayList<>();

    @Builder.Default
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "image_phashes", nullable = false, columnDefinition = "jsonb")
    private List<String> imagePhashes = new ArrayList<>();

    @Builder.Default
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "image_dhashes", nullable = false, columnDefinition = "jsonb")
    private List<String> imageDhashes = new ArrayList<>();

    @Column(name = "verified_at", nullable = false)
    private OffsetDateTime verifiedAt;

    @Builder.Default
    @Column(name = "status", nullable = false, length = 32)
    private String status = "ACTIVE";
}
