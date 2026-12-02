package io.jupidb.query;

import io.jupidb.sql.Expression;
import io.jupidb.sql.Statement;

import java.util.ArrayList;
import java.util.List;

/**
 * Physical query plan tree and EXPLAIN formatter.
 */
public sealed interface QueryPlan
        permits QueryPlan.SeqScanNode, QueryPlan.IndexScanNode, QueryPlan.IndexRangeScanNode,
                QueryPlan.JoinNode, QueryPlan.FilterNode, QueryPlan.AggregateNode,
                QueryPlan.ProjectNode, QueryPlan.DistinctNode, QueryPlan.SortNode,
                QueryPlan.LimitOffsetNode, QueryPlan.ValuesNode {

    long estimatedRows();

    record ValuesNode() implements QueryPlan {
        @Override public long estimatedRows() { return 1; }
    }

    record SeqScanNode(String tableName, String alias, long estimatedRows) implements QueryPlan {}

    record IndexScanNode(
            String tableName,
            String alias,
            String indexName,
            String columnName,
            Expression lookupExpr,
            long estimatedRows
    ) implements QueryPlan {}

    record IndexRangeScanNode(
            String tableName,
            String alias,
            String indexName,
            String columnName,
            Expression lowExpr,
            boolean lowInclusive,
            Expression highExpr,
            boolean highInclusive,
            long estimatedRows
    ) implements QueryPlan {}

    record JoinNode(
            Statement.JoinType joinType,
            QueryPlan left,
            QueryPlan right,
            String rightTable,
            String rightAlias,
            Expression onCondition,
            long estimatedRows
    ) implements QueryPlan {}

    record FilterNode(QueryPlan child, Expression predicate, long estimatedRows) implements QueryPlan {}

    record AggregateNode(
            QueryPlan child,
            List<Expression> groupBy,
            List<Statement.SelectItem> selectItems,
            Expression having,
            long estimatedRows
    ) implements QueryPlan {}

    record ProjectNode(QueryPlan child, List<Statement.SelectItem> items, long estimatedRows) implements QueryPlan {}

    record DistinctNode(QueryPlan child, long estimatedRows) implements QueryPlan {}

    record SortNode(QueryPlan child, List<Statement.OrderByItem> orderBy, long estimatedRows) implements QueryPlan {}

    record LimitOffsetNode(QueryPlan child, Integer limit, Integer offset, long estimatedRows) implements QueryPlan {}

    static List<String> formatExplain(QueryPlan plan) {
        List<String> lines = new ArrayList<>();
        formatNode(plan, "", true, lines);
        return lines;
    }

    private static void formatNode(QueryPlan node, String indent, boolean isLast, List<String> out) {
        String prefix = indent.isEmpty() ? "" : indent + (isLast ? "└─ " : "├─ ");
        String childIndent = indent + (indent.isEmpty() ? "   " : (isLast ? "   " : "│  "));

        switch (node) {
            case ValuesNode ignored -> out.add(prefix + "Result (no table scan, est_rows=1)");
            case SeqScanNode s -> out.add(prefix + "SeqScan on " + s.tableName()
                    + (s.alias() != null ? " AS " + s.alias() : "")
                    + " (est_rows=" + s.estimatedRows() + ")");
            case IndexScanNode i -> out.add(prefix + "IndexScan on " + i.tableName()
                    + " using " + i.indexName() + " (" + i.columnName() + " = ?)"
                    + " (est_rows=" + i.estimatedRows() + ")");
            case IndexRangeScanNode r -> out.add(prefix + "IndexRangeScan on " + r.tableName()
                    + " using " + r.indexName() + " on " + r.columnName()
                    + " (est_rows=" + r.estimatedRows() + ")");
            case JoinNode j -> {
                out.add(prefix + j.joinType().name() + " NestedLoopJoin with " + j.rightTable()
                        + " (est_rows=" + j.estimatedRows() + ")");
                formatNode(j.left(), childIndent, false, out);
                formatNode(j.right(), childIndent, true, out);
            }
            case FilterNode f -> {
                out.add(prefix + "Filter (est_rows=" + f.estimatedRows() + ")");
                formatNode(f.child(), childIndent, true, out);
            }
            case AggregateNode a -> {
                out.add(prefix + "HashAggregate"
                        + (a.groupBy().isEmpty() ? "" : " (group_by=" + a.groupBy().size() + ")")
                        + (a.having() != null ? " + Having" : "")
                        + " (est_rows=" + a.estimatedRows() + ")");
                formatNode(a.child(), childIndent, true, out);
            }
            case ProjectNode p -> {
                out.add(prefix + "Projection (cols=" + p.items().size() + ", est_rows=" + p.estimatedRows() + ")");
                formatNode(p.child(), childIndent, true, out);
            }
            case DistinctNode d -> {
                out.add(prefix + "Distinct (est_rows=" + d.estimatedRows() + ")");
                formatNode(d.child(), childIndent, true, out);
            }
            case SortNode s -> {
                out.add(prefix + "Sort (keys=" + s.orderBy().size() + ", est_rows=" + s.estimatedRows() + ")");
                formatNode(s.child(), childIndent, true, out);
            }
            case LimitOffsetNode l -> {
                out.add(prefix + "LimitOffset (limit=" + l.limit() + ", offset=" + l.offset()
                        + ", est_rows=" + l.estimatedRows() + ")");
                formatNode(l.child(), childIndent, true, out);
            }
        }
    }
}
