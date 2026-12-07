---
name: casc-web-ui
description: Starts the casc-generator web interface (a six-step wizard that reads sources, collects system context and classification and governance decisions, then validates and exports a manifest) on a local address. Use when the user wants a browser UI instead of the command line, wants to review and decide interactively, or asks how to run the web app.
---

# Web UI

## Before you start
- Needs JDK 21 and the built jar `build/libs/casc-generator.jar` (build it once with `./gradlew jar`; see the project README).
- Run commands from the repository root with the launcher: Linux/macOS `infrastructure/launchers/run-cli.sh`, Windows `infrastructure\launchers\run-cli.bat`. Below this is written `run-cli`.
- If a command fails, report its message and exit code. Do not work around it, and do not read files the user did not give you.

## Command
`run-cli web [--bind ADDR] [--port N] [--max-body-bytes N] [--allow-clipboard] [--url-allow HOST ...] [--url-allow-http] [--url-timeout S] [--url-max-bytes N]`

Or use the launcher: Linux/macOS `infrastructure/launchers/run-web.sh`, Windows `infrastructure\launchers\run-web.bat`.

- Defaults to `127.0.0.1:8080` (environment: `CASC_BIND`, `CASC_PORT`). Open `http://127.0.0.1:8080/wizard` in a browser. Stop it with Ctrl+C.
- The application has **no authentication**. Keep it on the loopback address. If the user binds a non-loopback address, warn them that it needs approved access control in front of it.
- URL sources in the UI are blocked unless hosts are allowed with `--url-allow`; never add hosts the user did not name.
- `--allow-clipboard` shows a copy button on the export step. The UI also offers project-file save and restore, and the tool contracts at `POST /api/tool/NAME`.
- If the port is taken the command exits with code 3; pick another `--port`.

## Pages for every command
Besides the wizard (`/wizard`), the UI has a page for each command: `/sources` (ingest and draft), `/validate` (validate and export), `/datasets` (dataset manifests and combine), `/json`, `/compare`, `/explain`, `/tools` (and `POST /api/tool/NAME`), `/about` (capabilities, version, help). `mcp` has no page. They run the same code as the command line, so tell the user the CLI command and the page give the same result (`docs/COMMANDS.md`, "Every command has a web page").

## Showing where values come from
When the user asks whether the metadata is right or how it was combined, point them to `/wizard/trace` ("How the manifest was built"): per value S (source file and line), Y (their decision) or not set, with the manifest path, plus what was left out and why. It shows origin, not correctness.
When the user wants to build on an earlier manifest, use wizard step 1 "Start from an earlier manifest" (command line: `ingest --baseline FILE`): sources give the structure, the old manifest gives decisions (matched by name, carried once, differences listed, marked B on the trace page); with no sources the old manifest is the structure. Stored procedures and triggers found in SQL are only scanned (tables read, written, called), never run; they become transformations when ticked in step 4. Details: `docs/UPDATING.md`.

## Workflow
Start the server in a terminal the user can see, tell them the address, and explain the six steps in the page (1 Sources, 2 System, 3 Classification, 4 Governance, 5 Validation and export, 6 Dataset manifests; details in `docs/WIZARD.md`). Do not run it in the background without telling the user.

## Explaining findings (always do this)
Every finding has a severity (ERROR blocks export, WARNING needs attention but does not block, INFO is for information), a code, a path (where in the file), a message and a fix.
For each one, tell the user in plain words: **what it means**, **why it matters**, **exactly what to do**, and **where to look**. Do not just repeat the code.
- Get the authoritative explanation with `run-cli explain CODE` (for example `run-cli explain UNKNOWN_FIELD`); `run-cli explain` lists every code. The same text is in `docs/FINDINGS.md`.
- "Validation level LOCAL" means the manifest was checked only against this tool's provisional rules: not the official CasC schema and not FDC acceptance. Say so whenever you report a result.
- Never tell the user to ignore a finding without saying why it is safe. Never hide warnings.
