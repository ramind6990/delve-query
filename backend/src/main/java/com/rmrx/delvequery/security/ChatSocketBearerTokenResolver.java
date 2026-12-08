package com.rmrx.delvequery.security;

import com.rmrx.delvequery.chat.ws.ChatWebSocketConfig;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.oauth2.server.resource.web.BearerTokenResolver;
import org.springframework.security.oauth2.server.resource.web.DefaultBearerTokenResolver;

/**
 * The bearer token of a request: the {@code Authorization} header, or, on the chat socket's handshake only, the
 * {@code access_token} query parameter (a browser cannot set headers on a WebSocket handshake).
 */
final class ChatSocketBearerTokenResolver implements BearerTokenResolver {

    private final DefaultBearerTokenResolver header = new DefaultBearerTokenResolver();
    private final DefaultBearerTokenResolver headerOrQuery = new DefaultBearerTokenResolver();

    ChatSocketBearerTokenResolver() {
        headerOrQuery.setAllowUriQueryParameter(true);
    }

    @Override
    public String resolve(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        return ChatWebSocketConfig.PATH.equals(path) ? headerOrQuery.resolve(request) : header.resolve(request);
    }
}
