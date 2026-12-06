package com.example.claim;

import com.example.claim.support.MySqlTestcontainers;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;

@SpringBootTest
@ImportTestcontainers(MySqlTestcontainers.class)
class ClaimServiceApplicationTests {

	@Test
	void contextLoads() {
	}

}
