package com.chatapp.api_gateway.config;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.actuate.health.*;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@Component
public class ServicesHealth implements ReactiveHealthIndicator {
    private final WebClient client = WebClient.create();
    private final List<String> services = List.of("auth-service:8081", "chat-service:8082",
            "media-service:8083", "friend-service:8085", "notification-service:8080");

    @Override
    public Mono<Health> health() {
        return Flux.fromIterable(services).flatMap(service -> client.get()
                        .uri("http://" + service + "/actuator/health").retrieve().toBodilessEntity()
                        .timeout(Duration.ofSeconds(2)))
                .then(Mono.just(Health.up().build())).onErrorReturn(Health.down().build());
    }
}
