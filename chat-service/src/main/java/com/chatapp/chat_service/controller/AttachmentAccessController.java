package com.chatapp.chat_service.controller;

import com.chatapp.chat_service.service.ChatMessageService;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/internal/attachment")
public class AttachmentAccessController {
    private final ChatMessageService messages;

    public AttachmentAccessController(ChatMessageService messages) { this.messages = messages; }

    @GetMapping("/read")
    public boolean canRead(@RequestParam String url, @RequestParam String sender, @RequestParam String caller) {
        return messages.canDownload(url, sender, caller);
    }

    @GetMapping("/referenced")
    public boolean referenced(@RequestParam String url) {
        return messages.referencedAttachment(url);
    }
}
