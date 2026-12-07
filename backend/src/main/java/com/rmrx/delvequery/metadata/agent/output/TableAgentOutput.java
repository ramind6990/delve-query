package com.rmrx.delvequery.metadata.agent.output;

import java.util.List;

import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * The table agent's final answer (structured output, see {@link OutputSchema}). A field the agent asked a human
 * about is null and listed in its item's {@code pending}. Lists are never null in a schema-conform answer.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record TableAgentOutput(TableItem table, List<ColumnItem> columns) {

    /**
     * @param softDelete null = no soft-delete marker
     * @param history    null = no history / versioning pattern
     * @param tenantKey  null = no tenant key
     */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record TableItem(String tableType, String grain, String description, List<String> synonyms,
                            SoftDelete softDelete, History history, String tenantKey, List<String> keyColumns,
                            double confidence, List<String> evidenceIds, String rationale,
                            List<Pending> pending) {
    }

    /** @param deletedWhen the condition of a deleted row, e.g. {@code deleted_at IS NOT NULL} */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record SoftDelete(String column, String deletedWhen) {
    }

    /** @param currentRowFilter the filter selecting current rows, e.g. {@code valid_to IS NULL} */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record History(String pattern, String currentRowFilter) {
    }

    /** @param description what the column means, including anything needed to use it correctly in SQL */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ColumnItem(String name, String role, String timestampRole, String description,
                             List<String> synonyms, List<ValueAlias> valueAliases, double confidence,
                             List<String> evidenceIds, String rationale, List<Pending> pending) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ValueAlias(String value, List<String> aliases) {
    }

    /** @param questionId the {@code q…} id returned by {@code escalate_to_human} */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Pending(String field, String questionId) {
    }
}
