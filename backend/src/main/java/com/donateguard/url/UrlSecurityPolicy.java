package com.donateguard.url;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class UrlSecurityPolicy {

    private static final int MAX_URL_LENGTH = 2048;
    private static final Pattern IPV4_LITERAL = Pattern.compile("^\\d{1,3}(?:\\.\\d{1,3}){3}$");
    private static final Pattern TRACKING_PARAM_NAME = Pattern.compile(
            "^(?:fbclid|gclid|dclid|msclkid|mibextid|zarsrc|mc_cid|mc_eid|_ga|_gl|utm_[a-z0-9_]+)$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern THIEN_NGUYEN_PATH = Pattern.compile("^/donate-target/([0-9]{1,30})/?$");

    public static final List<String> DEFAULT_PAGE_HOSTS = List.of(
            "thiennguyen.app",
            "quyhyvong.com",
            "www.quyhyvong.com",
            "quybongsen.org",
            "www.quybongsen.org",
            "nangbuoctuoitho.org",
            "www.nangbuoctuoitho.org",
            "redcross.org.vn",
            "www.redcross.org.vn",
            "mattran.org.vn",
            "m.mattran.org.vn",
            "www.mattran.org.vn",
            "baochinhphu.vn",
            "www.baochinhphu.vn",
            "vnexpress.net",
            "tuoitre.vn",
            "thanhnien.vn",
            "dantri.com.vn",
            "vietnamnet.vn");

    public static final List<String> DEFAULT_IMAGE_HOST_SUFFIXES = List.of(
            "thiennguyen.app",
            ".thiennguyen.app",
            "quyhyvong.com",
            ".quyhyvong.com",
            "api.vietqr.io",
            "img.vietqr.io",
            "redcross.org.vn",
            ".redcross.org.vn",
            "mattran.org.vn",
            ".mattran.org.vn",
            "baochinhphu.vn",
            ".baochinhphu.vn",
            ".cdnchinhphu.vn",
            "vnexpress.net",
            ".vnecdn.net",
            "tuoitre.vn",
            ".tuoitre.vn",
            "thanhnien.vn",
            ".thanhnien.vn",
            "dantri.com.vn",
            ".dantri.com.vn",
            "vietnamnet.vn",
            ".vnncdn.net");

    @FunctionalInterface
    public interface DnsResolver {
        InetAddress[] resolveAll(String host) throws UnknownHostException;
    }

    public enum ValidationOutcome {
        OK,
        UNSUPPORTED_DOMAIN,
        BLOCKED_UNSAFE_URL
    }

    public record ValidatedUrl(
            ValidationOutcome outcome,
            URI fetchUri,
            String displayUrl,
            String domain,
            List<InetAddress> resolvedAddresses,
            String reason) {

        public boolean isOk() {
            return outcome == ValidationOutcome.OK;
        }
    }

    private final Set<String> allowedPageHosts;
    private final List<String> allowedImageHostSuffixes;
    private final DnsResolver dnsResolver;

    @Autowired
    public UrlSecurityPolicy(
            @Value("${app.url-reader.allowed-page-hosts:}") List<String> configuredPageHosts,
            @Value("${app.url-reader.allowed-image-host-suffixes:}") List<String> configuredImageSuffixes) {
        this(
                configuredPageHosts == null || configuredPageHosts.isEmpty()
                        ? DEFAULT_PAGE_HOSTS
                        : configuredPageHosts,
                configuredImageSuffixes == null || configuredImageSuffixes.isEmpty()
                        ? DEFAULT_IMAGE_HOST_SUFFIXES
                        : configuredImageSuffixes,
                InetAddress::getAllByName);
    }

    public UrlSecurityPolicy(
            List<String> pageHosts,
            List<String> imageHostSuffixes,
            DnsResolver dnsResolver) {
        this.allowedPageHosts = pageHosts.stream()
                .filter(s -> s != null && !s.isBlank())
                .map(s -> s.trim().toLowerCase(Locale.ROOT))
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        this.allowedImageHostSuffixes = imageHostSuffixes.stream()
                .filter(s -> s != null && !s.isBlank())
                .map(s -> s.trim().toLowerCase(Locale.ROOT))
                .toList();
        this.dnsResolver = dnsResolver;
    }

    public ValidatedUrl validatePageUrl(String rawUrl) {
        return validate(rawUrl, false);
    }

    public ValidatedUrl validateImageUrl(String rawUrl) {
        return validate(rawUrl, true);
    }

    private ValidatedUrl validate(String rawUrl, boolean imageOnly) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return rejected(ValidationOutcome.BLOCKED_UNSAFE_URL, "Liên kết trống.");
        }
        String trimmed = rawUrl.trim();
        if (trimmed.length() > MAX_URL_LENGTH || containsControlOrWhitespace(trimmed)) {
            return rejected(ValidationOutcome.BLOCKED_UNSAFE_URL, "Liên kết chứa ký tự không hợp lệ hoặc quá dài.");
        }

        URI uri;
        try {
            uri = new URI(trimmed);
        } catch (URISyntaxException ex) {
            return rejected(ValidationOutcome.BLOCKED_UNSAFE_URL, "Định dạng URL không hợp lệ.");
        }

        String scheme = uri.getScheme();
        if (scheme == null || !"https".equalsIgnoreCase(scheme)) {
            return rejected(ValidationOutcome.BLOCKED_UNSAFE_URL, "Chỉ hỗ trợ liên kết HTTPS an toàn.");
        }
        if (uri.getRawUserInfo() != null) {
            return rejected(ValidationOutcome.BLOCKED_UNSAFE_URL, "Từ chối URL có thông tin xác thực nhúng (userinfo).");
        }
        int port = uri.getPort();
        if (port != -1 && port != 443) {
            return rejected(ValidationOutcome.BLOCKED_UNSAFE_URL, "Chỉ cho phép cổng HTTPS tiêu chuẩn (443).");
        }

        String rawHost = uri.getHost();
        if (rawHost == null || rawHost.isBlank()) {
            return rejected(ValidationOutcome.BLOCKED_UNSAFE_URL, "URL thiếu tên miền hợp lệ.");
        }
        String host = rawHost.toLowerCase(Locale.ROOT);
        if (host.endsWith(".")) {
            host = host.substring(0, host.length() - 1);
        }
        if (isIpLiteralHost(host)) {
            return rejected(ValidationOutcome.BLOCKED_UNSAFE_URL, "Từ chối truy cập trực tiếp địa chỉ IP.");
        }

        boolean allowed = imageOnly ? isAllowedImageHost(host) : allowedPageHosts.contains(host);
        if (!allowed) {
            return new ValidatedUrl(
                    ValidationOutcome.UNSUPPORTED_DOMAIN,
                    null,
                    null,
                    host,
                    List.of(),
                    "Miền " + host + " chưa nằm trong danh sách trang công khai được hỗ trợ.");
        }

        URI sanitizedUri = sanitizeUri(uri, host);
        List<InetAddress> publicAddresses;
        try {
            InetAddress[] resolved = dnsResolver.resolveAll(host);
            if (resolved == null || resolved.length == 0) {
                return rejected(ValidationOutcome.BLOCKED_UNSAFE_URL, "Không phân giải được địa chỉ máy chủ cho tên miền.");
            }
            publicAddresses = new ArrayList<>(resolved.length);
            for (InetAddress addr : resolved) {
                if (!isPublicGlobalAddress(addr)) {
                    return rejected(
                            ValidationOutcome.BLOCKED_UNSAFE_URL,
                            "Từ chối kết nối do địa chỉ đích thuộc mạng nội bộ hoặc vùng IP không công khai.");
                }
                publicAddresses.add(addr);
            }
        } catch (UnknownHostException ex) {
            return rejected(ValidationOutcome.BLOCKED_UNSAFE_URL, "Không thể phân giải DNS cho tên miền được yêu cầu.");
        }

        return new ValidatedUrl(
                ValidationOutcome.OK,
                sanitizedUri,
                sanitizedUri.toASCIIString(),
                host,
                List.copyOf(publicAddresses),
                null);
    }

    public boolean isAllowedImageHost(String host) {
        if (allowedPageHosts.contains(host)) {
            return true;
        }
        for (String suffix : allowedImageHostSuffixes) {
            if (suffix.startsWith(".")) {
                if (host.endsWith(suffix) && host.length() > suffix.length()) {
                    return true;
                }
            } else if (host.equals(suffix)) {
                return true;
            }
        }
        return false;
    }

    public static boolean isPublicGlobalAddress(InetAddress addr) {
        if (addr == null) {
            return false;
        }
        if (addr.isAnyLocalAddress()
                || addr.isLoopbackAddress()
                || addr.isLinkLocalAddress()
                || addr.isSiteLocalAddress()
                || addr.isMulticastAddress()) {
            return false;
        }
        byte[] bytes = addr.getAddress();
        if (addr instanceof Inet4Address || bytes.length == 4) {
            return isPublicIpv4(bytes);
        }
        if (addr instanceof Inet6Address && bytes.length == 16) {
            // Unwrap IPv4-mapped IPv6 (::ffff:a.b.c.d) or IPv4-compatible (::a.b.c.d)
            if (isIpv4MappedOrCompat(bytes)) {
                return isPublicIpv4(Arrays.copyOfRange(bytes, 12, 16));
            }
            int b0 = bytes[0] & 0xFF;
            int b1 = bytes[1] & 0xFF;
            // fc00::/7 (Unique Local Addresses)
            if ((b0 & 0xFE) == 0xFC) {
                return false;
            }
            // fe80::/10 (Link-local) and fec0::/10 (deprecated site-local)
            if (b0 == 0xFE && ((b1 & 0xC0) == 0x80 || (b1 & 0xC0) == 0xC0)) {
                return false;
            }
            // ff00::/8 (Multicast)
            if (b0 == 0xFF) {
                return false;
            }
            // 2001:db8::/32 (Documentation)
            if (b0 == 0x20 && b1 == 0x01 && (bytes[2] & 0xFF) == 0x0D && (bytes[3] & 0xFF) == 0xB8) {
                return false;
            }
            // 100::/64 (Discard-only)
            if (b0 == 0x01 && b1 == 0x00 && allZero(bytes, 2, 8)) {
                return false;
            }
            // 64:ff9b::/96 (NAT64)
            if (b0 == 0x00 && b1 == 0x64 && (bytes[2] & 0xFF) == 0xFF && (bytes[3] & 0xFF) == 0x9B
                    && allZero(bytes, 4, 12)) {
                return false;
            }
            return true;
        }
        return false;
    }

    private static boolean isPublicIpv4(byte[] b) {
        if (b.length != 4) {
            return false;
        }
        int a = b[0] & 0xFF;
        int c = b[1] & 0xFF;
        int d = b[2] & 0xFF;
        if (a == 0 || a == 10 || a == 127) {
            return false;
        }
        if (a == 100 && c >= 64 && c <= 127) { // CGNAT 100.64.0.0/10
            return false;
        }
        if (a == 169 && c == 254) { // Link-local / Cloud metadata
            return false;
        }
        if (a == 172 && c >= 16 && c <= 31) {
            return false;
        }
        if (a == 192 && c == 168) {
            return false;
        }
        if (a == 192 && c == 0 && (d == 0 || d == 2)) { // 192.0.0.0/24, TEST-NET-1
            return false;
        }
        if (a == 198 && (c == 18 || c == 19)) { // Benchmarking 198.18.0.0/15
            return false;
        }
        if (a == 198 && c == 51 && d == 100) { // TEST-NET-2
            return false;
        }
        if (a == 203 && c == 0 && d == 113) { // TEST-NET-3
            return false;
        }
        return a < 224; // Reject multicast & reserved 224.0.0.0/3
    }

    private static boolean isIpv4MappedOrCompat(byte[] bytes) {
        for (int i = 0; i < 10; i++) {
            if (bytes[i] != 0) {
                return false;
            }
        }
        return (bytes[10] == 0 && bytes[11] == 0)
                || ((bytes[10] & 0xFF) == 0xFF && (bytes[11] & 0xFF) == 0xFF);
    }

    private static boolean allZero(byte[] bytes, int from, int to) {
        for (int i = from; i < to; i++) {
            if (bytes[i] != 0) {
                return false;
            }
        }
        return true;
    }

    private static boolean isIpLiteralHost(String host) {
        if (host.startsWith("[") || host.contains(":")) {
            return true;
        }
        return IPV4_LITERAL.matcher(host).matches();
    }

    private static boolean containsControlOrWhitespace(String s) {
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (Character.isWhitespace(ch) || Character.isISOControl(ch)) {
                return true;
            }
        }
        return false;
    }

    public static String normalizeUrlForDedupe(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return null;
        }
        String trimmed = rawUrl.trim().replaceAll("[),.;!?\"'\\]>]+$", "");
        if (trimmed.isEmpty()) {
            return null;
        }
        try {
            URI uri = new URI(trimmed);
            String scheme = uri.getScheme();
            String rawHost = uri.getHost();
            if (scheme == null || rawHost == null || rawHost.isBlank()) {
                return trimmed;
            }
            if (!"https".equalsIgnoreCase(scheme)
                    || uri.getRawUserInfo() != null
                    || (uri.getPort() != -1 && uri.getPort() != 443)) {
                return trimmed;
            }
            String host = rawHost.toLowerCase(Locale.ROOT);
            if (host.endsWith(".")) {
                host = host.substring(0, host.length() - 1);
            }
            if (isIpLiteralHost(host)) {
                return trimmed;
            }
            return sanitizeUri(uri, host).toASCIIString();
        } catch (URISyntaxException ex) {
            return trimmed;
        }
    }

    static URI sanitizeUri(URI uri, String normalizedHost) {
        String rawPath = uri.getRawPath();
        String path = (rawPath == null || rawPath.isEmpty()) ? "/" : rawPath;
        String cleanQuery = null;

        boolean isThienNguyenTarget = "thiennguyen.app".equals(normalizedHost)
                && THIEN_NGUYEN_PATH.matcher(path).matches();
        if (!isThienNguyenTarget && uri.getRawQuery() != null && !uri.getRawQuery().isBlank()) {
            String[] pairs = uri.getRawQuery().split("&");
            List<String> kept = new ArrayList<>();
            for (String p : pairs) {
                if (p.isEmpty()) {
                    continue;
                }
                int eq = p.indexOf('=');
                String name = eq >= 0 ? p.substring(0, eq) : p;
                if (!TRACKING_PARAM_NAME.matcher(name).matches()) {
                    kept.add(p);
                }
            }
            if (!kept.isEmpty()) {
                cleanQuery = String.join("&", kept);
            }
        }

        try {
            return new URI("https", null, normalizedHost, -1, path, cleanQuery, null);
        } catch (URISyntaxException ex) {
            return uri;
        }
    }

    private static ValidatedUrl rejected(ValidationOutcome outcome, String reason) {
        return new ValidatedUrl(outcome, null, null, null, List.of(), reason);
    }
}
