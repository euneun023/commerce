package com.example.commerce.global;

import com.example.commerce.controller.HealthController;
import com.example.commerce.service.DbCheckService;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * 실제 DispatcherServlet 흐름에서 필터가 원본 URI 대신 라우트 패턴을 라벨로 쓰는지 확인합니다.
 */
@WebMvcTest(HealthController.class)
@Import({CustomMetrics.class, HttpMetricsFilterWebTest.RegistryConfig.class})
class HttpMetricsFilterWebTest {

    @TestConfiguration
    static class RegistryConfig {
        @Bean
        MeterRegistry meterRegistry() {
            return new SimpleMeterRegistry();
        }
    }

    @Autowired
    MockMvc mockMvc;

    @Autowired
    MeterRegistry registry;

    @MockitoBean
    DbCheckService dbCheckService;

    @Test
    void recordsRoutePatternForMatchedAndUnmatchedRequests() throws Exception {
        mockMvc.perform(get("/healthz"));
        mockMvc.perform(get("/does-not-exist-1"));
        mockMvc.perform(get("/does-not-exist-2"));

        assertThat(registry.get("http_request_total").tag("path", "/healthz").counter().count())
                .isEqualTo(1.0);
        // 컨트롤러에 없는 경로는 Spring Boot 기본 정적 리소스 핸들러 패턴(/**)으로 묶입니다.
        // 원본 URI(/does-not-exist-1, -2)가 라벨로 남지 않아 시계열 수가 늘어나지 않습니다.
        assertThat(registry.get("http_request_total").tag("path", "/**").counter().count())
                .isEqualTo(2.0);
        assertThat(registry.get("http_request_total").counters())
                .extracting(c -> c.getId().getTag("path"))
                .doesNotContain("/does-not-exist-1", "/does-not-exist-2");
    }
}
