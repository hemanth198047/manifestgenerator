package com.example.casc.wizard;

import static com.example.casc.TestKit.*;

import com.example.casc.app.DraftPipeline;
import com.example.casc.domain.Enums.Attestation;
import com.example.casc.domain.Enums.DatabaseType;
import com.example.casc.domain.Enums.TargetTableType;
import com.example.casc.ingest.RawMetadataBundle.RawTable;
import com.example.casc.ingest.SourceInput;
import com.example.casc.json.Json;
import com.example.casc.manifest.ManifestMapper;
import java.util.List;
import java.util.Map;

/** An earlier manifest as the starting point of a new one. */
public final class BaselineTests {
    private BaselineTests() {}

    private static final WizardService SERVICE = new WizardService(new DraftPipeline());

    private static final String DDL_OLD = "CREATE TABLE trade.orders (id INT, client_id INT, qty INT);\nCREATE TABLE trade.gone (a INT);\n";
    private static final String DDL_NEW = "CREATE TABLE trade.orders (id INT, client_id INT, amount DECIMAL(10,2));\nCREATE TABLE trade.fresh (b INT);\n";

    private static WizardState state(String ddl) {
        WizardState st = new WizardState();
        st.sources.add(SourceInput.of("schema.sql", ddl));
        st.system.databaseLogicalName = "TRADE_DB";
        st.system.databaseType = DatabaseType.ORACLE;
        SERVICE.ingest(st);
        return st;
    }

    private static RawTable table(WizardState st, String name) {
        return st.bundle.tables().stream().filter(t -> t.name().equals(name)).findFirst().orElseThrow();
    }

    /** An "old" manifest made by the wizard itself, with decisions on trade.orders. */
    private static String oldManifest() throws Exception {
        WizardState st = state(DDL_OLD);
        String key = AssetKeys.table(table(st, "orders"));
        st.asset(key).tableType = TargetTableType.TRANSACTION;
        WizardState.Gov g = st.column(AssetKeys.column(key, "qty"));
        g.description = "Units traded";
        g.element = "Trade Quantity";
        g.attestation = Attestation.NO;
        WizardState.Gov c = st.column(AssetKeys.column(key, "client_id"));
        c.element = "Client Identifier";
        c.attestation = Attestation.NO;
        WizardState.Element e = new WizardState.Element();
        e.name = "Trade Quantity";
        st.elements.add(e);
        WizardState.Element e2 = new WizardState.Element();
        e2.name = "Client Identifier";
        st.elements.add(e2);
        WizardState.Service s = new WizardState.Service();
        s.name = "TradeService";
        s.onPrem = true;
        st.services.add(s);
        return Json.write(ManifestMapper.toTree(SERVICE.assemble(st).manifest()));
    }

    private static String cli(int expected, String... args) {
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
        java.io.ByteArrayOutputStream e = new java.io.ByteArrayOutputStream();
        int code = com.example.casc.cli.Cli.run(args, java.io.InputStream.nullInputStream(), new java.io.PrintStream(o, true, java.nio.charset.StandardCharsets.UTF_8),
                new java.io.PrintStream(e, true, java.nio.charset.StandardCharsets.UTF_8), k -> null);
        if (code != expected) {
            throw new AssertionError("exit " + code + " instead of " + expected + ": " + o + e);
        }
        return o + "\n" + e;
    }

