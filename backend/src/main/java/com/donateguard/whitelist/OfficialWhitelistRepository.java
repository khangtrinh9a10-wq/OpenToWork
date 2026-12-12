package com.donateguard.whitelist;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface OfficialWhitelistRepository extends JpaRepository<OfficialWhitelist, Long> {

    List<OfficialWhitelist> findByIsActiveTrueOrderByOrganizationNameAsc();

    @Query("""
            SELECT w FROM OfficialWhitelist w
            WHERE w.isActive = true
              AND (LOWER(w.organizationName) LIKE LOWER(CONCAT('%', :q, '%'))
                OR LOWER(w.organizationId) LIKE LOWER(CONCAT('%', :q, '%'))
                OR LOWER(w.bankName) LIKE LOWER(CONCAT('%', :q, '%'))
                OR LOWER(w.accountHolder) LIKE LOWER(CONCAT('%', :q, '%'))
                OR w.normalizedStk LIKE CONCAT('%', :q, '%'))
            ORDER BY w.organizationName ASC
            """)
    List<OfficialWhitelist> searchActive(@Param("q") String q);
}
