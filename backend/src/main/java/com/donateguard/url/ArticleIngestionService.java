package com.donateguard.url;

import com.donateguard.scan.AiWorkerClient.ImagePayload;
import com.donateguard.url.GenericArticleParser.ParsedArticle;
import com.donateguard.url.DonationPageParser.CardQrTarget;
import com.donateguard.url.DonationPageParser.Page;
import com.donateguard.url.SafeHttpFetcher.FetchResult;
import com.donateguard.url.ThienNguyenParser.ParsedThienNguyen;
import com.donateguard.url.ThienNguyenParser.StructuredAccount;
import com.donateguard.url.UrlSecurityPolicy.ValidatedUrl;
import com.donateguard.url.UrlSecurityPolicy.ValidationOutcome;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.stereotype.Service;

@Service
public class ArticleIngestionService {

    private static final Set<String> ALLOWED_IMAGE_CT = Set.of(
            "image/jpeg", "image/jpg", "image/png", "image/webp");

    public record CardQrLinkage(
            int fileIndex,
            int cardIndex,
            String bankBin,
            String bankName,
            String normalizedStk) {}

    public record IngestedArticle(
            String fetchStatus,
            String domain,
            String displayUrl,
            String title,
            OffsetDateTime fetchedAt,
            String completeness,
            Long targetAmount,
            String pageCampaignStatus,
            String holderNameFromText,
            String holderNameFromStructured,
            String articleText,
            String vietQrPayload,
            List<StructuredAccount> structuredAccounts,
            boolean structuredConflict,
            List<ImagePayload> articleImages,
            List<String> warnings,
            int imagesFoundCount,
            int imagesProcessedCount,
            int imagesSkippedCount,
            boolean skipOcrForArticleImages,
            List<CardQrLinkage> cardQrLinkages,
            List<String> unprocessedReasons) {

        public IngestedArticle(
                String fetchStatus,
                String domain,
                String displayUrl,
                String title,
                OffsetDateTime fetchedAt,
                String completeness,
                Long targetAmount,
                String pageCampaignStatus,
                String holderNameFromText,
                String holderNameFromStructured,
                String articleText,
                String vietQrPayload,
                List<StructuredAccount> structuredAccounts,
                boolean structuredConflict,
                List<ImagePayload> articleImages,
                List<String> warnings) {
            this(
                    fetchStatus,
                    domain,
                    displayUrl,
                    title,
                    fetchedAt,
                    completeness,
                    targetAmount,
                    pageCampaignStatus,
                    holderNameFromText,
                    holderNameFromStructured,
                    articleText,
                    vietQrPayload,
                    structuredAccounts,
                    structuredConflict,
                    articleImages,
                    warnings,
                    articleImages != null ? articleImages.size() : 0,
                    articleImages != null ? articleImages.size() : 0,
                    0,
                    false,
                    List.of(),
                    List.of());
        }

        public boolean hasExtractableData() {
            return (articleText != null && !articleText.isBlank())
                    || (vietQrPayload != null && !vietQrPayload.isBlank())
                    || (structuredAccounts != null && !structuredAccounts.isEmpty())
                    || (articleImages != null && !articleImages.isEmpty());
        }

        public IngestedArticle withUndecodedCards(long missing) {
            if (missing == 0) return this;
            var reasons = new ArrayList<>(unprocessedReasons);
            String message = "Có " + missing + " ảnh QR đã tải nhưng chưa giải mã được.";
            reasons.add(message);
            var notices = new ArrayList<>(warnings);
            notices.add(message);
            return new IngestedArticle("PARTIAL", domain, displayUrl, title, fetchedAt, "PARTIAL",
                    targetAmount, pageCampaignStatus, holderNameFromText, holderNameFromStructured,
                    articleText, vietQrPayload, structuredAccounts, structuredConflict, articleImages,
                    List.copyOf(notices), imagesFoundCount, imagesProcessedCount, imagesSkippedCount,
                    skipOcrForArticleImages, cardQrLinkages, List.copyOf(reasons));
        }
    }

    private final UrlSecurityPolicy securityPolicy;
    private final SafeHttpFetcher httpFetcher;

    public ArticleIngestionService(UrlSecurityPolicy securityPolicy, SafeHttpFetcher httpFetcher) {
        this.securityPolicy = securityPolicy;
        this.httpFetcher = httpFetcher;
    }

    public IngestedArticle ingest(String rawUrl, int maxArticleImages) {
        return ingest(rawUrl, maxArticleImages, System.nanoTime() + 18_000_000_000L);
    }

