package com.donateguard.scan;

import com.donateguard.scan.ScanDto.ScanAuditLogResponse;
import com.donateguard.scan.ScanDto.ScanVerifyResponse;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/scans")
@RequiredArgsConstructor
public class ScanController {

    private final PolicyEngineService policyEngineService;

    @PostMapping(value = "/verify", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ScanVerifyResponse verify(
            @RequestParam(name = "text", required = false) String text,
            @RequestParam(name = "qr_raw_payload", required = false) String qrRawPayload,
            @RequestPart(name = "images", required = false) List<MultipartFile> images,
            @RequestParam(name = "enable_ai", defaultValue = "true") boolean enableAi) {
        return policyEngineService.verify(text, qrRawPayload, images, enableAi);
    }

    @GetMapping("/{scan_id}")
    public ScanAuditLogResponse getAuditLog(@PathVariable("scan_id") UUID scanId) {
        return policyEngineService.getAuditLog(scanId);
    }
}
