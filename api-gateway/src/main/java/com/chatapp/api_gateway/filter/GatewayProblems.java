package com.chatapp.api_gateway.filter;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.web.reactive.error.ErrorWebExceptionHandler;
import org.springframework.core.annotation.Order;
import org.springframework.http.*;
import org.springframework.stereotype.Component;
import org.springframework.web.ErrorResponse;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import java.net.URI;

@Component
@Order(-2)
public class GatewayProblems implements ErrorWebExceptionHandler {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Override
    public Mono<Void> handle(ServerWebExchange exchange, Throwable failure) {
        if (exchange.getResponse().isCommitted()) return Mono.error(failure);
        var status = failure instanceof ErrorResponse e ? e.getStatusCode() : HttpStatus.INTERNAL_SERVER_ERROR;
        var title = HttpStatus.resolve(status.value());
        return write(exchange, status, title == null ? "Gateway error" : title.getReasonPhrase());
    }

    static Mono<Void> write(ServerWebExchange exchange, HttpStatusCode status, String detail) {
        var response = exchange.getResponse();
        response.setStatusCode(status);
        response.getHeaders().setContentType(MediaType.APPLICATION_PROBLEM_JSON);
        if (status.value() == 401) response.getHeaders().set(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        var problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setInstance(URI.create(exchange.getRequest().getURI().getRawPath()));
        try {
            return response.writeWith(Mono.just(response.bufferFactory().wrap(JSON.writeValueAsBytes(problem))));
        } catch (JsonProcessingException error) {
            return Mono.error(error);
        }
    }
}