    public static void register() {
        test("table definitions: a column list becomes CREATE TABLE, a CREATE statement is kept, nothing is invented", () -> {
            eq("CREATE TABLE trade.o (\n  id INT,\n  qty DECIMAL(10,2)\n);\n", TableDefinitions.toSql("trade.o", "id INT\nqty DECIMAL(10,2),\n"));
            eq("CREATE TABLE trade.o (\n  id INT,\n  qty DECIMAL(10,2),\n  name VARCHAR(5)\n);\n", TableDefinitions.toSql("trade.o", "id INT, qty DECIMAL(10,2), name VARCHAR(5)"));
            eq("CREATE TABLE x.y (a INT);\n", TableDefinitions.toSql("trade.o", "CREATE TABLE x.y (a INT)"));
            eq("CREATE TABLE trade.o (\n  id\n);\n", TableDefinitions.toSql("trade.o", "-- columns\nid"));
            eq("CREATE TABLE trade.o (\n  created_at TIMESTAMP,\n  alter_flag CHAR(1),\n  comment TEXT,\n  with_tax INT\n);\n",
                    TableDefinitions.toSql("trade.o", "created_at TIMESTAMP\nalter_flag CHAR(1)\ncomment TEXT\nwith_tax INT"));
            eq("create or replace view v as select 1;\n", TableDefinitions.toSql("v", "create or replace view v as select 1"));
            eq("COMMENT ON TABLE t IS 'x';\n", TableDefinitions.toSql("t", "COMMENT ON TABLE t IS 'x';"));
            String scripted = "/****** Object:  Table [dbo].[Orders] ******/\nSET ANSI_NULLS ON\nGO\n-- the orders\nCREATE TABLE [dbo].[Orders](\n [Id] [int] IDENTITY(1,1) NOT NULL,\n [Qty] [int] NULL,\n CONSTRAINT [PK_Orders] PRIMARY KEY CLUSTERED ([Id] ASC)\n) ON [PRIMARY]\nGO";
            eq(scripted + ";\n", TableDefinitions.toSql("dbo.Orders", scripted));
            eq("CREATE TABLE t (\n  id INT\n);\n", TableDefinitions.toSql("t", "-- create table of orders\nid INT"));
            eq(null, TableDefinitions.toSql("trade.o", "  \n -- nothing\n"));
            eq(null, TableDefinitions.toSql("trade.o", null));
        });

        test("procedures: ingest lists the tables that no source defines and asks for their definitions", () -> {
            java.nio.file.Path dir = tempDir("casc-undefined");
            java.nio.file.Path sql = dir.resolve("p.sql");
            java.nio.file.Files.writeString(sql, "CREATE PROCEDURE trade.load() BEGIN INSERT INTO trade.summary SELECT id FROM trade.orders; END;\n");
            String text = cli(0, "ingest", "--input-files", sql.toString());
            contains(text, "Tables and views used by stored procedures but not defined in any source (2):");
            contains(text, "trade.summary  (used by trade.load)");
            contains(text, "Please provide their definitions");
            java.nio.file.Path defs = dir.resolve("t.sql");
            java.nio.file.Files.writeString(defs, "CREATE TABLE trade.summary (id INT);\nCREATE TABLE trade.orders (id INT);\n");
            yes(!cli(0, "ingest", "--input-files", sql.toString(), "--input-files", defs.toString()).contains("not defined in any source"), "nothing missing once defined");
        });

        test("baseline: ingest --baseline carries decisions, lists the differences and writes the new draft; with no sources the old manifest is the structure", () -> {
            java.nio.file.Path dir = tempDir("casc-baseline");
            java.nio.file.Path old = dir.resolve("old.json");
            java.nio.file.Files.writeString(old, oldManifest());
            java.nio.file.Path sql = dir.resolve("new.sql");
            java.nio.file.Files.writeString(sql, DDL_NEW);
            java.nio.file.Path out = dir.resolve("new.json");
            String text = cli(0, "ingest", "--input-files", sql.toString(), "--baseline", old.toString(), "--output", out.toString());
            contains(text, "1 table(s) matched");
            contains(text, "New tables (no earlier decisions) (1): trade.fresh");
            contains(text, "Columns in the earlier manifest but not in the sources (1): trade.orders.qty");
            contains(text, "Wrote UNREVIEWED draft");
            String written = java.nio.file.Files.readString(out);
            contains(written, "TradeService");
            contains(written, "Client Identifier");
            yes(!written.contains("\"qty\""), "removed column is gone");
            String again = cli(0, "ingest", "--baseline", old.toString(), "--output", dir.resolve("again.json").toString());
            contains(again, "the structure comes from the earlier manifest");
            contains(java.nio.file.Files.readString(dir.resolve("again.json")), "\"qty\"");
            java.nio.file.Files.writeString(dir.resolve("bad.json"), "not json at all");
            cli(1, "ingest", "--input-files", sql.toString(), "--baseline", dir.resolve("bad.json").toString(), "--output", dir.resolve("x.json").toString());
            yes(!java.nio.file.Files.exists(dir.resolve("x.json")), "nothing written for an unreadable old manifest");
        });

        test("baseline: decisions of an old manifest are carried to matching columns, and what is new or gone is listed", () -> {
            String old = oldManifest();
            WizardState st = new WizardState();
            st.sources.add(SourceInput.of("schema.sql", DDL_NEW));
            st.baselineName = "old.json";
            st.baselineText = old;
            st.system.databaseLogicalName = "";
            SERVICE.ingest(st);
            var r = st.baselineReport;
            yes(r.present(), "report present");
            eq(1, r.tablesMatched());
            eq(List.of("trade.fresh"), r.newTables());
            eq(List.of("trade.gone"), r.removedTables());
            eq(List.of("trade.orders.amount"), r.newColumns());
            eq(List.of("trade.orders.qty"), r.removedColumns());
            String key = AssetKeys.table(table(st, "orders"));
            eq(TargetTableType.TRANSACTION, st.asset(key).tableType);
            eq("Client Identifier", st.column(AssetKeys.column(key, "client_id")).element);
            yes(!st.columns.containsKey(AssetKeys.column(key, "amount")), "new column has no decision");
            eq("TRADE_DB", st.system.databaseLogicalName);
            yes(st.services.stream().anyMatch(s -> s.name.equals("TradeService") && Boolean.TRUE.equals(s.onPrem)), "service carried");
            yes(st.elements.stream().anyMatch(e -> e.name.equals("Trade Quantity")), "element carried");
            // carrying happens once: a decision the user changed or cleared afterwards is not put back
            st.column(AssetKeys.column(key, "client_id")).element = "";
            SERVICE.ingest(st);
            eq("", st.column(AssetKeys.column(key, "client_id")).element);
            // the new manifest uses the carried decisions and the new structure
            Map<?, ?> out = (Map<?, ?>) Json.parse(Json.write(ManifestMapper.toTree(SERVICE.assemble(st).manifest())));
            String text = Json.write(out);
            contains(text, "TradeService");
            contains(text, "amount");
            yes(!text.contains("\"qty\""), "removed column is gone");
            yes(!text.contains("gone"), "removed table is gone");
        });

        test("baseline: values that are still exactly the old ones are traced as coming from the old manifest", () -> {
            String old = oldManifest();
            WizardState st = new WizardState();
            st.sources.add(SourceInput.of("schema.sql", DDL_NEW));
            st.baselineName = "old.json";
            st.baselineText = old;
            SERVICE.ingest(st);
            String key = AssetKeys.table(table(st, "orders"));
            st.column(AssetKeys.column(key, "client_id")).attestation = Attestation.YES;        // changed after carrying
            Provenance.Report rep = Provenance.build(st);
            Provenance.Group g = rep.tables().stream().filter(t -> t.name().endsWith("orders")).findFirst().orElseThrow();
            Provenance.Row client = g.rows().stream().filter(x -> x.name().equals("client_id")).findFirst().orElseThrow();
            Provenance.Cell el = client.cells().stream().filter(c -> c.field().equals("systemDataElement")).findFirst().orElseThrow();
            eq(Provenance.Origin.BASELINE, el.origin());
            Provenance.Cell att = client.cells().stream().filter(c -> c.field().equals("sensitiveDataAttestation")).findFirst().orElseThrow();
            eq(Provenance.Origin.YOU, att.origin());
            Provenance.Cell type = g.own().stream().filter(c -> c.field().equals("targetTableType")).findFirst().orElseThrow();
            eq(Provenance.Origin.BASELINE, type.origin());
            yes(rep.flow().fromBaseline() > 0, "totals count the old manifest");
            yes(rep.baseline().present(), "the report is carried to the trace page");
        });

        test("baseline: without new sources the old manifest is the structure and a round trip keeps it", () -> {
            String old = oldManifest();
            WizardState st = new WizardState();
            st.baselineName = "old.json";
            st.baselineText = old;
            SERVICE.ingest(st);
            eq(2, st.bundle.tables().size());
            yes(st.baselineReport.newTables().isEmpty() && st.baselineReport.removedTables().isEmpty(), "nothing differs from itself");
            var a = ManifestMapper.fromTree(Json.parse(old)).manifest();
            var b = SERVICE.assemble(st).manifest();
            eq(Json.write(ManifestMapper.toTree(a).get("databases")), Json.write(ManifestMapper.toTree(b).get("databases")));
            eq(Json.write(ManifestMapper.toTree(a).get("logicalServices")), Json.write(ManifestMapper.toTree(b).get("logicalServices")));
            // a project file keeps the old manifest and what was already carried
            WizardState back = ProjectFile.fromTree(Json.parse(Json.write(ProjectFile.toTree(st))));
            eq("old.json", back.baselineName);
            eq(old, back.baselineText);
            eq(st.carried, back.carried);
        });

        test("baseline: a sloppy old manifest is read with a warning, an unreadable one gives an error and carries nothing", () -> {
            String sloppy = oldManifest().replaceFirst("\\]\\s*\\}\\s*$", "],\n}");
            WizardState st = new WizardState();
            st.sources.add(SourceInput.of("schema.sql", DDL_NEW));
            st.baselineName = "sloppy.json";
            st.baselineText = sloppy;
            SERVICE.ingest(st);
            yes(st.baselineReport.findings().stream().anyMatch(f -> f.code().equals("BASELINE_LENIENT_READ")), "lenient warning: " + st.baselineReport.findings());
            eq(1, st.baselineReport.tablesMatched());
            WizardState bad = new WizardState();
            bad.sources.add(SourceInput.of("schema.sql", DDL_NEW));
            bad.baselineName = "bad.json";
            bad.baselineText = "this is not json";
            SERVICE.ingest(bad);
            yes(bad.baselineReport.findings().stream().anyMatch(f -> f.code().equals("BASELINE_UNREADABLE")), "unreadable error");
            eq(0, bad.baselineReport.tablesMatched());
            yes(bad.columns.isEmpty(), "nothing carried");
            WizardState list = new WizardState();
            list.sources.add(SourceInput.of("schema.sql", DDL_NEW));
            list.baselineText = "[1,2]";
            list.baselineName = "list.json";
            SERVICE.ingest(list);
            yes(list.baselineReport.findings().stream().anyMatch(f -> f.code().equals("BASELINE_UNREADABLE")), "a list is not a manifest");
        });
    }
}
