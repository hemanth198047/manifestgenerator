# Ingestion reference (Phases 3 and 4)

Sources are read into a `RawMetadataBundle` first (tables, columns, terms, notes, lineage hints, findings, with the source and
location of everything). A manifest is only generated afterwards, and only as an unreviewed draft.

## Rules that apply to every source
- Text must be valid UTF-8 (a BOM is removed). Invalid bytes make the source unreadable; they are never replaced.
- Formats that need a library are read only when the matching **optional adapter** is enabled (`docs/ADAPTERS.md`): XLSX/XLS and DOCX (Apache POI), PDF (Apache PDFBox), HTML and Confluence (jsoup),
  SQL DML lineage (JSqlParser). Without the adapter they are errors with an alternative, never skipped. YAML always needs an approved YAML parser (none is supplied). Convert to CSV, TSV, text, Markdown or (for OpenAPI) JSON.
- Row values from data files are not retained, only column names, inferred types and counts.
- The same table defined by two sources is reported as `TABLE_CONFLICT` and not merged. Columns with the same name in different
  tables are never merged.
- Nothing in a source is executed or followed as an instruction.

## CSV and TSV
- Quoted fields, doubled quotes, delimiters and line breaks inside quotes; LF, CRLF or CR line ends; blank lines skipped.
- Line breaks inside a quoted value are stored as LF whether the file used LF, CRLF or CR, so output does not depend on the operating system that saved the file.
- Rejected with the line number (never guessed): a quote inside an unquoted field, text after a closing quote, an unterminated quote.
- Options: `delimiter` (comma, tab, semicolon, pipe or one character; `.tsv` defaults to tab), `hasHeader`, `headerRow`, `maxRows`
  (sampling limit), `mode` (`auto`, `data`, `dictionary`) and `map.table|column|description|type|schema` to name the header of each field.
- `data` mode: one table named after the file; types (INTEGER, DECIMAL, DATE, TIMESTAMP, BOOLEAN, TEXT) are inferred from at most
  `maxRows` rows and flagged as inferred.
- `dictionary` mode: rows describe columns. Recognised headers (case and punctuation ignored): table/entity, column/field/attribute/element,
  description/definition/comment, type/data type, schema. `auto` picks dictionary when a column-name header and a description or type
  header exist. Without a table column the rows become candidate terms. `schema.table` in a table cell is split when it contains exactly one dot.
- XLSX sheet selection is not available (needs POI). Export the sheet to CSV.

## TXT and Markdown
Extracted: `#` headings (kept as notes); pipe tables with a Column/Field header plus Description or Type (table name from a Table column or the
nearest heading); candidate terms from `NAME: description` lines when NAME contains `_` or `.`, is camelCase, or is wrapped in backticks or bold;
lines with `->`, an arrow or wording such as "derived from" (kept as text, no structure inferred). Fenced code blocks are skipped and reported.
Not detected: interface definitions, free-prose field definitions, tables without a recognised header.

## SQL subset (never executed)
Supported: `CREATE [OR REPLACE] [GLOBAL|LOCAL] [TEMPORARY|VOLATILE|SET|MULTISET|TRANSIENT|...] TABLE`, column name, type, `NOT NULL`, `NULL`,
`PRIMARY KEY`, inline `COMMENT 'text'` (Snowflake style), table-level (also SQL Server `PRIMARY KEY CLUSTERED|NONCLUSTERED (...)`) and `ALTER TABLE ... ADD CONSTRAINT ... PRIMARY KEY`,
`ALTER TABLE ... ADD [COLUMN] ...` (single, comma separated or parenthesised), `COMMENT ON TABLE|VIEW|COLUMN ... IS '...'`,
`CREATE [OR REPLACE] VIEW name [(columns)] AS SELECT ...` (column names when explicit or when the select list is plain columns).
View lineage hints are produced only for a single-table SELECT of plain columns; they are shown for review and are never written to a manifest.
Dialect handling is limited to tokenizing and batch separators: `[bracket]` identifiers (SQL Server, Sybase), `GO` (SQL Server, Sybase, auto),
`/` on its own line (Oracle, auto), `$$` strings (PostgreSQL), Teradata table options before the column list. Dialect samples are in the tests.
Names have up to three parts (database.schema.table); case is kept as written.

