package com.example.commerce;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * 전체 컨텍스트 로딩 테스트는 MariaDB/Redis 연결이 필요하므로 integration 태그로 분리합니다.
 * 실행: ./gradlew integrationTest (docker compose로 DB를 띄운 뒤)
 */
@Tag("integration")
@SpringBootTest
class CommerceApplicationTests {

	@Test
	void contextLoads() {
	}

}
