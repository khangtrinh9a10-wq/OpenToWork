package com.donateguard.url;

import com.donateguard.url.UrlSecurityPolicy.ValidatedUrl;
import com.donateguard.url.UrlSecurityPolicy.ValidationOutcome;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.Socket;
import java.net.URI;
import java.net.URL;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.zip.GZIPInputStream;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Slf4j
@Component
public class SafeHttpFetcher {

    public static final int MAX_HTML_BYTES = 2 * 1024 * 1024;
    public static final int MAX_IMAGE_BYTES = 5 * 1024 * 1024;
    private static final int MAX_REDIRECTS = 3;
    private static final int CONNECT_TIMEOUT_MS = 3000;
    private static final int PAGE_READ_TIMEOUT_MS = 5000;
    private static final int IMAGE_READ_TIMEOUT_MS = 3000;
    private static final int MAX_REQUESTS_PER_MINUTE = 90;

    public record RawHttpResponse(
            int statusCode,
            String contentType,
            String locationHeader,
            String contentEncoding,
            byte[] body) {}

    @FunctionalInterface
    public interface HttpTransport {
        RawHttpResponse execute(
                ValidatedUrl target,
                int maxBytes,
                int connectTimeoutMs,
                int readTimeoutMs,
                boolean imageRequest) throws IOException;
    }

    public record FetchResult(
            boolean success,
            ValidationOutcome policyOutcome,
            int statusCode,
            String contentType,
            String finalUrl,
            String finalDomain,
            byte[] body,
            String errorMessage) {}

    private final UrlSecurityPolicy securityPolicy;
    private final HttpTransport transport;
    private final Deque<Long> recentFetchTimestamps = new ArrayDeque<>();

    @Autowired
    public SafeHttpFetcher(UrlSecurityPolicy securityPolicy) {
        this(securityPolicy, new PinnedIpHttpsTransport());
    }

    public SafeHttpFetcher(UrlSecurityPolicy securityPolicy, HttpTransport transport) {
        this.securityPolicy = securityPolicy;
        this.transport = transport;
    }

    public FetchResult fetchPage(String rawUrl) {
        return fetchWithPolicy(rawUrl, false, MAX_HTML_BYTES, PAGE_READ_TIMEOUT_MS);
    }

    public FetchResult fetchImage(String rawUrl) {
        return fetchWithPolicy(rawUrl, true, MAX_IMAGE_BYTES, IMAGE_READ_TIMEOUT_MS);
    }

