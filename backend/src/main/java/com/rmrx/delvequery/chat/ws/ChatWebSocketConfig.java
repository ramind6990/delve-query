package com.rmrx.delvequery.chat.ws;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

/** Registers the chat WebSocket at {@code /api/chat/ws}. */
@Configuration
@EnableWebSocket
public class ChatWebSocketConfig implements WebSocketConfigurer {

    public static final String PATH = "/api/chat/ws";

    private final ChatWebSocketHandler handler;
    private final ChatWebSocketProperties props;

    public ChatWebSocketConfig(ChatWebSocketHandler handler, ChatWebSocketProperties props) {
        this.handler = handler;
        this.props = props;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(handler, PATH)
                .setAllowedOriginPatterns(props.allowedOrigins().toArray(String[]::new));
    }
}
