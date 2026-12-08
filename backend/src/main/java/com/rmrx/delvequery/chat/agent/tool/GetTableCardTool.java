package com.rmrx.delvequery.chat.agent.tool;

import com.rmrx.delvequery.document.DocumentStore;
import com.rmrx.delvequery.document.Documents.TableCard;
import com.rmrx.delvequery.metadata.agent.tool.ToolRefusal;
import com.rmrx.delvequery.persistence.Databases;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/** {@code get_table_card}: a table's stored card (Document Generation), as is. */
@Component
public class GetTableCardTool implements ChatTool {

    static final String NAME = "get_table_card";

    private final Databases databases;
    private final DocumentStore documents;

    public GetTableCardTool(Databases databases, DocumentStore documents) {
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
                Returns a table's card: what one row is (grain), what the table holds, size, keys, soft delete, \
                history and tenant rules, usual filters, indexes, its relationships to other tables (the joins to \
                use, with the columns on both sides), and one line per column (type, key, role, reference, short \
                description). Read the card of a table before using it in SQL; use the relationships to join \
                tables, never guess a join. Read only the cards the SQL needs: answer from the cards you have, and \
                do not read a related or next-ranked table's card just in case.""";
    }

    @Override
    public String inputSchema() {
        return """
                {"type": "object",
                 "properties": {"schema": {"type": "string"}, "relation": {"type": "string"}},
                 "required": ["schema", "relation"], "additionalProperties": false}""";
    }

    @Override
    public String activity(JsonNode args) {
        return "Reading the card of " + ChatToolArgs.describe(args);
    }

    @Override
    public ChatToolResult execute(JsonNode args) {
        ChatToolArgs.TableRef t = ChatToolArgs.table(args);
        return documents.card(databases.activeName(), t.schema(), t.relation())
                .map(TableCard::card)
                .map(ChatToolResult::text)
                .orElseThrow(() -> new ToolRefusal("No card for " + t.qualified() + ". Find tables with "
                                                   + SearchTablesTool.NAME + " and use the names it returns."));
    }
}
