import { readFile } from 'node:fs/promises'
import { resolve } from 'node:path'
import { fileURLToPath, pathToFileURL } from 'node:url'
import type { NewestArrow, Waiting } from './live.ts'

/**
 * The report UI's single-file shell, as lsd-mono-report-html builds it (`npm run build:single` in
 * modules/lsd-mono-report-html/ui). The server reuses it as is, the same way lsd-mono-jvm writes a
 * report page: the report goes in as `window.__LSD_REPORT__` before the shell's first script, and
 * the shell reads it, upgrading a 0.x report on the way (upgradeLegacyReport).
 */
export const DEFAULT_SHELL = new URL('../../lsd-mono-report-html/ui/dist/lsd-report.html', import.meta.url)

/** The copy `npm install` builds (scripts/build-viewer.mjs) and the package ships. */
export const BUNDLED_SHELL = new URL('../viewer/lsd-report.html', import.meta.url)

/**
 * Where the server looks for the shell, in order: an explicit [override] (a path, relative to the
 * working directory), the bundled copy, then the report UI's own build in the checkout.
 */
export function viewerShells(override?: string): URL[] {
  const bundled = [BUNDLED_SHELL, DEFAULT_SHELL]
  return override === undefined ? bundled : [pathToFileURL(resolve(override)), ...bundled]
}

const SHELL_READS = 'window.__LSD_REPORT__??'

/**
 * Says on stderr (via [warn]) when the [override] viewer is missing or isn't the report viewer, so
 * a typo doesn't go unnoticed while the server falls back to the next viewer.
 */
export async function checkOverride(
  override: string | undefined,
  warn: (line: string) => void = console.error,
): Promise<void> {
  if (override === undefined) return
  const [shell] = viewerShells(override)
  if ((await readShell(shell)) === undefined) {
    warn(
      `LSD Studio: viewer override ${fileURLToPath(shell)} is missing or not the report viewer; falling back to the bundled viewer or the report UI build.`,
    )
  }
}

/** The first of [shells] that is the report shell, or undefined when none is built. */
export async function findShell(shells: readonly URL[]): Promise<string | undefined> {
  for (const shell of shells) {
    const html = await readShell(shell)
    if (html !== undefined) return html
  }
  return undefined
}

/** Reads the shell, or undefined when it isn't built (or isn't the report shell). */
export async function readShell(shell: URL): Promise<string | undefined> {
  const html = await readFile(shell, 'utf8').catch(() => undefined)
  return html?.includes(SHELL_READS) ? html : undefined
}

/**
 * [json] as a JavaScript literal that is safe inside a `<script>` element: `<`, `>`, `&` and
 * U+2028/U+2029 are escaped, so no report text can end the script.
 */
export function scriptJson(json: string): string {
  return JSON.stringify(JSON.parse(json) as unknown).replace(
    /[<>&\u2028\u2029]/g,
    (c) => `\\u${c.charCodeAt(0).toString(16).padStart(4, '0')}`,
  )
}

// A bar with a link back to the server's list, first in the body so it is first in tab order and
// takes its own space above the report UI (which only renders into #app), rather than covering it.
// Hidden in print. The tab title is set after the shell's scripts, from the report itself.
const BACK_BAR =
  '<style>#lsd-studio-back{display:block;padding:6px 12px;background:#1f2937;color:#fff;' +
  'font:14px system-ui,sans-serif;text-decoration:none}#lsd-studio-back:focus-visible{outline:2px solid #7dd3fc;' +
  'outline-offset:-2px}@media print{#lsd-studio-back{display:none}}</style>\n' +
  '<a id="lsd-studio-back" href="/">&larr; All reports</a>\n'

const TAB_TITLE =
  "<script>document.title=(window.__LSD_REPORT__&&typeof window.__LSD_REPORT__.title==='string'&&" +
  "window.__LSD_REPORT__.title.trim()||'Untitled report')+' – LSD Studio';</script>\n"

/** How often an open live report asks whether it has changed, in milliseconds. */
export const LIVE_POLL_MS = 1000

/** How long, in milliseconds, the newest arrow stays marked after a reload. */
export const NEWEST_MARK_MS = 3000

