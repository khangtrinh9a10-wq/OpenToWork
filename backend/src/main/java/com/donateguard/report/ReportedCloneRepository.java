package com.donateguard.report;

import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ReportedCloneRepository extends JpaRepository<ReportedClone, Long> {

    List<ReportedClone> findByNormalizedStkInAndReviewStatus(Collection<String> stks, String reviewStatus);

    @Query("""
            SELECT COUNT(DISTINCT r.reporterIpHash)
            FROM ReportedClone r
            WHERE r.normalizedStk = :stk
              AND r.reviewStatus <> 'REJECTED'
            """)
    long countDistinctReportersByStk(@Param("stk") String normalizedStk);
}
