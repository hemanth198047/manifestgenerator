package com.example.casc.web;

import com.example.casc.wizard.Provenance;
import com.example.casc.wizard.Provenance.Cell;
import com.example.casc.wizard.Provenance.Group;
import com.example.casc.wizard.Provenance.Origin;
import com.example.casc.wizard.Provenance.Row;
import java.util.List;

/**
 * Draws the provenance report: a flow picture, one coverage bar per table and a grid that marks every value as read from
 * a source, decided by you, or not set. Styles come from app.css classes only (the page policy forbids inline styles).
 */
final class TracePage {
    private TracePage() {}

    private static String e(String s) {
        return Html.esc(s == null ? "" : s);
    }

    private static String cls(Origin o) {
        return switch (o) {
            case SOURCE -> "o-source";
            case BASELINE -> "o-base";
            case YOU -> "o-you";
            case NOT_SET -> "o-none";
        };
    }

    private static String letter(Origin o) {
        return switch (o) {
            case SOURCE -> "S";
            case BASELINE -> "B";
            case YOU -> "Y";
            case NOT_SET -> "\u2013";
        };
    }

    private static String word(Origin o) {
        return switch (o) {
            case SOURCE -> "From your source";
            case BASELINE -> "From your previous manifest";
            case YOU -> "Your decision";
            case NOT_SET -> "Not set";
        };
    }

    static String render(Provenance.Report r, boolean gapsOnly, String errors, String warnings, String open) {
        StringBuilder b = new StringBuilder("<h1>How your manifest was built</h1>");
        b.append("<p>Every value in the manifest has exactly one origin. This page shows which, so you can check the metadata before you export. ")
                .append("Nothing is guessed: a value that no source and no decision supplies stays empty.</p>");
        legend(b);
        flow(b, r.flow(), errors, warnings, open);
        b.append(baselineHtml(r.baseline()));
        rules(b);
        b.append("<h2>Tables</h2>");
        if (r.tables().isEmpty()) {
            b.append("<p class=\"muted\">No table is written to the manifest. Add a source with tables in step 1 and include them in step 3.</p>");
        }
        for (Group g : r.tables()) {
            group(b, g, gapsOnly, "Column");
        }
        if (!r.interfaces().isEmpty()) {
            b.append("<h2>Interfaces</h2>");
            for (Group g : r.interfaces()) {
                group(b, g, gapsOnly, "Field");
            }
        }
        b.append("<h2>Left out of the manifest</h2>");
        if (r.left().isEmpty()) {
            b.append("<p>Everything that was read is written.</p>");
        } else {
            b.append("<table><thead><tr><th>Item</th><th>Why it is not in the manifest</th></tr></thead><tbody>");
            for (var l : r.left()) {
                b.append("<tr><td>").append(e(l.what())).append("</td><td>").append(e(l.why())).append("</td></tr>");
            }
            b.append("</tbody></table>");
        }
        b.append("<h2>Good to know</h2><ul>");
        for (String n : r.notes()) {
            b.append("<li>").append(e(n)).append("</li>");
        }
        b.append("</ul><p class=\"muted\">This checks where values come from, not whether they are right. The local checks on step 5 use a provisional profile; "
                + "they do not confirm acceptance by the official schema or the FDC service.</p>");
        b.append("<p><a class=\"button\" href=\"/wizard/5\">Back to step 5</a></p>");
        return b.toString();
    }

    private static void list(StringBuilder b, String title, List<String> items, String hint) {
        if (items.isEmpty()) {
            return;
        }
        b.append("<details><summary>").append(e(title)).append(" (").append(items.size()).append(items.size() >= 200 ? "+" : "").append(")</summary><p class=\"muted\">").append(e(hint)).append("</p><ul>");
        for (String i : items) {
            b.append("<li><code>").append(e(i)).append("</code></li>");
        }
        b.append("</ul></details>");
    }

