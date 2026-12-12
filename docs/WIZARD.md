# Wizard guide (Phase 5)

Open `/wizard`. The first five steps feed one manifest (step 6 makes the optional dataset manifests); nothing is written to disk by the server.

## Saving while you move
Every page with a form has "Save and continue" buttons, and with JavaScript on, clicking a step in the bar at the top (or the trace link) saves the form on the current page first and then opens the page you clicked. If the save reports an error you stay on the page. Without JavaScript the step links only navigate; use the Save buttons. Step 4 has "Fill defaults for every column ..." at the top: it saves the page, fills only empty entries and lists, under every table, how many descriptions, elements and sensitive-data decisions are filled in.

## Session, state and project files
- State is kept **in memory per browser session**. The session cookie holds only a random 256-bit id (`HttpOnly`, `SameSite=Strict`, 2 hours idle).
  Sessions are isolated from each other. At most 200 sessions exist; the longest idle one is evicted first. A restart of the server clears everything.
- Every POST carries the session's CSRF token and also passes the global Origin and Host checks.
- **Save project file** downloads the whole state as JSON; **Load project** (step 1) restores it. The file contains the source texts and every decision, so treat it
  as sensitive as the sources. Loading is strict and names the path of any problem. **Start over** clears the session.
- The cookie has no `Secure` flag because the server speaks plain HTTP; if you place it behind a TLS-terminating proxy, add `Secure` there.
  Creating sessions needs no login, so an unauthenticated network could evict other sessions: bind to loopback or put approved authentication in front (see D-015).

## Steps
1. **Sources**: paste, load files or fetch allowlisted URLs; options include the dictionary header mapping (`map.*`). Saving re-reads every source and drops decisions
   for tables that no longer exist (the count is shown).
2. **System**: EON ID, system name, TAI database name, database type, default schema and logical services. The EON ID and name are **not written to the manifest**.
   An unset "deployed on premises" stays unset and is reported.
3. **Classification**: include or exclude each table, set Transaction or Reference, give each interface a direction and logical services, and exclude individual payload paths.
   Only paths for the chosen direction are used (DISTRIBUTION: response paths, SOURCING: request paths; provisional rule). Interfaces without a direction are left out.
   The same table in two included sources is a conflict you must resolve by excluding all but one. Views are listed but not included.
4. **Governance**: logical elements, data entities and transformations (comma separated lists for references), plus a page per table or interface with description override,
   logical element, sensitive-data attestation, PII elements, data subject categories and (tables only) raw lineage JSON.
   - *Suggested elements* come from candidate terms and repeated column names. A suggestion is only added when you tick it, and it never maps a column by itself.
   - *Hints* flag names that resemble sensitive data. They never set or clear an attestation, PII element or category.
   - *Lineage*: hints and statements from the sources are shown for review but are not written, because the official `sourcedFromColumns` shape is unconfirmed.
     Valid JSON you type is passed through unverified; invalid JSON is an error, never silently dropped.
5. **Validation and export**: the manifest is assembled and validated; errors, warnings, unresolved decisions and info are listed separately with paths and corrections.
   Choose JSON or YAML, preview (first 200,000 characters), download (blocked while errors remain unless you tick the override), optionally copy to the clipboard
   (only when the server was started with `--allow-clipboard`), and optionally generate missing system keys.

