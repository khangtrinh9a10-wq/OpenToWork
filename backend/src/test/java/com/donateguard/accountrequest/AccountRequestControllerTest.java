package com.donateguard.accountrequest;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.donateguard.accountrequest.AccountRequestController.Submission;
import com.donateguard.common.exception.AppException;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class AccountRequestControllerTest {
    private Submission sample(String kind,String sponsor,String number,String url,boolean consent) {
        return new Submission(kind,sponsor,"DEMO ONLY","970422",number,url,consent);
    }
    private final String url="https://example.org/publication";
    @Test void sponsorAndConsentAreRequired() {
        for(String kind:new String[]{"PERSONAL","ORGANIZATION"}) {
            assertThatThrownBy(()->AccountRequestController.validate(sample(kind," ","0001",url,true)))
                    .isInstanceOf(AppException.class);
            assertThatThrownBy(()->AccountRequestController.validate(sample(kind,"Demo","0001",url,false)))
                    .isInstanceOf(AppException.class);
        }
    }
    @Test void rejectUnusableEvidence() {
        for (String bad:new String[]{"","javascript:alert(1)","ftp://example.org/p","https://localhost/p","https://127.0.0.1/p",
                "https://user@example.org/path","https://example.org/has space"})
            assertThatThrownBy(()->AccountRequestController.validate(sample("PERSONAL","Demo","0001",bad,true)))
                    .isInstanceOf(AppException.class);
    }
    @Test void acceptDemoFriendlyUrlsAndFormattedStks() {
        var home = AccountRequestController.validate(sample("ORGANIZATION","Quỹ Demo","0001-2345.67","https://quybongsen.org",true));
        assertThat(home.accountNumber()).isEqualTo("0001234567");
        assertThat(home.sourceUrl()).isEqualTo("https://quybongsen.org");

        var homeSlash = AccountRequestController.validate(sample("ORGANIZATION","Quỹ Demo","0001 2345","https://quybongsen.org/",true));
        assertThat(homeSlash.sourceUrl()).isEqualTo("https://quybongsen.org/");

        var fb = AccountRequestController.validate(sample("PERSONAL","Quỹ Demo","0001_2345","https://www.facebook.com/photo/?fbid=12345&set=a.1",true));
        assertThat(fb.sourceUrl()).isEqualTo("https://www.facebook.com/photo/?fbid=12345&set=a.1");

        var fragment = AccountRequestController.validate(sample("ORGANIZATION","Quỹ Demo","0001","https://quybongsen.org/#donate",true));
        assertThat(fragment.sourceUrl()).isEqualTo("https://quybongsen.org/#donate");

        var bare = AccountRequestController.validate(sample("ORGANIZATION","Quỹ Demo","0001","quybongsen.org/ung-ho",true));
        assertThat(bare.sourceUrl()).isEqualTo("https://quybongsen.org/ung-ho");

        var upgraded = AccountRequestController.validate(sample("ORGANIZATION","Quỹ Demo","0001","http://example.org/p",true));
        assertThat(upgraded.sourceUrl()).isEqualTo("https://example.org/p");
    }
    @Test void rejectInvalidAccountsAndRoles() {
        for (String bad:new String[]{"","****","123","0000","00a1","12345678901234567890"})
            assertThatThrownBy(()->AccountRequestController.validate(sample("PERSONAL","Demo",bad,url,true)))
                    .isInstanceOf(AppException.class);
        assertThatThrownBy(()->AccountRequestController.validate(sample("ADMIN","Demo","0001",url,true)))
                .isInstanceOf(AppException.class);
    }
    @Test void retriesReturnOnlyPendingAndPreserveZeros() {
        JdbcTemplate db=mock(JdbcTemplate.class);
        when(db.queryForObject(anyString(),eq(Boolean.class),eq("970422"))).thenReturn(true);
        var api=new AccountRequestController(db);
        var s=sample("PERSONAL","Demo","00 01",url,true);
        assertThat(api.submit(s).status()).isEqualTo("PENDING");
        verify(db).update(contains("INSERT INTO dg_review.requests"),eq("PERSONAL"),eq("Demo"),
                eq("DEMO ONLY"),eq("970422"),eq("0001"),eq(url));
    }
}