    /** What an old manifest contributed and how it differs from the sources: shown in step 1 and on the trace page. */
    static String baselineHtml(com.example.casc.wizard.Baseline.Report r) {
        if (r == null || !r.present()) {
            return "";
        }
        StringBuilder b = new StringBuilder("<h2>Compared with your previous manifest</h2><p>Old manifest: <strong>").append(e(r.name())).append("</strong>. ")
                .append(r.tablesMatched()).append(" table(s) and ").append(r.interfacesMatched()).append(" interface(s) were found in both. Decisions carried over: ")
                .append(r.columnsCarried()).append(" column(s), ").append(r.fieldsCarried()).append(" interface field(s), ").append(r.topLevelCarried())
                .append(" service, element, entity, transformation or database setting(s). Carrying over only fills what you have not decided yet.</p>");
        for (var f : r.findings()) {
            b.append("<p class=\"").append(f.severity() == com.example.casc.validation.Severity.ERROR ? "banner-error" : "notice").append("\"><code>").append(e(f.code())).append("</code> ")
                    .append(e(f.message())).append("</p>");
        }
        list(b, "New in your sources, not in the old manifest: tables", r.newTables(), "These need decisions in steps 3 and 4.");
        list(b, "New columns", r.newColumns(), "These have no old decision. Fill them in step 4.");
        list(b, "In the old manifest, no longer in your sources: tables", r.removedTables(), "Not written to the new manifest. Check that this is intended.");
        list(b, "Removed columns", r.removedColumns(), "Their old decisions are not carried over.");
        list(b, "New interfaces", r.newInterfaces(), "These need a direction in step 3.");
        list(b, "Removed interfaces", r.removedInterfaces(), "Not written to the new manifest.");
        list(b, "New interface fields", r.newFields(), "These have no old decision.");
        list(b, "Removed interface fields", r.removedFields(), "Their old decisions are not carried over.");
        return b.toString();
    }

    private static void legend(StringBuilder b) {
        b.append("<p class=\"trace-legend\"><span class=\"chip o-source\">S</span> From your source file (read as it is) ")
                .append("<span class=\"chip o-base\">B</span> From your previous manifest, unchanged ")
                .append("<span class=\"chip o-you\">Y</span> Your decision in the wizard ")
                .append("<span class=\"chip o-none\">&ndash;</span> Not set ")
                .append("<span class=\"chip o-over\">!</span> Your text replaced the text read from a source</p>");
    }

    private static void rules(StringBuilder b) {
        b.append("<details><summary>The rules for combining sources and your decisions</summary><ol>")
                .append("<li>Structure comes from the sources: table, column and field names, and any description that the source states.</li>")
                .append("<li>Classification and governance come from you: table type, interface direction, system data elements, attestations, PII and categories.</li>")
                .append("<li>If you type a description, it replaces the one read from the source. The source text is kept in the source, not in the manifest.</li>")
                .append("<li>Only what you included is written. Excluded tables, views, interfaces without a direction and excluded fields are listed below.</li>")
                .append("<li>Nothing is inferred. Glossary terms and hints only suggest; they never write a value by themselves.</li>")
                .append("</ol></details>");
    }

    private static void box(StringBuilder b, int x, int y, int w, int h, String css, String title, String l1, String l2) {
        b.append("<rect class=\"tr-box ").append(css).append("\" x=\"").append(x).append("\" y=\"").append(y).append("\" width=\"").append(w)
                .append("\" height=\"").append(h).append("\" rx=\"6\"/>");
        b.append("<text class=\"tr-h\" x=\"").append(x + w / 2).append("\" y=\"").append(y + 20).append("\" text-anchor=\"middle\">").append(e(title)).append("</text>");
        b.append("<text class=\"tr-t\" x=\"").append(x + w / 2).append("\" y=\"").append(y + 38).append("\" text-anchor=\"middle\">").append(e(l1)).append("</text>");
        b.append("<text class=\"tr-t\" x=\"").append(x + w / 2).append("\" y=\"").append(y + 54).append("\" text-anchor=\"middle\">").append(e(l2)).append("</text>");
    }

