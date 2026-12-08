/**
 * The "Live from your tests" GIF for the LSD Studio README (#204 slice 3).
 *
 * Starts this checkout's LSD Studio on a free port with a throwaway home, opens its report list in
 * headless Chromium, then runs the slow live demo test (`liveDemo`, a JUnit test in the readme
 * source set of lsd-mono-junit-jupiter) with `LSD_MONO_STUDIO_URL` pointing at that Studio. It
 * records the list with the demo's report marked Running, then the report page while the demo's
 * calls arrive, until the capture is done. The frames are encoded with the report UI's tour encoder.
 *
 * Frames are taken every FRAME_MS of wall-clock time, so the clip's length does not depend on how
 * fast screenshots are. The clip's own clock stops while Gradle starts (nothing to see yet), and the
 * clip ends at CLIP_MS. The demo is compiled by the `liveDemoGif` task before this script runs, so
 * a compile error shows in Gradle's output; run the script by hand only after
 * `./gradlew :modules:lsd-mono-junit-jupiter:compileReadmeKotlin`.
 *
 * Usage: node scripts/live-demo-gif.mjs <gradlew> <out.gif> [out-still.png]
 * Not part of build or check: it runs Gradle and takes about half a minute.
 */
import { spawn } from 'node:child_process'
import { mkdtempSync, mkdirSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import path from 'node:path'
import { fileURLToPath } from 'node:url'
import pngjs from '../../lsd-mono-report-html/ui/node_modules/pngjs/lib/png.js'
import { encodeTour } from '../../lsd-mono-report-html/ui/scripts/readme/gif.mjs'

const { PNG } = pngjs

const [gradlew, outGif, outStill] = process.argv.slice(2)
if (!gradlew || !outGif) {
  console.error('usage: node scripts/live-demo-gif.mjs <gradlew> <out.gif> [out-still.png]')
  process.exit(1)
}
const studioDir = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..')
const rootDir = path.resolve(studioDir, '../..')

/** 1280 wide, as the plan asks. Tall enough for the Running strip and the whole 13-message diagram. */
const WIDTH = 1280
const HEIGHT = 1500
/** Milliseconds between screenshots, on the wall clock, and so the delay of each frame in the GIF. */
const FRAME_MS = 250
/**
 * Milliseconds the demo waits before each step (`lsd.demo.pauseMs`). Longer than Studio's 1000 ms
 * live poll, so each reload of the report page adds one step and every arrow is seen.
 */
const PAUSE_MS = 1300
/** How long the empty list is on screen at the start. */
const EMPTY_LIST_MS = 1000
/** How long the list, with the Running badge, stays on screen before the report page opens. */
const BADGE_LIST_MS = 1500
/** How long the finished report stays on screen at the end, at least. */
const HOLD_END_MS = 2000
/**
 * The clip's total length. The demo's steps are paced by sleeps and Studio's live page reloads on a
 * 1000 ms poll, so the moment the finished report shows moves by up to a second between runs. The
 * final hold is stretched so that every clip ends at this length.
 */
const CLIP_MS = 14000
/** The title of the demo's report, to pick it out of the list. */
const REPORT_TITLE = 'Checkout service tests'

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms))

async function waitFor(what, check, timeoutMs = 90000) {
  const until = Date.now() + timeoutMs
  while (Date.now() < until) {
    const value = await check().catch(() => undefined)
    if (value) return value
    await sleep(100)
  }
  throw new Error(`timed out waiting for ${what}`)
}

/** Collects a child's output, so a failure can show it. */
function collect(child) {
  let out = ''
  child.stdout?.on('data', (d) => (out += d))
  child.stderr?.on('data', (d) => (out += d))
  return () => out
}

/** Stops a process and everything it started (Gradle starts a test JVM), and waits for it to end. */
async function stopTree(child) {
  if (!child || child.exitCode !== null || child.signalCode !== null) return
  const ended = new Promise((resolve) => child.once('exit', resolve))
  const signal = (sig) => {
    try {
      process.kill(-child.pid, sig)
    } catch {
      child.kill(sig)
    }
  }
  signal('SIGTERM')
  await Promise.race([ended, sleep(5000)])
  if (child.exitCode === null && child.signalCode === null) {
    signal('SIGKILL')
    await Promise.race([ended, sleep(2000)])
  }
}