    private FetchResult fetchWithPolicy(String rawUrl, boolean imageRequest, int maxBytes, int readTimeoutMs) {
        if (!allowRateSlot()) {
            return new FetchResult(false, ValidationOutcome.OK, 429, null, null, null, null,
                    "Hệ thống đang giới hạn tốc độ tải trang công khai. Vui lòng thử lại sau ít phút.");
        }

        String currentUrl = rawUrl;
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            ValidatedUrl validated = imageRequest
                    ? securityPolicy.validateImageUrl(currentUrl)
                    : securityPolicy.validatePageUrl(currentUrl);
            if (!validated.isOk()) {
                return new FetchResult(
                        false,
                        validated.outcome(),
                        0,
                        null,
                        validated.displayUrl(),
                        validated.domain(),
                        null,
                        validated.reason());
            }

            try {
                RawHttpResponse resp = transport.execute(
                        validated, maxBytes, CONNECT_TIMEOUT_MS, readTimeoutMs, imageRequest);
                int status = resp.statusCode();
                if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                    String loc = resp.locationHeader();
                    if (loc == null || loc.isBlank()) {
                        return new FetchResult(false, ValidationOutcome.OK, status, null,
                                validated.displayUrl(), validated.domain(), null,
                                "Trang chuyển hướng thiếu địa chỉ đích.");
                    }
                    URI nextUri = validated.fetchUri().resolve(loc.trim());
                    currentUrl = nextUri.toASCIIString();
                    continue;
                }
                if (status < 200 || status >= 300) {
                    return new FetchResult(
                            false,
                            ValidationOutcome.OK,
                            status,
                            resp.contentType(),
                            validated.displayUrl(),
                            validated.domain(),
                            null,
                            "Máy chủ trang nguồn trả về mã HTTP " + status + ".");
                }
                return new FetchResult(
                        true,
                        ValidationOutcome.OK,
                        status,
                        resp.contentType(),
                        validated.displayUrl(),
                        validated.domain(),
                        resp.body(),
                        null);
            } catch (IOException ex) {
                log.debug("Safe fetch failed for host {}: {}", validated.domain(), ex.getClass().getSimpleName());
                return new FetchResult(
                        false,
                        ValidationOutcome.OK,
                        0,
                        null,
                        validated.displayUrl(),
                        validated.domain(),
                        null,
                        "Không thể tải nội dung từ trang nguồn (" + ex.getClass().getSimpleName() + ").");
            }
        }
        return new FetchResult(
                false,
                ValidationOutcome.BLOCKED_UNSAFE_URL,
                0,
                null,
                null,
                null,
                null,
                "Quá số lần chuyển hướng cho phép.");
    }

    private synchronized boolean allowRateSlot() {
        long now = System.currentTimeMillis();
        long cutoff = now - 60_000L;
        while (!recentFetchTimestamps.isEmpty() && recentFetchTimestamps.peekFirst() < cutoff) {
            recentFetchTimestamps.removeFirst();
        }
        if (recentFetchTimestamps.size() >= MAX_REQUESTS_PER_MINUTE) {
            return false;
        }
        recentFetchTimestamps.addLast(now);
        return true;
    }

    static final class PinnedIpHttpsTransport implements HttpTransport {

        @Override
        public RawHttpResponse execute(
                ValidatedUrl target,
                int maxBytes,
                int connectTimeoutMs,
                int readTimeoutMs,
                boolean imageRequest) throws IOException {
            URL url = target.fetchUri().toURL();
            HttpsURLConnection conn = (HttpsURLConnection) url.openConnection(Proxy.NO_PROXY);
            conn.setInstanceFollowRedirects(false);
            conn.setUseCaches(false);
            conn.setConnectTimeout(connectTimeoutMs);
            conn.setReadTimeout(readTimeoutMs);
            conn.setRequestMethod("GET");
            conn.setRequestProperty("User-Agent", "DonateGuardVN-MVP/1.0");
            conn.setRequestProperty("Accept", imageRequest
                    ? "image/jpeg,image/png,image/webp,*/*;q=0.5"
                    : "text/html,application/xhtml+xml;q=0.9");
            conn.setRequestProperty("Accept-Encoding", "gzip");
            conn.setSSLSocketFactory(new PinnedIpSslSocketFactory(
                    target.domain(), target.resolvedAddresses(), connectTimeoutMs));

            try {
                int status = conn.getResponseCode();
                String contentType = conn.getContentType();
                String location = conn.getHeaderField("Location");
                String encoding = conn.getContentEncoding();
                if (status >= 300 && status < 400) {
                    return new RawHttpResponse(status, contentType, location, encoding, new byte[0]);
                }
                if (status < 200 || status >= 300) {
                    return new RawHttpResponse(status, contentType, null, encoding, new byte[0]);
                }

                InputStream rawStream = conn.getInputStream();
                boolean isGzip = encoding != null && encoding.toLowerCase(Locale.ROOT).contains("gzip");
                try (InputStream bodyStream = isGzip ? new GZIPInputStream(rawStream) : rawStream) {
                    byte[] body = readBounded(bodyStream, maxBytes);
                    return new RawHttpResponse(status, contentType, null, encoding, body);
                }
            } finally {
                conn.disconnect();
            }
        }

        private static byte[] readBounded(InputStream in, int maxBytes) throws IOException {
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(maxBytes, 65_536));
            byte[] buf = new byte[8192];
            int total = 0;
            int n;
            while ((n = in.read(buf)) != -1) {
                total += n;
                if (total > maxBytes) {
                    throw new IOException("Response exceeds bounded size limit of " + maxBytes + " bytes");
                }
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }

    private static final class PinnedIpSslSocketFactory extends SSLSocketFactory {
        private final SSLSocketFactory delegate = (SSLSocketFactory) SSLSocketFactory.getDefault();
        private final String expectedHost;
        private final List<InetAddress> pinnedAddresses;
        private final int connectTimeoutMs;

        private PinnedIpSslSocketFactory(
                String expectedHost,
                List<InetAddress> pinnedAddresses,
                int connectTimeoutMs) {
            this.expectedHost = expectedHost;
            this.pinnedAddresses = pinnedAddresses;
            this.connectTimeoutMs = connectTimeoutMs;
        }

        @Override
        public String[] getDefaultCipherSuites() {
            return delegate.getDefaultCipherSuites();
        }

        @Override
        public String[] getSupportedCipherSuites() {
            return delegate.getSupportedCipherSuites();
        }

        @Override
        public Socket createSocket(Socket s, String host, int port, boolean autoClose) throws IOException {
            SSLSocket ssl = (SSLSocket) delegate.createSocket(s, expectedHost, port, autoClose);
            enforceHostnameVerification(ssl);
            return ssl;
        }

        @Override
        public Socket createSocket(String host, int port) throws IOException {
            return connectPinned(port);
        }

        @Override
        public Socket createSocket(String host, int port, InetAddress localHost, int localPort) throws IOException {
            return connectPinned(port);
        }

        @Override
        public Socket createSocket(InetAddress host, int port) throws IOException {
            return connectPinned(port);
        }

        @Override
        public Socket createSocket(InetAddress address, int port, InetAddress localAddress, int localPort)
                throws IOException {
            return connectPinned(port);
        }

        private Socket connectPinned(int port) throws IOException {
            IOException lastEx = null;
            for (InetAddress addr : pinnedAddresses) {
                Socket tcp = new Socket();
                try {
                    tcp.connect(new InetSocketAddress(addr, port), connectTimeoutMs);
                    SSLSocket ssl = (SSLSocket) delegate.createSocket(tcp, expectedHost, port, true);
                    enforceHostnameVerification(ssl);
                    return ssl;
                } catch (IOException ex) {
                    lastEx = ex;
                    try {
                        tcp.close();
                    } catch (IOException ignored) {
                        // best-effort cleanup
                    }
                }
            }
            throw lastEx != null ? lastEx : new IOException("No pinned public IP reachable");
        }

        private void enforceHostnameVerification(SSLSocket ssl) {
            SSLParameters params = ssl.getSSLParameters();
            params.setEndpointIdentificationAlgorithm("HTTPS");
            ssl.setSSLParameters(params);
        }
    }
}
