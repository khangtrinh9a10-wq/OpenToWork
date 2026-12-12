package com.donateguard.scan;

import com.donateguard.common.exception.AppException;
import com.donateguard.scan.ScanEnums.AiStatus;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.io.IOException;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.multipart.MultipartFile;

@Slf4j
@Component
@RequiredArgsConstructor
public class AiWorkerClient {

    private final RestClient aiWorkerRestClient;

    public record QrResultDto(
            String rawPayload,
            Boolean crcValid,
            String bankBin,
            String bankName,
            String normalizedStk,
            String serviceCode,
            String amount) {}

    public record TextStkDto(
            String bankBin,
            String bankName,
            String normalizedStk) {}

    public record ImageHashDto(
            Integer fileIndex,
            String phashHex,
            String dhashHex) {}

    public record ExtractResponse(
            List<QrResultDto> qrResults,
            List<TextStkDto> textStks,
            List<TextStkDto> typedStks,
            List<TextStkDto> ocrStks,
            String normalizedText,
            @JsonProperty("word_2grams") List<String> word2grams,
            List<ImageHashDto> imageHashes,
            String ocrExtractedText,
            List<String> warnings) {

        public ExtractResponse(
                List<QrResultDto> qrResults,
                List<TextStkDto> textStks,
                String normalizedText,
                List<String> word2grams,
                List<ImageHashDto> imageHashes,
                String ocrExtractedText,
                List<String> warnings) {
            this(qrResults, textStks, null, null, normalizedText, word2grams, imageHashes, ocrExtractedText, warnings);
        }

        public List<QrResultDto> safeQrResults() {
            return qrResults != null ? qrResults : List.of();
        }

        public List<TextStkDto> safeTextStks() {
            return textStks != null ? textStks : List.of();
        }

        public List<TextStkDto> safeTypedStks() {
            return typedStks != null ? typedStks : List.of();
        }

        public List<TextStkDto> safeOcrStks() {
            return ocrStks != null ? ocrStks : List.of();
        }

        public List<String> safeWord2grams() {
            return word2grams != null ? word2grams : List.of();
        }

        public List<ImageHashDto> safeImageHashes() {
            return imageHashes != null ? imageHashes : List.of();
        }

        public List<String> safeWarnings() {
            return warnings != null ? warnings : List.of();
        }
    }

    // Compatible with both contract spec and Long's current ai/app/main.py payload
    public record WorkerAiDetails(String status, List<String> checks, List<Object> links) {}

    public record AnalyzeAiResponse(
            String aiStatus,
            String ocrExtractedText,
            Boolean hasContextContradiction,
            String contradictionReasoning,
            WorkerAiDetails ai) {

        public AiStatus resolvedStatus() {
            if ("COMPLETED".equalsIgnoreCase(aiStatus) || "OK".equalsIgnoreCase(aiStatus)) {
                return AiStatus.COMPLETED;
            }
            return AiStatus.UNAVAILABLE;
        }

        public boolean hasContradiction() {
            return Boolean.TRUE.equals(hasContextContradiction);
        }

        public String resolvedReasoning() {
            if (contradictionReasoning != null && !contradictionReasoning.isBlank()) {
                return contradictionReasoning;
            }
            if (ai != null && ai.checks() != null && !ai.checks().isEmpty()) {
                return String.join("; ", ai.checks());
            }
            return null;
        }

        public static AnalyzeAiResponse unavailable() {
            return new AnalyzeAiResponse("UNAVAILABLE", null, false, null, null);
        }
    }

    public ExtractResponse extract(String text, String qrRawPayload, List<MultipartFile> images) {
        return extract(text, qrRawPayload, images, hasNonEmptyImages(images));
    }

