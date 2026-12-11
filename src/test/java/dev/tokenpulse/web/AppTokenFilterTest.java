package dev.tokenpulse.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.tokenpulse.app.AppSession;
import dev.tokenpulse.config.TokenPulseProperties;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;

class AppTokenFilterTest {

    private static AppSession session(boolean appMode) {
        TokenPulseProperties props = new TokenPulseProperties();
        props.getTokenpulse().getApp().setEnabled(appMode);
        return new AppSession(props, e -> { });
    }

    private static MockHttpServletResponse run(LocalOnlyFilter filter, MockHttpServletRequest request) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());
        return response;
    }

    private static MockHttpServletRequest localGet(String uri) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", uri);
        request.setLocalPort(7788);
        request.addHeader("Host", "127.0.0.1:7788");
        return request;
    }

    @Test
    void browserModeNeedsNoToken() throws Exception {
        LocalOnlyFilter filter = new LocalOnlyFilter(new ObjectMapper(), session(false));
        assertThat(run(filter, localGet("/api/v1/overview")).getStatus()).isEqualTo(200);
    }

    @Test
    void appModeAcceptsHeaderOrCookieAndRejectsEverythingElse() throws Exception {
        AppSession session = session(true);
        LocalOnlyFilter filter = new LocalOnlyFilter(new ObjectMapper(), session);

        MockHttpServletResponse missing = run(filter, localGet("/api/v1/overview"));
        assertThat(missing.getStatus()).isEqualTo(403);
        assertThat(missing.getContentAsString()).contains("MISSING_APP_TOKEN");

        MockHttpServletRequest wrong = localGet("/");
        wrong.addHeader(AppSession.TOKEN_HEADER, "not-the-token");
        assertThat(run(filter, wrong).getStatus()).isEqualTo(403);

        MockHttpServletRequest header = localGet("/api/v1/overview");
        header.addHeader(AppSession.TOKEN_HEADER, session.token());
        assertThat(run(filter, header).getStatus()).isEqualTo(200);

        MockHttpServletRequest cookie = localGet("/index.html");
        cookie.setCookies(new Cookie(AppSession.TOKEN_COOKIE, session.token()));
        assertThat(run(filter, cookie).getStatus()).isEqualTo(200);
    }

    @Test
    void appModeStillRequiresCsrfHeaderForWrites() throws Exception {
        AppSession session = session(true);
        LocalOnlyFilter filter = new LocalOnlyFilter(new ObjectMapper(), session);
        MockHttpServletRequest post = localGet("/api/v1/app/state");
        post.setMethod("POST");
        post.addHeader(AppSession.TOKEN_HEADER, session.token());
        MockHttpServletResponse response = run(filter, post);
        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(response.getContentAsString()).contains("MISSING_CSRF_HEADER");
    }
}
