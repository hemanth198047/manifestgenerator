# Updating a manifest from an earlier one, and stored procedures

Two questions this page answers, with the flow of each:
1. Can an **old manifest** be the starting point of a new one? Yes (wizard step 1, or `ingest --baseline FILE`).
2. Are **stored procedures** handled? Yes, as scanned hints that become transformations only when you choose them (wizard step 4).

Validation stays LOCAL and provisional: nothing here is checked against the official CasC schema or FDC.

## 1. Starting from an earlier manifest

### What it does
The sources (SQL, CSV, OpenAPI ...) say **what exists now**. The old manifest says **what was decided before**. The tool puts the two together:
- **With new sources:** the structure (tables, columns, interfaces, fields) comes from the sources. The old manifest only supplies decisions, and only for things that still exist.
- **Without sources:** the old manifest itself is the structure. Use this to re-validate, edit and re-export a manifest you made earlier.

Nothing in your old file is changed. The new manifest is a new draft, still UNREVIEWED.

### Flow (wizard)
1. **Step 1:** in "Start from an earlier manifest" choose the file (or paste the JSON) and save. Add your current sources, or leave them out.
2. The tool reads the old manifest. Strictly valid JSON is read as is; a manifest with only comma mistakes is read with a warning (`BASELINE_LENIENT_READ`); anything else gives `BASELINE_UNREADABLE` and nothing is carried.
3. Matching is **by name only**, case-insensitively: `schema.table`, `schema.table.column`, interface name, field path. A renamed table or column is seen as one removed and one new.
4. For each matched table, column, interface and field, the old decision is copied **only where you have not decided anything yet**: table type, interface direction, system keys, services, description, system data element, sensitive-data attestation, PII, data subject categories, lineage. Top-level items (logical services, system data elements, data entities, transformations, the database name and type) are added when not already present.
5. Carrying happens **once per table or interface**. If you later change or clear a decision, it is not put back when you save step 1 again. Removing the old manifest and adding it again carries again.
6. **Steps 2 to 5** work as usual on top of the carried decisions. Step 5 validates the result.
7. **Trace page** (`/wizard/trace`): values that are still exactly the old manifest's are marked **B** (from the earlier manifest), values you changed are **Y**, values from sources are **S**. The page lists what is new and what was removed.

### Flow (command line)
```
casc-generator ingest --input-files schema.sql --baseline old-manifest.json --output new-manifest.json
casc-generator ingest --baseline old-manifest.json --output new-manifest.json     (no sources: the old manifest is the structure)
```
It prints the comparison (matched tables, carried decisions, new and removed tables, columns, interfaces and fields), the validation report, and writes the draft when there are no errors. Without `--output` it only prints the comparison. `--db-name`, `--db-type`, `--default-schema`, `--interface-direction` and `--format` work as before; the old manifest's database name and type are used when you give none.

### What you must still check
- **New** tables, columns and interfaces have no earlier decisions. They are listed; decide them in steps 3 and 4.
- **Removed** items are dropped from the new manifest and listed, so a removal is never silent.
- A column whose meaning changed but whose name did not keeps its old decisions. Review carried decisions that matter (attestation, PII).
- Parts of the old manifest that this tool's model cannot represent are not copied (`BASELINE_FIELD_NOT_CARRIED` names them). Add them by hand if you need them.
- Project files (`.json` saved from the wizard) keep the old manifest and the list of what was carried.

### Not covered
The Quick draft page (`/sources`) and the REST contract `/api/draft` do not take an earlier manifest. Use the wizard, the command line, or the agent tool `generate_casc_manifest` (also `POST /api/tool/generate_casc_manifest`) with its optional `baseline` object: the old manifest is passed as JSON, its decisions are carried where `userInputs` gives none, and the answer has a `baseline` object listing the counts and the new and removed items.

## 2. Stored procedures, functions, triggers and packages

### Flow
1. **Read:** `CREATE [OR REPLACE] PROCEDURE|FUNCTION|TRIGGER|PACKAGE [BODY]` in a SQL source is cut out as one unit (Oracle `/`, SQL Server `GO`, MySQL `DELIMITER` and PostgreSQL `$$` bodies are understood).
2. **Scan, never run:** the body is scanned for the tables it **reads**, **writes** and the procedures it **calls**. This is table level only. Dynamic SQL is flagged, not followed.
3. **List:** the CLI `ingest` output, the `/sources` page and wizard step 4 show each procedure with its lists and its source location.
3a. **Views and missing tables:** each name a procedure reads or writes is classified as a table, a view or not defined, and the step 4 description says so (for example `trade.v_open (view over trade.orders, trade.clients)`). A view that is defined in the sources is looked through, also view over view (up to 6 levels, cycles are cut): the tables and views behind it count as used by the procedure, "through view X". Views themselves stay out of the manifest (D-043); only their dependencies are followed. A table or view that a procedure reads or writes (directly or through a view) but that no source defines is listed with the procedures that use it (warning `SQL_PROCEDURE_TABLE_UNDEFINED`, one per table). Temporary tables, CTE names, `dual`, `inserted`/`deleted`, system schemas and called procedures are not listed; an unqualified name matches a table of that name in any schema. You are asked for the definitions: wizard step 1 has an "Add the missing table and view definitions" form with a separate box for each missing table or view (paste a CREATE TABLE or CREATE VIEW statement, or just the columns, one per line as `name type`; or load a file into that box). Each filled box is added as its own source (`schema.table.sql`) and everything is read again; a list of columns becomes a CREATE TABLE with only the columns you typed. If a box produces no table or view, the message says so with the reason. A statement is recognised by CREATE TABLE/VIEW, ALTER TABLE or COMMENT ON anywhere in the text (a script copied from a database tool may start with comments, SET or GO lines); anything else is read as a column list, so columns called created_at or comment are fine. A collapsed box below takes a whole SQL file or data dictionary for several tables at once; on the command line the output asks for more `--input-files`. Names that are still missing stay listed (a view's own SELECT must be readable: complex SELECTs may hide some dependencies, which are then not followed). Once defined, a table goes through steps 3 and 4 like any other. The warning does not block anything: a table can be left undefined on purpose (for example one that belongs to another system).
4. **Choose:** in wizard step 4 tick the procedures that belong in the manifest. Only ticked ones become **transformations**. The name is the procedure name; the description holds the kind, the source, the scanned lists and the warning that the table names came from scanning.
5. **Complete:** a transformation links **system data elements**, not tables. You add the source and target elements in step 4 yourself, using the reads and writes as hints.
6. **Validate and trace:** step 5 validates the transformations like any other; the trace page shows the description as your decision.

### Limits
Table-level hints only; no column lineage; no control flow; dynamic SQL, `SELECT ... INTO` variants and unusual layouts can be missed or over-reported. Procedures from sources other than SQL are not detected. The scan was checked with Oracle, SQL Server, PostgreSQL and MySQL style samples.
