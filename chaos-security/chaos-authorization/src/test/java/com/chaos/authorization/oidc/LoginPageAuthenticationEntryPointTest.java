package com.chaos.authorization.oidc;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.InsufficientAuthenticationException;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;

class LoginPageAuthenticationEntryPointTest {

    private final LoginPageAuthenticationEntryPoint entryPoint = new LoginPageAuthenticationEntryPoint(
            "/login", "return_to", "/oauth2/authorize", new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED));

    @Test
    void shouldRedirectBrowserToLoginPageWithLocalReturnAddress() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/oauth2/authorize");
        request.setQueryString("response_type=code&client_id=app&state=a%20b");
        MockHttpServletResponse response = new MockHttpServletResponse();

        entryPoint.commence(request, response, new InsufficientAuthenticationException("login required"));

        assertThat(response.getRedirectedUrl()).isEqualTo(
                "/login?return_to=%2Foauth2%2Fauthorize%3Fresponse_type%3Dcode%26client_id%3Dapp%26state%3Da%2520b");
    }

    /**
     * 授权端点之外的请求保持原来的入口，不跳登录页。
     */
    @Test
    void shouldFallBackOutsideAuthorizationEndpoint() throws Exception {
        MockHttpServletResponse userInfo = new MockHttpServletResponse();
        entryPoint.commence(new MockHttpServletRequest("GET", "/userinfo"), userInfo,
                new InsufficientAuthenticationException("login required"));
        MockHttpServletResponse post = new MockHttpServletResponse();
        entryPoint.commence(new MockHttpServletRequest("POST", "/oauth2/authorize"), post,
                new InsufficientAuthenticationException("login required"));

        assertThat(userInfo.getStatus()).isEqualTo(401);
        assertThat(userInfo.getRedirectedUrl()).isNull();
        assertThat(post.getStatus()).isEqualTo(401);
    }

    @Test
    void shouldAppendReturnParameterToLoginPageWithQuery() {
        LoginPageAuthenticationEntryPoint withQuery = new LoginPageAuthenticationEntryPoint(
                "https://sso.example.com/login?theme=dark", "next", "/oauth2/authorize",
                new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED));

        assertThat(withQuery.loginPageUrl(new MockHttpServletRequest("GET", "/oauth2/authorize")))
                .isEqualTo("https://sso.example.com/login?theme=dark&next=%2Foauth2%2Fauthorize");
    }
}
