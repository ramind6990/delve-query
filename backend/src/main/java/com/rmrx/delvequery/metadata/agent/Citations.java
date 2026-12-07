package com.rmrx.delvequery.metadata.agent;

import static com.rmrx.delvequery.metadata.question.QuestionTables.QUESTION;
import static com.rmrx.delvequery.metadata.edges.EdgeStoreQueries.EDGE;
import static com.rmrx.delvequery.metadata.knowledge.FactStore.EVIDENCE;
import static com.rmrx.delvequery.metadata.knowledge.FactStore.FACT;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.rmrx.delvequery.persistence.Databases;
import org.springframework.stereotype.Component;

/**
 * Resolves the ids the agent cites ({@code e12} evidence, {@code f34} fact, {@code g5} edge, {@code q7} question)
 * on the active datasource. Facts and edges are expanded to the evidence they cite, so whatever the agent cites
 * can be stored in an {@code evidence_ids bigint[]} column.
 */
@Component
public class Citations {

    private static final Pattern ID = Pattern.compile("^\\s*\\[?([efgqEFGQ])(\\d+)]?\\s*$");

    private static final String EVIDENCE_ROWS = """
            SELECT e.id, e.type, e.relation_id, e.schema_name, e.relation_name,
                   e.result -> 'with' ->> 'schema' AS with_schema, e.result -> 'with' ->> 'relation' AS with_relation
            FROM %s e WHERE e.datasource = :datasource AND e.id = ANY (:ids)
            """.formatted(EVIDENCE);

    private static final String FACT_ROWS = """
            SELECT f.id, f.relation_id, f.evidence_ids FROM %s f WHERE f.datasource = :datasource AND f.id = ANY (:ids)
            """.formatted(FACT);

    private static final String EDGE_ROWS = """
            SELECT g.id, g.child_relation_id, g.parent_relation_id, g.evidence_ids
            FROM %s g WHERE g.datasource = :datasource AND g.id = ANY (:ids)
            """.formatted(EDGE);

    private static final String QUESTION_ROWS = """
            SELECT q.id FROM %s q WHERE q.datasource = :datasource AND q.id = ANY (:ids)
            """.formatted(QUESTION);

    private final Databases databases;

    public Citations(Databases databases) {
        this.databases = databases;
    }

    /**
     * One cited id, resolved.
     *
     * @param relations   relations it is about (both sides of a join or an edge)
     * @param evidenceIds evidence behind it (itself for evidence, the cited evidence for a fact or edge)
     * @param types       evidence types behind it
     */
    public record Ref(String id, Set<Long> relations, Set<String> relationNames, List<Long> evidenceIds,
                      Set<String> types) {
    }

    /**
     * Resolved citations.
     *
     * @param malformed ids that are not {@code e|f|g|q + digits}
     * @param unknown   well-formed ids that do not exist on this datasource
     */
    public record Resolved(Map<String, Ref> refs, List<String> malformed, List<String> unknown) {

        public boolean ok() {
            return malformed.isEmpty() && unknown.isEmpty();
        }

        /** Every evidence id behind the citations, without duplicates, in citation order. */
        public List<Long> evidenceIds() {
            Set<Long> out = new LinkedHashSet<>();
            refs.values().forEach(r -> out.addAll(r.evidenceIds()));
            return new ArrayList<>(out);
        }

        public Set<String> types() {
            Set<String> out = new LinkedHashSet<>();
            refs.values().forEach(r -> out.addAll(r.types()));
            return out;
        }

        /** A message listing what is wrong, for the agent. */
        public String problem() {
            List<String> parts = new ArrayList<>();
            if (!malformed.isEmpty()) {
                parts.add("not ids (use e12, f34, g5 or q7): " + String.join(", ", malformed));
            }
            if (!unknown.isEmpty()) {
                parts.add("unknown ids: " + String.join(", ", unknown));
            }
            return String.join("; ", parts);
        }
    }

    /** Normalized form ({@code e12}) or null when malformed. */
    public static String normalize(String id) {
        Matcher m = ID.matcher(id == null ? "" : id);
        return m.matches() ? m.group(1).toLowerCase() + Long.parseLong(m.group(2)) : null;
    }

