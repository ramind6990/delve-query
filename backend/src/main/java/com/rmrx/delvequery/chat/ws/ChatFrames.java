package com.rmrx.delvequery.chat.ws;

import java.util.List;

import com.rmrx.delvequery.chat.session.ChatMessage;

/**
 * The chat WebSocket's protocol: JSON text frames, each with a {@code type}.
 * <pre>
 * client -> server   ask {text}                     clear {}
 * server -> client   session {messages, questions, maxQuestions, state}   on connect
 *                    question {text}                 a question was accepted (every tab of the user shows it)
 *                    progress {tool, text}           what the agent is doing ("Running query")
 *                    answer {question, message, questions, maxQuestions, state}
 *                    session_near_limit {questions, maxQuestions, text}
 *                    session_cleared {reason, text}  reason: limit, user, datasource
 *                    error {code, message}           code: empty, busy, no_answer, failed, bad_request
 * </pre>
 */
public final class ChatFrames {

    private ChatFrames() {
    }

    /** A frame from the client; {@code text} for {@code ask}. */
    public record Inbound(String type, String text) {
    }

    public record Session(String type, List<ChatMessage> messages, int questions, int maxQuestions, String state) {
        Session(List<ChatMessage> messages, int questions, int maxQuestions, String state) {
            this("session", messages, questions, maxQuestions, state);
        }
    }

    /** The question as the user typed it (not stored yet; the answer frame carries the stored one). */
    public record Question(String type, String text) {
        Question(String text) {
            this("question", text);
        }
    }

    public record Progress(String type, String tool, String text) {
        Progress(String tool, String text) {
            this("progress", tool, text);
        }
    }

    public record Answer(String type, ChatMessage question, ChatMessage message, int questions, int maxQuestions,
                         String state) {
        Answer(ChatMessage question, ChatMessage message, int questions, int maxQuestions, String state) {
            this("answer", question, message, questions, maxQuestions, state);
        }
    }

    public record NearLimit(String type, int questions, int maxQuestions, String text) {
        NearLimit(int questions, int maxQuestions) {
            this("session_near_limit", questions, maxQuestions, (maxQuestions - questions == 1
                    ? "One more question, then the session will be cleared."
                    : (maxQuestions - questions) + " more questions, then the session will be cleared."));
        }
    }

    public record Cleared(String type, String reason, String text) {
        Cleared(String reason, String text) {
            this("session_cleared", reason, text);
        }
    }

    public record Error(String type, String code, String message) {
        Error(String code, String message) {
            this("error", code, message);
        }
    }
}
