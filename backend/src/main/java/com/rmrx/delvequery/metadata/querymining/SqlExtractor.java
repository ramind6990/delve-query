package com.rmrx.delvequery.metadata.querymining;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.rmrx.delvequery.metadata.knowledge.Vocabulary.Access;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.Clause;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.Command;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.JoinType;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.Predicate;
import com.rmrx.delvequery.metadata.querymining.CatalogIndex.ColumnRef;
import com.rmrx.delvequery.metadata.querymining.CatalogIndex.RelationRef;
import net.sf.jsqlparser.JSQLParserException;
import net.sf.jsqlparser.expression.AnyComparisonExpression;
import net.sf.jsqlparser.expression.CastExpression;
import net.sf.jsqlparser.expression.DateUnitExpression;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.ExpressionVisitorAdapter;
import net.sf.jsqlparser.expression.Function;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.expression.NotExpression;
import net.sf.jsqlparser.expression.operators.conditional.AndExpression;
import net.sf.jsqlparser.expression.operators.conditional.OrExpression;
import net.sf.jsqlparser.expression.operators.conditional.XorExpression;
import net.sf.jsqlparser.expression.operators.relational.Between;
import net.sf.jsqlparser.expression.operators.relational.EqualsTo;
import net.sf.jsqlparser.expression.operators.relational.ExistsExpression;
import net.sf.jsqlparser.expression.operators.relational.GreaterThan;
import net.sf.jsqlparser.expression.operators.relational.GreaterThanEquals;
import net.sf.jsqlparser.expression.operators.relational.InExpression;
import net.sf.jsqlparser.expression.operators.relational.IsBooleanExpression;
import net.sf.jsqlparser.expression.operators.relational.IsDistinctExpression;
import net.sf.jsqlparser.expression.operators.relational.IsNullExpression;
import net.sf.jsqlparser.expression.operators.relational.LikeExpression;
import net.sf.jsqlparser.expression.operators.relational.MinorThan;
import net.sf.jsqlparser.expression.operators.relational.MinorThanEquals;
import net.sf.jsqlparser.expression.operators.relational.NotEqualsTo;
import net.sf.jsqlparser.expression.operators.relational.ParenthesedExpressionList;
import net.sf.jsqlparser.expression.operators.relational.RegExpMatchOperator;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.delete.Delete;
import net.sf.jsqlparser.statement.insert.Insert;
import net.sf.jsqlparser.statement.insert.ParenthesedInsert;
import net.sf.jsqlparser.statement.merge.Merge;
import net.sf.jsqlparser.statement.select.AllColumns;
import net.sf.jsqlparser.statement.select.AllTableColumns;
import net.sf.jsqlparser.statement.select.FromItem;
import net.sf.jsqlparser.statement.select.Join;
import net.sf.jsqlparser.statement.select.LateralSubSelect;
import net.sf.jsqlparser.statement.select.OrderByElement;
import net.sf.jsqlparser.statement.select.ParenthesedFromItem;
import net.sf.jsqlparser.statement.select.ParenthesedSelect;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.SelectItem;
import net.sf.jsqlparser.statement.select.SetOperationList;
import net.sf.jsqlparser.statement.select.TableFunction;
import net.sf.jsqlparser.statement.select.Values;
import net.sf.jsqlparser.statement.select.WithItem;
import net.sf.jsqlparser.statement.update.ParenthesedUpdate;
import net.sf.jsqlparser.statement.update.Update;
import net.sf.jsqlparser.statement.update.UpdateSet;
import net.sf.jsqlparser.statement.delete.ParenthesedDelete;

/**
 * Parses one SQL statement (JSqlParser) and lists what it uses, resolved to collected relations and columns:
 * relations read or written, filters, joins, GROUP BY and ORDER BY columns. Each use is listed once.
 *
 * <p>Name resolution follows Postgres: an alias hides the table name; an unqualified column belongs to the only
 * FROM item of the innermost scope that has it, else to an outer scope (correlation). Derived tables and CTEs pass
 * plain columns through ({@code SELECT customer_id FROM orders} keeps {@code orders.customer_id}); computed columns,
 * unknown relations and table functions resolve to nothing. Anything ambiguous is skipped, never guessed.
 *
 * <p>Filters: a column compared with a value (parameter, constant or an expression without columns).
 * {@code topLevel} marks a conjunct of the top AND chain of a WHERE or ON; leaves under OR / NOT are not top level.
 * Joins: an equality between columns of two FROM items in a top-level conjunct, {@code USING}, {@code NATURAL},
 * a correlated subquery, or {@code IN (SELECT col …)}. Equalities between the same two items form one join
 * (composite keys). Sides are ordered by schema, relation, then columns; {@code left}/{@code right} are flipped
 * with them, so the type always reads "first side TYPE JOIN second side".
 */
final class SqlExtractor {