## Step 6: Dataset manifests
The CasC manifest of step 5 has no `datasets` section. Dataset manifests are separate files, one per included table, made by the same generator as `ingest --manifest-input` (see `docs/COMMANDS.md`).
On `/wizard/6` (step 6, reached with "Continue to step 6" at the end of step 5) set the database and schema (empty means `a2` and `dbo`), a default domain and boundary, whether to write upstream datasets, and per table a domain, boundary, upstream dataset and producer EON ID (a value typed for a table replaces the default).
**Lists of permitted values and proposals.** Open "Lists of permitted values" at the top of step 6 and load up to five one-column CSV files (a header line, then one value per line): line of business, product, geography and process boundaries, and domain/concept. The lists fill the dropdowns of the page and are kept in the project file (`datasets.values`). For each table the page proposes values from the table name and description, its column names and descriptions and their system data elements, by word matching with partial credit (same word, plural or other ending, prefix, abbreviation such as `acct` for account, close spelling). Each dropdown lists the proposals first with a confidence (**High**, **Medium**, **Low**, or **Default** when nothing matched and the value is the general one of the list, such as `*All Regions` or `Undefined`) and then every value of the file; "Why these proposals" under the table shows the words that matched. An empty field is preselected with the best proposal down to the level chosen under Defaults ("Preselect proposals from", default Medium and above; Default-level proposals are never preselected unless you choose that); a value you saved is never replaced. Nothing needs a model and nothing leaves the machine; proposals are hints to review. The generated dataset manifest has `boundaries` with `frontToBack` (line of business), `product`, `geography` and `process`, each only when it has a value; the list shape is unconfirmed against the official format.
Missing values are reported as warnings, never guessed. Download a ZIP with one file per table, one combined manifest, or a single file. The settings are saved in project files (`datasets`).
These files are outside the CasC manifest model, so validating one with `validate` shows the expected `UNKNOWN_FIELD` warning.

## Starting from an earlier manifest, and stored procedures
- **Step 1** has a box "Start from an earlier manifest". Decisions of the old manifest are carried to what still exists in the new sources (or the old manifest is the structure when there are no sources). New and removed items are listed in step 1 and on the trace page. Flow and limits: `docs/UPDATING.md`.
- **Step 1** also lists tables and views that stored procedures use (directly or through a view) but no source defines, and asks for their definitions: a separate box for each table or view (a CREATE statement or just its columns, or a loaded file), each added as its own source, plus one box for a whole file.
- **Step 3** with nothing to classify says what the sources contained (per source: status and counts), how many views were found, and which tables are still undefined, instead of only asking for sources. When tables exist, the views are listed below them with what each reads. Views are not classified or written to the manifest.
- **Step 4** lists the stored procedures, functions and triggers found in your SQL (scanned, never run). Tick the ones that belong in the manifest; each becomes a transformation whose description holds what the scan found. You add the source and target elements yourself.

## Select all and defaults (step 4)
- **Select all:** the suggested elements and the structure candidates each have a "Select all" box. Ticking rows one by one still works; unticking one row clears Select all. Without JavaScript the Select all box applies to every row.
- **Defaults (opt-in):** for users who do not want to type each decision. They fill only EMPTY entries and never change what was typed or chosen. The defaults are: description = the description found in the source; logical element = the element whose name equals the suggested name for the column (if it was defined); sensitive data = **No**, except where the name resembles sensitive data (hints), which stays open for review.
  Use them one by one (the "Use defaults" box on a column row, or "All on this page"), for a whole table or interface ("Save and fill defaults for every column of this table"), or for everything (the button in step 4).
  Sensitive data = No is an attestation made on your behalf: check it before you export.

## How the manifest was built (traceability page)
`/wizard/trace` (linked from step 5 and the wizard toolbar) shows where every value in the manifest comes from: **S** read from a source file (with file and line), **Y** your decision in the wizard, **-** not set, and **!** a description you typed that replaced a source description. It has a flow picture (sources and decisions combined into the manifest, then local checks), a coverage bar per table, a grid per table and interface with the exact manifest path of each row, a list of everything left out and why (views, excluded tables, interfaces without a direction, excluded fields, unreadable sources) and a "Show only columns with gaps" switch. It only reads your state. It shows where values come from, not whether they are correct.

## Unresolved decisions
Each open decision appears as an `UNRESOLVED_DECISION` warning. Some can be **acknowledged** (for example "no table type set"); acknowledging records that you looked and does not change
the manifest. Others must be fixed: sources that failed, conflicting tables, interfaces without a direction, and columns whose names resemble sensitive data but have no attestation.

## System keys (provisional policy)
Generated only on request, only for services, elements, interfaces, entities and transformations: `svc-`, `elem-`, `intf-`, `ent-`, `xform-` plus the lower-case slug of the name
(runs of other characters become one hyphen). A collision with any existing key appends `-2`, `-3`, and so on. Keys you typed are never changed. Tables, schemas and columns get no keys.

## Limits
Pages show 50 columns or paths at a time; at most 20,000,000 characters of sources per session; request bodies are limited by `--max-body-bytes` (default 5 MiB).
