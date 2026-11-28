package com.chatapp.api_gateway;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = "jwt.secret=local-test-key-for-gateway-context-only")
class ApiGatewayApplicationTests {

	@Test
	void contextLoads() {
	}

}
