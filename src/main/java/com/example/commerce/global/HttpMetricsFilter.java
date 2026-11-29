package com.example.commerce.global;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerMapping;

import java.io.IOException;

@Component
public class HttpMetricsFilter extends OncePerRequestFilter {
    private final CustomMetrics customMetrics;

    public HttpMetricsFilter(CustomMetrics customMetrics){
        this.customMetrics = customMetrics;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        filterChain.doFilter(request, response);

        String path = resolvePathLabel(request);
        String status = String.valueOf(response.getStatus());

        customMetrics.incrementHttpRequest(path, status);
    }

    /**
     * 메트릭 path 라벨에는 원본 URI 대신 매칭된 라우트 패턴을 사용합니다.
     * 원본 URI를 그대로 쓰면 스캐너/봇이 임의 경로를 호출할 때마다 새로운 시계열이 생겨
     * Prometheus cardinality가 무한히 증가할 수 있습니다.
     * 컨트롤러에 없는 경로는 Spring Boot 정적 리소스 핸들러 패턴("/**")으로 묶이고,
     * 패턴 속성 자체가 없는 경우(필터 단계에서 끝난 요청 등)는 "UNMATCHED"로 묶습니다.
     */
    static String resolvePathLabel(HttpServletRequest request) {
        Object pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        if (pattern instanceof String p && !p.isBlank()) {
            return p;
        }
        return "UNMATCHED";
    }
}
