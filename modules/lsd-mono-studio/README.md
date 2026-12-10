# LSD Studio

[![npm: lsd-mono-studio](https://img.shields.io/npm/v/lsd-mono-studio?label=lsd-mono-studio)](https://www.npmjs.com/package/lsd-mono-studio)

LSD Studio runs locally on your machine and turns LSD reports and traces into sequence diagrams.

Part of [LSD: living sequence diagrams](../../README.md). It keeps the reports you give it on this
machine, lists them, and opens any of them in the same interactive report the tests write. Nothing
is uploaded. LSD Studio is a preview: tell us what you need on
[#186](https://github.com/lsd-consulting/lsd-mono/issues/186).

![The sample trace's sequence diagram in LSD Studio: a caller, four services, a database and an
async order.placed event](docs/sample-diagram.png)

## Start it

```sh
npx lsd-mono-studio      # then open http://127.0.0.1:7357
```

It needs Node 22.6 or newer. `npx lsd-mono-studio --demo` imports a sample trace at startup, so there
is something to open straight away. Without it, an empty list offers **Try a sample**, which does the
same.

Options for `npx lsd-mono-studio`, each also settable as an environment variable:

| Option            | Environment variable       | What                                         |
| ----------------- | -------------------------- | -------------------------------------------- |
| `--port 8080`     | `LSD_STUDIO_PORT=8080`     | Another port (default 7357)                  |
| `--expose`        | `LSD_STUDIO_EXPOSE=1`      | Listen on every interface, not only this one |
| `--demo`          |                            | Import the sample trace at startup, once     |
| `--viewer <file>` | `LSD_STUDIO_VIEWER=<file>` | A report viewer build to try first           |

> [!WARNING]
> `--expose` has no access control yet: anyone who can reach the port can read and delete your
> reports. Only use it on a network you trust.

Reports are kept in `~/.lsd/server/reports`.

From a Gradle build, the `io.github.lsd-consulting.lsd-mono-studio` plugin adds an `lsdStudio`
task that installs and runs LSD Studio for you. It needs Gradle 9.0 or newer, and Node 22.6 or newer
on your `PATH` (or `downloadNode = true`, below). Under `--offline` it installs LSD Studio from npm's
cache only. The plugin is not on the Gradle Plugin Portal yet
([#210](https://github.com/lsd-consulting/lsd-mono/issues/210)), so no version of it can be
used from there today. Once it is, it is released with the rest of lsd-mono, at the same version,
and goes on the `id(...)` line:

```kotlin
plugins {
    id("io.github.lsd-consulting.lsd-mono-studio") // version "<the lsd-mono version>", once on the Portal
}
```

```sh
./gradlew lsdStudio      # opens LSD Studio in your browser
```

The plugin runs the lsd-mono-studio npm package at its own version; `studioPackage` runs another.
Options, all optional, in an `lsdStudio { }` block in your build file:

| Option          | Default                                     | What                                                                    |
| --------------- | ------------------------------------------- | ----------------------------------------------------------------------- |
| `port`          | `7357`                                      | The port Studio listens on (`0` picks a free one)                       |
| `expose`        | `false`                                     | Listen on every interface, not only this one (see the warning above)    |
| `openBrowser`   | `true`                                      | Open Studio in the browser once it is up (never on CI)                  |
| `wireTests`     | `true`                                      | Point the project's `Test` tasks at a running Studio (below)            |
| `wireRun`       | `false`                                     | Point `run` and `bootRun` at a running Studio, in app mode (below)      |
| `studioPackage` | the plugin's version                        | Another lsd-mono-studio: an exact npm version, a `.tgz`, or a directory |
| `cacheDir`      | `<Gradle user home>/caches/lsd-mono-studio` | Where installed lsd-mono-studio versions are kept                       |
| `nodeCommand`   | `node`                                      | The Node.js to run                                                      |
| `npmCommand`    | `npm`                                       | The npm that installs lsd-mono-studio                                   |

On a restricted network:

| Option         | Default                     | What                                                              |
| -------------- | --------------------------- | ----------------------------------------------------------------- |
| `npmRegistry`  | npm's own (`.npmrc`)        | The npm registry lsd-mono-studio is installed from (`--registry`) |
| `downloadNode` | `false`                     | Download Node.js instead of using the one on the `PATH`           |
| `nodeVersion`  | the plugin's pinned version | The Node.js version `downloadNode` fetches                        |
| `nodeDistUrl`  | `https://nodejs.org/dist`   | A Node.js mirror for `downloadNode` (`https` or `file`)           |

Gradle's proxy settings (`systemProp.https.proxyHost` and the rest, in `gradle.properties`) are passed
to npm, unless npm's proxy variables are already set.

While LSD Studio is running on that port, the plugin also points the project's `Test` tasks at it,
so `./gradlew test` in another terminal streams its reports live (see **Live from your tests**
below). Each test task checks the port as it starts: 300 ms to connect and 1.5 s to answer. Only a
server that answers as LSD Studio counts, and one of another version gets the tests with a warning
naming both versions. When Studio is not running the tests run as usual. A test task that is up to
date or comes from the build cache does not run, so nothing streams: use `./gradlew test --rerun` or
`./gradlew cleanTest test` to watch a live run. A test task that already sets
`lsd.mono.studio.url` or `LSD_MONO_STUDIO_URL`, as a system property, a JVM argument (including
from its own `jvmArgumentProviders`) or in its environment, is left alone. A URL in `lsd-mono.properties`
or JUnit configuration is not seen, and the plugin's system property wins over it. It needs a fixed port,
so not `port = 0`, and it always uses `127.0.0.1`, even with `expose`. To turn it off:

```kotlin
lsdStudio {
    wireTests = false
}
```

### Watching a running app (experimental)

`wireRun` does the same for an app you start by hand, so `./gradlew run` (the `application`
plugin) or `./gradlew bootRun` draws the app's own requests in Studio as it serves them:

```kotlin
lsdStudio {
    wireRun = true
}
```

While Studio is running on `port`, the plugin gives `run` and `bootRun` (only those two, by name)
`-Dlsd.mono.studio.url`, `-Dlsd.mono.app.mode=true` and `-Dlsd.mono.app.name=<the project's name>`.
The check, and its limits, are those of `wireTests` above: Studio must answer as LSD Studio on
a fixed port, a task that already sets `lsd.mono.studio.url` is left alone, and `run` starts as
usual when Studio is not up. A task that sets `lsd.mono.app.mode` or `lsd.mono.app.name` itself, as
a system property, a JVM argument or an environment variable, keeps its own. Set
`systemProperty("lsd.mono.app.name", "Orders service")` on the task to name the report
differently. What is drawn depends on the integration: today, a Ktor app with `install(Lsd)` and a Spring Boot app with the starter (MVC or WebFlux)
(see [App mode](../lsd-mono-jvm/README.md#app-mode-a-running-application)). The report is written
when the app exits.

## Three ways in

1. **The sample.** **Try a sample** on the empty list, or `--demo`: a small trace of an order placed
   through four services.
2. **A trace from your tracing tool.** Export a trace as OTLP JSON from Jaeger or Tempo, or write
   one with an OpenTelemetry Collector's `file` exporter (the way in for Zipkin, whose own export
   is Zipkin JSON, not OTLP), then choose the files with **Import** or drop
   them on the page. Exported LSD reports (`*-report.json`) import the same way. Several files can
   be imported at once. See [OTLP import](#otlp-import-96) for how spans become a diagram.
3. **Live from your tests (experimental).** Point a JVM test run at LSD Studio and each report
   appears in the list while its tests run, marked "Running", from JUnit, Cucumber or Spring
   Boot alike:

    With the Gradle plugin above and Studio running, `./gradlew test` does this for you. Without
    the plugin, set the URL yourself:

    ```sh
    LSD_MONO_STUDIO_URL=ws://127.0.0.1:7357/ws/captures ./gradlew test
    ```

    or `lsd.mono.studio.url` in `lsd-mono.properties`. The setting, and the
    [protocol](#live-capture-protocol-152) behind it, can change in any release. See
    [Live capture to LSD Studio](../lsd-mono-jvm/README.md#live-capture-to-lsd-studio-experimental).

    <a href="docs/live-from-your-tests.gif">
    <picture>
      <source media="(prefers-reduced-motion: reduce)" srcset="docs/live-from-your-tests.png">
      <img src="docs/live-from-your-tests.gif" alt="LSD Studio during a test run: the report list with the report marked Running, then the open report with its Running strip, its sequence diagram growing a step at a time, and the finished report marked Success">
    </picture>
    </a>

    _A live run in LSD Studio. If your system asks for less motion, you'll see a still; [open the animated clip (GIF)](docs/live-from-your-tests.gif)._

The list checks for new and growing reports every few seconds. Select a title to open the report;
**Delete** removes one, or tick several and **Delete selected**.

![The LSD Studio report list with the sample trace imported](docs/report-list.png)

## For contributors

The rest of this page is how LSD Studio is built and what it speaks.

### Run it from a checkout

To run it from a checkout of this repo, with the Node version in the repo's `.nvmrc`:

```sh
cd modules/lsd-mono-studio
nvm use
npm install      # once: installs dependencies and builds the report viewer
npm start        # then open http://127.0.0.1:7357
```

`npm start -- --demo` does the same as `--demo` above.

### Options and older names

Each option above also reads an environment variable, and `LSD_STUDIO_SKIP_VIEWER=1` skips the
viewer build at install. The `LSD_SERVER_*` names from before the rename (`LSD_SERVER_PORT`,
`LSD_SERVER_EXPOSE`, `LSD_SERVER_VIEWER`, `LSD_SERVER_SKIP_VIEWER`) still work. When both are set,
`LSD_STUDIO_*` wins.

### The report viewer

Reports open in the report UI's single-file build (`modules/lsd-mono-report-html`). `npm install`
and `npm ci` build it for you: the `prepare` script (`scripts/build-viewer.mjs`) runs `npm ci` and
`npm run build:single` in `modules/lsd-mono-report-html/ui` and copies the result to
`viewer/lsd-report.html`, which is gitignored. It takes a few seconds the first time and is skipped
while the copy is newer than the UI's sources (it copies the UI's own `dist` build instead when that
is up to date). If the build fails, installing still succeeds with a warning, and reports show the
"Report viewer not built" page until `npm run build:viewer` (always rebuilds) succeeds.
`LSD_STUDIO_SKIP_VIEWER=1` (or `LSD_SERVER_SKIP_VIEWER=1`) skips the build, which the studio CI job
does since its tests bring their own viewer.

When opening a report LSD Studio uses the first viewer it finds:

1. The `--viewer <file>` or `LSD_STUDIO_VIEWER` override, for working on the UI: point it at
   `modules/lsd-mono-report-html/ui/dist/lsd-report.html` and rerun `npm run build:single` there.
2. The bundled copy, `viewer/lsd-report.html`.
3. The report UI's build in the checkout, `modules/lsd-mono-report-html/ui/dist/lsd-report.html`.

A file that is not the report viewer is passed over. When the override is missing or is not the
viewer, LSD Studio says so on stderr at startup, naming the path, and falls back to the next one.
With none of them, the page says how to build it.

### Packaging

`npm pack` runs `prepack`. It copies the report schema, builds the viewer (failing if it can't),
and compiles `src` to `dist/` with `tsc -p tsconfig.build.json`, because Node does not strip types
from files under `node_modules`. The `files` list ships `bin/`, `dist/`, `public/`,
`viewer/lsd-report.html`, `schema/lsd-report.schema.json`, `samples/`, `protocol/` and this README,
so installing a packed tarball builds nothing, and its `lsd-mono-studio` command
(`bin/lsd-mono-studio.js`) runs `dist/main.js`.

The weekly release publishes it to npm at the release version (`release.yml`, the `npm` job), with
provenance, through npm trusted publishing. The repo keeps `0.0.0` in `package.json`; the job sets
the version before it publishes, and skips a version that is already on npm.

The report schema is copied from `modules/lsd-mono-report-schema` to `schema/` (gitignored) by
`prepare` and `prepack` (`scripts/copy-schema.mjs`). At runtime the bundled copy is used first,
then the checkout's.

`npm test`, `npm run lint` and `npm run typecheck` are what CI runs.

### What is there

| Path                            | What                                                                                             |
| ------------------------------- | ------------------------------------------------------------------------------------------------ |
| `GET /`                         | The report list: import a file, open, delete one or delete a selection, see below                |
| `GET /reports/<id>`             | Open one stored report in the report UI, see below                                               |
| `GET /health`                   | `ok`                                                                                             |
| `GET /api/reports`              | The report index, newest first: `id`, `title`, `importedAt`, `source`, `size`                    |
| `GET /api/reports/<id>`         | One stored report's JSON                                                                         |
| `POST /api/reports/import`      | Import an LSD report (validated) or an OTLP/JSON trace export (converted), see below             |
| `DELETE /api/reports/<id>`      | Delete one report                                                                                |
| `POST /api/reports/bulk-delete` | Delete several reports: see below                                                                |
| `GET /api/diff`                 | 501 for now: side-by-side diff of two reports                                                    |
| `GET /api/reports/<id>/live`    | A live capture's `{revision, live, newest?, waitingFor?}`, see below; 404 for other reports      |
| `ws://…/ws/captures`            | Live capture in the `lsd-live` protocol, see [Live capture protocol](#live-capture-protocol-152) |

### Import

`POST /api/reports/import` with the file as the body:

| Status | When                                                           | Body                                        |
| ------ | -------------------------------------------------------------- | ------------------------------------------- |
| 201    | A valid LSD report or OTLP export, now stored                  | Its index entry                             |
| 422    | An LSD report that fails validation                            | `{"error": "...", "errors": ["path: why"]}` |
| 422    | A malformed OTLP/JSON export                                   | `{"error": "...", "errors": ["path: why"]}` |
| 500    | An OTLP export whose converted report fails the schema (a bug) | Same shape as 422                           |
| 415    | Neither, including OTLP protobuf                               | A plain-text reason                         |
| 413    | The body is over 50 MiB                                        | A plain-text reason                         |

Validation mirrors what the report UI can open:

- **1.x** reports are checked against the repo's report schema
  (`modules/lsd-mono-report-schema/lsd-report.schema.json`, frozen at 1.0.0 in #181), read in
  place with ajv and formats. The schema accepts newer minors by design. At most 50 errors are
  listed.
- **0.x** reports (major 0, or no `schemaVersion` but a `scenarios` list) predate the schema. The
  report UI upgrades them on read, so they are stored as they are, after a basic check that
  `title` is a string and `scenarios` a list of objects.
- **2.0.0 and later** are refused with 422: the report UI would only say to upgrade lsd-mono.

The schema is the bundled copy in `schema/`, or the checkout's when that is missing, see [Packaging](#packaging).

### Sample trace

The package ships `samples/sample-trace.json`, a small OTLP/JSON trace of a made-up order placed
through four services (storefront, orders, inventory and payments). The empty report list offers
it with **Try a sample**, which fetches it from `GET /samples/sample-trace.json` and imports it
through `POST /api/reports/import` like a chosen file. `--demo` imports it at startup unless a
report with its title converted from OTLP is already stored, so repeated runs keep one copy; after
it is deleted, the next `--demo` run imports it again.

### OTLP import (#96)

A body with `resourceSpans` is read as an OTLP/JSON `ExportTraceServiceRequest`, the file an
OpenTelemetry Collector `file` exporter writes, or a trace exported as OTLP JSON from Jaeger or
Tempo. It is converted to an LSD 1.0 report, checked with the same schema validator as
an imported report, and stored with `"source": "otlp"` in the index. The report itself records
`generator.name` `LSD Studio (OTLP import)`, which the report header shows and which is how a
rebuilt index keeps that source. Reports converted before the rename, with
`lsd-mono-server OTLP import`, are still recognised.

How spans map, using the schema's OTel fields (`trace`, `attributes`, `origin`, `source`,
`startedAt`, `accuracy`):

- **Traces → scenarios.** One scenario per `traceId` (`trace-<traceId>`), earliest first, titled
  after its root span. Facts list the trace id, span and service counts.
- **`service.name` → participants**, with the resource's `service.*` attributes. A server span
  with no client span in the export is called by a **Caller** actor. A client span with no server
  span goes to a remote named by `peer.service`, `server.address` or `db.system` (marked
  `lsd.external`).
- **CLIENT → SERVER** pairs (linked by `parentSpanId`) become a synchronous call and its reply;
  **PRODUCER → CONSUMER** pairs become an asynchronous message. A producer or consumer on its own
  goes through a queue named by `messaging.destination.name`.
- Each message carries `trace` (`traceId`, `spanId`, `parentSpanId`), the span attributes plus
  `lsd.span.kind`, `durationMs`, `startedAt`, `source` (the service whose clock it is),
  `origin: "imported"`, `timing: "measured"` and `pairing: "trace"`. `parentId` nests a call under
  the call that caused it.
- **Errors come from span status.** `STATUS_CODE_ERROR` marks the message (`· error`, `✕` on the
  reply) and fails its scenario, with the status message as the scenario error.
- **Order is structural first, then start time:** a call, then what it caused by start time, then
  its reply. Clock skew between hosts cannot move a reply before its call.

Limits:

- OTLP **protobuf** is not supported: send JSON, or it gets 415.
- Ids must be hex, as OTLP/JSON specifies. Base64 ids (from a protobuf-to-JSON dump) get 422.
- **INTERNAL** and unspecified spans are not drawn; a fact counts them. Their client and server
  children still are, called from the internal span's service.
- Span events, links, `kvlistValue` and `bytesValue` attributes are not mapped.
- Fetching a trace by id from Jaeger or Tempo is not built: export the trace and import the file.

### The report list

`GET /` lists the stored reports, newest first. Each title opens the report. A **Local only** badge
says that reports are stored on this machine and nothing is uploaded.

- **Import** a file with the picker and **Import**. While it runs, the button says "Importing…"
  and is disabled, so a double click imports once. Success is announced politely. A refusal is
  an alert that takes focus: a plain reason, then the first five problems and "and N more".
- **Drop** one or more `.json` files (LSD reports or OTLP JSON) anywhere on the page to import
  them. While files are dragged over it, the page shows a dashed drop zone. They are imported one
  after another through the same import. One file gets the same messages as the picker; several
  get "Imported 2 of 3 files." with a line per file, and an alert listing each refused file with
  its reason and first problem. Files not named `.json` are refused without being sent. The file
  picker is the keyboard way to do the same.
- Each row shows when it was imported (or "Captured" for a live capture), in the report UI's date format plus seconds ("31 Oct 2026,
  21:47:05 GMT"). The time is also in the checkbox, Delete button and dialog wording, so reports
  with the same title can be told apart.
- **Delete** on a row, or tick reports (or **Select all**) and press **Delete selected**, which
  calls `POST /api/reports/bulk-delete`. Nothing goes until you confirm in a dialog that names
  the report, or lists the first five and "and N more". Cancel or Escape keeps everything. While
  nothing is selected, **Delete selected** is disabled and says "Select reports first", which
  screen readers hear as its description.
- After a delete the list reloads and a status line says what went.
- The list checks for changes every 3 seconds while the tab is visible and no dialog is open, and
  at once when the tab is shown again, so a new or growing live capture appears without a reload.
  It redraws only when something changed, and keeps the selection.
- A capture still running has a **Running** badge beside its title, its dot pulsing unless you have
  asked your system for reduced motion. Its stored status is still `warn` (see below).
- With no reports, the page says so and hides the bulk controls.
- Light and dark follow the system setting, with the report UI's colours.
- Every control is labelled for screen readers. Status lines are live regions, and focus goes back
  to the button you pressed when you cancel.

The page is plain HTML and a script in `public/index.html`, tested in jsdom
(`src/list-page.test.ts`).

### Open a report

Click a report's title in the list, or go to `GET /reports/<id>`. LSD Studio serves the report
UI's single-file build with the report injected, the same way the JVM writer does. An
"All reports" bar above it links back to the list: first in tab order, taking its own space so it
covers nothing, and hidden in print. The tab is titled "<report title> – LSD Studio". 0.x reports
open too: the UI upgrades them on read.

| Status | When                       | Body                           |
| ------ | -------------------------- | ------------------------------ |
| 200    | The report exists          | The report page                |
| 404    | No report with that id     | A page with a link to the list |
| 503    | No report viewer was found | The folder and build command   |

Both pages fit phones and follow the system's light or dark setting.

The viewer comes from `npm install`, see [The report viewer](#the-report-viewer).

### Live capture protocol (#152)

A sender (a test run, a capture filter) opens `ws://127.0.0.1:7357/ws/captures` and streams what it
captures as it happens. The server builds a report from it, stored like an import (source
`capture`), so it shows on the report list and opens like any other report.

**The schema** is [`protocol/lsd-live.schema.json`](protocol/lsd-live.schema.json) (JSON Schema
2020-12). It lives in this module, not in `lsd-mono-report-schema`: that module is published and its
versions are frozen once released, while this protocol is v0 and has one implementation. Captured
events and statuses are not redefined: the protocol refers to the report schema's `DiagramEvent`,
`Participant`, `Status` and `ScenarioError` by `$id`, so a sender sends exactly what a report holds. A
JVM sender's tests in this repo can read the schema and the fixtures from
`modules/lsd-mono-studio/protocol/`. When a second implementation ships, it moves next to the report
schema and is published with it.

**Messages.** Every message is one JSON text frame with a `type`:

| From   | `type`           | Fields                                                                     |
| ------ | ---------------- | -------------------------------------------------------------------------- |
| sender | `hello`          | `protocol: "lsd-live"`, `version`, optional `title`, `sender.name`         |
| sender | `scenario.start` | `scenarioId`, `title`, optional `participants`                             |
| sender | `event`          | `scenarioId`, `event`: one report `DiagramEvent`                           |
| sender | `scenario.end`   | `scenarioId`, `status`, optional `error`                                   |
| sender | `error`          | `message`, optional `scenarioId`: the sender's own trouble, kept as a fact |
| sender | `report.done`    | The capture is complete                                                    |
| server | `welcome`        | `protocol`, `version`, `reportId`, `url` of the report page                |
| server | `error`          | `code`, `message`, optional `errors` (schema paths)                        |
| server | `stored`         | `reportId`, after `report.done`                                            |

**Versioning.** `version` is semver; this server speaks `0.1.0`. The server takes a hello of the
same major at any minor and refuses any other major with `unsupported-version` and close code
`4001`. A minor only adds optional fields or message types, and both sides ignore fields they do
not know, so an older server reads a newer sender. A breaking change is a new major.

**Errors.** The first message must be a valid `hello`; anything else gets an error and close code
`4002`. After the hello, a bad message (`invalid-json`, `invalid-message`, `unknown-scenario`,
`duplicate-scenario`, `scenario-ended`, `duplicate-hello`, `report-done`) gets an error reply and
is otherwise ignored: the capture goes on. `report.done` gets `stored` and close code `1000`.

**The live report.** It is stored at the hello and rewritten after every accepted message. A
report carries each scenario's `measuredRatio` and `pairedRatio`, computed as for OTLP imports, so
the Accuracy card reads them. A running scenario shows as `warn` with the fact "Live: still
capturing"; until the first scenario starts, a placeholder scenario says it is waiting. If the
socket closes before `report.done`, running scenarios become `aborted` ("Capture cut off") and the report is kept.

**Watching it.** An open live report page polls `GET /api/reports/<id>/live` once a second and
reloads when the revision changes, keeping its scroll position; it stops once the capture is done.
The report UI renders a report once, so a reload is the simple, robust update. The report list
shows a new capture within a few seconds.

While the capture runs, a **Running** strip under the "All reports" link says that a scenario marked
`warn` with "Live: still capturing" is in progress, not a warning. It adds a hint while the
capture has nothing to draw at all: "Waiting for the first scenario to start", or, once a scenario
has started, "Waiting for the first reply" (an arrow appears once its call is answered). Once any
scenario has an arrow the hint goes, so a scenario that starts after another one is just running. A
scenario with only notes so far shows neither an arrow nor a hint. After a reload that
brought a new arrow, the page marks that arrow for about three seconds: a fade, or a still glow
with reduced motion. It does not scroll to the arrow, and an arrow Find has matched is left to Find.
`GET /api/reports/<id>/live` carries what the page needs: `newest` (`scenarioId` and `messageId` of
the last message event) and `waitingFor` (`"scenario"` or `"reply"`), each present only when it applies.
None of this changes the stored report or the report schema.

**Contract fixtures.** [`protocol/fixtures/`](protocol/fixtures) holds message streams, one frame
per line, valid and invalid, and a `manifest.json` with the replies, close code and stored report
each one must produce. This module's tests replay every stream; a sender's tests can check it
produces streams the schema accepts and that match them.

**Replay one** to a running studio, for a demo or to try a sender's output:

```bash
npm run replay -- protocol/fixtures/streams/checkout.jsonl --delay 800
```

`--url` points it elsewhere (default `ws://127.0.0.1:7357/ws/captures`).

**Senders.** `lsd-mono-jvm` streams test runs in this protocol (experimental, see
[Live capture to LSD Studio](../lsd-mono-jvm/README.md#live-capture-to-lsd-studio-experimental)),
and its tests check every frame against this schema and these fixtures.

### Storage

Each report is `<id>.json` in the reports directory, next to an `index.json` that the report list
reads, so listing never opens the reports. Each entry holds the `id`, the report's `title` (or
"Untitled report"), `importedAt` (ISO-8601), `source` (`import`, `otlp` or `capture`) and `size` in
bytes. The index is replaced whole via a temp file and a rename, and writes are queued. A reports
directory without an index gets one rebuilt from its report files.

### Bulk delete

`POST /api/reports/bulk-delete` with `{"ids": ["…", "…"]}` (1 to 1000 ids):

| Status | When                               | Body                                    |
| ------ | ---------------------------------- | --------------------------------------- |
| 200    | Always, even if no id exists       | `{"deleted": [...], "notFound": [...]}` |
| 400    | The body is not JSON of that shape | A plain-text reason                     |

Deletes are idempotent: repeating one succeeds. Duplicate ids count once. `DELETE /api/reports/<id>`
answers 204 whether or not the report existed, and 400 for an id that is not a report id.

### Telling Studio apart

Studio answers every HTTP request it handles, errors such as 404, 413 and 500 included, with an
`X-LSD-Studio` header, and adds it to the `101 Switching Protocols` that opens `/ws/captures`. The
value is Studio's npm package version, in semver (for example `X-LSD-Studio: 0.16.0`; `0.0.0` from
a checkout). Responses Studio does not write itself lack it: Node's own `400` for a malformed
request, and the `400` for a WebSocket upgrade on any other path.

The header name is stable. Clients use it to tell a running Studio from anything else on the port,
and may compare the value with the version they expect. The Gradle plugin reuses a server only when
`GET /api/reports` answers 200 with a non-empty header. When the version differs from the one the
build runs, it still reuses it but warns that the live view may not line up. The live-capture
protocol version is agreed separately, in the WebSocket `hello`.

### Design decisions

The choices behind LSD Studio so far, discussed on
[#186](https://github.com/lsd-consulting/lsd-mono/issues/186):

1. **Secure by default.** Binds to `127.0.0.1`. Only `--expose` (or `LSD_STUDIO_EXPOSE=1`) binds every interface.
2. **Import** takes exported LSD report JSON and OTLP JSON telemetry exports. Both land as stored reports.
3. **Storage** is a directory the server owns, hard-coded to `~/.lsd/server/reports` for v1.
4. **No access control** yet. It comes later, after the expose flag, so only use `--expose` on a
   network you trust.
5. **Cleanup is manual:** delete per report and bulk delete. No maximum count, no auto-expiry.
6. **Real-time captures** use a WebSocket interface defined by its protocol, the `lsd-live`
   protocol v0 ([#152](https://github.com/lsd-consulting/lsd-mono/issues/152)), not by any capture
   library. The JVM sender in `lsd-mono-jvm`
   ([#203](https://github.com/lsd-consulting/lsd-mono/pull/203)) is the first client; any library
   that speaks the protocol can be another.
