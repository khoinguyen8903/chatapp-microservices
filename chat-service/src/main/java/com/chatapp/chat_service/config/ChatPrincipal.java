package com.chatapp.chat_service.config;

import java.security.Principal;

public record ChatPrincipal(String id, String displayName) implements Principal {
    @Override public String getName() { return id; }
}
