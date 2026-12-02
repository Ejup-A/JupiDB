package io.jupidb.cli;

import io.jupidb.core.Value;
import io.jupidb.query.QueryResult;

import java.util.List;

/**
 * Formats JupiDB QueryResult tables into clean fixed-width ASCII boxes for terminal output.
 */
public final class ResultTableFormatter {
    private ResultTableFormatter() {}

    public static String format(QueryResult res) {
        StringBuilder sb = new StringBuilder();
        if (!res.columns().isEmpty()) {
            int cols = res.columns().size();
            int[] widths = new int[cols];
            for (int c = 0; c < cols; c++) {
                widths[c] = res.columns().get(c).name().length();
            }
            for (List<Value> row : res.rows()) {
                for (int c = 0; c < cols && c < row.size(); c++) {
                    String s = display(row.get(c));
                    widths[c] = Math.max(widths[c], s.length());
                }
            }
            String sep = separator(widths);
            sb.append(sep).append('\n').append("| ");
            for (int c = 0; c < cols; c++) {
                sb.append(padRight(res.columns().get(c).name(), widths[c])).append(" | ");
            }
            sb.append('\n').append(sep).append('\n');
            for (List<Value> row : res.rows()) {
                sb.append("| ");
                for (int c = 0; c < cols; c++) {
                    String s = c < row.size() ? display(row.get(c)) : "NULL";
                    sb.append(padRight(s, widths[c])).append(" | ");
                }
                sb.append('\n');
            }
            sb.append(sep).append('\n');
        }
        sb.append(res.message());
        if (res.indexUsed() != null) {
            sb.append(" [index: ").append(res.indexUsed()).append("]");
        }
        sb.append(String.format(" (%.2f ms)", res.executionDurationMs()));
        return sb.toString();
    }

    private static String display(Value v) {
        return v == null || v.isNull() ? "NULL" : v.displayString();
    }

    private static String separator(int[] widths) {
        StringBuilder sb = new StringBuilder("+");
        for (int w : widths) {
            sb.append("-".repeat(w + 2)).append("+");
        }
        return sb.toString();
    }

    private static String padRight(String s, int width) {
        if (s.length() >= width) return s;
        return s + " ".repeat(width - s.length());
    }
}
