package com.example.commerce.controller;

import com.example.commerce.global.CustomMetrics;
import com.example.commerce.service.DbCheckService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * DB/Redis 없이 웹 계층만 띄워 헬스체크 엔드포인트 계약을 검증합니다.
 * /healthz 는 liveness/readiness probe와 k6 부하 테스트 대상이므로 응답이 바뀌면 배포가 실패합니다.
 */
@WebMvcTest(HealthController.class)
class HealthControllerTest {

    @Autowired
    MockMvc mockMvc;

    @MockitoBean
    DbCheckService dbCheckService;

    @MockitoBean
    CustomMetrics customMetrics;

    @Test
    void healthzReturns200WithoutTouchingDb() throws Exception {
        mockMvc.perform(get("/healthz"))
                .andExpect(status().isOk())
                .andExpect(content().string("200 OK"));
    }

    @Test
    void dbzReportsProductCount() throws Exception {
        given(dbCheckService.productCount()).willReturn(3L);

        mockMvc.perform(get("/dbz"))
                .andExpect(status().isOk())
                .andExpect(content().string("DB OK, product count: 3"));
    }

    @Test
    void statusReturnsLive() throws Exception {
        mockMvc.perform(get("/status"))
                .andExpect(status().isOk())
                .andExpect(content().string("live"));
    }
}
