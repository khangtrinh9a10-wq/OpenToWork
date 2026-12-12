package com.donateguard.campaign;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface VerifiedCampaignRepository extends JpaRepository<VerifiedCampaign, Long> {

    List<VerifiedCampaign> findAllByOrderByVerifiedAtDesc();

    @Query("""
            SELECT c FROM VerifiedCampaign c
            WHERE LOWER(c.campaignCode) LIKE LOWER(CONCAT('%', :q, '%'))
               OR LOWER(c.title) LIKE LOWER(CONCAT('%', :q, '%'))
               OR LOWER(c.sourceName) LIKE LOWER(CONCAT('%', :q, '%'))
            ORDER BY c.verifiedAt DESC
            """)
    List<VerifiedCampaign> search(@Param("q") String q);

    @Query(value = """
            SELECT id, campaign_code, title, normalized_content, source_name, source_url,
                   status, verified_at, image_phashes, image_dhashes
            FROM verified_campaigns
            """, nativeQuery = true)
    List<Object[]> findCacheRows();
}
