# lsd-mono-jvm

Part of [LSD: living sequence diagrams](../../README.md).

`lsd-mono-jvm` is the core of LSD. Use its `LsdContext` API from a test, from application code, or by hand to draw how your services talk, and write an interactive HTML report. It needs no test framework: draw a flow from a sample app, a batch job or a tool, or describe one by hand ([Capture a scenario by hand](#capture-a-scenario-by-hand)). The JUnit, Cucumber and coroutines integrations and the framework modules build on it.

## Depend on it

<!-- release-version:start (the release workflow updates the versions up to the end marker) -->

[![Maven Central: lsd-mono-jvm](https://img.shields.io/maven-central/v/io.github.lsd-consulting/lsd-mono-jvm?label=lsd-mono-jvm)](https://central.sonatype.com/artifact/io.github.lsd-consulting/lsd-mono-jvm)

```kotlin
testImplementation("io.github.lsd-consulting:lsd-mono-jvm:0.16.0")
```

<!-- release-version:end -->

Use `implementation(...)` instead of `testImplementation(...)` to draw diagrams from application code rather than from tests.

## Layout

It maps what it captured to the report model ([lsd-mono-report-model](../lsd-mono-report-model)) and writes the
report JSON and the interactive HTML report with [lsd-mono-report-html](../lsd-mono-report-html),
which it depends on. The report UI lives in lsd-mono-report-html's `ui/` (TypeScript and a
custom SVG diagram).

```text
lsd-mono-jvm/
├── src/main/kotlin/…/mono/jvm/  # Kotlin façade (capture, timing, mapping to the report model)
└── build.gradle.kts             # depends on lsd-mono-report-model and lsd-mono-report-html
lsd-mono-report-html/
├── ui/                          # Vite+TS report UI (dev with npm)
│   ├── src/                     # UI, custom SVG diagram, sample data
│   ├── dist/                    # build output (gitignored): lsd-report.html and the demo's lsd-report-payloads.js
│   └── README.md
├── src/main/kotlin/…/report/html/ # the writer (JSON, HTML pages, index)
└── build.gradle.kts             # reportSingle + reportTest; packages ui/dist/lsd-report.html as the jar's shell
```

## What it does

- `LsdContext`: facts, `completeScenario`, `completeReport`, `createIndex`,
  `clear`, id generation and HTML escaping
- The public API is checked: explicit API mode, and an ABI dump in `api/lsd-mono-jvm.api`
  that `check` compares against (see [generated files](../../docs/generated-files.md))
- `completeReport` writes, per report, files named `<title>-<hash>` (the hash is of the report
  key, or of the title when there is no key):
  - `*-diagram.html` — the classpath shell (`/lsd-mono-report-html/lsd-report.single.html`, in lsd-mono-report-html's jar) with the captured
    `ReportJson` injected (the shell falls back to sample data when opened without one)
  - `*-payloads.js` — message bodies, loaded when the inspector opens
  - `*-report.js` — the same report data as a script, which the index page loads when the report is opened
  - `*-report.json` — the report data, as the [report schema](../lsd-mono-report-schema/README.md) describes it, with its `schemaVersion`
  - `index.html` from `createIndex`: the report app for every report in the directory. Reports
    are listed failed first with scenario counts; a report's `*-report.js` loads when it is opened,
    so the page stays small for large suites. `index.html#report=<stem>` opens one report, and
    `#report=<stem>&scenario=<id>` or `&msg=<scenario>/<message>` opens a scenario or message.
  - Files are written to a temporary file and moved into place. There are no shared
    "latest" files, so test classes, forks and modules can share one directory.
- Timing: durations, start times, call/reply pairing and clock ordering, with an accuracy level per scenario (see [Timing](../../docs/jvm-api.md#timing))
- Payloads are copied when captured, with size limits and redaction of secret-looking keys (see [Message data](../../docs/jvm-api.md#message-data))
- The report page shows one scenario at a time. Per scenario: the sequence diagram, the component diagram, timing (summary strip, swim lanes and waterfall) and metrics. A diagram taller than the screen extends the page and scrolls with it, with the toolbar and participant header kept in view. The theme follows the operating system until a fixed theme is chosen

PlantUML and Handlebars output are not supported; the report is drawn by the report UI.

## Component diagram

Each scenario's diagram has two views, **Sequence** and **Components**, picked with the tabs beside its heading. Components draws that scenario's components and the calls between them in place of the sequence diagram, at full size, and scrolls both ways when it is bigger than the card. The report builds the diagram in the browser from the messages it already has, so there is nothing to switch on in the build and no extra file.

The [feature tour](../../README.md#whats-in-a-report) shows it, and so can you in the [live example report](https://lsd-consulting.github.io/lsd-mono/example-report.html).

- Every participant on a sync, async, bi-directional, or lost message is a component, drawn with its participant type (actor, database, queue, and so on). Responses and short arrows add no edges.
- Links carry no captions, so a busy pair of components stays readable. Sync links are solid and async links are dashed, and the head shows the direction. Repeated calls between the same two components share one link with a small count badge.
- Hover over a link to see its messages in its tooltip, for example `Orders to Orders DB, 3 interactions:` then `load basket · sync` on the next line. Click a link, or focus it and press Enter, to list them in the side panel. Each one has a **Show in sequence** button that goes back to the Sequence view with that message open. Escape or Close puts focus back on the link.
- Callers sit above the components they call.
- The view has the same Zoom group, keys and Ctrl/Cmd+wheel as the sequence diagram, kept per scenario. It opens at 100%, where names are 11px. **Overview** fits the whole drawing both ways, down to 10%, and a click in it goes back to 100% there.
- The view you pick stays for the next scenario you open, and is in the URL (`&view=components`), so a reload or a shared link opens it again. Printing prints the view that is shown.

## Capture a scenario by hand

Capture with `LsdContext` from any code, with participant shapes, payloads, facts and activations:

```kotlin
import io.github.lsdconsulting.lsd.mono.jvm.LsdContext
import io.github.lsdconsulting.lsd.mono.jvm.domain.ParticipantType.ACTOR
import io.github.lsdconsulting.lsd.mono.jvm.domain.ParticipantType.DATABASE
import io.github.lsdconsulting.lsd.mono.jvm.domain.ParticipantType.PARTICIPANT
import io.github.lsdconsulting.lsd.mono.jvm.domain.ParticipantType.QUEUE

val lsd = LsdContext.instance
lsd.addParticipants(
    ACTOR.called("Customer"),
    PARTICIPANT.called("Checkout"),
    DATABASE.called("Orders"),
    QUEUE.called("Order events"),
)
lsd.addFact("orderId", "ord-1001")
lsd.capture {
    "Customer" calls "Checkout" label "POST /orders" data mapOf(
        "method" to "POST",
        "path" to "/orders",
        "status" to 201,
        "body" to mapOf("sku" to "SOCK-1", "qty" to 2),
    )
    activate("Checkout")
    "Checkout" calls "Orders" label "insert order"
    "Orders" repliesTo "Checkout" label "row saved"
    "Checkout" sends "Order events" label "order.placed" data mapOf(
        "orderId" to "ord-1001",
        "sku" to "SOCK-1",
    )
    "Checkout" repliesTo "Customer" label "201 Created"
    deactivate("Checkout")
}
lsd.completeScenario("Place an order", "Customer checks out two pairs of socks.")
val listing = lsd.completeReport("Place an order")
lsd.createIndex()
```

`completeReport` writes under `build/reports/lsd` (set `lsd.mono.report.outputDir` to move it). Open `Place-an-order-1153f62c-diagram.html`: the interactive diagram. `Place-an-order-1153f62c-report.json` holds the data. `completeReport` returns both as `ReportFiles` (`diagramHtml`, `reportJson`). The 8 characters are a hash of the title, so two titles that read the same as file names (`Place an order`, `Place-an-order`) never overwrite each other. `createIndex()` writes `index.html`: the same report app with every report in the directory in its sidebar (failed first), including ones written by other test JVMs or modules. A report's data loads when you open it, and `index.html#report=<file stem>` links to one report.

Click an arrow to open its JSON. `method`, `path`, and `status` stay on the arrow. Any other fields load from `Place-an-order-1153f62c-payloads.js` when the panel opens.

The participant type is the header shape. `ACTOR` is a person, `DATABASE` a cylinder, `QUEUE` stacked plates. `ENTITY` is a circle and `BOUNDARY` a circle with a bar. Anything else, including `PARTICIPANT`, is a rounded box. Sync responses and async messages draw an arrow head at the destination.

## Live capture to LSD Studio (experimental)

Set `lsd.mono.studio.url` (or the `LSD_MONO_STUDIO_URL` environment variable) to a running
[LSD Studio](../lsd-mono-studio/README.md)'s live endpoint, and each report streams there while
its tests run, as well as being written to a file:

```properties
# src/test/resources/lsd-mono.properties, or -Dlsd.mono.studio.url=…
lsd.mono.studio.url=ws://127.0.0.1:7357/ws/captures
```

The [LSD Studio Gradle plugin](../lsd-mono-studio/README.md#start-it) sets it for a build's tests while
Studio is running. It is off when the property is unset, and it works the same from JUnit, Cucumber, Spring Boot or
`LsdContext` by hand, because it hangs off `LsdContext` itself.

- **What is sent:** a report opens its own WebSocket when its first scenario begins, and sends
  `report.done` once the report file is written. A scenario run by JUnit, Cucumber, Spring Boot or
  `lsd.scenario(title) { }` is sent as it runs, because its title is known when it begins: its
  start goes with its first settled event, and each event follows once it has settled, that is,
  once every call before it has its reply. A call's arrow appears when it is answered, with its
  duration. The rest, and the scenario's end, follow when it completes. A scenario begun with
  `beginScenario` by hand is sent whole when it completes.
- **A call with no reply holds the view back:** a synchronous call (`call()`, or `message()`,
  which is synchronous by default) that is never answered, because it timed out, threw, or was
  fire-and-forget, holds back every later event of its scenario until the scenario completes;
  they then all arrive at once. Capture fire-and-forget messages as asynchronous to keep them
  flowing.
- **The same as the report file:** events are mapped exactly as the file report maps them. The
  file maps a scenario again as it completes, and events can still change then: a clock that orders
  events by `startedAt` can move one, and a reply can pair with a different call. If what was sent
  no longer matches the file, or the title changed, the remaining events are still sent once each
  and LSD Studio shows a sender error on that scenario saying the live view differs and the file
  is right. A participant first named after the start shows under its id until the file is opened
  (protocol 0.1.0 cannot declare one later), and a scenario its test discards (a retried test)
  ends as skipped, as the file leaves it out.
- **Best effort:** it never fails a test or a report and hardly slows one. Frames go through a
  bounded queue to one background thread, and every connect and send has a two-second timeout.
  Only `report.done` waits, for up to two seconds, for LSD Studio to say it stored the report.
- **A run that is killed partway:** a report still open when the JVM exits (a test run stopped
  with Ctrl-C or SIGTERM, a build that is cancelled, `System.exit`) is finished by a shutdown
  hook: it sends what was queued, then `report.done`, so LSD Studio stores the report with
  the scenario that was running shown as still capturing, rather than leaving it cut off. The
  hook is there only while live capture is on and a report is open, and it stays registered
  until LSD Studio has said `stored` (or the two seconds are up) for the last report being
  written. Finishing sends `report.done` once, never twice. The hook waits at most the same two
  seconds however many reports are open, including for a report whose `completeReport` is
  already waiting for LSD Studio. No report opens once the hook has run. A kill that cannot be
  caught (SIGKILL, the OS killing the process) still leaves it cut off, and the report file is
  not written.
- **When something goes wrong:** if LSD Studio is not running, refuses the protocol version or
  cannot keep up, LSD logs one warning and the tests carry on. If it cannot be reached at all,
  or stalls so that a connect, send or the stored reply times out, live capture stays off for the
  rest of the run.
- **The protocol:** `lsd-live` 0.1.0, from lsd-mono-studio's
  [protocol](../lsd-mono-studio/README.md#live-capture-protocol-152). The sender's tests check
  every frame against that schema and fixtures.

### App mode: a running application

Tests are not the only thing worth watching. With `lsd.mono.app.mode=true` (or `LSD_MONO_APP_MODE`)
**and** `lsd.mono.studio.url` set, an application you run by hand is captured as one report for the
whole run, with one scenario per unit of work (a request, say) streamed to LSD Studio as it happens.
It is off by default, has no effect without a Studio URL, and logs one line at startup saying it is
on. It is for local development: leave it off in production.

```properties
lsd.mono.studio.url=ws://127.0.0.1:7357/ws/captures
lsd.mono.app.mode=true
lsd.mono.app.name=Orders service   # optional; default: the main class, or the jar's name
```

- **The report:** it is titled `lsd.mono.app.name`, else after the main class. The title is decided
  when the first scenario begins and used for the Studio stream and the file written at exit. The
  main class is read from the JVM's launch command, which can mislead: a jar path with spaces is cut
  at the first space, and a Spring Boot executable jar reports its launcher class (`JarLauncher`).
  Set `lsd.mono.app.name` in those cases. Its scenarios
  stream to LSD Studio as they run, and the report file is written, and its Studio stream
  finished, when the JVM exits (the same shutdown hook as a killed test run, above). A request still
  running then is written as a warning. A kill that cannot be caught (SIGKILL) writes no file.
- **Bounded:** the file keeps the last 500 scenarios, and a first scenario says how many older ones
  it dropped. LSD Studio had every one of them as it happened.
- **Who starts a scenario:** an integration, through one internal hook, `LsdContext.beginAppScenario`
  (`@InternalLsdApi`). It returns null when app mode is off. The integration binds the scenario
  where the work runs and completes it when the work ends. The Ktor `Lsd` plugin does, for each
  request ([lsd-mono-ktor-3](../lsd-mono-ktor-3/README.md#app-mode-a-scenario-per-request)), and so
  does the Spring Boot starter, in Spring MVC and WebFlux
  ([lsd-mono-spring-boot-4](../lsd-mono-spring-boot-4/README.md#app-mode-a-scenario-per-request));
  no other integration does yet, so with those alone it captures nothing.
- **Work that belongs to no request:** a capture made through the direct API (`lsd.call(...)`, say)
  outside any request, such as a scheduled job, startup work or a plain thread, is drawn in a
  **background scenario** of the app run, titled `Background work`. It is streamed to LSD Studio as
  it fills. When 200 captures have gone to it, it is completed and the next capture begins a new
  one, so no background scenario grows without bound. Completed ones are kept in the report like
  any other scenario, under the 500-scenario limit. The one still running when the app exits is
  completed as a success. A background scenario sits between the requests it happened between. It
  is never "the only running scenario", so it does not take captures from a request.
- **Starting it from Gradle:** `lsdStudio { wireRun = true }` in the
  [Gradle plugin](../lsd-mono-studio/README.md#watching-a-running-app-experimental) sets the three
  properties on `run` and `bootRun` whenever Studio is running.

`LsdProperties.STUDIO_URL`, `APP_MODE` and `APP_NAME` are marked `@ExperimentalLsdStudioApi`: the names and behaviour can
change in any release until the protocol reaches 1.0.

## API reference

The full Kotlin API is in [docs/jvm-api.md](../../docs/jvm-api.md):

- [Capture verbs](../../docs/jvm-api.md#capture-verbs)
- [Capture blocks](../../docs/jvm-api.md#capture-blocks)
- [Interceptors](../../docs/jvm-api.md#interceptors)
- [Timing](../../docs/jvm-api.md#timing)
- [Scenarios and reports in code](../../docs/jvm-api.md#scenarios-and-reports-in-code)
- [Configuration reference](../../docs/jvm-api.md#configuration-reference)
- [Threads and parallel tests](../../docs/jvm-api.md#threads-and-parallel-tests)
- [Message data](../../docs/jvm-api.md#message-data)
- [Escaping](../../docs/jvm-api.md#escaping)

## What this is / is not

| | |
|--|--|
| **Is** | Mono-owned artifact `lsd-mono-jvm`, package `io.github.lsdconsulting.lsd.mono.jvm` |
| **Is not** | A vendor of legacy Maven `io.github.lsd-consulting:lsd-core` sources |
| **Earlier library** | Upstream [lsd-core](https://github.com/lsd-consulting/lsd-core), for comparing behaviour |

## Building the report UI

How to build and test the report UI is in [CONTRIBUTING.md](../../CONTRIBUTING.md#the-report-ui) and [the report UI's README](../lsd-mono-report-html/ui/README.md).
