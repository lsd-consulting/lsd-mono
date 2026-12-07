import { runInNewContext } from 'node:vm'
import { mkdtemp, rm, writeFile } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { pathToFileURL } from 'node:url'
import { JSDOM } from 'jsdom'
import { describe, expect, it } from 'vitest'
import {
  BUNDLED_SHELL,
  checkOverride,
  DEFAULT_SHELL,
  MESSAGES,
  messagePage,
  readShell,
  renderReportPage,
  runningStrip,
  scriptJson,
  viewerShells,
  WAITING_TEXT,
  type LivePage,
} from './viewer.ts'

const SHELL =
  '<html><head><script>x</script></head><body><div id="app"></div><script>const r=window.__LSD_REPORT__??s</script></body></html>'

describe('the report viewer', () => {
  it('puts the report before the shell script, the back link first in the body', () => {
    const page = renderReportPage(SHELL, '{"title":"t"}')
    expect(page.indexOf('window.__LSD_REPORT__={"title":"t"};')).toBeLessThan(page.indexOf('<script>x'))
    expect(page).toMatch(
      /<body>\n<style>[^<]*@media print\{#lsd-studio-back\{display:none\}\}<\/style>\n<a id="lsd-studio-back" href="\/">&larr; All reports<\/a>\n<div id="app">/,
    )
    expect(page.indexOf('document.title=')).toBeGreaterThan(page.indexOf('const r='))
    expect(page).toMatch(/<\/script>\n<\/body>/)
  })

  it('works on a shell with no script or body', () => {
    const page = renderReportPage('<p>', '{}')
    expect(page).toMatch(
      /^<style>[\s\S]*<a id="lsd-studio-back"[^\n]*\n<script>window.__LSD_REPORT__=\{\};<\/script>\n<p>/,
    )
    expect(page).toMatch(/<p><script>document\.title=[^\n]*<\/script>\n$/)
  })

  it('titles the tab after the report, or Untitled report', () => {
    const title = (json: string) => {
      const script = /<script>(document\.title=[^<]*)<\/script>/.exec(renderReportPage(SHELL, json))![1]
      const context = { window: { __LSD_REPORT__: JSON.parse(json) as unknown }, document: { title: '' } }
      runInNewContext(script, context)
      return context.document.title
    }
    expect(title('{"title":"Checkout"}')).toBe('Checkout – LSD Studio')
    expect(title('{"title":"  "}')).toBe('Untitled report – LSD Studio')
    expect(title('{"title":5}')).toBe('Untitled report – LSD Studio')
  })

  it('escapes what could end the script', () => {
    const json = JSON.stringify({ title: '</script><!-- & \u2028\u2029' })
    expect(scriptJson(json)).toBe('{"title":"\\u003c/script\\u003e\\u003c!-- \\u0026 \\u2028\\u2029"}')
    expect(JSON.parse(scriptJson(json))).toEqual(JSON.parse(json))
  })

  it('reads only a built report shell', async () => {
    const dir = await mkdtemp(join(tmpdir(), 'lsd-shell-'))
    try {
      await writeFile(join(dir, 'shell.html'), SHELL)
      await writeFile(join(dir, 'other.html'), '<html></html>')
      expect(await readShell(pathToFileURL(join(dir, 'shell.html')))).toBe(SHELL)
      expect(await readShell(pathToFileURL(join(dir, 'other.html')))).toBeUndefined()
      expect(await readShell(pathToFileURL(join(dir, 'missing.html')))).toBeUndefined()
    } finally {
      await rm(dir, { recursive: true, force: true })
    }
  })

  it('looks for the override, then the bundled viewer, then the report UI build', () => {
    expect(viewerShells()).toEqual([BUNDLED_SHELL, DEFAULT_SHELL])
    expect(BUNDLED_SHELL.href).toMatch(/\/lsd-mono-studio\/viewer\/lsd-report\.html$/)
    expect(DEFAULT_SHELL.href).toMatch(/\/lsd-mono-report-html\/ui\/dist\/lsd-report\.html$/)
    expect(viewerShells('/tmp/mine.html')).toEqual([pathToFileURL('/tmp/mine.html'), BUNDLED_SHELL, DEFAULT_SHELL])
    expect(viewerShells('mine.html')[0]).toEqual(pathToFileURL(join(process.cwd(), 'mine.html')))
  })

  it('warns when the override is missing or not the viewer, and only then', async () => {
    const dir = await mkdtemp(join(tmpdir(), 'lsd-override-'))
    try {
      await writeFile(join(dir, 'shell.html'), SHELL)
      await writeFile(join(dir, 'other.html'), '<html></html>')
      const warnings: string[] = []
      const warn = (line: string) => warnings.push(line)
      await checkOverride(undefined, warn)
      await checkOverride(join(dir, 'shell.html'), warn)
      expect(warnings).toEqual([])
      await checkOverride(join(dir, 'missing.html'), warn)
      await checkOverride(join(dir, 'other.html'), warn)
      expect(warnings).toEqual([
        `LSD Studio: viewer override ${join(dir, 'missing.html')} is missing or not the report viewer; falling back to the bundled viewer or the report UI build.`,
        `LSD Studio: viewer override ${join(dir, 'other.html')} is missing or not the report viewer; falling back to the bundled viewer or the report UI build.`,
      ])
    } finally {
      await rm(dir, { recursive: true, force: true })
    }
  })

  it('has message pages that link back to the list', () => {
    expect(messagePage(MESSAGES.notFound)).toMatch(/<h1>Report not found<\/h1>[\s\S]*<a href="\/">/)
    expect(messagePage(MESSAGES.notFound)).not.toContain('<pre>')
  })

  it('works on phones and in dark mode, and gives the exact build steps', () => {
    const page = messagePage(MESSAGES.noShell)
    expect(page).toContain('<meta name="viewport" content="width=device-width, initial-scale=1" />')
    expect(page).toContain('@media (prefers-color-scheme: dark)')
    expect(page).toContain('<pre><code>cd modules/lsd-mono-studio\nnpm run build:viewer</code></pre>')
  })
})

describe('a live report page', () => {
  const URL_PATH = '/api/reports/r1/live'
  const SCROLL = `lsd-live-scroll:${URL_PATH}`
  const NEWEST = `lsd-live-new:${URL_PATH}`
  const live: LivePage = { id: 'r1', revision: 4, newest: { scenarioId: 'pays', messageId: 'm2' } }
  const arrow = (scenarioId: string, messageId: string) => JSON.stringify({ scenarioId, messageId })

  it('says Running under the back bar, with fixed words, and no strip or script once it is done', () => {
    const page = renderReportPage(SHELL, '{"title":"t"}', live)
    expect(page.indexOf('id="lsd-studio-back"')).toBeLessThan(page.indexOf('id="lsd-studio-running"'))
    expect(page.indexOf('id="lsd-studio-running"')).toBeLessThan(page.indexOf('<div id="app">'))
    expect(page).toMatch(
      /<div id="lsd-studio-running" role="status">[^]*<strong>Running<\/strong>[^]*not a warning\.<\/div>/,
    )
    const done = renderReportPage(SHELL, '{"title":"t"}')
    expect(done).not.toContain('lsd-studio-running')
    expect(done).not.toContain('lsd-live')
  })

  it('adds the waiting hint only while the capture has nothing to show', () => {
    expect(runningStrip()).not.toContain('class="waiting"')
    expect(runningStrip('scenario')).toContain(`<span class="waiting">${WAITING_TEXT.scenario}</span>`)
    expect(runningStrip('reply')).toContain(`<span class="waiting">${WAITING_TEXT.reply}</span>`)
    expect(WAITING_TEXT.reply).toMatch(/first reply.*once it is answered/)
    expect(renderReportPage(SHELL, '{}', { ...live, waitingFor: 'reply' })).toContain(WAITING_TEXT.reply)
  })

  it('pulses the dot only when the reader has not asked for less motion, and prints without the strip', () => {
    const css = /<style>#lsd-studio-running[^]*?<\/style>/.exec(runningStrip())![0]
    const motion = /@media \(prefers-reduced-motion:no-preference\)\{[^]*?\}\}/.exec(css)![0]
    expect(motion).toContain('animation:lsd-studio-pulse')
    expect(css.replace(motion, '')).not.toContain('animation:')
    expect(css).toContain('@media print{#lsd-studio-running{display:none}}')
  })

  it('passes the page its poll address, revision, interval and newest arrow, safely', () => {
    const page = renderReportPage(SHELL, '{}', live)
    expect(page).toContain(
      '{"url":"/api/reports/r1/live","revision":4,"every":1000,"newest":{"scenarioId":"pays","messageId":"m2"}}',
    )
    const hostile = renderReportPage(SHELL, '{}', {
      id: 'r1',
      revision: 1,
      newest: { scenarioId: '</script>', messageId: '&' },
    })
    expect(hostile).toContain('"scenarioId":"\\u003c/script\\u003e","messageId":"\\u0026"')
    expect(renderReportPage(SHELL, '{}', { id: 'r1', revision: 1 })).not.toContain('"newest"')
  })

  /** Runs the page's live script as a browser would, with the page's timers, storage and fetch in the test's hands. */
  function open(
    state: LivePage,
    options: {
      stored?: Record<string, string>
      answers?: (object | null | Error)[]
      escape?: ((v: string) => string) | null
      /** Storage that throws: on every call (cookies and site data blocked), or only on removal. */
      blocked?: boolean | 'removal'
    } = {},
  ) {
    const html = renderReportPage(SHELL, '{}', state)
    const script = /<script>(\(function\(s\)[^]*?)<\/script>/.exec(html)![1]
    const dom = new JSDOM('<!doctype html><html><head></head><body></body></html>')
    const storage = new Map(Object.entries(options.stored ?? {}))
    const timers: { run: () => void; ms: number }[] = []
    const answers = [...(options.answers ?? [])]
    const scrolled: number[][] = []
    const listeners: Record<string, () => void> = {}
    let reloads = 0
    const blocked = (): never => {
      throw new Error('The operation is insecure.')
    }
    const fetched: string[] = []
    const escape = options.escape === undefined ? (v: string) => `ESC(${v})` : options.escape
    runInNewContext(script, {
      document: dom.window.document,
      ...(escape && { CSS: { escape } }),
      sessionStorage: {
        getItem: (key: string) => (options.blocked === true ? blocked() : (storage.get(key) ?? null)),
        setItem: (key: string, value: string) => (options.blocked === true ? blocked() : storage.set(key, value)),
        removeItem: (key: string) => (options.blocked ? blocked() : storage.delete(key)),
      },
      location: { reload: () => reloads++ },
      scrollY: 240,
      scrollTo: (...to: number[]) => scrolled.push(to),
      addEventListener: (type: string, run: () => void) => (listeners[type] = run),
      setTimeout: (run: () => void, ms: number) => timers.push({ run, ms }),
      fetch: (url: string) => {
        fetched.push(url)
        const answer = answers.shift()
        if (answer instanceof Error) return Promise.reject(answer)
        return Promise.resolve({ ok: answer !== null, json: () => Promise.resolve(answer) })
      },
    })
    const poll = async () => {
      timers.shift()!.run()
      await new Promise((resolve) => setImmediate(resolve))
    }
    return { dom, storage, timers, scrolled, listeners, fetched, poll, reloads: () => reloads }
  }

  const styles = (page: ReturnType<typeof open>) => [...page.dom.window.document.head.querySelectorAll('style')]

  it('polls at the interval and goes on while the revision stands and the capture is live', async () => {
    const page = open(live, {
      answers: [
        { revision: 4, live: true },
        { revision: 4, live: true },
      ],
    })
    expect(page.timers.map((timer) => timer.ms)).toEqual([1000])
    await page.poll()
    await page.poll()
    expect(page.fetched).toEqual([URL_PATH, URL_PATH])
    expect(page.timers.map((timer) => timer.ms)).toEqual([1000])
    expect(page.reloads()).toBe(0)
    expect([...page.storage.keys()]).toEqual([])
  })

  it('stops polling when the capture is done or the server no longer knows it, and tries again when it cannot be reached', async () => {
    const done = open(live, { answers: [{ revision: 4, live: false }] })
    await done.poll()
    expect(done.timers).toEqual([])
    const gone = open(live, { answers: [null] })
    await gone.poll()
    expect(gone.timers).toEqual([])
    const down = open(live, { answers: [new Error('down'), { revision: 4, live: true }] })
    await down.poll()
    expect(down.timers.map((timer) => timer.ms)).toEqual([1000])
    await down.poll()
    expect(down.timers.map((timer) => timer.ms)).toEqual([1000])
    expect(down.reloads()).toBe(0)
  })

  it('on a new revision keeps the scroll place, hands the newest arrow to the next page, and reloads', async () => {
    const newest = { scenarioId: 'pays', messageId: 'm3' }
    const page = open(live, { answers: [{ revision: 5, live: true, newest }] })
    await page.poll()
    expect(page.storage.get(SCROLL)).toBe('240')
    expect(page.storage.get(NEWEST)).toBe(JSON.stringify(newest))
    expect(page.reloads()).toBe(1)
  })

  it('reloads without marking an arrow when the revision is not about a new one', async () => {
    const same = open(live, { answers: [{ revision: 5, live: true, newest: live.newest }] })
    await same.poll()
    expect([...same.storage.keys()]).toEqual([SCROLL])
    expect(same.reloads()).toBe(1)
    const none = open({ id: 'r1', revision: 1 }, { answers: [{ revision: 2, live: true }] })
    await none.poll()
    expect([...none.storage.keys()]).toEqual([SCROLL])
    const first = open({ id: 'r1', revision: 1 }, { answers: [{ revision: 2, live: true, newest: live.newest }] })
    await first.poll()
    expect(first.storage.get(NEWEST)).toBe(JSON.stringify(live.newest))
    // The same arrow with its keys in another order is the same arrow.
    const reordered = { messageId: 'm2', scenarioId: 'pays' }
    const again = open(live, { answers: [{ revision: 5, live: true, newest: reordered }] })
    await again.poll()
    expect([...again.storage.keys()]).toEqual([SCROLL])
    // The same message id in another scenario is another arrow (a run goes on from A's m1 to B's m1).
    const other = open(
      { id: 'r1', revision: 4, newest: { scenarioId: 'A', messageId: 'm1' } },
      { answers: [{ revision: 5, live: true, newest: { scenarioId: 'B', messageId: 'm1' } }] },
    )
    await other.poll()
    expect(other.storage.get(NEWEST)).toBe(arrow('B', 'm1'))
  })

  it('keeps no mark for the last reload, which has no script to show it', async () => {
    const newest = { scenarioId: 'pays', messageId: 'm3' }
    const page = open(live, { answers: [{ revision: 5, live: false, newest }] })
    await page.poll()
    expect([...page.storage.keys()]).toEqual([SCROLL])
    expect(page.reloads()).toBe(1)
  })

  it('goes on polling, and reloads, when the browser will not let it use storage', async () => {
    const page = open(live, {
      blocked: true,
      answers: [
        { revision: 4, live: true },
        { revision: 5, live: true, newest: { scenarioId: 'pays', messageId: 'm3' } },
      ],
    })
    expect(page.timers.map((timer) => timer.ms)).toEqual([1000])
    await page.poll()
    expect(page.timers.map((timer) => timer.ms)).toEqual([1000])
    await page.poll()
    expect(page.reloads()).toBe(1)
    const stored = open(live, { blocked: true, stored: { [SCROLL]: '240', [NEWEST]: arrow('pays', 'm2') } })
    expect(stored.listeners.load).toBeUndefined()
    expect(stored.timers.map((timer) => timer.ms)).toEqual([1000])
    expect(styles(stored)).toEqual([])
    // Storage that reads but will not remove (a get that worked, a remove that throws): the page still
    // gives back the scroll place, marks the arrow and goes on polling.
    const stuck = open(live, { blocked: 'removal', stored: { [SCROLL]: '240', [NEWEST]: arrow('pays', 'm2') } })
    stuck.listeners.load()
    expect(stuck.scrolled).toEqual([[0, 240]])
    expect(styles(stuck)).toHaveLength(1)
    expect(stuck.timers.map((timer) => timer.ms)).toEqual([3000, 1000])
  })

  it('gives the scroll place back once the reloaded page has loaded', () => {
    const page = open(live, { stored: { [SCROLL]: '240' } })
    expect(page.storage.has(SCROLL)).toBe(false)
    expect(page.scrolled).toEqual([])
    page.listeners.load()
    expect(page.scrolled).toEqual([[0, 240]])
  })

  it('marks the newest arrow after the reload, and takes the mark off after a moment', () => {
    const page = open(live, { stored: { [NEWEST]: arrow('pays', 'm2') } })
    expect(page.storage.has(NEWEST)).toBe(false)
    const [style] = styles(page)
    const css = style.textContent
    // Both names go through CSS.escape; Find's matches are left to Find; no scrolling is done for it.
    expect(css).toContain('[id="ESC(card-pays)"] g.message[data-message-id="ESC(m2)"]:not(.search-hit) .msg-path')
    expect(page.scrolled).toEqual([])
    expect(page.timers.map((timer) => timer.ms)).toEqual([3000, 1000])
    page.timers[0].run()
    expect(styles(page)).toEqual([])
  })

  it('fades the mark for most readers and holds it still for those who asked for reduced motion', () => {
    const css = styles(open(live, { stored: { [NEWEST]: arrow('pays', 'm2') } }))[0].textContent
    const motion = /@media \(prefers-reduced-motion:no-preference\)\{[^]*?\}\}/.exec(css)![0]
    const still = /@media \(prefers-reduced-motion:reduce\)\{[^]*?\}\}/.exec(css)![0]
    expect(motion).toContain('animation:lsd-live-new 2.4s')
    expect(still).not.toContain('animation')
    expect(still).toContain('stroke-width:4;filter:drop-shadow')
    expect(css.replace(motion, '').replace(still, '')).not.toContain('animation:')
    expect(css).toMatch(/@keyframes lsd-live-new\{from\{stroke-width:4;filter:[^}]*\}to\{stroke-width:2;/)
  })

  it('matches the newest arrow of its scenario only, and not one Find has matched', () => {
    const page = open(live, { stored: { [NEWEST]: arrow('pays', 'm2') }, escape: (v) => v })
    const document = page.dom.window.document
    document.body.innerHTML =
      '<div id="card-pays"><svg>' +
      '<g class="message" data-message-id="m1"><line class="msg-path"/></g>' +
      '<g class="message has-data" data-message-id="m2" id="hit"><line class="msg-path"/></g>' +
      '<g class="message search-hit" data-message-id="m2" id="found"><line class="msg-path"/></g></svg></div>' +
      '<div id="card-other"><svg><g class="message" data-message-id="m2"><line class="msg-path"/></g></svg></div>'
    const selector = /@media \(prefers-reduced-motion:no-preference\)\{([^{]*)\{animation/.exec(
      styles(page)[0].textContent,
    )![1]
    const found = [...document.querySelectorAll(selector)].map((line) => line.parentElement?.id)
    expect(found).toEqual(['hit'])
  })

  it('leaves the page alone when the stored arrow is unreadable or the browser cannot escape selectors', () => {
    for (const damaged of ['{not json', 'null']) {
      expect(styles(open(live, { stored: { [NEWEST]: damaged } })), damaged).toEqual([])
    }
    const old = open(live, { stored: { [NEWEST]: arrow('pays', 'm2') }, escape: null })
    expect(styles(old)).toEqual([])
    expect(old.storage.has(NEWEST)).toBe(false)
  })
})