const home = mkdtempSync(path.join(tmpdir(), 'lsd-live-demo-'))
// `--port 0`: Studio picks a free port and prints it, so nothing else can take it in between.
const studio = spawn(process.execPath, ['--experimental-strip-types', 'src/main.ts', '--port', '0'], {
  cwd: studioDir,
  env: { ...process.env, HOME: home },
  stdio: ['ignore', 'pipe', 'inherit'],
  detached: true,
})
const studioLog = collect(studio)
let demo
let browser
try {
  const port = await waitFor('LSD Studio to say which port it listens on', async () => {
    const match = /LSD Studio on http:\/\/127\.0\.0\.1:(\d+)/.exec(studioLog())
    return match ? Number(match[1]) : undefined
  })
  const base = `http://127.0.0.1:${port}`
  await waitFor('LSD Studio', async () => (await fetch(`${base}/api/reports`)).ok)

  const { chromium } = await import(
    path.join(rootDir, 'modules/lsd-mono-report-html/ui/node_modules/@playwright/test/index.mjs')
  )
  // Both tabs stay live: Chromium otherwise throttles timers in a tab that is not in front, and the
  // report page, opened in a second tab, would poll late.
  browser = await chromium.launch({
    headless: true,
    args: [
      '--disable-background-timer-throttling',
      '--disable-renderer-backgrounding',
      '--disable-backgrounding-occluded-windows',
    ],
  })
  const context = await browser.newContext({
    viewport: { width: WIDTH, height: HEIGHT },
    deviceScaleFactor: 1,
    colorScheme: 'light',
  })
  let page = await context.newPage()
  await page.goto(`${base}/`, { waitUntil: 'load' })

  // Frames sit on a fixed grid of FRAME_MS on the clip's own clock, which pauses once, between the
  // empty list and the list with the Running badge, while Gradle starts and the demo's report
  // appears. The report page opens in a second tab during the badge segment, so that costs no clip
  // time and the clock does not pause for it. A frame is stamped with its grid slot, not with the moment the
  // screenshot finished, so a slow screenshot does not stretch or squeeze the clip. If a screenshot
  // (or a failed one, during a live reload) takes longer than a slot, the slots it overran are
  // skipped and the frame before lasts longer.
  const frames = []
  let clock = 0
  let segmentStart = 0
  const clipNow = () => clock + (Date.now() - segmentStart)
  let nextAt = 0
  // The report page reloads itself whenever the capture grows. A screenshot can catch the new page
  // before its diagram is drawn: the header and sidebar are there, the diagram is blank. Such a frame
  // is dropped, and the frame before it lasts longer.
  let onReportPage = false
  const diagramBlank = (png) => {
    const image = PNG.sync.read(png)
    let ink = 0
    // The diagram area, as fractions of the 1280x1500 frame: y 700-1400, x 300-1200.
    const top = Math.round(image.height * (700 / 1500))
    const bottom = Math.round(image.height * (1400 / 1500))
    const left = Math.round(image.width * (300 / 1280))
    const right = Math.round(image.width * (1200 / 1280))
    for (let y = top; y < bottom; y++) {
      for (let x = left; x < right; x++) {
        const i = (y * image.width + x) * 4
        if (image.data[i] < 100 && image.data[i + 1] < 100 && image.data[i + 2] < 100) ink++
      }
    }
    return ink === 0
  }
  const takeFrame = async (slot) => {
    try {
      const png = await page.screenshot({ type: 'png', caret: 'hide', animations: 'disabled', timeout: 400 })
      if (onReportPage && diagramBlank(png)) return
      frames.push({ png, at: slot })
    } catch (error) {
      if (frames.length === 0) throw error
    }
  }
  /** Records a frame every FRAME_MS of wall-clock time until [until] (ms on the clip clock). */
  const recordUntil = async (until) => {
    while (nextAt < until) {
      const wait = nextAt - clipNow()
      if (wait > 0) await sleep(wait)
      await takeFrame(nextAt)
      nextAt += FRAME_MS
      while (nextAt + FRAME_MS <= clipNow() && nextAt + FRAME_MS < until) nextAt += FRAME_MS
    }
  }
  /** The clip's segments: a new one starts after a gap that is not recorded. */
  const resume = () => {
    segmentStart = Date.now()
  }
  const pauseClock = () => {
    clock = nextAt
  }

  // 1. The list, empty, for a fixed time.
  resume()
  await recordUntil(EMPTY_LIST_MS)
  pauseClock()

  // Start the demo. liveDemoGif has compiled it; Gradle's own start-up is the gap left out of the clip.
  demo = spawn(
    gradlew,
    [
      ':modules:lsd-mono-junit-jupiter:liveDemo',
      '--tests',
      '*.LiveDemoTest.pays',
      `-Plsd.demo.pauseMs=${PAUSE_MS}`,
      '--console=plain',
    ],
    {
      cwd: rootDir,
      env: { ...process.env, LSD_MONO_STUDIO_URL: `ws://127.0.0.1:${port}/ws/captures` },
      stdio: ['ignore', 'pipe', 'pipe'],
      detached: true,
    },
  )
  const demoLog = collect(demo)
  const demoExit = new Promise((resolve) => demo.on('exit', resolve))

  // 2. The list with the demo's report, marked Running, for a fixed time.
  const report = await waitFor("the demo's report in the list", async () => {
    const reports = await (await fetch(`${base}/api/reports`)).json()
    return reports.find((r) => r.title === REPORT_TITLE)
  })
  // The list refreshes itself every 3 s, so reload it to show the new report, marked Running, now.
  await page.reload({ waitUntil: 'load' })
  await page.locator('#reports .running').first().waitFor({ timeout: 15000 })
  resume()
  const badgeStart = clock
  // 3. The report page is opened in a second tab while the list is recorded, so opening it does not
  // take time out of the clip. The viewport is tall enough for the whole diagram.
  const reportPage = await context.newPage()
  const reportReady = reportPage
    .goto(`${base}/reports/${encodeURIComponent(report.id)}`, { waitUntil: 'load' })
    .then(() => reportPage.locator('#lsd-studio-running').waitFor())
  await recordUntil(badgeStart + BADGE_LIST_MS)
  await reportReady
  page = reportPage
  onReportPage = true

  // Record until the capture is done and the page has dropped the Running strip, then hold.
  const live = async () => (await (await fetch(`${base}/api/reports/${report.id}/live`)).json()).live
  while (await live()) await recordUntil(nextAt + FRAME_MS)
  // Keep recording while the page reloads into its finished state, so there is no gap in the clip.
  const strip = page.locator('#lsd-studio-running')
  const card = page.locator('.scenario-card').first()
  const shown = async (locator, state) =>
    state === 'detached' ? (await locator.count()) === 0 : await locator.isVisible()
  const deadline = Date.now() + 15000
  while (!(await shown(strip, 'detached')) || !(await shown(card, 'visible'))) {
    if (Date.now() > deadline) throw new Error('timed out waiting for the finished report')
    await recordUntil(nextAt + FRAME_MS)
  }
  const doneAt = nextAt
  await recordUntil(Math.max(doneAt + HOLD_END_MS, CLIP_MS))

  const code = await demoExit
  if (code !== 0) throw new Error(`the demo test failed (${code}):\n${demoLog()}`)

  // Each frame lasts until the next one is due; the last one gets one frame's time.
  const timed = frames.map((frame, i) => ({
    png: frame.png,
    delay: Math.max(20, (frames[i + 1]?.at ?? frame.at + FRAME_MS) - frame.at),
  }))
  const ms = timed.reduce((n, f) => n + f.delay, 0)
  mkdirSync(path.dirname(path.resolve(outGif)), { recursive: true })
  encodeTour(timed, path.resolve(outGif), WIDTH, HEIGHT)
  if (outStill) writeFileSync(path.resolve(outStill), frames[frames.length - 1].png)
  console.log(`${outGif}: ${frames.length} frames, ${(ms / 1000).toFixed(1)} s`)
} finally {
  await browser?.close()
  await stopTree(demo)
  await stopTree(studio)
  rmSync(home, { recursive: true, force: true })
}
