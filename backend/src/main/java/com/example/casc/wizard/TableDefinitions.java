package com.example.casc.wizard;

import java.util.ArrayList;
import java.util.List;

/**
 * Turns what a person types for one missing table into SQL the normal reader understands: a CREATE statement is used as written,
 * and a plain list of columns (one per line, or separated by commas) becomes a CREATE TABLE for the table. Nothing is invented: only
 * the columns the person gave are used.
 */
public final class TableDefinitions {
    private TableDefinitions() {}

    /**
     * A statement, not a column list. The keyword phrase may come after comments, USE, SET or GO lines (as in scripts copied from a database tool), so it is searched
     * anywhere in the text. A column may well be called created_at, altered or comment, so the phrase must be complete (CREATE TABLE, CREATE VIEW, ALTER TABLE, COMMENT ON).
     */
    private static final java.util.regex.Pattern STATEMENT = java.util.regex.Pattern.compile(
            "(?<![\\w$#@])(CREATE\\s+(OR\\s+REPLACE\\s+|OR\\s+ALTER\\s+)?(GLOBAL\\s+|LOCAL\\s+|TEMP\\s+|TEMPORARY\\s+|UNLOGGED\\s+|EXTERNAL\\s+|MATERIALIZED\\s+|MULTISET\\s+|SET\\s+|VOLATILE\\s+)*(TABLE|VIEW)\\b"
                    + "|ALTER\\s+TABLE\\b|COMMENT\\s+ON\\b)", java.util.regex.Pattern.CASE_INSENSITIVE);

    /** SQL for the table, or null when the text holds no column. */
    public static String toSql(String table, String text) {
        String t = text == null ? "" : text.strip();
        if (t.isEmpty()) {
            return null;
        }
        String probe = t.replaceAll("(?s)/\\*.*?\\*/", " ").replaceAll("(?m)--.*$", " ");
        if (STATEMENT.matcher(probe).find()) {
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