/** What an open live report knows about its capture when the page is made. */
export interface LivePage {
  id: string
  revision: number
  /** The newest arrow in the page as it is made; a reload marks the arrow only when this has changed. */
  newest?: NewestArrow
  waitingFor?: Waiting
}

// While a capture runs, a strip under the back bar says so, so a scenario shown as warn (the stored
// status of one that has not finished) is not read as a warning. Fixed text only, like MESSAGES: nothing
// from the report goes into it. The dot pulses unless the reader asks for less motion.
const RUNNING_STYLE =
  '<style>#lsd-studio-running{padding:6px 12px;background:#0f3d47;color:#fff;font:14px system-ui,sans-serif}' +
  '#lsd-studio-running .dot{display:inline-block;width:.6em;height:.6em;margin-right:.5em;border-radius:50%;' +
  'background:#7dd3fc}#lsd-studio-running .waiting{display:block;margin-top:2px;color:#cbd5e1}' +
  '@media (prefers-reduced-motion:no-preference){#lsd-studio-running .dot{animation:lsd-studio-pulse 1.4s ease-in-out infinite}}' +
  '@keyframes lsd-studio-pulse{50%{opacity:.3}}@media print{#lsd-studio-running{display:none}}</style>\n'

/** What a running capture is waiting for, in words. */
export const WAITING_TEXT: Record<Waiting, string> = {
  scenario: 'Waiting for the first scenario to start.',
  reply: 'Waiting for the first reply. A call appears once it is answered.',
}

/** The "Running" strip, with the waiting hint when the capture has nothing to show yet. */
export function runningStrip(waitingFor?: Waiting): string {
  const hint = waitingFor === undefined ? '' : `<span class="waiting">${WAITING_TEXT[waitingFor]}</span>`
  return (
    RUNNING_STYLE +
    '<div id="lsd-studio-running" role="status"><span class="dot" aria-hidden="true"></span><strong>Running</strong> ' +
    'This report updates as the tests run. A scenario marked warn with &ldquo;Live: still capturing&rdquo; is ' +
    `in progress, not a warning.${hint}</div>\n`
  )
}

/**
 * For a report being captured: asks the server for its revision and reloads when it changes, keeping
 * the scroll position, until the capture is done. The report UI renders a report once, so a reload is
 * the simplest way to show new events; polling needs no socket for the page to keep open.
 *
 * When the reload brings a new arrow, the poll hands its id to the next page in sessionStorage (the
 * report UI owns the URL hash), and that page marks the arrow for NEWEST_MARK_MS: a style rule that
 * matches the arrow (data-message-id, rows.ts) whenever the report UI paints it, so scrolling and
 * repainting cannot lose it. An arrow Find has matched is left to Find (:not(.search-hit)), the page
 * is not scrolled (scroll restore keeps the reader's place), and with reduced motion the mark is a
 * still glow instead of a fade.
 *
 * Nothing here may stop the page or the polling: storage that is blocked (some privacy modes) is read
 * as empty and written to in vain, and a mark that cannot be made (no CSS.escape, a damaged stored
 * arrow) is dropped by the one try/catch around it. The last reload, when the capture is done, has no
 * script to read a mark, so none is stored for it.
 */
