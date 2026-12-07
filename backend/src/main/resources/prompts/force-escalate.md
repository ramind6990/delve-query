Your budget for this table is spent ({reason}). Do not continue the investigation. Call `escalate_to_human` once, with form `text` and the table as subject (column null):

- in `question`, ask the human for the help that would let a next run finish this table;
- in `context`, summarize what you finished, what blocked you, and which columns and fields are still open, naming the evidence ids you relied on;
- in `guess`, your best idea of how to finish.