    public Resolved resolve(String datasource, Collection<String> ids) {
        Map<Character, Set<Long>> byKind = new HashMap<>();
        List<String> malformed = new ArrayList<>();
        List<String> wanted = new ArrayList<>();
        for (String raw : ids) {
            String id = normalize(raw);
            if (id == null) {
                malformed.add(raw);
            } else if (!wanted.contains(id)) {
                wanted.add(id);
                byKind.computeIfAbsent(id.charAt(0), k -> new LinkedHashSet<>()).add(Long.parseLong(id.substring(1)));
            }
        }
        Map<String, Ref> found = new HashMap<>();
        var app = databases.app();

        Map<Long, EvidenceRow> evidence = new HashMap<>();
        Set<Long> evidenceWanted = new LinkedHashSet<>(byKind.getOrDefault('e', Set.of()));
        List<FactRow> facts = query(datasource, FACT_ROWS, byKind.get('f'), FactRow.class);
        List<EdgeRow> edges = query(datasource, EDGE_ROWS, byKind.get('g'), EdgeRow.class);
        facts.forEach(f -> evidenceWanted.addAll(List.of(f.evidenceIds())));
        edges.forEach(g -> evidenceWanted.addAll(List.of(g.evidenceIds())));
        query(datasource, EVIDENCE_ROWS, evidenceWanted, EvidenceRow.class).forEach(e -> evidence.put(e.id(), e));

        for (Long id : byKind.getOrDefault('e', Set.of())) {
            EvidenceRow e = evidence.get(id);
            if (e != null) {
                Set<Long> rel = new LinkedHashSet<>();
                if (e.relationId() != null) {
                    rel.add(e.relationId());
                }
                Set<String> names = new LinkedHashSet<>();
                if (e.relationName() != null) {
                    names.add(e.schemaName() + "." + e.relationName());
                }
                if (e.withRelation() != null) {
                    names.add(e.withSchema() + "." + e.withRelation());
                }
                found.put("e" + id, new Ref("e" + id, rel, names, List.of(id), Set.of(e.type())));
            }
        }
        for (FactRow f : facts) {
            found.put("f" + f.id(), expand("f" + f.id(), f.relationId() == null ? Set.of() : Set.of(f.relationId()),
                    f.evidenceIds(), evidence));
        }
        for (EdgeRow g : edges) {
            Set<Long> rel = new LinkedHashSet<>();
            rel.add(g.childRelationId());
            if (g.parentRelationId() != null) {
                rel.add(g.parentRelationId());
            }
            found.put("g" + g.id(), expand("g" + g.id(), rel, g.evidenceIds(), evidence));
        }
        for (Long id : query(datasource, QUESTION_ROWS, byKind.get('q'), Long.class)) {
            found.put("q" + id, new Ref("q" + id, Set.of(), Set.of(), List.of(), Set.of()));
        }

        Map<String, Ref> refs = new LinkedHashMap<>();
        List<String> unknown = new ArrayList<>();
        for (String id : wanted) {
            if (found.containsKey(id)) {
                refs.put(id, found.get(id));
            } else {
                unknown.add(id);
            }
        }
        return new Resolved(refs, malformed, unknown);
    }

    private static Ref expand(String id, Set<Long> relations, Long[] evidenceIds, Map<Long, EvidenceRow> evidence) {
        Set<String> types = new LinkedHashSet<>();
        Set<String> names = new LinkedHashSet<>();
        for (Long e : evidenceIds) {
            EvidenceRow row = evidence.get(e);
            if (row != null) {
                types.add(row.type());
                if (row.relationName() != null) {
                    names.add(row.schemaName() + "." + row.relationName());
                }
                if (row.withRelation() != null) {
                    names.add(row.withSchema() + "." + row.withRelation());
                }
            }
        }
        return new Ref(id, relations, names, List.of(evidenceIds), types);
    }

    @SuppressWarnings("unchecked")
    private <T> List<T> query(String datasource, String sql, Set<Long> ids, Class<T> type) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        Map<String, Object> params = Map.of("datasource", datasource, "ids", ids.toArray(Long[]::new));
        if (type == Long.class) {
            return (List<T>) databases.app().query(sql, params, (rs, n) -> rs.getLong(1));
        }
        return databases.app().query(sql, params, com.rmrx.delvequery.persistence.Rows.of(type));
    }

    record EvidenceRow(long id, String type, Long relationId, String schemaName, String relationName,
                       String withSchema, String withRelation) {
    }

    record FactRow(long id, Long relationId, Long[] evidenceIds) {
    }

    record EdgeRow(long id, long childRelationId, Long parentRelationId, Long[] evidenceIds) {
    }
}
