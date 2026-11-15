package com.jobx.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.io.IOException;
import java.io.InputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RequestSizeLimitFilterTest {

    private final RequestSizeLimitFilter filter = new RequestSizeLimitFilter(10);

    @Test
    void declaredOversizedBodyIs413AndNeverReachesTheChain() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/auth/register");
        request.setContent(new byte[11]);
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertThat(response.getStatus()).isEqualTo(413);
        assertThat(response.getContentAsString()).contains("\"code\":\"payload_too_large\"");
        assertThat(chain.getRequest()).isNull();
    }

    @Test
    void bodyAtTheCapPassesThroughReadable() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/auth/login");
        request.setContent(new byte[10]);
        byte[][] seen = new byte[1][];
        FilterChain chain = (req, res) -> seen[0] = req.getInputStream().readAllBytes();

        filter.doFilter(request, new MockHttpServletResponse(), chain);

        assertThat(seen[0]).hasSize(10);
    }

    @Test
    void undeclaredLengthFailsOnceTheStreamPassesTheCap() throws Exception {
        // Chunked: no Content-Length, so the stream itself has to stop it.
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/profile/filter") {
            @Override
            public long getContentLengthLong() {
                return -1;
            }
        };
        request.setContent(new byte[11]);
        HttpServletRequest[] wrapped = new HttpServletRequest[1];
        FilterChain chain = (req, res) -> wrapped[0] = (HttpServletRequest) req;

        filter.doFilter(request, new MockHttpServletResponse(), chain);

        InputStream in = wrapped[0].getInputStream();
        assertThatThrownBy(in::readAllBytes).isInstanceOf(IOException.class);
    }
}
