package com.example.commerce.global;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.HandlerMapping;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * http_request_total 의 path 라벨이 원본 URI가 아니라 라우트 패턴으로 기록되는지 검증합니다.
 */
class HttpMetricsFilterTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final HttpMetricsFilter filter = new HttpMetricsFilter(new CustomMetrics(registry));

    @Test
    void usesMatchedRoutePatternAsPathLabel() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/healthz");
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/healthz");

        filter.doFilter(request, new MockHttpServletResponse(), new MockFilterChain());

        assertThat(registry.get("http_request_total").tag("path", "/healthz").tag("status", "200")
                .counter().count()).isEqualTo(1.0);
    }

    @Test
    void unmatchedRequestsShareOneSeries() throws Exception {
        for (String uri : new String[]{"/wp-admin", "/.env", "/random-123"}) {
            MockHttpServletResponse response = new MockHttpServletResponse();
            response.setStatus(404);
            filter.doFilter(new MockHttpServletRequest("GET", uri), response, new MockFilterChain());
        }

        assertThat(registry.get("http_request_total").counters()).hasSize(1);
        assertThat(registry.get("http_request_total").tag("path", "UNMATCHED").counter().count())
                .isEqualTo(3.0);
    }
}
