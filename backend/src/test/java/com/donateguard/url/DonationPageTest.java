package com.donateguard.url;

import static org.assertj.core.api.Assertions.assertThat;

import com.donateguard.url.SafeHttpFetcher.RawHttpResponse;
import com.donateguard.url.ThienNguyenParser.StructuredAccount;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class DonationPageTest {
    private static final String LOTUS = "https://quybongsen.org/dong-gop/21841/";
    private static final String CHILDREN = "https://nangbuoctuoitho.org/quyen-gop/";
    private final UrlSecurityPolicy policy = new UrlSecurityPolicy(
            UrlSecurityPolicy.DEFAULT_PAGE_HOSTS, UrlSecurityPolicy.DEFAULT_IMAGE_HOST_SUFFIXES,
            host -> new InetAddress[] {InetAddress.getByName("8.8.8.8")});

    private ArticleIngestionService service(String html, String svg) {
        return new ArticleIngestionService(policy, new SafeHttpFetcher(policy,
                (target, max, connect, read, image) -> new RawHttpResponse(
                        200, image ? "image/svg+xml" : "text/html", null, null,
                        (image ? svg : html).getBytes(StandardCharsets.UTF_8))));
    }

    @Test
    void onlySelectedHostsAndVietQrForImages() {
        assertThat(policy.validatePageUrl(LOTUS).isOk()).isTrue();
        assertThat(policy.validatePageUrl(CHILDREN).isOk()).isTrue();
        assertThat(policy.validatePageUrl("https://unknown.org").isOk()).isFalse();
        assertThat(policy.validateImageUrl("https://img.vietqr.io/image/test").isOk()).isTrue();
        assertThat(policy.validatePageUrl("https://img.vietqr.io/image/test").isOk()).isFalse();
    }

    @Test
    void directTransferReadsBothCurrenciesWithoutHotlineOrAmounts() {
        var a = service("""
                <form>0900000000 100.000 <div id="boxThongTinTaiKhoanNganHang_Bank">
                <b>QUY THU NGHIEM</b><br>00 1234 5678 (VND)<br>12 3456 7890 (USD)<br>
                Ngân hàng TMCP Á Châu (ACB)<br>Swift Code ASCBVNVX</div></form>
                """, "").ingest(CHILDREN, 3);
        assertThat(a.fetchStatus()).isEqualTo("SUCCESS");
        assertThat(a.structuredAccounts()).extracting(StructuredAccount::normalizedStk)
                .containsExactly("0012345678", "1234567890");
        assertThat(a.structuredAccounts()).allMatch(acc -> "970416".equals(acc.bankBin()));
    }

    private static final String CARD = """
            <div class="entry-content"><img src="https://img.vietqr.io/image/970416-0000123456-demo.jpg"></div>
            """;
    private static final String SVG = """
            <svg><rect width="21" height="21" fill="#ffffff"/><path fill="#111111" d="M0 0h7v1h-7zM20 20h1v1h-1z" shape-rendering="crispEdges"/></svg>
            """;

    @Test
    void vietQrGridBecomesPngForIndependentWorkerDecoding() {
        var a = service(CARD, SVG).ingest(LOTUS, 3);
        assertThat(a.fetchStatus()).isEqualTo("SUCCESS");
        assertThat(a.articleImages()).hasSize(1);
        assertThat(a.cardQrLinkages().getFirst().normalizedStk()).isEqualTo("0000123456");
        assertThat(a.skipOcrForArticleImages()).isTrue();
    }

    @Test
    void guideReadsAccountColumnsAndSkipsContacts() {
        var guide = service("""
                <table><tr><td>Tên tài khoản</td><td>Số tài khoản</td><td>Ngân hàng</td></tr>
                <tr><td>QUY THU NGHIEM</td><td>0000001234 (Dự án 7)</td><td>Vietcombank</td></tr></table>
                <table><tr><td>Địa chỉ</td><td>Hotline</td><td>Giờ mở cửa</td></tr>
                <tr><td>Thử</td><td>0987654321</td><td>08h00</td></tr></table>
                """, "").ingest("https://quybongsen.org/huong-dan-dong-gop", 1);
        assertThat(guide.structuredAccounts()).extracting(StructuredAccount::normalizedStk)
                .containsExactly("0000001234");
    }

    @Test
    void duplicateCurrencyDoesNotCountAsTwoTransferOptions() {
        String twoVnd = """
                <div id="boxThongTinTaiKhoanNganHang_Bank">
                <b>QUY THU NGHIEM</b><br>00 1234 5678 (VND)<br>12 3456 7890 (VND)<br>ACB</div>
                """;
        assertThat(service(twoVnd, "").ingest(CHILDREN, 1).fetchStatus()).isEqualTo("PARTIAL");
    }

    @Test
    void missingOrUnreadableEvidenceRemainsPartial() {
        assertThat(service(CARD, SVG).ingest(LOTUS, 0).fetchStatus()).isEqualTo("PARTIAL");
        assertThat(service(CARD, SVG.replace("M20", "M99")).ingest(LOTUS, 1).fetchStatus()).isEqualTo("PARTIAL");
        assertThat(service(CARD.replace("img.vietqr.io", "other.org"), SVG)
                .ingest(LOTUS, 1).fetchStatus()).isEqualTo("PARTIAL");
        assertThat(service("<form>0900000000</form>", "").ingest(CHILDREN, 1).fetchStatus()).isEqualTo("PARTIAL");
    }
}
