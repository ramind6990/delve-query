package com.rmrx.delvequery.api;

import java.util.List;

import com.rmrx.delvequery.chat.ChatDatasources;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** What the chat page needs besides its WebSocket: the datasources it can ask about. */
@RestController
@RequestMapping("/api/chat")
@PreAuthorize("hasAnyRole('ADMIN', 'STAFF')")
public class ChatController {

    /** A datasource with a finished harvest. */
    public record ChatDatasource(String name) {
    }

    private final ChatDatasources datasources;

    public ChatController(ChatDatasources datasources) {
        this.datasources = datasources;
    }

    /** Datasources with a finished harvest, sorted; empty when none is harvested yet. */
    @GetMapping("/datasources")
    public List<ChatDatasource> datasources() {
        return datasources.ready().stream().map(ChatDatasource::new).toList();
    }
}
