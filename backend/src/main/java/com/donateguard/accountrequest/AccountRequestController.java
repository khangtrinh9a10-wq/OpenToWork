package com.donateguard.accountrequest;

import com.donateguard.common.exception.AppException;
import java.net.URI;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/account-requests")
@RequiredArgsConstructor
public class AccountRequestController {
    private final JdbcTemplate db;

    public record Bank(String bin, String name) {}
    public record Submission(String applicantType, String organizationName, String accountHolder,
                             String bankBin, String accountNumber, String sourceUrl, Boolean publicationConsent) {}
    public record Receipt(String status, String message) {}

    @GetMapping("/banks")
    public List<Bank> banks() {
        try {
            return db.query("SELECT bin,name FROM dg_review.banks ORDER BY name",
                    (rs,i) -> new Bank(rs.getString(1),rs.getString(2)));
        } catch (DataAccessException e) {
            throw unavailable();
        }
    }

    @PostMapping(consumes=MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Receipt submit(@RequestBody Submission input) {
        Submission s = validate(input);
        try {
            if (!Boolean.TRUE.equals(db.queryForObject(
                    "SELECT EXISTS (SELECT 1 FROM dg_review.banks WHERE bin=?)", Boolean.class, s.bankBin()))) {
                throw invalid("Hãy chọn một ngân hàng trong danh sách.");
            }
            // Never accept caller-supplied status, organization ID or reviewer.
            db.update("""
                    INSERT INTO dg_review.requests
                    (applicant_type,organization_name,account_holder,bank_bin,normalized_stk,source_url,publication_consent)
                    VALUES (?,?,?,?,?,?,true) ON CONFLICT DO NOTHING
                    """, s.applicantType(), s.organizationName(), s.accountHolder(),
                    s.bankBin(), s.accountNumber(), s.sourceUrl());
        } catch (DataAccessException e) {
            throw unavailable();
        }
        // Same response for retries. No private ticket or account lookup is exposed.
        return new Receipt("PENDING","Đề nghị đang chờ nhóm DonateGuard đối chiếu.");
    }

    static Submission validate(Submission s) {
        if (s == null || !("PERSONAL".equals(s.applicantType()) || "ORGANIZATION".equals(s.applicantType())))
            throw invalid("Hãy chọn cá nhân hoặc tổ chức.");
        if (!Boolean.TRUE.equals(s.publicationConsent()))
            throw invalid("Cần xác nhận quyền gửi và đồng ý công khai sau khi duyệt.");
        String org = label(s.organizationName(),180,"Vui lòng nhập tên tổ chức công bố tài khoản.");
        String holder = label(s.accountHolder(),150,"Vui lòng nhập đúng tên chủ tài khoản.");
        if (s.bankBin()==null || !s.bankBin().matches("[0-9]{6}"))
            throw invalid("Hãy chọn ngân hàng.");
        String number = s.accountNumber()==null ? "" : s.accountNumber().replace(" ","");
        if (!number.matches("[0-9]{4,19}") || number.matches("0+"))
            throw invalid("Số tài khoản cần từ 4 đến 19 chữ số, giữ nguyên số 0 ở đầu.");
        String url = s.sourceUrl()==null ? "" : s.sourceUrl().strip();
        if (!publicSource(url)) throw invalid("Cần đường dẫn HTTPS công khai đến trang của tổ chức, không có thông tin đăng nhập hoặc mã theo dõi.");
        return new Submission(s.applicantType(),org,holder,s.bankBin(),number,url,true);
    }

    private static boolean publicSource(String url) {
        // Store evidence as plain text only. No network request is made here.
        if (url.length()>1000 || !url.startsWith("https://") || url.matches(".*[\\p{Cc}\\p{Cf}].*")) return false;
        try {
            URI u = URI.create(url);
            String h = u.getHost();
            return h!=null && h.matches("(?i)[a-z0-9.-]+\\.[a-z]{2,63}")
                    && !h.matches("(?i).*\\.(local|internal|localhost|invalid|test|example|onion)")
                    && u.getRawUserInfo()==null && u.getPort()==-1 && u.getRawQuery()==null
                    && u.getRawFragment()==null && u.getRawPath().length()>1;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static String label(String value,int max,String message) {
        String text = value==null ? "" : value.strip();
        if (text.length()<2 || text.length()>max || text.matches("(?s).*[\\p{Cc}\\p{Cf}<>].*")
                || text.codePoints().noneMatch(Character::isLetter)) throw invalid(message);
        return text;
    }

    private static AppException invalid(String text) {
        return new AppException(HttpStatus.BAD_REQUEST,"INVALID_INPUT",text);
    }

    private static AppException unavailable() {
        return new AppException(HttpStatus.SERVICE_UNAVAILABLE,"REQUESTS_UNAVAILABLE",
                "Chưa thể tiếp nhận đề nghị. Vui lòng thử lại sau.",true);
    }
}
