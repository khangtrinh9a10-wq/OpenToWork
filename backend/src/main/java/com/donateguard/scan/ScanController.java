package com.donateguard.scan;

import com.donateguard.scan.ScanDto.ScanAuditLogResponse;
import com.donateguard.scan.ScanDto.ScanVerifyResponse;
import jakarta.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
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
            HttpServletRequest request,
            @RequestPart(name = "images", required = false) List<MultipartFile> images) {
        String text = request.getParameter("text");
        List<String> urls = mergeValues(
                request.getParameterValues("url"),
                request.getParameterValues("urls"));
        List<String> qrRawPayloads = mergeValues(
                request.getParameterValues("qr_raw_payload"),
                request.getParameterValues("qr_raw_payloads"));
        boolean enableAi = Boolean.parseBoolean(request.getParameter("enable_ai"));
        boolean explicitUrlSelection = Boolean.parseBoolean(request.getParameter("explicit_url_selection"));
        return policyEngineService.verifyMulti(
                text, urls, qrRawPayloads, images, enableAi, explicitUrlSelection);
    }

    @GetMapping("/{scan_id}")
    public ScanAuditLogResponse getAuditLog(@PathVariable("scan_id") UUID scanId) {
        return policyEngineService.getAuditLog(scanId);
    }

    private static List<String> mergeValues(String[] primary, String[] alias) {
        List<String> merged = new ArrayList<>();
        if (primary != null) {
            for (String v : primary) {
                if (v != null && !v.isBlank()) {
                    merged.add(v);
                }
            }
        }
        if (alias != null) {
            for (String v : alias) {
                if (v != null && !v.isBlank()) {
                    merged.add(v);
                }
            }
        }
        return merged;
    }
}
