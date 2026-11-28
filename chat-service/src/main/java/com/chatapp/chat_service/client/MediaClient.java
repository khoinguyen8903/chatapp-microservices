package com.chatapp.chat_service.client;

import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

@FeignClient(name = "media-service", url = "${MEDIA_SERVICE_URL:http://media-service:8083}")
public interface MediaClient {
    @GetMapping("/internal/chat-upload")
    boolean ownsChatUpload(@RequestParam("url") String url, @RequestParam("sender") String sender);
}
