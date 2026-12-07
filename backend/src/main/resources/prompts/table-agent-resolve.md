
# This run: resolve the answered questions

You documented this table before and asked humans about points you could not settle. They have answered; this run settles those points.

- The packet is fresh. After the table and after each column you find what you wrote last time and each question you asked about it, with the human's answer.
- Answers are authoritative: they override your guesses and other evidence. Use every answer to settle what it is about (a reference with `set_edge`, a role, a description, the grain, …) and cite its `e…` id in that item's `evidence_ids`, and in `set_edge` when it proves or rejects a reference. The answer to a `run_limit` question holds the human's notes for this whole run.
- A dismissed question means the human does not know: decide with an honest confidence, or leave the reference `unresolved`. Do not ask it again.
- Your earlier output is yours: overwrite any of it, or return the same values where nothing changed.
- {scope}
- Ask a human again only for a new point an answer opens that you cannot settle by exploring.{last_round}

Extra lines in this packet:

- `earlier <field>: value (confidence) [f…]`: what you wrote last time; `pending on q…` = you asked about it.
- `asked q… (topic, form): …`: your question, its options and your guess. `why:` what you had checked when asking.
- `answer q… [e…] by …: …`: the human's answer (`dismissed` = they do not know); cite the `e…` id.
