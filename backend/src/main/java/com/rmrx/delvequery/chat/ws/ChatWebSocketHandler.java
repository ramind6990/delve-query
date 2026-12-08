package com.rmrx.delvequery.chat.ws;

import java.io.IOException;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import com.rmrx.delvequery.chat.session.ChatSessionService;
import com.rmrx.delvequery.chat.session.ChatSessionService.Answered;
import com.rmrx.delvequery.chat.session.ChatSessionService.ClearReason;
import com.rmrx.delvequery.chat.session.ChatSessionService.ContextState;
import com.rmrx.delvequery.chat.session.ChatSessionService.Refused;
import com.rmrx.delvequery.chat.session.ChatSessionService.SessionView;
import com.rmrx.delvequery.chat.session.ChatSessionService.TurnResult;
import com.rmrx.delvequery.user.AppUser;
import com.rmrx.delvequery.user.CurrentUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * The chat over a WebSocket ({@code /api/chat/ws}, protocol in {@link ChatFrames}). Every connection acts as the
 * {@link CurrentUser}; a user's connections (tabs) all get every frame of the user's session, which is about one
 * datasource with a finished harvest (the client opens it, and names it with every question). A question runs on a
 * virtual thread, never on the socket's thread; while it runs the agent's tool calls go out as {@code progress}
 * frames, then the answer and, when the session is nearly full or was just cleared, a frame saying so.
 */