    public IngestedArticle ingest(String rawUrl, int maxArticleImages, long deadlineNanos) {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        ValidatedUrl preflight = securityPolicy.validatePageUrl(rawUrl);
        if (!preflight.isOk()) {
            String status = preflight.outcome() == ValidationOutcome.UNSUPPORTED_DOMAIN
                    ? "UNSUPPORTED_DOMAIN"
                    : "BLOCKED_UNSAFE_URL";
            return failed(status, preflight.domain(), preflight.displayUrl(), now, preflight.reason());
        }

        FetchResult pageFetch = httpFetcher.fetchPage(rawUrl);
        if (!pageFetch.success()) {
            String status = switch (pageFetch.policyOutcome()) {
                case UNSUPPORTED_DOMAIN -> "UNSUPPORTED_DOMAIN";
                case BLOCKED_UNSAFE_URL -> "BLOCKED_UNSAFE_URL";
                default -> "FETCH_FAILED";
            };
            return failed(status, pageFetch.finalDomain(), pageFetch.finalUrl(), now, pageFetch.errorMessage());
        }

        String ct = pageFetch.contentType() != null ? pageFetch.contentType().toLowerCase(Locale.ROOT) : "";
        if (!ct.contains("text/html") && !ct.contains("application/xhtml+xml")) {
            return failed(
                    "FETCH_FAILED",
                    pageFetch.finalDomain(),
                    pageFetch.finalUrl(),
                    now,
                    "Đường dẫn không trả về tài liệu HTML công khai.");
        }

        String html = new String(pageFetch.body(), StandardCharsets.UTF_8);
        URI canonicalUri = URI.create(pageFetch.finalUrl());

        if (ThienNguyenParser.supports(canonicalUri)) {
            ParsedThienNguyen tn = ThienNguyenParser.parse(html, canonicalUri);
            String fetchStatus = "PARTIAL".equals(tn.completeness()) ? "PARTIAL" : "SUCCESS";
            List<String> unprocessed = "PARTIAL".equals(tn.completeness())
                    ? List.copyOf(tn.warnings())
                    : List.of();
            return new IngestedArticle(
                    fetchStatus,
                    pageFetch.finalDomain(),
                    pageFetch.finalUrl(),
                    tn.campaignTitle(),
                    now,
                    tn.completeness(),
                    tn.targetAmount(),
                    tn.pageCampaignStatus(),
                    tn.holderNameFromText(),
                    tn.holderNameFromStructured(),
                    tn.descriptionText(),
                    tn.vietQrPayload(),
                    tn.structuredAccounts(),
                    tn.structuredConflict(),
                    List.of(),
                    tn.warnings(),
                    0,
                    0,
                    0,
                    false,
                    List.of(),
                    unprocessed);
        }

        Page donation = DonationPageParser.parse(html, canonicalUri, securityPolicy);
        if (donation != null) {
            List<String> warnings = new ArrayList<>(donation.warnings());
            List<String> unprocessedReasons = new ArrayList<>(warnings);
            List<ImagePayload> downloadedImages = new ArrayList<>();
            List<CardQrLinkage> linkages = new ArrayList<>();
            int imageLimit = Math.max(0, Math.min(9, maxArticleImages));
            int foundQrUrls = 0;
            int skippedImages = 0;

            for (CardQrTarget target : donation.cardTargets()) {
                if (target.missingQrReason() != null) {
                    if (!unprocessedReasons.contains(target.missingQrReason())) unprocessedReasons.add(target.missingQrReason());
                    continue;
                }
                foundQrUrls++;
                if (downloadedImages.size() >= imageLimit) {
                    skippedImages++;
                    String reason = "Thẻ #" + (target.cardIndex() + 1) + ": chưa tải ảnh QR do vượt ngân sách ảnh mỗi lượt.";
                    unprocessedReasons.add(reason);
                    warnings.add(reason);
                    continue;
                }
                if (System.nanoTime() > deadlineNanos) {
                    skippedImages++;
                    String reason = "Thẻ #" + (target.cardIndex() + 1) + ": bỏ qua ảnh QR do chạm giới hạn thời gian xử lý.";
                    unprocessedReasons.add(reason);
                    warnings.add(reason);
                    continue;
                }
                FetchResult imgFetch = httpFetcher.fetchImage(target.qrImageUrl());
                if (!imgFetch.success() || imgFetch.body() == null || imgFetch.body().length == 0) {
                    skippedImages++;
                    String reason = "Thẻ #" + (target.cardIndex() + 1) + ": không tải được ảnh QR từ trang nguồn.";
                    unprocessedReasons.add(reason);
                    warnings.add(reason);
                    continue;
                }
                String imgCt = normalizeImageContentType(imgFetch.contentType());
                byte[] pixels = imgFetch.body();
                if ("img.vietqr.io".equals(imgFetch.finalDomain())
                        && "image/svg+xml".equalsIgnoreCase(String.valueOf(imgFetch.contentType()).split(";")[0].trim())) {
                    pixels = VietQrGrid.asPng(pixels);
                    if (pixels != null) imgCt = "image/png";
                }
                if (imgCt == null) {
                    skippedImages++;
                    String reason = "Thẻ #" + (target.cardIndex() + 1) + ": định dạng ảnh QR không được hỗ trợ.";
                    unprocessedReasons.add(reason);
                    warnings.add(reason);
                    continue;
                }
                int fileIdx = downloadedImages.size();
                downloadedImages.add(new ImagePayload("donation_qr_" + (fileIdx + 1), imgCt, pixels));
                if (target.bankBin() != null && target.normalizedStk() != null) {
                    linkages.add(new CardQrLinkage(
                            fileIdx,
                            target.cardIndex(),
                            target.bankBin(),
                            target.bankName(),
                            target.normalizedStk()));
                }
            }

            boolean hasAnyPartial = donation.totalCards() == 0
                    || donation.cardsWithoutQr() > 0
                    || skippedImages > 0
                    || !unprocessedReasons.isEmpty();
            String completeness = hasAnyPartial ? "PARTIAL" : "COMPLETE";
            String fetchStatus = "PARTIAL".equals(completeness) ? "PARTIAL" : "SUCCESS";
            String holderFromStructured = donation.structuredAccounts().stream()
                    .map(StructuredAccount::accountHolder)
                    .filter(h -> h != null && !h.isBlank())
                    .findFirst()
                    .orElse(null);

            return new IngestedArticle(
                    fetchStatus,
                    pageFetch.finalDomain(),
                    pageFetch.finalUrl(),
                    donation.title(),
                    now,
                    completeness,
                    null,
                    null,
                    ThienNguyenParser.extractHolderFromText(donation.extractedText()),
                    holderFromStructured,
                    donation.extractedText(),
                    null,
                    donation.structuredAccounts(),
                    false,
                    List.copyOf(downloadedImages),
                    List.copyOf(warnings),
                    foundQrUrls,
                    downloadedImages.size(),
                    skippedImages,
                    true,
                    List.copyOf(linkages),
                    List.copyOf(unprocessedReasons));
        }

        ParsedArticle article = GenericArticleParser.parse(html, canonicalUri, securityPolicy);
        List<String> warnings = new ArrayList<>(article.warnings());
        List<String> unprocessedReasons = new ArrayList<>();
        if ("PARTIAL".equals(article.completeness())) {
            unprocessedReasons.addAll(article.warnings());
        }
        List<ImagePayload> downloadedImages = new ArrayList<>();
        int imageLimit = Math.max(0, Math.min(3, maxArticleImages));
        int foundImages = article.candidateImageUrls().size();
        int skippedImages = 0;

        for (String imgUrl : article.candidateImageUrls()) {
            if (downloadedImages.size() >= imageLimit) {
                skippedImages++;
                continue;
            }
            if (System.nanoTime() > deadlineNanos) {
                skippedImages++;
                continue;
            }
            FetchResult imgFetch = httpFetcher.fetchImage(imgUrl);
            if (!imgFetch.success() || imgFetch.body() == null || imgFetch.body().length == 0) {
                skippedImages++;
                continue;
            }
            String imgCt = normalizeImageContentType(imgFetch.contentType());
            if (imgCt == null) {
                skippedImages++;
                continue;
            }
            downloadedImages.add(new ImagePayload("article_img_" + (downloadedImages.size() + 1), imgCt, imgFetch.body()));
        }
        if (skippedImages > 0) {
            String msg = "Có " + skippedImages + " ảnh trong bài viết chưa được xử lý hết (vượt giới hạn hoặc lỗi tải ảnh).";
            warnings.add(msg);
            unprocessedReasons.add(msg);
        }

        String completeness = (skippedImages > 0 || "PARTIAL".equals(article.completeness()))
                ? "PARTIAL"
                : article.completeness();
        String fetchStatus = "PARTIAL".equals(completeness) ? "PARTIAL" : "SUCCESS";
        return new IngestedArticle(
                fetchStatus,
                pageFetch.finalDomain(),
                pageFetch.finalUrl(),
                article.title(),
                now,
                completeness,
                null,
                null,
                ThienNguyenParser.extractHolderFromText(article.extractedText()),
                null,
                article.extractedText(),
                null,
                List.of(),
                false,
                List.copyOf(downloadedImages),
                List.copyOf(warnings),
                foundImages,
                downloadedImages.size(),
                skippedImages,
                false,
                List.of(),
                List.copyOf(unprocessedReasons));
    }

    private static IngestedArticle failed(
            String status, String domain, String displayUrl, OffsetDateTime now, String reason) {
        List<String> reasons = reason == null ? List.of() : List.of(reason);
        return new IngestedArticle(
                status,
                domain,
                displayUrl,
                null,
                now,
                "NONE",
                null,
                null,
                null,
                null,
                "",
                null,
                List.of(),
                false,
                List.of(),
                reasons,
                0,
                0,
                0,
                false,
                List.of(),
                reasons);
    }

    private static String normalizeImageContentType(String rawCt) {
        if (rawCt == null || rawCt.isBlank()) {
            return null;
        }
        String base = rawCt.split(";")[0].trim().toLowerCase(Locale.ROOT);
        if (ALLOWED_IMAGE_CT.contains(base)) {
            return "image/jpg".equals(base) ? "image/jpeg" : base;
        }
        return null;
    }
}
