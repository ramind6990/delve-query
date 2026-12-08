-- Users and the chat session. No login yet: users exist with a role, and the chat uses a configured default user
-- (delveq.users.default-username) until authentication comes.

CREATE TABLE app_user (
    id          bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    username    text NOT NULL UNIQUE,
    role        text NOT NULL CHECK (role IN ('admin', 'user')),
    created_at  timestamptz NOT NULL DEFAULT now()
);

INSERT INTO app_user (username, role) VALUES ('admin', 'admin');

-- One chat session per user: the questions and answers that give the agent its context for follow-ups. Not a
-- history: clearing (by the user, or by code once it holds its maximum number of questions) deletes the session and
-- its messages. datasource: the one the session's answers are about; a session of another datasource is cleared.
CREATE TABLE chat_session (
    id              bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id         bigint NOT NULL UNIQUE REFERENCES app_user (id) ON DELETE CASCADE,
    datasource      text NOT NULL,
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now()
);

-- A user question or an agent answer. An answer keeps what a follow-up needs: its SQL, the tables it used and its
-- assumptions (not the tool calls). status: the agent run's status (done, budget_spent) for an answer.
CREATE TABLE chat_message (
    id          bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    session_id  bigint NOT NULL REFERENCES chat_session (id) ON DELETE CASCADE,
    role        text NOT NULL CHECK (role IN ('user', 'assistant')),
    text        text NOT NULL,
    sql         text,
    tables      text[] NOT NULL DEFAULT '{}',
    assumptions text[] NOT NULL DEFAULT '{}',
    status      text,
    created_at  timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX ON chat_message (session_id, id);
