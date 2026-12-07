package com.example.casc.wizard;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Turns what a person types for one missing table into SQL the normal reader understands: a CREATE statement is used as written,
 * and a plain list of columns (one per line, or separated by commas) becomes a CREATE TABLE for the table. Nothing is invented: only
 * the columns the person gave are used.
 */
public final class TableDefinitions {
    private TableDefinitions() {}

    /** SQL for the table, or null when the text holds no column. */
    public static String toSql(String table, String text) {
        String t = text == null ? "" : text.strip();
        if (t.isEmpty()) {
            return null;
        }
        String head = t.length() > 8 ? t.substring(0, 8).toUpperCase(Locale.ROOT) : t.toUpperCase(Locale.ROOT);
        if (head.startsWith("CREATE") || head.startsWith("ALTER") || head.startsWith("COMMENT") || head.startsWith("WITH")) {
            return t.endsWith(";") ? t + "\n" : t + ";\n";
        }
        List<String> cols = new ArrayList<>();
        if (t.contains("\n")) {
            for (String line : t.split("\\R")) {
                add(cols, line);
            }
        } else {
            int depth = 0;
            StringBuilder cur = new StringBuilder();
            for (char c : t.toCharArray()) {
                if (c == '(') {
                    depth++;
                } else if (c == ')') {
                    depth = Math.max(0, depth - 1);
                }
                if (c == ',' && depth == 0) {
                    add(cols, cur.toString());
                    cur.setLength(0);
                } else {
                    cur.append(c);
                }
            }
            add(cols, cur.toString());
        }
        if (cols.isEmpty()) {
            return null;
        }
        StringBuilder b = new StringBuilder("CREATE TABLE ").append(table).append(" (\n");
        for (int i = 0; i < cols.size(); i++) {
            b.append("  ").append(cols.get(i)).append(i + 1 < cols.size() ? ",\n" : "\n");
        }
        return b.append(");\n").toString();
    }

    private static void add(List<String> cols, String raw) {
        String s = raw.strip();
        while (s.endsWith(",")) {
            s = s.substring(0, s.length() - 1).strip();
        }
        if (!s.isEmpty() && !s.startsWith("--")) {
            cols.add(s);
        }
    }
}
