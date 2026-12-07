-- Answers to escalated questions. Each answer (or dismissal) is written as one human_statement evidence on the
-- question's subject; evidence_id points at it. A full rebuild deletes that evidence by cascade and nulls the pointer;
-- the question keeps the answer, so the evidence is re-created from it (HumanStatements).
-- Status: open -> answered | dismissed -> resolved (a resolve run used the answer); stale = subject gone.
ALTER TABLE escalated_question
    ADD COLUMN evidence_id bigint REFERENCES evidence (id) ON DELETE SET NULL,
    ADD COLUMN resolved_at timestamptz;