Reported, not applied: other ALTER actions, DROP, TRUNCATE, RENAME, CREATE TABLE AS/LIKE (table recorded without columns), external tables.
Reported, not analysed: INSERT, UPDATE, DELETE, MERGE, SELECT, CALL and similar DML outside a procedure (no lineage is inferred from them).
Skipped quietly (INFO): GRANT, indexes, sequences, transactions. Procedures, functions, triggers and packages are scanned (next section). Column options such as DEFAULT, REFERENCES, CHECK, IDENTITY and UNIQUE/FOREIGN KEY/CHECK constraints are
not extracted. Oracle `q'[...]'` literals are not understood. Analysing general DML or complex queries needs an approved SQL parser (for example JSqlParser).

## Stored procedures, functions, triggers and packages (scanned, never run)
Flow: SQL file, then split into statements (aware of `BEGIN`/`END`/`CASE` depth, `$$` bodies, `GO`, a lone `/` and `DELIMITER`), then each `CREATE [OR REPLACE] PROCEDURE|FUNCTION|TRIGGER|PACKAGE [BODY]`
is scanned as one unit, then it is listed (CLI `ingest`, `/sources`, wizard step 4), and only when you tick it in wizard step 4 does it become a **transformation** of the manifest.
- Found by scanning the code, table level only: **reads** (`FROM`, `JOIN`, `USING`), **writes** (`INSERT`, `UPDATE`, `DELETE`, `MERGE`, `TRUNCATE`, `CREATE TABLE`), **calls** (`CALL`, `EXEC`), and the table a trigger is `ON`.
  Common table expressions, aliases, temporary tables and `FROM` inside `EXTRACT`/`TRIM`/`SUBSTRING` are not reported as tables.
