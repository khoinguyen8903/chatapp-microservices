package com.chatapp.chat_service;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {
        "JWT_SECRET=local-signing-key-used-only-for-context-tests",
        "app.kafka.enabled=false"
})
class ChatServiceApplicationTests {

	@Test
	void contextLoads() {
	}

}
