package com.donateguard.scan;

import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ScanAuditLogRepository extends JpaRepository<ScanAuditLog, UUID> {}