    public ExtractResponse extract(
            String text, String qrRawPayload, List<MultipartFile> images, boolean needOcr) {
        MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
        if (text != null && !text.isBlank()) {
            body.add("text", text);
        }
        if (qrRawPayload != null && !qrRawPayload.isBlank()) {
            body.add("qr_raw_payload", qrRawPayload);
        }
        if (needOcr) {
            body.add("need_ocr", "true");
        }
        attachImages(body, images);

        try {
            ExtractResponse response = aiWorkerRestClient.post()
                    .uri("/v1/extract")
                    .contentType(MediaType.MULTIPART_FORM_DATA)
                    .body(body)
                    .retrieve()
                    .body(ExtractResponse.class);
            if (response == null) {
                throw new AppException(HttpStatus.BAD_GATEWAY, "AI_WORKER_EMPTY_RESPONSE",
                        "Dịch vụ trích xuất không trả về dữ liệu.", true);
            }
            return response;
        } catch (RestClientResponseException ex) {
            if (ex.getStatusCode().value() == 400 || ex.getStatusCode().value() == 422) {
                throw new AppException(HttpStatus.BAD_REQUEST, "INVALID_INPUT",
                        "Ảnh hoặc dữ liệu QR không hợp lệ.", false);
            }
            if (ex.getStatusCode().value() == 413) {
                throw new AppException(HttpStatus.CONTENT_TOO_LARGE, "PAYLOAD_TOO_LARGE",
                        "Ảnh vượt quá kích thước cho phép.", false);
            }
            log.warn("AI worker /v1/extract HTTP error: {}", ex.getStatusCode());
            throw new AppException(HttpStatus.SERVICE_UNAVAILABLE, "AI_WORKER_UNAVAILABLE",
                    "Dịch vụ trích xuất đang tạm gián đoạn. Vui lòng thử lại.", true);
        } catch (RestClientException ex) {
            log.warn("AI worker /v1/extract failed: {}", ex.getClass().getSimpleName());
            throw new AppException(HttpStatus.SERVICE_UNAVAILABLE, "AI_WORKER_UNAVAILABLE",
                    "Không thể kết nối dịch vụ trích xuất. Vui lòng thử lại.", true);
        }
    }

    public AnalyzeAiResponse analyzeAi(String redactedText, boolean needOcr, List<MultipartFile> images) {
        MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
        if (redactedText != null && !redactedText.isBlank()) {
            body.add("redacted_text", redactedText);
        }
        body.add("need_ocr", String.valueOf(needOcr));
        body.add("use_ai", "true");
        if (needOcr) {
            attachImages(body, images);
        }

        try {
            AnalyzeAiResponse response = aiWorkerRestClient.post()
                    .uri("/v1/analyze-ai")
                    .contentType(MediaType.MULTIPART_FORM_DATA)
                    .body(body)
                    .retrieve()
                    .body(AnalyzeAiResponse.class);
            return response != null ? response : AnalyzeAiResponse.unavailable();
        } catch (RestClientException ex) {
            // Layer 2 must degrade gracefully to UNAVAILABLE without breaking Layer 1 result
            log.warn("AI worker /v1/analyze-ai degraded to UNAVAILABLE: {}", ex.getClass().getSimpleName());
            return AnalyzeAiResponse.unavailable();
        }
    }

    private static boolean hasNonEmptyImages(List<MultipartFile> images) {
        return images != null && images.stream().anyMatch(f -> f != null && !f.isEmpty());
    }

    private void attachImages(MultiValueMap<String, Object> body, List<MultipartFile> images) {
        if (images == null || images.isEmpty()) {
            return;
        }
        int idx = 0;
        for (MultipartFile file : images) {
            if (file == null || file.isEmpty()) {
                continue;
            }
            idx++;
            String filename = file.getOriginalFilename() != null && !file.getOriginalFilename().isBlank()
                    ? file.getOriginalFilename()
                    : "image_" + idx + ".jpg";
            MediaType mediaType = file.getContentType() != null
                    ? MediaType.parseMediaType(file.getContentType())
                    : MediaType.APPLICATION_OCTET_STREAM;
            try {
                byte[] bytes = file.getBytes();
                ByteArrayResource resource = new ByteArrayResource(bytes) {
                    @Override
                    public String getFilename() {
                        return filename;
                    }
                };
                HttpHeaders headers = new HttpHeaders();
                headers.setContentType(mediaType);
                body.add("images", new HttpEntity<>(resource, headers));
            } catch (IOException ex) {
                throw new AppException(HttpStatus.BAD_REQUEST, "INVALID_IMAGE",
                        "Không thể đọc tệp hình ảnh tải lên.", false);
            }
        }
    }
}