@Component
public class ChatWebSocketHandler extends TextWebSocketHandler implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(ChatWebSocketHandler.class);

    static final String USER = "delveq.user";
    static final int SEND_TIME_LIMIT_MS = 10_000;
    static final int BUFFER_SIZE_LIMIT = 1024 * 1024;

    private final ChatSessionService sessions;
    private final CurrentUser currentUser;
    private final ObjectMapper json;
    private final Map<Long, Set<WebSocketSession>> connections = new ConcurrentHashMap<>();
    /** Users with a question accepted here and not answered yet, and its datasource (a second one is refused). */
    private final Map<Long, String> running = new ConcurrentHashMap<>();
    private final ExecutorService runs = Executors.newVirtualThreadPerTaskExecutor();

    public ChatWebSocketHandler(ChatSessionService sessions, CurrentUser currentUser, ObjectMapper json) {
        this.sessions = sessions;
        this.currentUser = currentUser;
        this.json = json;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession raw) {
        AppUser user = currentUser.resolve(raw.getPrincipal());
        WebSocketSession ws = new ConcurrentWebSocketSessionDecorator(raw, SEND_TIME_LIMIT_MS, BUFFER_SIZE_LIMIT);
        raw.getAttributes().put(USER, user);
        connections.computeIfAbsent(user.id(), id -> ConcurrentHashMap.newKeySet()).add(ws);
    }

    @Override
    protected void handleTextMessage(WebSocketSession raw, TextMessage message) {
        AppUser user = (AppUser) raw.getAttributes().get(USER);
        WebSocketSession ws = find(user, raw);
        ChatFrames.Inbound in;
        try {
            in = json.readValue(message.getPayload(), ChatFrames.Inbound.class);
        } catch (JacksonException e) {
            send(ws, new ChatFrames.Error("bad_request", "Not a JSON frame."));
            return;
        }
        switch (in.type() == null ? "" : in.type()) {
            case "open" -> open(user, ws, in.datasource());
            case "ask" -> ask(user, ws, in.text(), in.datasource());
            case "clear" -> {
                if (!running.containsKey(user.id()) && sessions.clear(user)) {
                    broadcast(user, new ChatFrames.Cleared(ClearReason.USER.key(), "The session was cleared."));
                } else {
                    send(ws, new ChatFrames.Error("busy", "Wait for the answer before clearing the session."));
                }
            }
            default -> send(ws, new ChatFrames.Error("bad_request", "Unknown frame type '" + in.type() + "'."));
        }
    }

    /** Sends the session about {@code datasource}; a switch clears it, and every tab of the user hears that. */
    private void open(AppUser user, WebSocketSession ws, String datasource) {
        if (!sessions.ready(datasource)) {
            send(ws, new ChatFrames.Error("no_harvest", ChatSessionService.noHarvest(datasource)));
            return;
        }
        String runningOn = running.get(user.id());
        if (runningOn != null && !runningOn.equals(datasource)) {
            send(ws, new ChatFrames.Error("busy", "Wait for the answer before switching the datasource."));
            return;
        }
        SessionView view = sessions.open(user, datasource);
        if (!opened(user, view)) {
            send(ws, session(view));
        }
        if (runningOn != null) {
            send(ws, new ChatFrames.Progress(null, "Thinking"));
        }
    }

    /** When opening cleared the session (datasource switch): tells every tab, with the new session. */
    private boolean opened(AppUser user, SessionView view) {
        if (view.cleared() == null) {
            return false;
        }
        broadcast(user, new ChatFrames.Cleared(view.cleared().key(),
                "Switched to " + view.datasource() + ", so the session was cleared."));
        broadcast(user, session(view));
        return true;
    }

    private static ChatFrames.Session session(SessionView view) {
        return new ChatFrames.Session(view.datasource(), view.messages(), view.questions(), view.maxQuestions(),
                view.state().key());
    }

    private void ask(AppUser user, WebSocketSession ws, String text, String datasource) {
        if (text == null || text.isBlank()) {
            send(ws, new ChatFrames.Error("empty", "The question is empty."));
            return;
        }
        if (!sessions.ready(datasource)) {
            send(ws, new ChatFrames.Error("no_harvest", ChatSessionService.noHarvest(datasource)));
            return;
        }
        if (running.putIfAbsent(user.id(), datasource) != null) {
            send(ws, new ChatFrames.Error("busy", "The previous question is still being answered."));
            return;
        }
        try {
            opened(user, sessions.open(user, datasource));
        } catch (RuntimeException e) {
            running.remove(user.id());
            throw e;
        }
        broadcast(user, new ChatFrames.Question(text.strip()));
        broadcast(user, new ChatFrames.Progress(null, "Thinking"));
        runs.submit(() -> {
            TurnResult result;
            try {
                result = sessions.ask(user, datasource, text,
                        (tool, activity) -> broadcast(user, new ChatFrames.Progress(tool, activity)));
            } finally {
                running.remove(user.id());
            }
            switch (result) {
                case Answered a -> {
                    broadcast(user, new ChatFrames.Answer(a.question(), a.answer(), a.questions(), a.maxQuestions(),
                            a.state().key()));
                    if (a.state() == ContextState.NEAR_LIMIT) {
                        broadcast(user, new ChatFrames.NearLimit(a.questions(), a.maxQuestions()));
                    } else if (a.state() == ContextState.CLEARED) {
                        broadcast(user, new ChatFrames.Cleared(ClearReason.LIMIT.key(),
                                "The session reached " + a.maxQuestions() + " questions, so it was cleared: the next "
                                + "question starts fresh."));
                    }
                }
                case Refused r -> broadcast(user, new ChatFrames.Error(r.code(), r.message()));
            }
        });
    }

    @Override
    public void afterConnectionClosed(WebSocketSession raw, CloseStatus status) {
        AppUser user = (AppUser) raw.getAttributes().get(USER);
        if (user == null) {
            return;
        }
        Set<WebSocketSession> set = connections.get(user.id());
        if (set != null) {
            set.removeIf(s -> s.getId().equals(raw.getId()));
        }
    }

    @Override
    public void handleTransportError(WebSocketSession raw, Throwable error) {
        log.debug("Chat socket {} transport error: {}", raw.getId(), error.toString());
    }

    /** The decorated connection of {@code raw} (sends must go through it). */
    private WebSocketSession find(AppUser user, WebSocketSession raw) {
        Set<WebSocketSession> set = connections.get(user.id());
        if (set != null) {
            for (WebSocketSession s : set) {
                if (s.getId().equals(raw.getId())) {
                    return s;
                }
            }
        }
        return new ConcurrentWebSocketSessionDecorator(raw, SEND_TIME_LIMIT_MS, BUFFER_SIZE_LIMIT);
    }

    private void broadcast(AppUser user, Object frame) {
        Set<WebSocketSession> set = connections.get(user.id());
        if (set != null) {
            set.forEach(ws -> send(ws, frame));
        }
    }

    private void send(WebSocketSession ws, Object frame) {
        if (!ws.isOpen()) {
            return;
        }
        try {
            ws.sendMessage(new TextMessage(json.writeValueAsString(frame)));
        } catch (IOException | RuntimeException e) {
            log.debug("Chat socket {}: send failed: {}", ws.getId(), e.toString());
        }
    }

    @Override
    public void destroy() {
        runs.shutdownNow();
    }
}
