package com.example.commerce.service;

import com.example.commerce.global.CustomMetrics;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;

import com.example.commerce.repository.ProductRepository;

@Slf4j
@Service
public class DbCheckService {

    private final ProductRepository productRepository;
    private final CustomMetrics customMetrics;

    public DbCheckService(ProductRepository productRepository, CustomMetrics customMetrics) {
        this.productRepository = productRepository;
        this.customMetrics = customMetrics;
    }

    @Cacheable(value = "productCount")
    public long productCount() {
        long start = System.currentTimeMillis();

        // @Cacheable 본문은 캐시 미스일 때만 실행되므로 여기서 미스를 기록합니다.
        // 적중(hit)은 프록시 단계에서 처리되어 본문이 호출되지 않으므로,
        // spring.cache.redis.enable-statistics 로 노출되는 cache_gets_total{result="hit"}를 사용합니다.
        customMetrics.cacheMiss();
        log.info("[redis - cache test] DB 조회 실행 - product count");

        long count = productRepository.count();
        long elapsed = System.currentTimeMillis() - start;

        customMetrics.recordDbQuery(elapsed);
        return count;
    }
}