    /** First keyword of a statement worth parsing, after comments and opening parentheses. */
    private static final Pattern QUERY_START = Pattern.compile(
            "^(?:\\s+|/\\*.*?\\*/|--[^\\n]*(?:\\n|$)|\\()*(?:select|with|insert|update|delete|merge|values|table)\\b",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    private static final Comparator<RelationRef> RELATION_ORDER =
            Comparator.comparing(RelationRef::schemaName).thenComparing(RelationRef::relationName);

    private final CatalogIndex catalog;

    SqlExtractor(CatalogIndex catalog) {
        this.catalog = catalog;
    }

    /** What one statement uses. */
    record Extraction(Command command, List<Reference> references) {
    }

    /** One use of a relation or column; fields not relevant to the clause are null. */
    record Reference(String schemaName, String relationName, String columnName, Clause clause, Access access,
                     Predicate predicate, Boolean topLevel, JoinType joinType, Integer joinGroup,
                     String otherSchemaName, String otherRelationName, String otherColumnName) {

        static Reference relation(RelationRef r, Access access) {
            return new Reference(r.schemaName(), r.relationName(), null, Clause.RELATION, access,
                    null, null, null, null, null, null, null);
        }

        static Reference filter(ColumnRef c, Predicate predicate, boolean topLevel) {
            return new Reference(c.relation().schemaName(), c.relation().relationName(), c.column(), Clause.FILTER,
                    null, predicate, topLevel, null, null, null, null, null);
        }

        static Reference column(ColumnRef c, Clause clause) {
            return new Reference(c.relation().schemaName(), c.relation().relationName(), c.column(), clause,
                    null, null, null, null, null, null, null, null);
        }

        static Reference join(ColumnRef c, ColumnRef other, JoinType type, int group) {
            return new Reference(c.relation().schemaName(), c.relation().relationName(), c.column(), Clause.JOIN,
                    null, null, null, type, group,
                    other.relation().schemaName(), other.relation().relationName(), other.column());
        }
    }

    /** False for utility statements ({@code BEGIN}, {@code SET}, {@code SHOW}, DDL, …), which are not parsed. */
    static boolean isQuery(String sql) {
        return QUERY_START.matcher(sql).lookingAt();
    }

    Extraction extract(String sql) throws JSQLParserException {
        return new Walk().statement(CCJSqlParserUtil.parse(castTypedParameters(sql)));
    }

    /**
     * A typed literal ({@code date '2025-01-01'}) reaches us normalized as {@code date $1}, which JSqlParser rejects
     * for most types. Rewrites it to {@code CAST($1 AS date)}, outside string literals, quoted names and comments.
     * Only listed type names are rewritten: a word followed by a parameter is otherwise a keyword ({@code LIMIT $1}).
     * {@code interval $1} must be rewritten too: JSqlParser accepts it but takes everything after it as the interval
     * ({@code interval $1 AND x = $2} hides the filter on {@code x}). Its field qualifier ({@code day},
     * {@code hour to minute}) is dropped; only the structure matters here.
     */
    static String castTypedParameters(String sql) {
        StringBuilder out = new StringBuilder(sql.length() + 16);
        int code = 0;
        int i = 0;
        while (i < sql.length()) {
            int end = quotedEnd(sql, i);
            if (end == i) {
                i++;
                continue;
            }
            out.append(castTypedParametersIn(sql.substring(code, i))).append(sql, i, end);
            code = end;
            i = end;
        }
        return out.append(castTypedParametersIn(sql.substring(code))).toString();
    }

    private static final Pattern TYPED_PARAMETER = Pattern.compile(
            "(?<![\\w.$\":])((?:pg_catalog\\s*\\.\\s*)?(?:"
                    + "timestamp\\s+with(?:out)?\\s+time\\s+zone|time\\s+with(?:out)?\\s+time\\s+zone"
                    + "|double\\s+precision|character\\s+varying|bit\\s+varying"
                    + "|timestamptz|timestamp|timetz|time|date"
                    + "|int2|int4|int8|smallint|integer|bigint|int|numeric|decimal|real|float4|float8"
                    + "|boolean|bool|text|varchar|character|char|bpchar|uuid|jsonb|json|bytea"
                    + "|inet|cidr|macaddr8|macaddr|money|varbit|bit|xml|oid|regclass|tsvector|tsquery"
                    + "))\\s+(\\$\\d+)(?![\\w$])",
            Pattern.CASE_INSENSITIVE);

    private static final String INTERVAL_FIELD = "(?:year|month|day|hour|minute|second)(?:\\s*\\(\\s*\\d+\\s*\\))?";

    private static final Pattern INTERVAL_PARAMETER = Pattern.compile(
            "(?<![\\w.$\":])(?:pg_catalog\\s*\\.\\s*)?interval(?:\\s*\\(\\s*\\d+\\s*\\))?\\s+(\\$\\d+)(?![\\w$])"
                    + "(?:\\s+" + INTERVAL_FIELD + "(?:\\s+to\\s+" + INTERVAL_FIELD + ")?(?![\\w$]))?",
            Pattern.CASE_INSENSITIVE);

    private static String castTypedParametersIn(String code) {
        String typed = TYPED_PARAMETER.matcher(code).replaceAll("CAST($2 AS $1)");
        return INTERVAL_PARAMETER.matcher(typed).replaceAll("CAST($1 AS interval)");
    }

    /**
     * End of the string literal, quoted name, comment or dollar-quoted string starting at {@code i}, or {@code i}
     * if none starts there. An unterminated one runs to the end of the text.
     */
    private static int quotedEnd(String sql, int i) {
        char c = sql.charAt(i);
        if (c == '\'' || c == '"') {
            int j = i + 1;
            while (j < sql.length()) {
                if (sql.charAt(j) == c) {
                    if (j + 1 < sql.length() && sql.charAt(j + 1) == c) {
                        j += 2;
                        continue;
                    }
                    return j + 1;
                }
                // E'…' strings escape quotes with a backslash; elsewhere a backslash before a quote is rare
                if (c == '\'' && sql.charAt(j) == '\\' && i > 0 && (sql.charAt(i - 1) == 'E' || sql.charAt(i - 1) == 'e')) {
                    j += 2;
                    continue;
                }
                j++;
            }
            return sql.length();
        }
        if (sql.startsWith("--", i)) {
            int nl = sql.indexOf('\n', i);
            return nl < 0 ? sql.length() : nl + 1;
        }
        if (sql.startsWith("/*", i)) {
            int depth = 0;
            int j = i;
            while (j < sql.length()) {
                if (sql.startsWith("/*", j)) {
                    depth++;
                    j += 2;
                } else if (sql.startsWith("*/", j)) {
                    j += 2;
                    if (--depth == 0) {
                        return j;
                    }
                } else {
                    j++;
                }
            }
            return sql.length();
        }
        if (c == '$' && (i == 0 || !Character.isLetterOrDigit(sql.charAt(i - 1)) && sql.charAt(i - 1) != '_')) {
            Matcher tag = DOLLAR_TAG.matcher(sql).region(i, sql.length());
            if (tag.lookingAt()) {
                int close = sql.indexOf(tag.group(), tag.end());
                return close < 0 ? sql.length() : close + tag.group().length();
            }
        }
        return i;
    }

    /** Opening tag of a dollar-quoted string: {@code $$} or {@code $tag$}, never a parameter ({@code $1}). */
    private static final Pattern DOLLAR_TAG = Pattern.compile("\\$(?:[A-Za-z_][A-Za-z_0-9]*)?\\$");

    /** Postgres identifier rules: quoted names keep their case, others fold to lower case. */
    static String ident(String name) {
        if (name == null) {
            return null;
        }
        if (name.length() >= 2 && name.startsWith("\"") && name.endsWith("\"")) {
            return name.substring(1, name.length() - 1).replace("\"\"", "\"");
        }
        return name.toLowerCase(Locale.ROOT);
    }

    /**
     * Strips parentheses around a single expression and casts ({@code col::text} is still {@code col}).
     * A bare date-unit keyword ({@code month}, {@code day}, …) is a column name in Postgres.
     */
    private static Expression unwrap(Expression e) {
        while (true) {
            if (e instanceof ParenthesedExpressionList<?> list && list.size() == 1) {
                e = list.getFirst();
            } else if (e instanceof CastExpression cast) {
                e = cast.getLeftExpression();
            } else if (e instanceof DateUnitExpression unit) {
                return new Column(unit.toString());
            } else {
                return e;
            }
        }
    }

    /** Columns and subqueries of an expression; subqueries are not entered. */
    private static final class Parts extends ExpressionVisitorAdapter<Void> {
        final List<Column> columns = new ArrayList<>();
        final List<Select> selects = new ArrayList<>();

        static Parts of(Expression e) {
            Parts parts = new Parts();
            if (e != null) {
                e.accept(parts, null);
            }
            return parts;
        }

        @Override
        public <S> Void visit(Column column, S context) {
            columns.add(column);
            return null;
        }

        @Override
        public <S> Void visit(DateUnitExpression unit, S context) {
            columns.add(new Column(unit.toString()));
            return null;
        }

        @Override
        public <S> Void visit(Select select, S context) {
            selects.add(select);
            return null;
        }

        @Override
        public <S> Void visit(AnyComparisonExpression any, S context) {
            if (any.getSelect() != null) {
                selects.add(any.getSelect());
            }
            return null;
        }
    }

    /** A value: no column and no subquery ({@code $1}, {@code now() - $2::interval}, {@code ANY($1)}). */
    private static boolean isValue(Expression e) {
        Parts parts = Parts.of(e);
        return parts.columns.isEmpty() && parts.selects.isEmpty();
    }

    /** {@code = ANY(…)} is IN, {@code <> ALL(…)} is NOT IN; other quantified comparisons are OTHER. */
    private static Predicate quantified(Predicate p, Expression value) {
        if (unwrap(value) instanceof Function f && f.getName() != null) {
            String name = f.getName().toUpperCase(Locale.ROOT);
            if (name.equals("ANY") || name.equals("SOME")) {
                return p == Predicate.EQ ? Predicate.IN : Predicate.OTHER;
            }
            if (name.equals("ALL")) {
                return p == Predicate.NE ? Predicate.NOT_IN : Predicate.OTHER;
            }
        }
        return p;
    }

    private static JoinType flip(JoinType t) {
        return switch (t) {
            case LEFT -> JoinType.RIGHT;
            case RIGHT -> JoinType.LEFT;
            default -> t;
        };
    }

    /**
     * A FROM item. Table: {@code relation} set (or null when not collected: then opaque). Derived table or CTE:
     * {@code outputs} maps its column names to base columns (null value = computed); null map = unknown columns.
     */
    private final class Instance {
        final String name;
        final RelationRef relation;
        final Map<String, ColumnRef> outputs;
        final boolean derived;

        Instance(String name, RelationRef relation, Map<String, ColumnRef> outputs, boolean derived) {
            this.name = name;
            this.relation = relation;
            this.outputs = outputs;
            this.derived = derived;
        }

        /** Columns are unknown: an uncollected table, a table function, or a derived table over one. */
        boolean opaque() {
            return derived ? outputs == null : relation == null;
        }

        boolean knows(String column) {
            if (derived) {
                return outputs != null && outputs.containsKey(column);
            }
            return relation != null && catalog.columns(relation).contains(column);
        }

        /** Base column behind a known name; null when computed. */
        ColumnRef ref(String column) {
            return derived ? outputs.get(column) : new ColumnRef(relation, column);
        }

        Set<String> names() {
            if (derived) {
                return outputs == null ? Set.of() : outputs.keySet();
            }
            return relation == null ? Set.of() : catalog.columns(relation);
        }
    }

    /** One SELECT level: its FROM items, the scope it is nested in, and the join type of correlations into it. */
    private static final class Scope {
        final Scope parent;
        final JoinType correlation;
        final Map<String, Map<String, ColumnRef>> ctes;
        final List<Instance> instances = new ArrayList<>();

        Scope(Scope parent, JoinType correlation, Map<String, Map<String, ColumnRef>> ctes) {
            this.parent = parent;
            this.correlation = correlation;
            this.ctes = ctes;
        }

        Instance add(Instance i) {
            instances.add(i);
            return i;
        }
    }

    /** A resolved column: its FROM item, base column (null when computed) and the scope holding the item. */
    private record Hit(Instance instance, ColumnRef ref, Scope scope) {
    }

    /** One join between two FROM items (identity) and two relations; equalities between them in written order. */
    private record JoinKey(Object first, Object second, RelationRef firstRelation, RelationRef secondRelation) {
    }

    private static final class JoinGroup {
        final JoinType type;
        final Set<List<ColumnRef>> pairs = new LinkedHashSet<>();

        JoinGroup(JoinType type) {
            this.type = type;
        }
    }

    /** State of one statement. */
    private final class Walk {
        private final Set<Reference> uses = new LinkedHashSet<>();
        private final Map<JoinKey, JoinGroup> joins = new LinkedHashMap<>();

        Extraction statement(Statement st) {
            Command command = switch (st) {
                case Select s -> {
                    select(s, null, JoinType.INNER, Map.of());
                    yield Command.SELECT;
                }
                case Insert i -> {
                    insert(i, null, Map.of());
                    yield Command.INSERT;
                }
                case Update u -> {
                    update(u, null, Map.of());
                    yield Command.UPDATE;
                }
                case Delete d -> {
                    delete(d, null, Map.of());
                    yield Command.DELETE;
                }
                case Merge m -> {
                    merge(m, null, Map.of());
                    yield Command.MERGE;
                }
                default -> Command.OTHER;
            };
            List<Reference> references = new ArrayList<>(uses);
            references.addAll(joinReferences());
            return new Extraction(command, references);
        }

        // ------------------------------------------------------------------ statements

        private void insert(Insert i, Scope parent, Map<String, Map<String, ColumnRef>> ctes) {
            Map<String, Map<String, ColumnRef>> visible = with(i.getWithItemsList(), parent, ctes);
            Scope scope = new Scope(parent, JoinType.INNER, visible);
            from(i.getTable(), scope, Access.WRITE, JoinType.INNER);
            if (i.getSelect() != null) {
                select(i.getSelect(), parent, JoinType.LEFT, visible);
            }
        }

        private void update(Update u, Scope parent, Map<String, Map<String, ColumnRef>> ctes) {
            Scope scope = new Scope(parent, JoinType.INNER, with(u.getWithItemsList(), parent, ctes));
            from(u.getTable(), scope, Access.WRITE, JoinType.INNER);
            joins(u.getStartJoins(), scope);
            if (u.getFromItem() != null) {
                from(u.getFromItem(), scope, Access.READ, JoinType.INNER);
            }
            joins(u.getJoins(), scope);
            conditions(u.getWhere(), scope, true, JoinType.INNER, null);
            if (u.getUpdateSets() != null) {
                for (UpdateSet set : u.getUpdateSets()) {
                    nested(set.getValues(), scope, JoinType.LEFT);
                }
            }
        }

        private void delete(Delete d, Scope parent, Map<String, Map<String, ColumnRef>> ctes) {
            Scope scope = new Scope(parent, JoinType.INNER, with(d.getWithItemsList(), parent, ctes));
            from(d.getTable(), scope, Access.WRITE, JoinType.INNER);
            if (d.getUsingFromItemList() != null) {
                for (FromItem using : d.getUsingFromItemList()) {
                    from(using, scope, Access.READ, JoinType.INNER);
                }
            }
            joins(d.getJoins(), scope);
            conditions(d.getWhere(), scope, true, JoinType.INNER, null);
        }

        private void merge(Merge m, Scope parent, Map<String, Map<String, ColumnRef>> ctes) {
            Scope scope = new Scope(parent, JoinType.INNER, with(m.getWithItemsList(), parent, ctes));
            from(m.getTable(), scope, Access.WRITE, JoinType.INNER);
            Instance source = from(m.getFromItem(), scope, Access.READ, JoinType.INNER);
            conditions(m.getOnCondition(), scope, true, JoinType.INNER, source);
        }

        /** CTEs visible to the statement: earlier ones are visible to later ones. */
        private Map<String, Map<String, ColumnRef>> with(List<WithItem<?>> items, Scope parent,
                                                         Map<String, Map<String, ColumnRef>> visible) {
            if (items == null || items.isEmpty()) {
                return visible;
            }
            Map<String, Map<String, ColumnRef>> all = new HashMap<>(visible);
            for (WithItem<?> w : items) {
                Map<String, ColumnRef> outputs = switch (w.getParenthesedStatement()) {
                    case ParenthesedSelect ps -> select(ps, parent, JoinType.INNER, all);
                    case ParenthesedInsert pi -> {
                        insert(pi.getInsert(), parent, all);
                        yield null;
                    }
                    case ParenthesedUpdate pu -> {
                        update(pu.getUpdate(), parent, all);
                        yield null;
                    }
                    case ParenthesedDelete pd -> {
                        delete(pd.getDelete(), parent, all);
                        yield null;
                    }
                    default -> null;
                };
                all.put(ident(w.getAlias().getName()), renamed(outputs, w.getWithItemList()));
            }
            return all;
        }

        /** {@code WITH x (a, b) AS (…)} renames the outputs by position. */
        private static Map<String, ColumnRef> renamed(Map<String, ColumnRef> outputs, List<? extends SelectItem<?>> names) {
            if (outputs == null || names == null || names.isEmpty()) {
                return outputs;
            }
            List<ColumnRef> refs = new ArrayList<>(outputs.values());
            Map<String, ColumnRef> result = new LinkedHashMap<>();
            for (int i = 0; i < names.size(); i++) {
                result.put(ident(names.get(i).toString().trim()), i < refs.size() ? refs.get(i) : null);
            }
            return result;
        }

        // ------------------------------------------------------------------ selects

        /** Walks a query; returns its output columns (null when unknown). */
        private Map<String, ColumnRef> select(Select s, Scope parent, JoinType correlation,
                                              Map<String, Map<String, ColumnRef>> ctes) {
            Map<String, Map<String, ColumnRef>> visible = with(s.getWithItemsList(), parent, ctes);
            return switch (s) {
                case PlainSelect ps -> plain(ps, parent, correlation, visible);
                case ParenthesedSelect ps -> select(ps.getSelect(), parent, correlation, visible);
                case SetOperationList set -> {
                    Map<String, ColumnRef> first = null;
                    for (int i = 0; i < set.getSelects().size(); i++) {
                        Map<String, ColumnRef> out = select(set.getSelects().get(i), parent, correlation, visible);
                        if (i == 0) {
                            first = out;
                        }
                    }
                    if (first == null) {
                        yield null;
                    }
                    Map<String, ColumnRef> computed = new LinkedHashMap<>();
                    first.keySet().forEach(name -> computed.put(name, null));
                    yield computed;
                }
                case Values v -> {
                    nested(v.getExpressions(), parent, correlation);
                    yield null;
                }
                default -> null;
            };
        }

        private Map<String, ColumnRef> plain(PlainSelect ps, Scope parent, JoinType correlation,
                                             Map<String, Map<String, ColumnRef>> ctes) {
            Scope scope = new Scope(parent, correlation, ctes);
            if (ps.getFromItem() != null) {
                from(ps.getFromItem(), scope, Access.READ, JoinType.INNER);
            }
            joins(ps.getJoins(), scope);
            conditions(ps.getWhere(), scope, true, JoinType.INNER, null);
            for (SelectItem<?> item : ps.getSelectItems()) {
                nested(item.getExpression(), scope, JoinType.LEFT);
            }
            nested(ps.getHaving(), scope, JoinType.LEFT);
            if (ps.getGroupBy() != null) {
                if (ps.getGroupBy().getGroupByExpressionList() != null) {
                    for (Object e : ps.getGroupBy().getGroupByExpressionList()) {
                        columns(output(ps, (Expression) e, scope, false), scope, Clause.GROUP_BY);
                    }
                }
                if (ps.getGroupBy().getGroupingSets() != null) {
                    for (Object set : ps.getGroupBy().getGroupingSets()) {
                        columns((Expression) set, scope, Clause.GROUP_BY);
                    }
                }
            }
            if (ps.getOrderByElements() != null) {
                for (OrderByElement o : ps.getOrderByElements()) {
                    columns(output(ps, o.getExpression(), scope, true), scope, Clause.ORDER_BY);
                }
            }
            return outputs(ps, scope);
        }

        /**
         * GROUP BY / ORDER BY may name a select item by position ({@code 1}) or by alias. ORDER BY prefers the
         * alias; GROUP BY prefers an input column of that name.
         */
        private Expression output(PlainSelect ps, Expression e, Scope scope, boolean preferAlias) {
            List<SelectItem<?>> items = ps.getSelectItems();
            if (e instanceof LongValue position) {
                long i = position.getValue() - 1;
                return i >= 0 && i < items.size() ? items.get((int) i).getExpression() : null;
            }
            if (unwrap(e) instanceof Column c && c.getTable() == null) {
                String name = ident(c.getColumnName());
                for (SelectItem<?> item : items) {
                    if (item.getAlias() != null && ident(item.getAlias().getName()).equals(name)) {
                        return preferAlias || resolve(c, scope) == null ? item.getExpression() : e;
                    }
                }
            }
            return e;
        }

        /** Output columns of a SELECT: plain columns keep their base column, others are computed. */
        private Map<String, ColumnRef> outputs(PlainSelect ps, Scope scope) {
            Map<String, ColumnRef> out = new LinkedHashMap<>();
            for (SelectItem<?> item : ps.getSelectItems()) {
                Expression e = item.getExpression();
                if (e instanceof AllTableColumns all) {
                    Instance i = instance(ident(all.getTable().getName()), scope);
                    if (i == null || !expand(i, out)) {
                        return null;
                    }
                } else if (e instanceof AllColumns) {
                    for (Instance i : scope.instances) {
                        if (!expand(i, out)) {
                            return null;
                        }
                    }
                } else {
                    Expression u = unwrap(e);
                    String name = item.getAlias() != null ? ident(item.getAlias().getName())
                            : u instanceof Column c ? ident(c.getColumnName()) : null;
                    if (name != null) {
                        Hit h = u instanceof Column c ? resolve(c, scope) : null;
                        out.putIfAbsent(name, h == null ? null : h.ref());
                    }
                }
            }
            return out;
        }

        /** Adds every column of a FROM item; false when its columns are unknown. */
        private boolean expand(Instance i, Map<String, ColumnRef> out) {
            if (i.opaque()) {
                return false;
            }
            for (String name : i.names()) {
                out.putIfAbsent(name, i.ref(name));
            }
            return true;
        }

        private Instance instance(String name, Scope scope) {
            for (Instance i : scope.instances) {
                if (name.equals(i.name)) {
                    return i;
                }
            }
            return null;
        }

        // ------------------------------------------------------------------ FROM

        /** Adds a FROM item to the scope (nested joins add several and return null). */
        private Instance from(FromItem f, Scope scope, Access access, JoinType lateral) {
            String alias = f.getAlias() == null ? null : ident(f.getAlias().getName());
            return switch (f) {
                case Table t -> {
                    String name = ident(t.getName());
                    String schema = ident(t.getSchemaName());
                    String visibleName = alias != null ? alias : name;
                    if (schema == null && scope.ctes.containsKey(name)) {
                        yield scope.add(new Instance(visibleName, null, scope.ctes.get(name), true));
                    }
                    Optional<RelationRef> relation = catalog.relation(schema, name);
                    relation.ifPresent(r -> uses.add(Reference.relation(r, access)));
                    yield scope.add(new Instance(visibleName, relation.orElse(null), null, false));
                }
                case LateralSubSelect l -> scope.add(new Instance(alias, null,
                        select(l.getSelect(), scope, lateral, scope.ctes), true));
                case ParenthesedSelect p -> scope.add(new Instance(alias, null,
                        select(p, scope.parent, scope.correlation, scope.ctes), true));
                case ParenthesedFromItem p -> {
                    from(p.getFromItem(), scope, access, lateral);
                    joins(p.getJoins(), scope);
                    yield null;
                }
                case TableFunction tf -> {
                    nested(tf.getFunction(), scope, JoinType.INNER);
                    yield scope.add(new Instance(alias, null, null, true));
                }
                default -> scope.add(new Instance(alias, null, null, true));
            };
        }

        private void joins(List<Join> list, Scope scope) {
            if (list == null) {
                return;
            }
            for (Join j : list) {
                List<Instance> left = List.copyOf(scope.instances);
                JoinType type = j.isLeft() ? JoinType.LEFT : j.isRight() ? JoinType.RIGHT
                        : j.isFull() ? JoinType.FULL : JoinType.INNER;
                Instance right = from(j.getFromItem(), scope, Access.READ, type);
                if (right != null) {
                    if (j.getUsingColumns() != null) {
                        for (Column c : j.getUsingColumns()) {
                            using(ident(c.getColumnName()), left, right, scope, type);
                        }
                    }
                    if (j.isNatural()) {
                        for (String name : right.names()) {
                            using(name, left, right, scope, type);
                        }
                    }
                }
                if (j.getOnExpressions() != null) {
                    for (Expression on : j.getOnExpressions()) {
                        conditions(on, scope, true, type, right);
                    }
                }
            }
        }

        /** {@code USING (col)} / {@code NATURAL}: joins when exactly one item on the left has the column. */
        private void using(String column, List<Instance> left, Instance right, Scope scope, JoinType type) {
            List<Instance> matches = left.stream().filter(i -> i.knows(column)).toList();
            if (matches.size() == 1 && right.knows(column)) {
                Instance l = matches.getFirst();
                join(new Hit(l, l.ref(column), scope), new Hit(right, right.ref(column), scope), scope, type, right);
            }
        }

        // ------------------------------------------------------------------ conditions

        /** One condition of a WHERE or ON. {@code joined}: the FROM item an ON belongs to (else null). */
        private void conditions(Expression e, Scope scope, boolean top, JoinType type, Instance joined) {
            if (e == null) {
                return;
            }
            switch (unwrap(e)) {
                case AndExpression and -> {
                    conditions(and.getLeftExpression(), scope, top, type, joined);
                    conditions(and.getRightExpression(), scope, top, type, joined);
                }
                case OrExpression or -> {
                    conditions(or.getLeftExpression(), scope, false, type, joined);
                    conditions(or.getRightExpression(), scope, false, type, joined);
                }
                case XorExpression xor -> {
                    conditions(xor.getLeftExpression(), scope, false, type, joined);
                    conditions(xor.getRightExpression(), scope, false, type, joined);
                }
                case NotExpression not -> negated(unwrap(not.getExpression()), scope, top, type, joined);
                case ExistsExpression exists ->
                        nested(exists.getRightExpression(), scope, exists.isNot() ? JoinType.ANTI : JoinType.SEMI);
                case EqualsTo c -> compare(c.getLeftExpression(), c.getRightExpression(), Predicate.EQ,
                        scope, top, type, joined);
                case NotEqualsTo c -> compare(c.getLeftExpression(), c.getRightExpression(), Predicate.NE,
                        scope, top, type, joined);
                case GreaterThan c -> compare(c.getLeftExpression(), c.getRightExpression(), Predicate.RANGE,
                        scope, top, type, joined);
                case GreaterThanEquals c -> compare(c.getLeftExpression(), c.getRightExpression(), Predicate.RANGE,
                        scope, top, type, joined);
                case MinorThan c -> compare(c.getLeftExpression(), c.getRightExpression(), Predicate.RANGE,
                        scope, top, type, joined);
                case MinorThanEquals c -> compare(c.getLeftExpression(), c.getRightExpression(), Predicate.RANGE,
                        scope, top, type, joined);
                case IsDistinctExpression c -> compare(c.getLeftExpression(), c.getRightExpression(),
                        c.isNot() ? Predicate.EQ : Predicate.NE, scope, top, type, joined);
                case Between b -> {
                    if (isValue(b.getBetweenExpressionStart()) && isValue(b.getBetweenExpressionEnd())) {
                        filter(b.getLeftExpression(), scope, b.isNot() ? Predicate.OTHER : Predicate.RANGE, top);
                    } else {
                        other(b, scope, top);
                    }
                }
                case InExpression in -> in(in, scope, top);
                case LikeExpression like -> valueFilter(like.getLeftExpression(), like.getRightExpression(),
                        like.isNot() ? Predicate.OTHER : Predicate.LIKE, like, scope, top);
                case RegExpMatchOperator re -> valueFilter(re.getLeftExpression(), re.getRightExpression(),
                        re.getOperatorType().name().startsWith("NOT") ? Predicate.OTHER : Predicate.LIKE,
                        re, scope, top);
                case IsNullExpression n ->
                        filter(n.getLeftExpression(), scope, n.isNot() ? Predicate.IS_NOT_NULL : Predicate.IS_NULL, top);
                case IsBooleanExpression b -> filter(b.getLeftExpression(), scope,
                        b.isNot() ? Predicate.OTHER : b.isTrue() ? Predicate.IS_TRUE : Predicate.IS_FALSE, top);
                case Column c -> filter(c, scope, Predicate.IS_TRUE, top);
                default -> other(e, scope, top);
            }
        }

        private void negated(Expression inner, Scope scope, boolean top, JoinType type, Instance joined) {
            switch (inner) {
                case Column c -> filter(c, scope, Predicate.IS_FALSE, top);
                case ExistsExpression exists ->
                        nested(exists.getRightExpression(), scope, exists.isNot() ? JoinType.SEMI : JoinType.ANTI);
                case IsNullExpression n ->
                        filter(n.getLeftExpression(), scope, n.isNot() ? Predicate.IS_NULL : Predicate.IS_NOT_NULL, top);
                default -> conditions(inner, scope, false, type, joined);
            }
        }

        /** {@code a op b}: a join (column = column of another FROM item), a filter (column op value), or other. */
        private void compare(Expression l, Expression r, Predicate p, Scope scope, boolean top, JoinType type,
                             Instance joined) {
            Expression lu = unwrap(l);
            Expression ru = unwrap(r);
            if (lu instanceof Column lc && ru instanceof Column rc) {
                Hit a = resolve(lc, scope);
                Hit b = resolve(rc, scope);
                if (p == Predicate.EQ && top && a != null && b != null && a.instance() != b.instance()) {
                    join(a, b, scope, type, joined);
                } else {
                    other(lu, scope, top);
                    other(ru, scope, top);
                }
            } else if (p == Predicate.EQ && lu instanceof ParenthesedExpressionList<?> ll
                       && ru instanceof ParenthesedExpressionList<?> rl && ll.size() == rl.size()) {
                for (int i = 0; i < ll.size(); i++) {
                    compare(ll.get(i), rl.get(i), p, scope, top, type, joined);
                }
            } else if (lu instanceof Column && ru instanceof AnyComparisonExpression any && any.getSelect() != null
                       && p == Predicate.EQ) {
                semiJoin(lu, any.getSelect(), scope, JoinType.SEMI);
            } else if (lu instanceof Column && isValue(ru)) {
                filter(lu, scope, quantified(p, ru), top);
            } else if (ru instanceof Column && isValue(lu)) {
                filter(ru, scope, quantified(p, lu), top);
            } else {
                other(lu, scope, top);
                other(ru, scope, top);
            }
        }

        private void in(InExpression in, Scope scope, boolean top) {
            Expression left = unwrap(in.getLeftExpression());
            Expression right = in.getRightExpression();
            if (right instanceof Select sub) {
                semiJoin(left, sub, scope, in.isNot() ? JoinType.ANTI : JoinType.SEMI);
            } else {
                valueFilter(left, right, in.isNot() ? Predicate.NOT_IN : Predicate.IN, in, scope, top);
            }
        }

        /** {@code col IN (SELECT x …)}: a join to {@code x} when it is a plain column. */
        private void semiJoin(Expression left, Select sub, Scope scope, JoinType type) {
            Map<String, ColumnRef> outputs = select(sub, scope, type, scope.ctes);
            if (left instanceof Column c && outputs != null && outputs.size() == 1) {
                Hit outer = resolve(c, scope);
                ColumnRef inner = outputs.values().iterator().next();
                if (outer != null && outer.ref() != null && inner != null) {
                    addJoin(outer.ref(), outer.instance(), inner, new Object(), type);
                }
            } else {
                other(left, scope, false);
            }
        }

        /** {@code column op value}; anything else is other. */
        private void valueFilter(Expression column, Expression value, Predicate p, Expression whole, Scope scope,
                                 boolean top) {
            if (unwrap(column) instanceof Column && isValue(value)) {
                filter(column, scope, p, top);
            } else {
                other(whole, scope, top);
            }
        }

        private void filter(Expression e, Scope scope, Predicate p, boolean top) {
            if (unwrap(e) instanceof Column c) {
                Hit h = resolve(c, scope);
                if (h != null && h.ref() != null) {
                    uses.add(Reference.filter(h.ref(), p, top));
                }
            } else {
                other(e, scope, top);
            }
        }

        /** A condition of no known shape: each column in it is filtered by OTHER; subqueries are walked. */
        private void other(Expression e, Scope scope, boolean top) {
            Parts parts = Parts.of(e);
            for (Column c : parts.columns) {
                Hit h = resolve(c, scope);
                if (h != null && h.ref() != null) {
                    uses.add(Reference.filter(h.ref(), Predicate.OTHER, top));
                }
            }
            for (Select s : parts.selects) {
                select(s, scope, JoinType.LEFT, scope.ctes);
            }
        }

        /** Walks subqueries inside an expression; correlated equalities in them become joins of that type. */
        private void nested(Expression e, Scope scope, JoinType correlation) {
            for (Select s : Parts.of(e).selects) {
                select(s, scope, correlation, scope == null ? Map.of() : scope.ctes);
            }
        }

        private void columns(Expression e, Scope scope, Clause clause) {
            for (Column c : Parts.of(e).columns) {
                Hit h = resolve(c, scope);
                if (h != null && h.ref() != null) {
                    uses.add(Reference.column(h.ref(), clause));
                }
            }
        }

        // ------------------------------------------------------------------ names

        private Hit resolve(Column c, Scope scope) {
            String column = ident(c.getColumnName());
            Table t = c.getTable();
            if (t != null && t.getName() != null) {
                String qualifier = ident(t.getName());
                String schema = ident(t.getSchemaName());
                for (Scope s = scope; s != null; s = s.parent) {
                    for (Instance i : s.instances) {
                        if (qualifier.equals(i.name)
                            && (schema == null || (i.relation != null && i.relation.schemaName().equals(schema)))) {
                            return i.knows(column) ? new Hit(i, i.ref(column), s) : null;
                        }
                    }
                }
                return null;
            }
            for (Scope s = scope; s != null; s = s.parent) {
                List<Instance> known = s.instances.stream().filter(i -> i.knows(column)).toList();
                if (known.size() == 1) {
                    Instance i = known.getFirst();
                    return new Hit(i, i.ref(column), s);
                }
                if (known.size() > 1 || s.instances.stream().anyMatch(Instance::opaque)) {
                    return null;
                }
            }
            return null;
        }

        // ------------------------------------------------------------------ joins

        /**
         * Same scope: the given type, the ON's own FROM item second. Across scopes (a correlated subquery): the
         * inner scope's correlation type, the inner column second.
         */
        private void join(Hit a, Hit b, Scope scope, JoinType type, Instance joined) {
            if (a.ref() == null || b.ref() == null) {
                return;
            }
            JoinType t = type;
            Hit first = a;
            Hit second = b;
            if (a.scope() == b.scope()) {
                if (a.scope() != scope) {
                    t = JoinType.INNER;
                }
                if (a.instance() == joined) {
                    first = b;
                    second = a;
                }
            } else {
                Scope inner = deeper(a.scope(), b.scope(), scope);
                t = inner.correlation;
                if (inner == a.scope()) {
                    first = b;
                    second = a;
                }
            }
            addJoin(first.ref(), first.instance(), second.ref(), second.instance(), t);
        }

        /** Of two scopes on the chain above {@code from}, the one reached first. */
        private static Scope deeper(Scope x, Scope y, Scope from) {
            for (Scope s = from; s != null; s = s.parent) {
                if (s == x || s == y) {
                    return s;
                }
            }
            return x;
        }

        private void addJoin(ColumnRef first, Object firstOwner, ColumnRef second, Object secondOwner, JoinType t) {
            JoinKey reverse = new JoinKey(secondOwner, firstOwner, second.relation(), first.relation());
            JoinGroup existing = joins.get(reverse);
            if (existing != null) {
                existing.pairs.add(List.of(second, first));
            } else {
                joins.computeIfAbsent(new JoinKey(firstOwner, secondOwner, first.relation(), second.relation()),
                        k -> new JoinGroup(t)).pairs.add(List.of(first, second));
            }
        }

        /** Orders each join's sides, drops joins already listed, numbers them. */
        private List<Reference> joinReferences() {
            List<Reference> result = new ArrayList<>();
            Set<List<Object>> seen = new LinkedHashSet<>();
            int group = 0;
            for (JoinGroup g : joins.values()) {
                List<ColumnRef> firsts = g.pairs.stream().map(List::getFirst).toList();
                List<ColumnRef> seconds = g.pairs.stream().map(List::getLast).toList();
                int cmp = RELATION_ORDER.compare(firsts.getFirst().relation(), seconds.getFirst().relation());
                if (cmp == 0) {
                    cmp = sortedColumns(firsts).compareTo(sortedColumns(seconds));
                }
                boolean swap = cmp > 0;
                JoinType type = swap ? flip(g.type) : g.type;
                List<List<ColumnRef>> pairs = g.pairs.stream()
                        .map(p -> swap ? List.of(p.getLast(), p.getFirst()) : p)
                        .sorted(Comparator.comparing((List<ColumnRef> p) -> p.getFirst().column())
                                .thenComparing(p -> p.getLast().column()))
                        .toList();
                if (!seen.add(List.of(pairs, type))) {
                    continue;
                }
                group++;
                for (List<ColumnRef> p : pairs) {
                    result.add(Reference.join(p.getFirst(), p.getLast(), type, group));
                }
            }
            return result;
        }

        private static String sortedColumns(List<ColumnRef> refs) {
            return String.join(",", refs.stream().map(ColumnRef::column).sorted().toList());
        }
    }
}