function liveScript(live: LivePage): string {
  const state = scriptJson(
    JSON.stringify({
      url: `/api/reports/${live.id}/live`,
      revision: live.revision,
      every: LIVE_POLL_MS,
      ...(live.newest && { newest: live.newest }),
    }),
  )
  const glow = 'drop-shadow(0 0 4px var(--accent,#38bdf8))'
  const mark =
    `function mark(t){` +
    `var q='[id="'+CSS.escape('card-'+t.scenarioId)+'"] g.message[data-message-id="'+CSS.escape(t.messageId)+'"]:not(.search-hit) .msg-path',` +
    `e=document.createElement('style');` +
    `e.textContent='@keyframes lsd-live-new{from{stroke-width:4;filter:${glow}}to{stroke-width:2;filter:drop-shadow(0 0 0 transparent)}}` +
    `@media (prefers-reduced-motion:no-preference){'+q+'{animation:lsd-live-new 2.4s ease-out}}` +
    `@media (prefers-reduced-motion:reduce){'+q+'{stroke-width:4;filter:${glow}}}';` +
    `document.head.appendChild(e);setTimeout(function(){e.remove()},${NEWEST_MARK_MS})}`
  return (
    `<script>(function(s){var k='lsd-live-scroll:'+s.url,n='lsd-live-new:'+s.url,y=get(k),m=get(n);` +
    `function get(i){try{return sessionStorage.getItem(i)}catch(x){return null}}` +
    `function put(i,v){try{sessionStorage.setItem(i,v)}catch(x){}}` +
    `function drop(i){try{sessionStorage.removeItem(i)}catch(x){}}` +
    `if(y!==null){drop(k);addEventListener('load',function(){scrollTo(0,Number(y))})}` +
    `${mark}` +
    `if(m!==null){drop(n);try{mark(JSON.parse(m))}catch(x){}}` +
    `function poll(){fetch(s.url).then(function(r){return r.ok?r.json():null}).then(function(l){` +
    `if(l&&l.revision!==s.revision){put(k,String(scrollY));var a=l.newest,b=s.newest;` +
    `if(l.live&&a&&!(b&&a.scenarioId===b.scenarioId&&a.messageId===b.messageId))put(n,JSON.stringify(a));` +
    `location.reload()}` +
    `else if(l&&l.live)setTimeout(poll,s.every)},function(){setTimeout(poll,s.every)})}` +
    `setTimeout(poll,s.every)})(${state});</script>\n`
  )
}

/**
 * The shell with [json] as its report, a back bar to the list and a "<title> – LSD Studio" tab. For a
 * report being captured ([live]) it also has the Running strip and the script that follows the capture.
 */
export function renderReportPage(shell: string, json: string, live?: LivePage): string {
  const injection = `<script>window.__LSD_REPORT__=${scriptJson(json)};</script>\n`
  const script = shell.indexOf('<script>')
  let page = script < 0 ? injection + shell : shell.slice(0, script) + injection + shell.slice(script)
  const bars = BACK_BAR + (live ? runningStrip(live.waitingFor) : '')
  const open = /<body[^>]*>/.exec(page)
  page =
    open === null
      ? bars + page
      : page.slice(0, open.index + open[0].length) + '\n' + bars + page.slice(open.index + open[0].length)
  const body = page.lastIndexOf('</body>')
  const tail = TAB_TITLE + (live ? liveScript(live) : '')
  return body < 0 ? page + tail : page.slice(0, body) + tail + page.slice(body)
}

interface Message {
  title: string
  message: string
  /** Commands to run, shown as a code block. */
  steps?: { folder: string; commands: string[] }
}

/** The pages shown when there is no report to show. Fixed text only: nothing from the request. */
export const MESSAGES = {
  notFound: { title: 'Report not found', message: 'There is no stored report with that id. It may have been deleted.' },
  noShell: {
    title: 'Report viewer not built',
    message:
      'LSD Studio opens reports in the report UI, which installing it normally builds. That step was skipped or failed. From the lsd-mono checkout, run this, then reload this page:',
    steps: { folder: 'modules/lsd-mono-studio', commands: ['npm run build:viewer'] },
  },
} as const satisfies Record<string, Message>

/** A small page with one of [MESSAGES] and a link back to the list, in light or dark. */
export function messagePage({ title, message, steps }: Message): string {
  const code = steps ? `\n    <pre><code>cd ${steps.folder}\n${steps.commands.join('\n')}</code></pre>` : ''
  return `<!doctype html>
<html lang="en">
  <head>
    <meta charset="utf-8" />
    <meta name="viewport" content="width=device-width, initial-scale=1" />
    <meta name="color-scheme" content="light dark" />
    <title>${title} - LSD Studio</title>
    <style>
      body{font:16px/1.5 system-ui,sans-serif;max-width:40rem;margin:4rem auto;padding:0 1rem;background:#f5f7fa;color:#1f2733}
      a{color:#0b6e7f}
      pre{background:#fff;border:1px solid #d5dbe3;border-radius:8px;padding:0.75rem 1rem;overflow-x:auto}
      @media (prefers-color-scheme: dark){
        body{background:#151b24;color:#eef1f5}
        a{color:#6fd3e3}
        pre{background:#212a36;border-color:#3a4554}
      }
    </style>
  </head>
  <body>
    <h1>${title}</h1>
    <p>${message}</p>${code}
    <p><a href="/">&larr; All reports</a></p>
  </body>
</html>
`
}
