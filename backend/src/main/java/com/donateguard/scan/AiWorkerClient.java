package com.donateguard.scan;

import com.donateguard.common.exception.AppException;
import com.donateguard.scan.ScanEnums.AiStatus;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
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

    public record QrObservationExtractDto(
            String observationId,
            String sourceId,
            String channel,
            Integer fileIndex,
            Integer qrIndex,
            String payloadType,
            String accountKind,
            Boolean decoded,
            Boolean crcValid,
            String statusCode,
            String reason,
            String bankBin,
            String bankName,
            String providerHint,
            String serviceCode,
            String normalizedStk,
            String maskedIdentifier,
            String targetKey) {}

    public record OcrPageExtractDto(
            Integer fileIndex,
            String text,
            Boolean ocrUnavailable,
            List<TextStkDto> ocrStks,
            List<QrResultDto> qrResults,
            List<QrObservationExtractDto> qrObservations) {

        public OcrPageExtractDto(
                Integer fileIndex,
                String text,
                Boolean ocrUnavailable,
                List<TextStkDto> ocrStks,
                List<QrResultDto> qrResults) {
            this(fileIndex, text, ocrUnavailable, ocrStks, qrResults, List.of());
        }

        public List<TextStkDto> safeOcrStks() {
            return ocrStks != null ? ocrStks : List.of();
        }

        public List<QrResultDto> safeQrResults() {
            return qrResults != null ? qrResults : List.of();
        }

        public List<QrObservationExtractDto> safeQrObservations() {
            return qrObservations != null ? qrObservations : List.of();
        }
    }

    public record ImagePayload(String filename, String contentType, byte[] bytes) {}

    public record ExtractResponse(
            List<QrResultDto> qrResults,
            List<TextStkDto> textStks,
            List<TextStkDto> typedStks,
            List<TextStkDto> ocrStks,
            String normalizedText,
            @JsonProperty("word_2grams") List<String> word2grams,
            List<ImageHashDto> imageHashes,
            String ocrExtractedText,
            List<String> warnings,
            List<OcrPageExtractDto> ocrPages,
            List<QrObservationExtractDto> qrObservations) {

        public ExtractResponse(
                List<QrResultDto> qrResults,
                List<TextStkDto> textStks,
                String normalizedText,
                List<String> word2grams,
                List<ImageHashDto> imageHashes,
                String ocrExtractedText,
                List<String> warnings) {
            this(qrResults, textStks, null, null, normalizedText, word2grams, imageHashes, ocrExtractedText, warnings, List.of(), List.of());
        }

        public ExtractResponse(
                List<QrResultDto> qrResults,
                List<TextStkDto> textStks,
                List<TextStkDto> typedStks,
                List<TextStkDto> ocrStks,
                String normalizedText,
                List<String> word2grams,
                List<ImageHashDto> imageHashes,
                String ocrExtractedText,
                List<String> warnings) {
            this(qrResults, textStks, typedStks, ocrStks, normalizedText, word2grams, imageHashes, ocrExtractedText, warnings, List.of(), List.of());
        }

        public ExtractResponse(
                List<QrResultDto> qrResults,
                List<TextStkDto> textStks,
                List<TextStkDto> typedStks,
                List<TextStkDto> ocrStks,
                String normalizedText,
                List<String> word2grams,
                List<ImageHashDto> imageHashes,
                String ocrExtractedText,
                List<String> warnings,
                List<OcrPageExtractDto> ocrPages) {
            this(qrResults, textStks, typedStks, ocrStks, normalizedText, word2grams, imageHashes, ocrExtractedText, warnings, ocrPages, List.of());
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

        public List<OcrPageExtractDto> safeOcrPages() {
            return ocrPages != null ? ocrPages : List.of();
        }

        public List<QrObservationExtractDto> safeQrObservations() {
            return qrObservations != null ? qrObservations : List.of();
        }
    }

    // Compatible with both contract spec and Long's current ai/app/main.py payload
    public record WorkerAiLink(String url, String published, String label) {}

    public record WorkerAiDetails(String status, List<String> checks, List<WorkerAiLink> links) {}

    public record AnalyzeAiResponse(
            String aiStatus,
            String ocrExtractedText,
            Boolean hasContextContradiction,
            String contradictionReasoning,
            WorkerAiDetails ai) {

        public AiStatus resolvedStatus() {
            String raw = effectiveStatusCode();
            if ("COMPLETED".equalsIgnoreCase(raw) || "OK".equalsIgnoreCase(raw)) {
                return AiStatus.COMPLETED;
            }
            if ("OFF".equalsIgnoreCase(raw)
                    || "NO_KEY".equalsIgnoreCase(raw)
                    || "NO_TEXT".equalsIgnoreCase(raw)) {
                return AiStatus.DISABLED;
            }
            if ("SKIPPED".equalsIgnoreCase(raw)) {
                return AiStatus.SKIPPED_DETERMINISTIC_HIT;
            }
            return AiStatus.UNAVAILABLE;
        }

        public String resolvedAiReason() {
            String raw = effectiveStatusCode();
            if ("COMPLETED".equalsIgnoreCase(raw) || "OK".equalsIgnoreCase(raw)) {
                return "COMPLETED";
            }
            if ("OFF".equalsIgnoreCase(raw)) {
                return "DISABLED";
            }
            if ("NO_KEY".equalsIgnoreCase(raw)) {
                return "NOT_CONFIGURED";
            }
            if ("NO_TEXT".equalsIgnoreCase(raw)) {
                return "INSUFFICIENT_TEXT";
            }
            if ("SKIPPED".equalsIgnoreCase(raw)) {
                return "DETERMINISTIC_HIT";
            }
            return "TEMPORARY_ERROR";
        }

        private String effectiveStatusCode() {
            if (aiStatus != null && !aiStatus.isBlank()) {
                return aiStatus.trim();
            }
            if (ai != null && ai.status() != null && !ai.status().isBlank()) {
                return ai.status().trim();
            }
            return "UNAVAILABLE";
        }

        public boolean hasContradiction() {
            return Boolean.TRUE.equals(hasContextContradiction);
        }

        public List<String> advisoryChecks() {
            if (ai != null && ai.checks() != null) {
                return ai.checks();
            }
            return List.of();
        }

        public List<WorkerAiLink> advisoryLinks() {
            if (ai != null && ai.links() != null) {
                return ai.links();
            }
            return List.of();
        }

        public String resolvedReasoning() {
            if (contradictionReasoning != null && !contradictionReasoning.isBlank()) {
                return contradictionReasoning;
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
        List<String> payloads = (qrRawPayload != null && !qrRawPayload.isBlank())
                ? List.of(qrRawPayload)
                : List.of();
        return extractMultiQr(text, payloads, images, needOcr);
    }

    public ExtractResponse extractMultiQr(
            String text, List<String> qrRawPayloads, List<MultipartFile> images, boolean needOcr) {
        MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
        if (text != null && !text.isBlank()) {
            body.add("text", text);
        }
        if (qrRawPayloads != null) {
            for (String payload : qrRawPayloads) {
                if (payload != null && !payload.isBlank()) {
                    body.add("qr_raw_payload", payload);
                }
            }
        }
        if (needOcr) {
            body.add("need_ocr", "true");
        }
        attachImages(body, images);
        return postExtract(body);
    }

    public ExtractResponse extractFromBytes(
            String text, String qrRawPayload, List<ImagePayload> images, boolean needOcr) {
        List<ImagePayload> safeImages = images != null ? images : List.of();
        if (safeImages.size() <= 3) {
            MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
            if (text != null && !text.isBlank()) {
                body.add("text", text);
            }
            if (qrRawPayload != null && !qrRawPayload.isBlank()) {
                body.add("qr_raw_payload", qrRawPayload);
            }
            if (needOcr || text == null || text.isBlank()) {
                body.add("need_ocr", String.valueOf(needOcr));
            }
            attachByteImages(body, safeImages);
            return postExtract(body);
        }

        List<QrResultDto> mergedQrResults = new ArrayList<>();
        Set<String> seenQrKeys = new LinkedHashSet<>();
        List<TextStkDto> mergedTextStks = new ArrayList<>();
        List<TextStkDto> mergedTypedStks = new ArrayList<>();
        List<TextStkDto> mergedOcrStks = new ArrayList<>();
        List<String> mergedWord2Grams = new ArrayList<>();
        List<ImageHashDto> mergedImageHashes = new ArrayList<>();
        List<String> mergedWarnings = new ArrayList<>();
        List<OcrPageExtractDto> mergedOcrPages = new ArrayList<>();
        List<QrObservationExtractDto> mergedQrObs = new ArrayList<>();
        StringBuilder mergedNormText = new StringBuilder();
        StringBuilder mergedOcrText = new StringBuilder();

        for (int start = 0; start < safeImages.size(); start += 3) {
            int end = Math.min(safeImages.size(), start + 3);
            List<ImagePayload> chunk = safeImages.subList(start, end);
            MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
            if (start == 0) {
                if (text != null && !text.isBlank()) {
                    body.add("text", text);
                }
                if (qrRawPayload != null && !qrRawPayload.isBlank()) {
                    body.add("qr_raw_payload", qrRawPayload);
                }
            }
            if (needOcr || start > 0 || text == null || text.isBlank()) {
                body.add("need_ocr", String.valueOf(needOcr));
            }
            attachByteImages(body, chunk);
            ExtractResponse part = postExtract(body);

            if (start == 0) {
                if (part.normalizedText() != null && !part.normalizedText().isBlank()) {
                    mergedNormText.append(part.normalizedText());
                }
                mergedTypedStks.addAll(part.safeTypedStks());
                mergedWord2Grams.addAll(part.safeWord2grams());
            }
            if (part.ocrExtractedText() != null && !part.ocrExtractedText().isBlank()) {
                if (!mergedOcrText.isEmpty()) {
                    mergedOcrText.append('\n');
                }
                mergedOcrText.append(part.ocrExtractedText());
            }
            for (QrResultDto qr : part.safeQrResults()) {
                String k = (qr.bankBin() == null ? "" : qr.bankBin()) + "|" + (qr.normalizedStk() == null ? "" : qr.normalizedStk());
                if (seenQrKeys.add(k)) {
                    mergedQrResults.add(qr);
                }
            }
            for (TextStkDto t : part.safeTextStks()) {
                if (!mergedTextStks.contains(t)) {
                    mergedTextStks.add(t);
                }
            }
            for (TextStkDto o : part.safeOcrStks()) {
                if (!mergedOcrStks.contains(o)) {
                    mergedOcrStks.add(o);
                }
            }
            for (ImageHashDto ih : part.safeImageHashes()) {
                Integer shifted = ih.fileIndex() != null ? ih.fileIndex() + start : null;
                mergedImageHashes.add(new ImageHashDto(shifted, ih.phashHex(), ih.dhashHex()));
            }
            for (OcrPageExtractDto page : part.safeOcrPages()) {
                Integer shiftedIdx = page.fileIndex() != null ? page.fileIndex() + start : null;
                List<QrObservationExtractDto> shiftedPageObs = new ArrayList<>();
                for (QrObservationExtractDto obs : page.safeQrObservations()) {
                    shiftedPageObs.add(shiftObservationFileIndex(obs, start));
                }
                mergedOcrPages.add(new OcrPageExtractDto(
                        shiftedIdx, page.text(), page.ocrUnavailable(), page.safeOcrStks(), page.safeQrResults(), shiftedPageObs));
            }
            for (QrObservationExtractDto obs : part.safeQrObservations()) {
                mergedQrObs.add(shiftObservationFileIndex(obs, start));
            }
            mergedWarnings.addAll(part.safeWarnings());
        }

        return new ExtractResponse(
                List.copyOf(mergedQrResults),
                List.copyOf(mergedTextStks),
                List.copyOf(mergedTypedStks),
                List.copyOf(mergedOcrStks),
                mergedNormText.toString(),
                List.copyOf(mergedWord2Grams),
                List.copyOf(mergedImageHashes),
                mergedOcrText.isEmpty() ? null : mergedOcrText.toString(),
                List.copyOf(mergedWarnings),
                List.copyOf(mergedOcrPages),
                List.copyOf(mergedQrObs));
    }

    private static QrObservationExtractDto shiftObservationFileIndex(QrObservationExtractDto obs, int offset) {
        if (offset == 0 || obs.fileIndex() == null) {
            return obs;
        }
        int shifted = obs.fileIndex() + offset;
        String newSourceId = "img:" + shifted;
        return new QrObservationExtractDto(
                newSourceId + ":qr:" + (obs.qrIndex() != null ? obs.qrIndex() : 0),
                newSourceId,
                obs.channel(),
                shifted,
                obs.qrIndex(),
                obs.payloadType(),
                obs.accountKind(),
                obs.decoded(),
                obs.crcValid(),
                obs.statusCode(),
                obs.reason(),
                obs.bankBin(),
                obs.bankName(),
                obs.providerHint(),
                obs.serviceCode(),
                obs.normalizedStk(),
                obs.maskedIdentifier(),
                obs.targetKey());
    }

    private ExtractResponse postExtract(MultiValueMap<String, Object> body) {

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

    private void attachByteImages(MultiValueMap<String, Object> body, List<ImagePayload> images) {
        if (images == null || images.isEmpty()) {
            return;
        }
        int idx = 0;
        for (ImagePayload img : images) {
            if (img == null || img.bytes() == null || img.bytes().length == 0) {
                continue;
            }
            idx++;
            String filename = (img.filename() != null && !img.filename().isBlank())
                    ? img.filename()
                    : "article_img_" + idx + ".jpg";
            MediaType mediaType = img.contentType() != null
                    ? MediaType.parseMediaType(img.contentType())
                    : MediaType.IMAGE_JPEG;
            ByteArrayResource resource = new ByteArrayResource(img.bytes()) {
                @Override
                public String getFilename() {
                    return filename;
                }
            };
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(mediaType);
            body.add("images", new HttpEntity<>(resource, headers));
        }
    }
}
