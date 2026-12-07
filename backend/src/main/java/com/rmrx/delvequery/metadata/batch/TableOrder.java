package com.rmrx.delvequery.metadata.batch;

import static com.rmrx.delvequery.metadata.catalog.CatalogTables.COLUMN;
import static com.rmrx.delvequery.metadata.catalog.CatalogTables.RELATION;
import static com.rmrx.delvequery.metadata.edges.EdgeStoreQueries.EDGE;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.rmrx.delvequery.metadata.knowledge.Vocabulary;
import com.rmrx.delvequery.persistence.Databases;
import com.rmrx.delvequery.persistence.Rows;
import org.springframework.stereotype.Component;

/**
 * Parents first: Kahn levels over the declared FKs of a datasource. Level 0 = no declared parent; a table's level is
 * one more than its deepest parent's. Self-references are ignored; the tables of a cycle share one level.
 * Every relation of the catalog takes part (tables, partitioned tables, views, materialized views).
 */
@Component
public class TableOrder {

    private static final String RELATIONS = """
            SELECT r.id, r.schema_name, r.relation_name, r.kind,
                   (SELECT count(*) FROM %s c WHERE c.relation_id = r.id) AS column_count
            FROM %s r WHERE r.datasource = :datasource
            ORDER BY r.schema_name, r.relation_name
            """.formatted(COLUMN, RELATION);

    private static final String DECLARED = """
            SELECT DISTINCT child_relation_id, parent_relation_id FROM %s
            WHERE datasource = :datasource AND stage = :edges AND status = :active
              AND parent_relation_id IS NOT NULL AND parent_relation_id <> child_relation_id
            """.formatted(EDGE);

    record Relation(long id, String schemaName, String relationName, String kind, int columnCount) {
    }

    record Link(long childRelationId, long parentRelationId) {
    }

    /** A relation with its level; the list is in run order (level, schema, name). */
    public record Ordered(String schemaName, String relationName, String kind, int columnCount, int level) {
    }

    private final Databases databases;

    public TableOrder(Databases databases) {
        this.databases = databases;
    }

    public List<Ordered> of(String datasource) {
        Map<String, Object> p = new HashMap<>(Vocabulary.PARAMS);
        p.put("datasource", datasource);
        List<Relation> relations = databases.app().query(RELATIONS, p, Rows.of(Relation.class));
        List<Link> links = databases.app().query(DECLARED, p, Rows.of(Link.class));
        Map<Long, Integer> levels = levels(relations.stream().map(Relation::id).toList(), links);
        return relations.stream()
                .map(r -> new Ordered(r.schemaName(), r.relationName(), r.kind(), r.columnCount(), levels.get(r.id())))
                .sorted(Comparator.comparingInt(Ordered::level))
                .toList();
    }

    /**
     * Level per id. The tables of a cycle (a strongly connected component) share one level; self-references and
     * links whose ends are not both in {@code ids} are ignored.
     */
    static Map<Long, Integer> levels(List<Long> ids, List<Link> links) {
        Set<Long> known = new HashSet<>(ids);
        Map<Long, Set<Long>> parents = new LinkedHashMap<>();
        ids.forEach(id -> parents.put(id, new LinkedHashSet<>()));
        links.stream().filter(l -> l.childRelationId() != l.parentRelationId())
                .filter(l -> known.contains(l.childRelationId()) && known.contains(l.parentRelationId()))
                .forEach(l -> parents.get(l.childRelationId()).add(l.parentRelationId()));

        Map<Long, Integer> component = new Components(ids, parents).run();
        Map<Integer, Set<Integer>> componentParents = new HashMap<>();
        component.values().forEach(c -> componentParents.put(c, new HashSet<>()));
        parents.forEach((child, ps) -> ps.forEach(p -> {
            if (!component.get(p).equals(component.get(child))) {
                componentParents.get(component.get(child)).add(component.get(p));
            }
        }));

        Map<Integer, Integer> componentLevel = new HashMap<>();
        int current = 0;
        while (componentLevel.size() < componentParents.size()) {
            List<Integer> next = new ArrayList<>();
            componentParents.forEach((c, ps) -> {
                if (!componentLevel.containsKey(c) && componentLevel.keySet().containsAll(ps)) {
                    next.add(c);
                }
            });
            for (int c : next) {
                componentLevel.put(c, current);
            }
            current++;
        }
        Map<Long, Integer> level = new HashMap<>();
        component.forEach((id, c) -> level.put(id, componentLevel.get(c)));
        return level;
    }

    /** Tarjan's strongly connected components over child -> parent links: component number per id. */
    private static final class Components {
        private final List<Long> ids;
        private final Map<Long, Set<Long>> parents;
        private final Map<Long, Integer> index = new HashMap<>();
        private final Map<Long, Integer> low = new HashMap<>();
        private final Deque<Long> stack = new ArrayDeque<>();
        private final Set<Long> onStack = new HashSet<>();
        private final Map<Long, Integer> component = new HashMap<>();
        private int counter;
        private int components;

        Components(List<Long> ids, Map<Long, Set<Long>> parents) {
            this.ids = ids;
            this.parents = parents;
        }

        Map<Long, Integer> run() {
            ids.forEach(id -> {
                if (!index.containsKey(id)) {
                    visit(id);
                }
            });
            return component;
        }

        private void visit(long id) {
            index.put(id, counter);
            low.put(id, counter);
            counter++;
            stack.push(id);
            onStack.add(id);
            for (long p : parents.get(id)) {
                if (!index.containsKey(p)) {
                    visit(p);
                    low.put(id, Math.min(low.get(id), low.get(p)));
                } else if (onStack.contains(p)) {
                    low.put(id, Math.min(low.get(id), index.get(p)));
                }
            }
            if (low.get(id).equals(index.get(id))) {
                long member;
                do {
                    member = stack.pop();
                    onStack.remove(member);
                    component.put(member, components);
                } while (member != id);
                components++;
            }
        }
    }
}
