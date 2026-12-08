package com.rmrx.delvequery.chat.ws;

import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code delveq.chat.ws.*}.
 *
 * @param allowedOrigins origin patterns a browser may connect from (the dev UI runs on another port)
 */
@ConfigurationProperties("delveq.chat.ws")
public record ChatWebSocketProperties(
        @DefaultValue({"http://localhost:*", "http://127.0.0.1:*"}) List<String> allowedOrigins) {
}
