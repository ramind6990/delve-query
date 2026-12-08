# Chat session and WebSocket

The backend side of the Chat page: users, one chat session per user, and the WebSocket the UI talks to. The agent itself is in [chat-agent.md](chat-agent.md); the page is in [frontend/README.md](../frontend/README.md#the-chat-page).

## Decisions (2026-12-08)

- **No conversation history**, but **one session per user**: the questions and answers that give the agent its context for follow-ups ("now per month"). Clearing deletes them.
- The session is **cleared by code** once it holds `max-questions` questions (20), right after the answer to the last one (so the user still sees it), and the UI is told. When `warn-before` questions are left (1: after the 19th answer), the UI is told the session is nearly full ("one more question"). The user can clear it too. (A token-based limit was tried first and replaced by the question count, 2026-12-08: simpler for the user to follow.)
- A turn keeps **answer + SQL + tables + assumptions**, never the tool calls.
- Stored in the **database**.
- **Users**: entity + role. Since login (2026-12-08, [auth.md](auth.md)) a connection acts as the user of its token; ADMIN and STAFF may both chat.
- **WebSocket** with JSON frames: a progress frame per tool call, then the answer.

## Users (`com.rmrx.delvequery.user`)

`app_user (id, username, role admin|staff, password_hash)`, seeded with `admin` and `staff` (V10, V11). `UserStore`, `Role`, `AppUser`. `CurrentUser.resolve(principal)` maps the authenticated principal (the token's `sub`) to the user.

## Session (`com.rmrx.delvequery.chat.session`)

Tables (`V10__users_chat.sql`): `chat_session (user_id UNIQUE, datasource)` and `chat_message (session_id, role user|assistant, text, sql, tables, assumptions, status)`, deleted by cascade when the session is.

`ChatSessionService` (independent of the transport):
- `open(user)`: the session, created empty when missing; a session about another datasource than the active one is cleared (`datasource`).
- `ask(user, question, listener)`: one question at a time per user (`busy`). Gives the agent the session's messages as history (`ChatAgent.ask(history, question, listener)`); stores the question and answer only when an answer came (`Answered`), else stores nothing (`Refused`: `empty`, `busy`, `no_answer`, `failed`).
- `clear(user)`: refused while a question runs.
- **Limit**: `questions` = the session's user messages, with the one just answered. After an answer: `≥ max-questions` → cleared (`cleared`); `≥ max-questions − warn-before` → `near_limit`; else `ok`. The log line of each answer also gives the prompt tokens the run started from, to watch how the context grows.

## WebSocket (`com.rmrx.delvequery.chat.ws`)

`/api/chat/ws` (`ChatWebSocketConfig`, plain WebSocket, no STOMP; allowed origins `delveq.chat.ws.allowed-origins`, localhost by default). The handshake needs a token as `?access_token=<jwt>` (a browser cannot set headers on it; the query parameter is accepted on this path only) and is refused with 401 without one. An open socket is not closed when its token expires; the next connect needs a new one. `ChatWebSocketHandler`: every connection of a user (tabs) gets every frame of the user's session; questions run on a virtual thread; sends go through `ConcurrentWebSocketSessionDecorator`.

| Direction | `type` | Fields |
|---|---|---|
| client → server | `ask` | `text` |
| client → server | `clear` | |
| server → client | `session` | `messages[]` (`id, role, text, sql, tables, assumptions, status, createdAt`), `questions`, `maxQuestions`, `state` — on connect |
| server → client | `question` | `text` — a question was accepted |
| server → client | `progress` | `tool` (null for "Thinking"), `text`: "Searching tables for “…”", "Reading the card of public.orders", "Reading a, b of public.orders", "Looking at how public.orders is usually queried", "Running query" |
| server → client | `answer` | `question` and `message` (both stored), `questions`, `maxQuestions`, `state` (`ok`, `near_limit`, `cleared`) |
| server → client | `session_near_limit` | `questions`, `maxQuestions`, `text` ("One more question, then the session will be cleared.") — after an answer |
| server → client | `session_cleared` | `reason` (`limit` after an answer, `user`, `datasource` on connect), `text` |
| server → client | `error` | `code` (`empty`, `busy`, `no_answer`, `failed`, `bad_request`), `message` |

A connection opened while a question runs gets a `progress` "Thinking" after its `session`.

## Config

`delveq.chat.session.{max-questions: 20, warn-before: 1}`; `delveq.chat.ws.allowed-origins`.

## Tests

- `ChatSessionServiceDevDbTest` (dev application database, scripted model, own user): turns stored and sent back as history; near limit then cleared; failed run stores nothing; one question at a time; empty question; datasource change.
- `ChatWebSocketDevDbTest` (random port, scripted model, own staff user and token): `session` on connect; `question` → `progress` (Thinking, tool) → `answer`; `clear`; bad frames.

## Later

- Cancelling a running question.
