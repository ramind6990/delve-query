package com.rmrx.delvequery.metadata.agent.prompt;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.rmrx.delvequery.metadata.agent.AgentProperties;
import com.rmrx.delvequery.metadata.agent.RunInfo;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.ColumnRole;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.Keyed;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.RunMode;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.TableType;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.TimestampRole;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/**
 * The table agent's prompts, from {@code prompts/*.md} with {@code {placeholders}} filled: the system prompt (role,
 * how to work, questions, packet legend, output with the vocabularies and their meanings; in a resolve run followed by
 * the resolve section), the first user message with the packet, and the message that forces the {@code run_limit}
 * question.
 */
@Component
public class PromptBuilder {

    static final String SYSTEM = "prompts/table-agent-system.md";
    static final String FORCE_ESCALATE = "prompts/force-escalate.md";
    static final String RESOLVE = "prompts/table-agent-resolve.md";

    private final String system;
    private final String resolve;
    private final String forceEscalate;
    private final double escalateBelow;

    public PromptBuilder(AgentProperties props) {
        this.escalateBelow = props.escalateBelow();
        this.system = load(SYSTEM);
        this.forceEscalate = load(FORCE_ESCALATE);
        this.resolve = load(RESOLVE);
        vocabularies(); // fails fast when a vocabulary value has no meaning
    }

    /** The system prompt; a resolve run gets the resolve section appended. */
    public String system(RunInfo run) {
        String out = system.replace("{escalate_below}", String.valueOf(escalateBelow))
                .replace("{vocabularies}", vocabularies());
        if (run.mode() == RunMode.RESOLVE && run.resolve() != null) {
            String scope = run.resolve().wholeTable()
                    ? "Your output covers the table item and every column, as in a first run."
                    : "Your output covers the table item and only the columns under `# COLUMNS IN SCOPE`. The columns "
                      + "under `# OTHER COLUMNS` keep what you wrote earlier (one line each: type · role · "
                      + "description, with fact ids); look at them with the tools when you need to.";
            String lastRound = run.resolve().lastRound()
                    ? " This is the last round: no more questions can be asked; decide with an honest confidence."
                    : "";
            out = out.stripTrailing() + "\n" + resolve.replace("{scope}", scope).replace("{last_round}", lastRound);
        }
        return out;
    }

    /** The first user message: the task and the packet (in a resolve run, with the earlier output and answers). */
    public String user(RunInfo run, String packet) {
        StringBuilder out = new StringBuilder();
        if (run.mode() == RunMode.RESOLVE) {
            out.append("Resolve the table ").append(run.qualified()).append(" (").append(run.columns().size())
                    .append(" columns) with the humans' answers. Its packet follows, with your earlier output and "
                            + "the answers.\n\n");
        } else {
            out.append("Document the table ").append(run.qualified()).append(" (").append(run.columns().size())
                    .append(" columns). Its packet follows.\n\n");
        }
        return out.append(packet).toString();
    }

    public String forceEscalate(String reason) {
        return forceEscalate.replace("{reason}", reason);
    }

    /** What each table type means; every value must have one. */
    static final Map<TableType, String> TABLE_TYPES = Map.of(
            TableType.EVENT_LOG, "one row per thing that happened (an event, a transaction); rows are added, not changed",
            TableType.CURRENT_STATE, "one row per thing (an entity or a part of one) holding its current data",
            TableType.LOOKUP, "a small fixed list of codes or categories that other tables refer to",
            TableType.BRIDGE, "rows only link rows of other tables (many-to-many) and hold no data of their own",
            TableType.HISTORY, "past versions or snapshots of rows of another thing",
            TableType.STAGING, "raw or intermediate data loaded for processing",
            TableType.LEGACY, "kept but no longer used",
            TableType.DERIVED, "computed from other tables (summaries, aggregates)",
            TableType.OTHER, "none of the above");

    /** What each column role means; every value must have one. */
    static final Map<ColumnRole, String> ROLES = Map.ofEntries(
            Map.entry(ColumnRole.IDENTIFIER, "identifies the row, alone or as part of its key, without referring to another table"),
            Map.entry(ColumnRole.FOREIGN_KEY, "refers to a row of another table of this database"),
            Map.entry(ColumnRole.POLYMORPHIC_TYPE, "names which table the sibling polymorphic_id column refers to"),
            Map.entry(ColumnRole.POLYMORPHIC_ID, "refers to a row of the table named by its polymorphic_type sibling"),
            Map.entry(ColumnRole.EXTERNAL_REFERENCE, "the id of a record in another system"),
            Map.entry(ColumnRole.TIMESTAMP, "a date or time (give timestamp_role)"),
            Map.entry(ColumnRole.SOFT_DELETE_MARKER, "marks rows as deleted while keeping them"),
            Map.entry(ColumnRole.STATUS, "the stage of a lifecycle"),
            Map.entry(ColumnRole.CATEGORY, "sorts rows into a set of kinds"),
            Map.entry(ColumnRole.MONEY_AMOUNT, "an amount of money"),
            Map.entry(ColumnRole.MEASURE, "another quantity that can be summed or averaged"),
            Map.entry(ColumnRole.TENANT_KEY, "separates the data of tenants in a multi-tenant database"),
            Map.entry(ColumnRole.FLAG, "a yes/no attribute"),
            Map.entry(ColumnRole.FREE_TEXT, "text written by people"),
            Map.entry(ColumnRole.JSON_DOCUMENT, "a structured document"),
            Map.entry(ColumnRole.ATTRIBUTE, "any other descriptive value"));

    static String vocabularies() {
        StringBuilder s = new StringBuilder("table_type:\n");
        for (TableType t : TableType.values()) {
            s.append("- `").append(t.key()).append("`: ").append(meaning(TABLE_TYPES, t)).append('\n');
        }
        s.append("\nrole:\n");
        for (ColumnRole r : ColumnRole.values()) {
            s.append("- `").append(r.key()).append("`: ").append(meaning(ROLES, r)).append('\n');
        }
        s.append("\ntimestamp_role (role timestamp only): ").append(keys(TimestampRole.values()));
        return s.toString();
    }

    private static <E extends Enum<E>> String meaning(Map<E, String> meanings, E value) {
        String m = meanings.get(value);
        if (m == null) {
            throw new IllegalStateException("No meaning for " + value + " in the agent prompt");
        }
        return m;
    }

    private static String keys(Keyed[] values) {
        List<String> out = new ArrayList<>();
        for (Keyed v : values) {
            out.add("`" + v.key() + "`");
        }
        return String.join(", ", out);
    }

    static String load(String path) {
        try {
            return new ClassPathResource(path).getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read " + path, e);
        }
    }
}
