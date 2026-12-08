package com.rmrx.delvequery.chat.agent.tool;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import com.rmrx.delvequery.document.DocumentStore;
import com.rmrx.delvequery.document.Documents.ColumnCard;
import com.rmrx.delvequery.metadata.agent.tool.ToolRefusal;
import com.rmrx.delvequery.persistence.Databases;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/** {@code get_table_columns}: the full blocks of some or all columns of a table (Document Generation). */
@Component
public class GetTableColumnsTool implements ChatTool {

    static final String NAME = "get_table_columns";

    private final Databases databases;
    private final DocumentStore documents;

    public GetTableColumnsTool(Databases databases, DocumentStore documents) {
        this.databases = databases;
        this.documents = documents;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public String description() {
        return """
                Returns the full block of columns of a table: definition, role, description, allowed and common \
                values with their aliases (e.g. 'DE' = Germany), ranges, units and formats (e.g. amounts in cents), \
                JSON keys, nulls, privacy. Call it only when a column's line on the table card is not enough: \
                before comparing it with a literal value (SQL needs the stored value), summing or averaging an \
                amount (its unit), or parsing text or JSON (its format). Not for count(*), join keys or date \
                ranges. Name the columns you need.""";
    }

    @Override
    public String inputSchema() {
        return """
                {"type": "object",
                 "properties": {"schema": {"type": "string"}, "relation": {"type": "string"},
                                "columns": {"type": "array", "items": {"type": "string"},
                                            "description": "column names; omit for all columns"}},
                 "required": ["schema", "relation"], "additionalProperties": false}""";
    }

    @Override
    public String activity(JsonNode args) {
        List<String> columns = new ArrayList<>();
        args.path("columns").forEach(c -> columns.add(c.asString("")));
        return columns.isEmpty() ? "Reading the columns of " + ChatToolArgs.describe(args)
                : "Reading " + String.join(", ", columns) + " of " + ChatToolArgs.describe(args);
    }

    @Override
    public ChatToolResult execute(JsonNode args) {
        ChatToolArgs.TableRef t = ChatToolArgs.table(args);
        List<String> wanted = ChatToolArgs.texts(args, "columns");
        String datasource = databases.activeName();
        if (documents.card(datasource, t.schema(), t.relation()).isEmpty()) {
            throw new ToolRefusal("No card for " + t.qualified() + ". Find tables with " + SearchTablesTool.NAME
                                  + " and use the names it returns.");
        }
        List<ColumnCard> blocks = documents.columns(datasource, t.schema(), t.relation(),
                wanted.isEmpty() ? null : wanted);
        Set<String> missing = new LinkedHashSet<>(wanted);
        blocks.forEach(b -> missing.remove(b.columnName()));
        if (blocks.isEmpty()) {
            throw new ToolRefusal(t.qualified() + " has no column " + String.join(", ", wanted)
                                  + ". The column names are on its card (" + GetTableCardTool.NAME + ").");
        }
        StringBuilder out = new StringBuilder();
        blocks.forEach(b -> out.append(b.block().stripTrailing()).append("\n\n"));
        if (!missing.isEmpty()) {
            out.append("Not columns of ").append(t.qualified()).append(": ").append(String.join(", ", missing))
                    .append('\n');
        }
        return ChatToolResult.text(out.toString().stripTrailing());
    }
}
