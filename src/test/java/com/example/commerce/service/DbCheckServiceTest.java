package com.example.commerce.service;

import com.example.commerce.global.CustomMetrics;
import com.example.commerce.repository.ProductRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * @Cacheable("productCount") 동작을 Redis 대신 인메모리 CacheManager로 검증합니다.
 * 캐시 적중 시 Repository(DB)가 다시 호출되지 않아야 합니다.
 */
@SpringJUnitConfig(DbCheckServiceTest.CacheTestConfig.class)
class DbCheckServiceTest {

    @Configuration
    @EnableCaching
    @Import(DbCheckService.class)
    static class CacheTestConfig {
        @Bean
        CacheManager cacheManager() {
            return new ConcurrentMapCacheManager("productCount");
        }
    }

    @Autowired
    DbCheckService dbCheckService;

    @MockitoBean
    ProductRepository productRepository;

    @MockitoBean
    CustomMetrics customMetrics;

    @Test
    void secondCallIsServedFromCache() {
        given(productRepository.count()).willReturn(5L);

        assertThat(dbCheckService.productCount()).isEqualTo(5L);
        assertThat(dbCheckService.productCount()).isEqualTo(5L);

        verify(productRepository, times(1)).count();
        verify(customMetrics, times(1)).recordDbQuery(anyLong());
        verify(customMetrics, times(1)).cacheMiss();
    }
}