    private static void arrow(StringBuilder b, int x1, int y1, int x2, int y2) {
        b.append("<line class=\"tr-arrow\" x1=\"").append(x1).append("\" y1=\"").append(y1).append("\" x2=\"").append(x2).append("\" y2=\"").append(y2)
                .append("\" marker-end=\"url(#tr-head)\"/>");
    }

    private static void flow(StringBuilder b, Provenance.Flow f, String errors, String warnings, String open) {
        b.append("<h2>From your files to the manifest</h2>");
        b.append("<svg class=\"trace-flow\" viewBox=\"0 0 900 220\" role=\"img\" aria-label=\"Source files and your decisions are combined into the manifest, which is then checked and exported\">");
        b.append("<defs><marker id=\"tr-head\" markerWidth=\"8\" markerHeight=\"8\" refX=\"7\" refY=\"4\" orient=\"auto\"><path class=\"tr-head\" d=\"M0,0 L8,4 L0,8 z\"/></marker></defs>");
        box(b, 10, 10, 190, 70, "tr-src", "Your source files", f.sources() + " read" + (f.sourcesFailed() > 0 ? ", " + f.sourcesFailed() + " failed" : ""),
                f.tablesRead() + " tables, " + f.interfacesRead() + " interfaces");
        box(b, 10, 130, 190, 70, "tr-you", "Your decisions", "steps 2 to 4", "include, classify, govern");
        box(b, 270, 70, 200, 80, "tr-mix", "Combine", "structure from sources,", "classification from you");
        box(b, 540, 70, 160, 80, "tr-out", "Manifest", f.tablesWritten() + " tables, " + f.columnsWritten() + " columns",
                f.interfacesWritten() + " interfaces, " + f.fieldsWritten() + " fields");
        box(b, 760, 70, 130, 80, "tr-chk", "Local checks", "Errors: " + errors, "Warnings: " + warnings + ", open: " + open);
        arrow(b, 200, 45, 270, 95);
        arrow(b, 200, 165, 270, 125);
        arrow(b, 470, 110, 540, 110);
        arrow(b, 700, 110, 760, 110);
        b.append("<text class=\"tr-t\" x=\"235\" y=\"60\" text-anchor=\"middle\">S</text><text class=\"tr-t\" x=\"235\" y=\"158\" text-anchor=\"middle\">Y</text>");
        b.append("</svg>");
        int total = f.fromSource() + f.fromBaseline() + f.fromYou() + f.notSet();
        b.append("<p>").append(total).append(" values in the manifest (optional ones such as PII details are not counted): <strong>")
                .append(f.fromSource()).append("</strong> from your sources, <strong>")
                .append(f.fromBaseline() > 0 ? f.fromBaseline() + "</strong> from your previous manifest, <strong>" : "").append(f.fromYou()).append("</strong> from your decisions, <strong>")
                .append(f.notSet()).append("</strong> not set");
        if (f.overrides() > 0) {
            b.append("; <strong>").append(f.overrides()).append("</strong> description(s) typed by you replace a source description");
        }
        b.append(".</p>");
        if (total > 0) {
            bar(b, f.fromSource(), f.fromBaseline(), f.fromYou(), f.notSet(), 600, "Overall");
        }
    }

    private static void bar(StringBuilder b, int s, int base, int y, int n, int width, String label) {
        int total = s + base + y + n;
        if (total == 0) {
            return;
        }
        int ws = Math.round((float) width * s / total);
        int wb = Math.round((float) width * base / total);
        int wy = Math.round((float) width * y / total);
        int wn = Math.max(0, width - ws - wb - wy);
        b.append("<svg class=\"trace-bar\" viewBox=\"0 0 ").append(width).append(" 14\" role=\"img\" aria-label=\"").append(e(label)).append(": ")
                .append(s).append(" from source, ").append(base).append(" from previous manifest, ").append(y).append(" your decisions, ").append(n).append(" not set\">")
                .append("<rect class=\"f-source\" x=\"0\" y=\"0\" width=\"").append(ws).append("\" height=\"14\"/>")
                .append("<rect class=\"f-base\" x=\"").append(ws).append("\" y=\"0\" width=\"").append(wb).append("\" height=\"14\"/>")
                .append("<rect class=\"f-you\" x=\"").append(ws + wb).append("\" y=\"0\" width=\"").append(wy).append("\" height=\"14\"/>")
                .append("<rect class=\"f-none\" x=\"").append(ws + wb + wy).append("\" y=\"0\" width=\"").append(wn).append("\" height=\"14\"/></svg>");
    }

