package com.rmrx.delvequery.metadata.catalog;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import net.sf.jsqlparser.JSQLParserException;
import net.sf.jsqlparser.expression.ArrayConstructor;
import net.sf.jsqlparser.expression.CastExpression;
import net.sf.jsqlparser.expression.DoubleValue;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.Function;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.expression.SignedExpression;
import net.sf.jsqlparser.expression.StringValue;
import net.sf.jsqlparser.expression.operators.conditional.OrExpression;
import net.sf.jsqlparser.expression.operators.relational.EqualsTo;
import net.sf.jsqlparser.expression.operators.relational.ExpressionList;
import net.sf.jsqlparser.expression.operators.relational.InExpression;
import net.sf.jsqlparser.expression.operators.relational.IsNullExpression;
import net.sf.jsqlparser.expression.operators.relational.ParenthesedExpressionList;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.Column;

/**
 * Reads the list of allowed values out of a one-column CHECK constraint, as {@code pg_get_constraintdef} prints it.
 * Accepted (casts and parentheses anywhere are ignored):
 * <ul>
 *   <li>{@code col = ANY (ARRAY['a'::text, 'b'::text])}: how Postgres prints {@code col IN ('a', 'b')}</li>
 *   <li>{@code col IN ('a', 'b')}</li>
 *   <li>an OR chain of the above and {@code col = 'a'}; {@code col IS NULL} parts are skipped (a CHECK lets
 *       null through anyway)</li>
 * </ul>
 * Anything else (ranges, regexes, other columns, functions) gives {@code null}: no list.
 * Values are returned as text, in first-seen order, without duplicates.
 */
public final class CheckValues {

    private static final Pattern CHECK = Pattern.compile("^\\s*CHECK\\s*\\((.*)\\)(\\s+NOT VALID)?\\s*$",
            Pattern.DOTALL | Pattern.CASE_INSENSITIVE);

    private CheckValues() {
    }

    /** The allowed values of {@code column}, or null when the definition is not a plain value list on it. */
    public static String[] parse(String definition, String column) {
        Matcher m = CHECK.matcher(definition);
        if (!m.matches()) {
            return null;
        }
        Set<String> values = new LinkedHashSet<>();
        try {
            if (!collect(CCJSqlParserUtil.parseCondExpression(m.group(1)), column, values) || values.isEmpty()) {
                return null;
            }
        } catch (JSQLParserException | RuntimeException e) {
            return null;
        }
        return values.toArray(String[]::new);
    }

    private static boolean collect(Expression e, String column, Set<String> values) {
        e = unwrap(e);
        if (e instanceof OrExpression or) {
            return collect(or.getLeftExpression(), column, values) && collect(or.getRightExpression(), column, values);
        }
        if (e instanceof IsNullExpression isNull) {
            return !isNull.isNot() && isColumn(isNull.getLeftExpression(), column);
        }
        if (e instanceof EqualsTo eq && isColumn(eq.getLeftExpression(), column)) {
            Expression right = unwrap(eq.getRightExpression());
            if (right instanceof Function f && "ANY".equalsIgnoreCase(f.getName())
                && f.getParameters() != null && f.getParameters().size() == 1
                && unwrap(f.getParameters().getFirst()) instanceof ArrayConstructor array) {
                return addAll(array.getExpressions(), values);
            }
            return add(right, values);
        }
        if (e instanceof InExpression in && !in.isNot() && isColumn(in.getLeftExpression(), column)) {
            return in.getRightExpression() instanceof ExpressionList<?> list
                    ? addAll(list, values)
                    : add(in.getRightExpression(), values);
        }
        return false;
    }

    private static boolean addAll(List<? extends Expression> list, Set<String> values) {
        if (list == null) {
            return false;
        }
        for (Expression item : list) {
            if (!add(item, values)) {
                return false;
            }
        }
        return true;
    }

    private static boolean add(Expression e, Set<String> values) {
        String value = literal(unwrap(e));
        if (value == null) {
            return false;
        }
        values.add(value);
        return true;
    }

    private static String literal(Expression e) {
        if (e instanceof StringValue s) {
            return s.getNotExcapedValue();
        }
        if (e instanceof LongValue || e instanceof DoubleValue) {
            return e.toString();
        }
        if (e instanceof SignedExpression signed && signed.getSign() == '-'
            && unwrap(signed.getExpression()) instanceof Expression n
            && (n instanceof LongValue || n instanceof DoubleValue)) {
            return "-" + n;
        }
        return null;
    }

    private static boolean isColumn(Expression e, String column) {
        return unwrap(e) instanceof Column c && c.getTable() == null && unquote(c.getColumnName()).equals(column);
    }

    private static String unquote(String name) {
        return name.length() > 1 && name.startsWith("\"") && name.endsWith("\"")
                ? name.substring(1, name.length() - 1).replace("\"\"", "\"")
                : name;
    }

    /** Drops casts and single-element parentheses. */
    private static Expression unwrap(Expression e) {
        while (true) {
            if (e instanceof CastExpression cast) {
                e = cast.getLeftExpression();
            } else if (e instanceof ParenthesedExpressionList<?> list && list.size() == 1) {
                e = list.getFirst();
            } else {
                return e;
            }
        }
    }
}
