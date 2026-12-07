-- Prompt tokens the provider served from its prompt cache (already counted in prompt_tokens).
ALTER TABLE agent_run ADD COLUMN cached_tokens bigint NOT NULL DEFAULT 0;