    private static void cell(StringBuilder b, Cell c) {
        String title = word(c.origin()) + (c.detail().isEmpty() ? "" : ": " + c.detail());
        b.append("<td class=\"").append(cls(c.origin())).append("\" title=\"").append(e(title)).append("\"><span class=\"chip ").append(cls(c.origin())).append("\">")
                .append(letter(c.origin())).append("</span>");
        if (c.overrides()) {
            b.append("<span class=\"chip o-over\" title=\"Replaces the description read from a source\">!</span>");
        }
        b.append(' ').append(e(c.value())).append("</td>");
    }

    private static boolean gap(Row r) {
        for (Cell c : r.cells()) {
            if (!c.optional() && c.origin() == Origin.NOT_SET) {
                return true;
            }
        }
        return false;
    }

    private static void group(StringBuilder b, Group g, boolean gapsOnly, String rowLabel) {
        int s = g.count(Origin.SOURCE);
        int y = g.count(Origin.YOU);
        int n = g.count(Origin.NOT_SET);
        int bs = g.count(Origin.BASELINE);
        b.append("<details class=\"trace-group\"").append(n > 0 ? " open" : "").append("><summary><strong>").append(e(g.name())).append("</strong> ")
                .append("<span class=\"muted\">").append(s).append(" source &middot; ").append(bs > 0 ? bs + " previous manifest &middot; " : "").append(y).append(" you &middot; ").append(n).append(" not set</span> ");
        bar(b, s, bs, y, n, 200, g.name());
        b.append("</summary><p class=\"muted\">Read from ").append(e(g.source())).append(", ").append(e(g.location())).append(". Written at <code>")
                .append(e(g.path())).append("</code>.</p><p>");
        for (Cell c : g.own()) {
            b.append("<span class=\"chip ").append(cls(c.origin())).append("\" title=\"").append(e(word(c.origin()) + (c.detail().isEmpty() ? "" : ": " + c.detail())))
                    .append("\">").append(letter(c.origin())).append("</span> <code>").append(e(c.field())).append("</code> ")
                    .append(c.value().isEmpty() ? "<span class=\"muted\">(not set)</span>" : e(c.value())).append("&nbsp;&nbsp; ");
        }
        b.append("</p>");
        List<Row> rows = g.rows();
        if (!rows.isEmpty()) {
            b.append("<table class=\"trace-grid\"><thead><tr><th>").append(e(rowLabel)).append("</th>");
            for (Cell c : rows.get(0).cells()) {
                if (!c.field().equals("physicalName")) {
                    b.append("<th>").append(e(c.field())).append("</th>");
                }
            }
            b.append("</tr></thead><tbody>");
            int shown = 0;
            for (Row r : rows) {
                if (gapsOnly && !gap(r)) {
                    continue;
                }
                shown++;
                b.append("<tr><td title=\"").append(e(r.path())).append("\"><strong>").append(e(r.name())).append("</strong><br><code class=\"muted\">")
                        .append(e(r.path())).append("</code></td>");
                for (Cell c : r.cells()) {
                    if (!c.field().equals("physicalName")) {
                        cell(b, c);
                    }
                }
                b.append("</tr>");
            }
            b.append("</tbody></table>");
            if (gapsOnly && shown == 0) {
                b.append("<p class=\"banner-ok\">No gaps in this table.</p>");
            }
        }
        b.append("</details>");
    }
}
