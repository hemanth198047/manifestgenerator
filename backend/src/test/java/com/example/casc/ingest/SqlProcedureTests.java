package com.example.casc.ingest;

import static com.example.casc.TestKit.*;

import com.example.casc.ingest.RawMetadataBundle.RawProcedure;
import java.util.List;

/** Stored procedures, functions and triggers are scanned at table level and never run. */
public final class SqlProcedureTests {
    private SqlProcedureTests() {}

    private static RawProcedure proc(RawMetadataBundle b, String name) {
        return b.procedures().stream().filter(p -> p.name().equalsIgnoreCase(name)).findFirst()
                .orElseThrow(() -> new AssertionError("no procedure " + name + " in " + b.procedures().stream().map(RawProcedure::name).toList()));
    }

    private static RawMetadataBundle sql(String dialect, String text) {
        return IngestTests.run("p.sql", text, IngestTests.opts("dialect", dialect));
    }

    private static boolean noNoise(RawMetadataBundle b) {
        return b.findings().stream().noneMatch(f -> f.code().equals("SQL_UNSUPPORTED") || f.code().equals("SQL_PARSE_FAILED"));
    }

    public static void register() {
        test("procedures: an Oracle procedure with declarations, nested blocks and a slash is one unit and the tables after it are still read", () -> {
            String s = "CREATE TABLE trade.orders (id INT, qty INT);\nCREATE TABLE trade.positions (id INT, qty INT);\n"
                    + "CREATE OR REPLACE PROCEDURE trade.load_positions (p_day IN DATE) IS\n  v_n NUMBER;\n  CURSOR c IS SELECT id FROM trade.orders;\nBEGIN\n"
                    + "  DELETE FROM trade.positions;\n  INSERT INTO trade.positions (id, qty)\n    SELECT o.id, CASE WHEN o.qty > 0 THEN o.qty ELSE 0 END FROM trade.orders o JOIN trade.clients c ON c.id = o.id;\n"
                    + "  IF v_n > 0 THEN\n    UPDATE trade.positions SET qty = 0 WHERE id = 1;\n  END IF;\n  FOR r IN (SELECT 1 FROM dual) LOOP NULL; END LOOP;\n"
                    + "  trade.audit_pkg.log('done');\n  CALL trade.notify();\nEND load_positions;\n/\nCREATE TABLE trade.clients (id INT);\n";
            RawMetadataBundle b = sql("oracle", s);
            eq(3, b.tables().size());
            eq(1, b.procedures().size());
            RawProcedure p = proc(b, "load_positions");
            eq("trade", p.schema());
            eq("PROCEDURE", p.kind());
            eq(List.of("trade.orders", "trade.clients"), p.reads());
            eq(List.of("trade.positions"), p.writes());
            eq(List.of("trade.notify"), p.calls());
            yes(!p.dynamicSql(), "not dynamic");
            yes(noNoise(b), "nothing inside the body is reported as an unsupported statement");
            IngestTests.expect(b, "SQL_PROCEDURE_SCANNED");
        });

        test("procedures: SQL Server procedures end at GO; try/catch, transactions, aliases, temp tables, EXEC and dynamic SQL", () -> {
            String s = "CREATE PROCEDURE dbo.refresh_summary @day date AS\nBEGIN\n  SET NOCOUNT ON;\n  BEGIN TRY\n    BEGIN TRANSACTION;\n"
                    + "    SELECT * INTO #tmp FROM dbo.orders;\n    TRUNCATE TABLE dbo.summary;\n    INSERT dbo.summary (id) SELECT id FROM #tmp t INNER JOIN dbo.clients c ON c.id = t.id;\n"
                    + "    UPDATE s SET s.qty = 1 FROM dbo.summary s WHERE s.id = 1;\n    EXEC dbo.log_run @day;\n    EXEC('select 1');\n    COMMIT TRANSACTION;\n"
                    + "  END TRY\n  BEGIN CATCH\n    ROLLBACK;\n  END CATCH\nEND\nGO\nCREATE TABLE dbo.after_go (a INT);\nGO\n";
            RawMetadataBundle b = sql("sqlserver", s);
            RawProcedure p = proc(b, "refresh_summary");
            // UPDATE s ... FROM dbo.summary s reads the table it updates; the alias "s" itself is not a table
            eq(List.of("dbo.orders", "dbo.clients", "dbo.summary"), p.reads());
            eq(List.of("dbo.summary"), p.writes());
            eq(List.of("dbo.log_run"), p.calls());
            yes(p.dynamicSql(), "EXEC(...) is dynamic SQL");
            IngestTests.expect(b, "SQL_PROCEDURE_DYNAMIC");
            eq(1, b.tables().size());
            eq("after_go", b.tables().get(0).name());
            yes(noNoise(b), "no noise");
        });

        test("procedures: a PostgreSQL function with a dollar-quoted body is scanned and the next statement is not swallowed", () -> {
            String s = "CREATE FUNCTION public.refresh() RETURNS void AS $$\nBEGIN\n  INSERT INTO public.t2 SELECT a, EXTRACT(year FROM d) FROM public.t1;\n"
                    + "  UPDATE public.t2 SET a = 1;\nEND;\n$$ LANGUAGE plpgsql;\nCREATE TABLE public.t3 (a int);\n";
            RawMetadataBundle b = sql("postgresql", s);
            RawProcedure p = proc(b, "refresh");
            eq("FUNCTION", p.kind());
            eq(List.of("public.t1"), p.reads());
            eq(List.of("public.t2"), p.writes());
            eq(1, b.tables().size());
            yes(noNoise(b), "no noise");
        });

        test("procedures: a MySQL trigger with DELIMITER, FOR UPDATE, trigger headers and CTE names", () -> {
            String s = "DELIMITER //\nCREATE TRIGGER trg_orders AFTER UPDATE ON orders FOR EACH ROW\nBEGIN\n  INSERT INTO orders_audit (id) VALUES (NEW.id);\n"
                    + "  WITH recent AS (SELECT id FROM orders_log) SELECT id FROM recent FOR UPDATE;\nEND//\nDELIMITER ;\nCREATE TABLE orders (id INT);\n";
            RawMetadataBundle b = sql("auto", s);
            RawProcedure p = proc(b, "trg_orders");
            eq("TRIGGER", p.kind());
            eq("Trigger on orders", p.description());
            eq(List.of("orders_log"), p.reads());
            eq(List.of("orders_audit"), p.writes());
            eq(1, b.tables().size());
            yes(noNoise(b), "no noise");
        });

        test("procedures: tables used but not defined are listed once with their procedures, and defining them removes them from the list", () -> {
            String proc = "CREATE PROCEDURE trade.load_summary() BEGIN INSERT INTO trade.summary SELECT o.id FROM trade.orders o JOIN [dbo].[Clients] c ON c.id = o.id; END;\n"
                    + "CREATE PROCEDURE trade.refresh() BEGIN DELETE FROM trade.summary; SELECT 1 FROM dual; SELECT * FROM sys.objects; CALL trade.load_summary(); END;\n";
            RawMetadataBundle b = sql("auto", proc);
            List<ProcedureTables.Missing> m = ProcedureTables.find(b);
            eq(List.of("trade.orders", "dbo.Clients", "trade.summary"), m.stream().map(ProcedureTables.Missing::table).toList());
            eq(List.of("trade.load_summary", "trade.refresh"), m.get(2).procedures());
            IngestTests.expect(b, "SQL_PROCEDURE_TABLE_UNDEFINED");
            long warnings = b.findings().stream().filter(f -> f.code().equals("SQL_PROCEDURE_TABLE_UNDEFINED")).count();
            eq(3L, warnings);
            RawMetadataBundle both = SourceIngestionService.baseline().ingest(List.of(SourceInput.of("p.sql", proc),
                    SourceInput.of("t.sql", "CREATE TABLE trade.summary (id INT);\nCREATE TABLE trade.orders (id INT);\n")), IngestOptions.defaults());
            eq(List.of("dbo.Clients"), ProcedureTables.find(both).stream().map(ProcedureTables.Missing::table).toList());
            // a definition in another source and a view both count as defined; an unqualified use matches any schema
            RawMetadataBundle unq = SourceIngestionService.baseline().ingest(List.of(SourceInput.of("p.sql", "CREATE PROCEDURE p AS BEGIN SELECT 1 FROM orders; END;\n"),
                    SourceInput.of("t.sql", "CREATE VIEW trade.orders AS SELECT 1 AS a;\n")), IngestOptions.defaults());
            eq(0, ProcedureTables.find(unq).size());
        });

        test("procedures: a view that a procedure reads is looked through to the tables behind it; undefined views and the tables behind views are asked for", () -> {
            String ddl = "CREATE TABLE trade.orders (id INT, client_id INT);\n"
                    + "CREATE VIEW trade.v_open AS SELECT o.id, c.name FROM trade.orders o JOIN trade.clients c ON c.id = o.client_id;\n"
                    + "CREATE VIEW trade.v_outer AS SELECT id FROM trade.v_open;\n"
                    + "CREATE PROCEDURE trade.report() BEGIN INSERT INTO trade.out_tbl SELECT id FROM trade.v_outer; SELECT * FROM trade.v_gone; END;\n";
            RawMetadataBundle b = sql("auto", ddl);
            eq(List.of("trade.orders", "trade.clients"), b.tables().stream().filter(t -> t.name().equals("v_open")).findFirst().get().uses());
            eq(List.of("trade.v_open"), b.tables().stream().filter(t -> t.name().equals("v_outer")).findFirst().get().uses());
            List<ProcedureTables.Missing> m = ProcedureTables.find(b);
            eq(List.of("trade.clients", "trade.v_gone", "trade.out_tbl"), m.stream().map(ProcedureTables.Missing::table).toList());
            eq(List.of("trade.report (through view trade.v_outer)"), m.get(0).procedures());
            eq("trade.v_outer (view over trade.v_open)", ProcedureTables.describe(b, "trade.v_outer"));
            eq("trade.orders (table)", ProcedureTables.describe(b, "trade.orders"));
            eq("trade.v_gone (not defined)", ProcedureTables.describe(b, "trade.v_gone"));
            eq("view", ProcedureTables.kindOf(b, "TRADE.V_OPEN"));
            contains(com.example.casc.wizard.Procedures.description(b.procedures().get(0), b), "Reads: trade.v_outer (view over trade.v_open)");
            // a cycle of views does not loop
            RawMetadataBundle cyc = sql("auto", "CREATE VIEW a.v1 AS SELECT x FROM a.v2;\nCREATE VIEW a.v2 AS SELECT x FROM a.v1;\nCREATE PROCEDURE a.p() BEGIN SELECT x FROM a.v1; END;\n");
            eq(0, ProcedureTables.find(cyc).size());
        });

        test("procedures: a SQL Server procedure that ends with END and no semicolon or GO does not swallow the tables defined after it", () -> {
            String s = "CREATE PROCEDURE dbo.p AS BEGIN SELECT id FROM dbo.orders END\nCREATE TABLE dbo.orders (id INT);\nCREATE TABLE dbo.other (id INT);\n";
            RawMetadataBundle b = sql("sqlserver", s);
            eq(2, b.tables().size());
            eq(1, b.procedures().size());
            eq(0, ProcedureTables.find(b).size());
            yes(b.findings().stream().noneMatch(f -> f.code().equals("SQL_DUPLICATE_TABLE")), "no duplicate");
            // with a statement after END on the same line, and with a body that follows END
            RawMetadataBundle c = sql("sqlserver", "CREATE PROCEDURE dbo.p AS BEGIN SELECT id FROM dbo.orders; END CREATE TABLE dbo.orders (id INT)");
            eq(1, c.tables().size());
            eq(0, ProcedureTables.find(c).size());
        });

        test("procedures: every statement is scanned only; nothing in the body is executed or leaks into tables, and a damaged header is reported", () -> {
            RawMetadataBundle b = sql("auto", "CREATE PROCEDURE ( ) AS BEGIN SELECT 1; END;\nCREATE TABLE a.t (x INT);\n");
            IngestTests.expect(b, "SQL_PROCEDURE_UNREADABLE");
            eq(1, b.tables().size());
            RawMetadataBundle only = sql("auto", "CREATE PROCEDURE a.p AS BEGIN DELETE FROM a.t WHERE x = 1; END;\n");
            eq(0, only.tables().size());
            yes(!only.findings().stream().anyMatch(f -> f.code().equals("SQL_NOTHING_EXTRACTED")), "a file with only procedures is not 'nothing extracted'");
            eq(List.of("a.t"), proc(only, "p").writes());
            // the bundle tree lists procedures only when there are some (older outputs stay identical)
            yes(!IngestTests.run("t.sql", "CREATE TABLE a.t (x INT);").toTree().containsKey("procedures"), "no procedures key without procedures");
            yes(only.toTree().containsKey("procedures"), "procedures key with procedures");
        });
    }
}
