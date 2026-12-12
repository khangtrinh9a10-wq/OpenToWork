package com.donateguard.report;

import com.donateguard.report.ReportDto.CreateReportRequest;
import com.donateguard.report.ReportDto.ReportResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/reports")
@RequiredArgsConstructor
public class ReportController {

    private final ReportService reportService;

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ReportResponse create(
            @Valid @RequestBody CreateReportRequest request,
            HttpServletRequest httpRequest) {
        return reportService.createReport(request, httpRequest.getRemoteAddr());
    }
}
