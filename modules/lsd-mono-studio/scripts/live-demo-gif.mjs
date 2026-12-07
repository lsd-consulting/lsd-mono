/**
 * The "Live from your tests" GIF for the LSD Studio README (#204 slice 3).
 *
 * Starts this checkout's LSD Studio on a free port with a throwaway home, opens its report list in
 * headless Chromium, then runs the slow live demo test (`liveDemo`, a JUnit test in the readme
 * source set of lsd-mono-junit-jupiter) with `LSD_MONO_STUDIO_URL` pointing at that Studio. Once the
 * demo's report shows in the list it opens the report page and records screenshots while the demo's
 * calls arrive, until the capture is done. The frames are encoded with the report UI's tour encoder.
 *
 * Usage: node scripts/live-demo-gif.mjs <gradlew> <out.gif> [out-still.png]
 * Not part of build or check: it runs Gradle and takes about half a minute.
 */
import { spawn } from 'node:child_process'
import { mkdtempSync, mkdirSync, rmSync, writeFileSync } from 'node:fs'
import { createServer } from 'node:net'
import { tmpdir } from 'node:os'
import path from 'node:path'
import { fileURLToPath } from 'node:url'
import { encodeTour } from '../../lsd-mono-report-html/ui/scripts/readme/gif.mjs'

const [gradlew, outGif, outStill] = process.argv.slice(2)
if (!gradlew || !outGif) {
  console.error('usage: node scripts/live-demo-gif.mjs <gradlew> <out.gif> [out-still.png]')
  process.exit(1)
}
const studioDir = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..')
const rootDir = path.resolve(studioDir, '../..')

/** 1280 wide, as the plan asks; tall enough for the Running strip and the growing diagram. */
const WIDTH = 1280
const HEIGHT = 1200
/** Milliseconds between screenshots, and so the delay of each frame in the GIF. */
const FRAME_MS = 250
/** Milliseconds the demo waits before each step (`lsd.demo.pauseMs`). */
const PAUSE_MS = 400
/** Frames held on the finished report at the end, and on the list with the Running badge at the start. */
const HOLD_END_MS = 1500
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms))

function freePort() {
  return new Promise((resolve, reject) => {
    const probe = createServer()
    probe.listen(0, '127.0.0.1', () => {
      const { port } = probe.address()
      probe.close(() => resolve(port))
    })
    probe.on('error', reject)
  })
}

async function waitFor(what, check, timeoutMs = 60000) {
  const until = Date.now() + timeoutMs
  while (Date.now() < until) {
    const value = await check().catch(() => undefined)
    if (value) return value
    await sleep(100)
  }
  throw new Error(`timed out waiting for ${what}`)
}

// Build the demo first, so Gradle's start-up is not part of the clip.
await new Promise((resolve, reject) => {
  const build = spawn(gradlew, [':modules:lsd-mono-junit-jupiter:compileReadmeKotlin', '--console=plain'], {
    cwd: rootDir,
    stdio: 'ignore',
  })
  build.on('exit', (code) => (code === 0 ? resolve() : reject(new Error(`building the demo failed (${code})`))))
})

const port = await freePort()
const base = `http://127.0.0.1:${port}`
const home = mkdtempSync(path.join(tmpdir(), 'lsd-live-demo-'))
const studio = spawn(process.execPath, ['--experimental-strip-types', 'src/main.ts', '--port', String(port)], {
  cwd: studioDir,
  env: { ...process.env, HOME: home },
  stdio: ['ignore', 'inherit', 'inherit'],
})
let demo
let browser
try {
  await waitFor('LSD Studio', async () => (await fetch(`${base}/api/reports`)).ok)

  const { chromium } = await import(
    path.join(rootDir, 'modules/lsd-mono-report-html/ui/node_modules/@playwright/test/index.mjs')
  )
  browser = await chromium.launch({ headless: true })
  const context = await browser.newContext({
    viewport: { width: WIDTH, height: HEIGHT },
    deviceScaleFactor: 1,
    colorScheme: 'light',
  })
  const page = await context.newPage()
  await page.goto(`${base}/`, { waitUntil: 'load' })

  const frames = []
  // The live report page reloads itself whenever the capture grows, so a screenshot can land in the
  // middle of a reload. Then the frame before it is shown a little longer instead.
  const snap = async (delay = FRAME_MS) => {
    try {
      await page.evaluate(() => globalThis.scrollTo(0, 0))
      frames.push({ png: await page.screenshot({ type: 'png', caret: 'hide', animations: 'disabled' }), delay })
    } catch (error) {
      if (frames.length === 0) throw error
      frames[frames.length - 1].delay += delay
    }
  }

  // The list, empty, for a moment.
  await snap(800)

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
    },
  )
  let demoLog = ''
  demo.stdout.on('data', (d) => (demoLog += d))
  demo.stderr.on('data', (d) => (demoLog += d))
  const demoExit = new Promise((resolve) => demo.on('exit', resolve))

  // The demo's report appears in the list, marked Running.
  const report = await waitFor('the demo report in the list', async () => {
    const reports = await (await fetch(`${base}/api/reports`)).json()
    return reports[0]
  })
  await page.locator('#reports .running').first().waitFor({ timeout: 15000 })
  for (let t = 0; t < 1200; t += FRAME_MS) await snap()

  await page.goto(`${base}/reports/${encodeURIComponent(report.id)}`, { waitUntil: 'load' })
  await page.locator('#lsd-studio-running').waitFor()

  // Record until the capture is done, then hold on the finished report.
  const live = async () => (await (await fetch(`${base}/api/reports/${report.id}/live`)).json()).live
  while (await live()) await snap()
  // The page reloads once more when the capture is done, and drops the Running strip.
  await page.locator('#lsd-studio-running').waitFor({ state: 'detached', timeout: 15000 })
  await page.locator('.scenario-card').first().waitFor()
  for (let t = 0; t < HOLD_END_MS; t += FRAME_MS) await snap()

  const code = await demoExit
  if (code !== 0) throw new Error(`the demo test failed (${code}):\n${demoLog}`)

  const ms = frames.reduce((n, f) => n + f.delay, 0)
  mkdirSync(path.dirname(path.resolve(outGif)), { recursive: true })
  encodeTour(frames, path.resolve(outGif), WIDTH, HEIGHT)
  if (outStill) writeFileSync(path.resolve(outStill), frames[frames.length - 1].png)
  console.log(`${outGif}: ${frames.length} frames, ${(ms / 1000).toFixed(1)} s`)
} finally {
  await browser?.close()
  if (demo && demo.exitCode === null) demo.kill()
  studio.kill()
  rmSync(home, { recursive: true, force: true })
}
