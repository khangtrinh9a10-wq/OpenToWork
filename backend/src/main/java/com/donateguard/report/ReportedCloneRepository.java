package com.donateguard.report;

import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ReportedCloneRepository extends JpaRepository<ReportedClone, Long> {

    List<ReportedClone> findByNormalizedStkInAndReviewStatus(Collection<String> stks, String reviewStatus);

    @Query("""
            SELECT r.normalizedStk
            FROM ReportedClone r
            WHERE r.normalizedStk IN :stks
              AND r.reviewStatus <> 'REJECTED'
            GROUP BY r.normalizedStk
            HAVING COUNT(DISTINCT r.reporterIpHash) >= :threshold
            """)
    List<String> findCommunityFlaggedStks(
            @Param("stks") Collection<String> stks,
            @Param("threshold") long threshold);
}