- Dynamic SQL (`EXECUTE IMMEDIATE`, `EXEC(...)`, `sp_executesql`, `PREPARE`) is not followed: the procedure is flagged `SQL_PROCEDURE_DYNAMIC` and the lists may be incomplete.
- No columns, no data flow between columns, no control flow: a procedure is never executed or interpreted. Names are as written; a name with more than three parts is reported as `SQL_PROCEDURE_UNREADABLE`.
- A transformation in the CasC model links **system data elements**, not tables. So the reads, writes and calls go into the transformation's description, and you add the source and target elements yourself in step 4.
- A view that a procedure reads is looked through to the tables behind it (the view's SELECT is scanned like a procedure body; views stay out of the manifest). Tables and views a procedure uses that no source defines are listed (`ProcedureTables`, finding `SQL_PROCEDURE_TABLE_UNDEFINED`) and you are asked for their definitions: more `--input-files` on the command line, the "Add the missing table and view definitions" box in wizard step 1 (flow in docs/UPDATING.md).
- Findings: `SQL_PROCEDURE_SCANNED` (INFO), `SQL_PROCEDURE_DYNAMIC`, `SQL_PROCEDURE_UNREADABLE`, `SQL_PROCEDURE_TABLE_UNDEFINED` (WARNING). `casc-generator explain CODE` explains each one.
- Limits: checked with Oracle, SQL Server, PostgreSQL and MySQL style samples in the tests only (Db2, Teradata, Snowflake and Sybase procedures are not tested); other dialect details and very unusual layouts can be mis-split. Check the lists.

## OpenAPI and Swagger JSON
A `.json` source must be OpenAPI 3.x or Swagger 2.0 (top-level `openapi` or `swagger`); other JSON is rejected with a reason. Directory scans include a `.json`
file only if it mentions "openapi" or "swagger". OpenAPI YAML is unavailable (needs a YAML parser).
- Each operation (path and method, in a fixed method order) becomes a **candidate interface** named by `operationId` or `METHOD /path`.
  Its request body (or Swagger body parameter) and its first of the 200, 201, 202, 203 or default responses are flattened into hierarchical field paths such as
  `client.clientId` and `items[].sku`, with type, description and role (request or response). Parameters in the query, path or header are not extracted.
- Each schema under `components.schemas` (or `definitions`) becomes a **candidate structure**. No relational table is ever created from a schema.
- Only local `#/...` references are followed. External references are reported and **never fetched**. Cycles and nesting deeper than 8 levels are cut off and reported.
  allOf is merged; oneOf/anyOf alternatives are merged into one candidate list and flagged.
- The SOURCING/DISTRIBUTION direction is never inferred. A draft includes interfaces only when you choose a direction: DISTRIBUTION lists response fields and
  SOURCING lists request fields (provisional rule; review it). Structures stay candidates and are not turned into data entities.

## URL sources
URLs are fetched with the JDK `HttpClient` and then handled exactly like files. Everything below is enforced in code and covered by tests.
- **Disabled until configured.** An empty allowlist blocks every URL. Configure `--url-allow HOST` (repeatable) or `CASC_URL_ALLOW=host1,host2`.
  Entries are `host`, `host:port` or `*.domain` (subdomains only). Without a port only the default port of the scheme is allowed.
- **https only** unless `--url-allow-http` is given. URLs with embedded credentials are refused.
- **Always refused**, even if listed: loopback, link-local (including 169.254.169.254), unspecified and multicast addresses, the Alibaba and AWS IPv6 metadata
  addresses, and metadata host names. Every address a name resolves to is checked. Private (RFC 1918) addresses are allowed only for allowlisted hosts.
- **Redirects**: at most 3, each hop is checked again, https is never downgraded to http.
- **Limits**: connect and overall time limit (default 15 s), response size limit (default 5 MiB), at most 10 URLs per request, UTF-8 text only.
- **Credentials**: an optional bearer token is read from `CASC_URL_TOKEN` and sent only to the host of the original URL, never after a redirect to another host.
  Query strings are never logged, shown or kept in source names (they are replaced by `?...`).
- **TLS**: JVM default trust, never weakened. Approved truststores and proxies use the standard JVM properties (see `infrastructure/README.md`).
- **Formats**: the URL path extension decides the format, otherwise the Content-Type: JSON, plain text, Markdown, CSV, TSV and SQL are read. HTML, YAML, Office and PDF
  responses are reported as unavailable with the alternative. Confluence pages are HTML even through its JSON API, so use a Markdown, text or CSV export or a plain-text endpoint.
- **Residual risk**: the connection resolves the host name again after the check, so a hostile DNS server could answer differently. The allowlist limits this to approved names;
  also rely on approved DNS and network controls. On a shared web deployment fetched content is shown to the requesting user, so require authentication (see D-015).

## Spreadsheets, Word, PDF and HTML (optional adapters)
Read as described in `docs/ADAPTERS.md`; they reuse the rules above: spreadsheet sheets follow the CSV rules (`--sheet` selects one), Word and HTML tables follow the Markdown table rules, and prose in Word, PDF and HTML
is scanned for candidate terms and lineage text. Locations name the sheet, table, paragraph or page. Binary files are carried as bytes (`contentBase64` in JSON requests).

## Draft manifest
Contains database, schemas, tables and columns with descriptions, and interfaces when a direction is chosen. Not inferred: logical services, logical data elements (terms stay candidates),
data entities (API structures stay candidates), table type, PII, attestations, system keys, lineage. Needs a database logical name when tables are present and, for tables without a schema, a default schema.
The draft is validated like any manifest and carries one UNRESOLVED_DECISION warning.

## Commands
Starting from an earlier manifest (`--baseline FILE`) is described in `docs/UPDATING.md`.
```
casc-generator ingest --input-files ./specs --root ./specs                      # inspect only
casc-generator ingest --input-files ./specs --db-name TRADE_DB --db-type Oracle --default-schema trade --output ./manifest.json
casc-generator ingest --input-files "./my specs/schema.sql" --bundle-output ./bundle.json --json
casc-generator ingest --input-files ./trade-api.json --interface-direction DISTRIBUTION --output ./manifest.yaml --format yaml
casc-generator ingest --url https://wiki.corp.example/api/trade.json --url-allow wiki.corp.example --interface-direction DISTRIBUTION --output ./manifest.json
```
Exit codes: 0 success, 1 a source failed or the draft has validation errors (nothing written), 2 usage error, 3 I/O error, 4 internal error.
`--root` (or `CASC_INPUT_ROOT`) limits where files may be read, after symbolic links are resolved. Directory scans go four levels deep, skip hidden files
and symbolic links, ignore unknown file types (reported as notes), and read files in sorted order of their relative path with `/` separators.

## REST contracts (also the future agent tool contracts)
- `POST /api/ingest` with `{"sources":[{"name","text"}],"urls":["https://..."],"options":{...}}` returns the bundle, including findings and `hasErrors`. At least one source or URL is required.
- `POST /api/draft?format=json|yaml` with the same body plus `"system":{"databaseLogicalName","databaseType","defaultSchema","interfaceDirection"}` returns the draft,
  validation report and unresolved decisions (HTTP 422 if the draft cannot be built).

## Dataset manifests per table
`ingest` can also write one dataset manifest per table. Everything below is one command; each input is optional unless it says required.

```
ingest ( --manifest-input MANIFEST.json | --sql-input SCHEMA.sql [--sql-input MORE.sql ...] [--default-schema S] [--dialect D] )
       --dataset-output OUT_DIR
       ( --table-metadata TABLE_METADATA.csv | --table-list TABLES.csv [--domain TEXT] [--boundary TEXT] )   at least one of the two
       [--table-descriptions DESCRIPTIONS.csv] [--column-metadata COLUMNS.csv]
       [--no-upstream] [--database-name DB] [--schema-name S] [--combine-output FILE ...] [--overwrite]
```

**Table names are compared by the bare table name.** In every input (metadata CSV, table list, descriptions file, column metadata CSV, `combine --tables`) and in the source itself, a prefix such as `a2.dbo.` is ignored: `a2.dbo.TAPSAccount`, `dbo.TAPSAccount`, `[dbo].[TAPSAccount]`, `"dbo"."TAPSAccount"` and `TAPSAccount` are the same table. Names are matched ignoring case.

**Where the tables come from (give one).**
- `--manifest-input FILE`: the `databases[].schemas[].tables[]` section of a manifest JSON. A manifest with trailing or missing commas is still read: only its `databases` section is parsed, leniently (`MANIFEST_LENIENT_READ`).
- `--sql-input FILE` (repeatable): `CREATE TABLE` statements, read by the normal SQL reader. A column's `description` comes from a SQL comment (`COMMENT ON COLUMN ...`) when there is one. SQL has no system data elements, so `systemDataElements` is left out unless `--column-metadata` supplies them. Views are skipped (`DATASET_VIEW_SKIPPED`). The database and schema in the SQL do not appear in the dataset name and are not used for matching.

**Which tables are generated, and their domain, boundary and upstream (give at least one).**
- `--table-metadata FILE`: CSV with the header `table name, domain, boundary, upstream dataset, producer eonid` (case and spacing ignored), plus an **optional `description` column**. A file with the description in it is the *complete* metadata file: it alone gives each table's domain, boundary, upstream and description, so no separate descriptions file is needed. Accepted header names: table (`table name`, `tables`, `table`), `description` (`descriptions`, `table description`), `domain`, `boundary`, `upstream dataset`, `producer eonid`; the producer eonid column is optional (a missing value is reported per table). A domain that starts with a stray character such as `.Account` is cleaned and reported (`METADATA_DOMAIN_CLEANED`). **One manifest per table that has a row.** A domain written `Account (Operations DGC Glossary)` is split into the domain and its glossary (default glossary: `Operations DGC Glossary`).
- `--table-list FILE`: the tables to generate, as a CSV or TSV with a `table name` column, a one-column file, or a `.txt` with one table per line (blank lines and `#` lines ignored). A name may carry a prefix such as `a2.dbo.`; the prefix is ignored and only the table name is compared.
  Only listed tables are generated. A listed table takes its domain, boundary and upstream from its row in `--table-metadata` when it has one; otherwise `--domain "Account (Operations DGC Glossary)"` and `--boundary TEXT` are used and it has no upstream dataset.
  With a table list, `--table-metadata` can be left out. Listed tables that are not in the source give `TABLE_LIST_NOT_IN_SOURCE`.
- A metadata row whose table is not in the source is a warning (`METADATA_TABLE_NOT_IN_MANIFEST`); a source table that is not selected is not generated (info `TABLE_WITHOUT_METADATA`).

**What goes into each dataset.**
- `name` = `a2.dbo.<tableName>`: **every dataset is named `a2.dbo.` followed by the table name**, whatever database and schema the source has. `--database-name DB` and `--schema-name S` replace `a2` and `dbo` (for example `TRADE_DB.sales.<tableName>`).
  If two tables with the same name come from different schemas of the source they get the same dataset name; this is reported (`DATASET_NAME_DUPLICATE`) and their files are kept apart.
- `description`, first found of: `--table-descriptions FILE` (a row for the table), the `description` column of `--table-metadata`, the table's own description in the source (a SQL comment), else generated from the table name.
  The file is a CSV or TSV with a table column (`table name`, `tables` or `table`) and a `description` column; other columns are ignored; a prefix such as `a2.dbo.` on the table name is ignored. Rows for tables that are not in the source are reported (`TABLE_DESCRIPTION_NOT_FOUND`);
  generated datasets without a row are counted (`TABLE_DESCRIPTION_DEFAULT_USED`).
- `format` = `ResultSet`; `boundaries` = `[{product:[boundary]}]`; `dgcDataDomains`; `upstreamDatasets` = `[{name, producerEonId}]` (left out with `--no-upstream`);
  `datasetElements` (one per column: `name`, `description` and `systemDataElements: [<system data element>]`; both are left out when the column has no system data element);
  `eucOrManualProcess` = `{}`; `originatingCatalogingSource` = `FDC`.

**Options.**
- `--no-upstream`: no `upstreamDatasets`; the `upstream dataset` and `producer eonid` columns of the metadata CSV become optional (the header then needs only `table name, domain, boundary`).
- `--column-metadata FILE`: CSV `table name, column name, system data element` (a prefix such as `a2.dbo.` on the table name is ignored). Each value becomes the column's `systemDataElements: [value]`; it fills what SQL cannot supply and, with a manifest JSON, replaces the manifest's own `systemDataElement`.
  When the column has no other description, the same text is its `description`. Rows that match nothing give `COLUMN_METADATA_NOT_FOUND`.
- `--combine-output FILE` (with `--combine-count N` or `--combine-tables A,B,...`, and `--combined-only`): also write one combined manifest; see *Combining dataset manifests* below.
- `--overwrite`: replace existing files.

**One manifest per table:** `manifest_<table>.json` (the schema is added to the file name only when two schemas share a table name). The run ends with a summary (tables read, rows or listed tables, manifests generated).
Errors (missing columns, no tables, unreadable files) write nothing. Examples: `infrastructure/integrations/examples/datasets/`. Every option is also listed in `docs/COMMANDS.md`.

## Combining dataset manifests
Merge the `datasets` of several dataset manifests into one manifest (`{"datasets": [ ... ]}`), either afterwards or while generating.
- **Afterwards:** `combine --input FILE_OR_DIR [--input ...] --output FILE [--count N | --tables A,B,...] [--overwrite]`. A directory contributes its `.json` files (sorted by name; the output file itself is skipped).
- **While generating:** add `--combine-output FILE` to `ingest --manifest-input/--sql-input ...`; add `--combined-only` to skip the per-table files. `--combine-count` and `--combine-tables` work as below.
- **Which datasets:** all by default. `--count N` (`--combine-count N` with ingest) takes the first N datasets in input order. `--tables A,B` (`--combine-tables`) takes only the named tables (the table name; a prefix such as `a2.dbo.` is ignored; case ignored). Use one of the two, not both.
- A dataset name that is already in the result is not added twice (`COMBINE_DUPLICATE_DATASET`); files without `datasets` are skipped (`COMBINE_FILE_SKIPPED`); other top-level fields are not carried over (`COMBINE_FIELD_DROPPED`); the last info line (`COMBINE_SUMMARY`) says how many were read and combined.
- The command refuses to replace an existing output file unless `--overwrite` is given. Nothing is written when there is an error.
