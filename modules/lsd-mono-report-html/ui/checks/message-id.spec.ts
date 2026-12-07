import { expect, test, type Page } from '@playwright/test'
import { openFixture } from './ux-helpers'

// Every arrow in the diagram carries its message's id on its own <g> (rows.ts), so a click on the
// drawing itself (not only on the button laid over it) finds the message, and LSD Studio's live page
// can mark the newest arrow with a style rule alone. These run against the real rendered report.

/**
 * What LSD Studio's live page marks an arrow with (modules/lsd-mono-studio/src/viewer.ts, liveScript):
 * a rule for the scenario's card, the arrow by message id, not one Find has matched, and its line.
 * This builds the same selector in the page and says which lines it finds for each arrow drawn, or
 * for [only]. Keep the two in step.
 */
const studioMarks = (page: Page, scenarioId: string, only?: string) =>
  page.evaluate(
    ({ scenario, one }) => {
      const card = `[id="${CSS.escape(`card-${scenario}`)}"]`
      const rule = (id: string) => `${card} g.message[data-message-id="${CSS.escape(id)}"]:not(.search-hit) .msg-path`
      const ids =
        one === null
          ? [...document.querySelectorAll(`${card} g.message`)].map(
              (arrow) => arrow.getAttribute('data-message-id') ?? '',
            )
          : [one]
      return ids.map((id) => {
        const lines = [...document.querySelectorAll(rule(id))]
        return {
          id,
          count: lines.length,
          ownLine: lines[0]?.parentElement?.getAttribute('data-message-id') === id,
          tag: lines[0]?.tagName ?? '',
        }
      })
    },
    { scenario: scenarioId, one: only ?? null },
  )

test('each arrow names its message, and the rule Studio marks the newest arrow with finds exactly its line', async ({
  page,
}) => {
  await openFixture(page, 'dark')
  const arrows = await studioMarks(page, 'ux')
  expect(arrows.length).toBeGreaterThan(3)
  for (const arrow of arrows) {
    expect(arrow.id, 'every drawn arrow has a message id').not.toBe('')
    expect(arrow, arrow.id).toMatchObject({ count: 1, ownLine: true })
    // A line between lanes, a path for an arrow to self or a short one.
    expect(['line', 'path']).toContain(arrow.tag)
  }
  expect(new Set(arrows.map((arrow) => arrow.id)).size).toBe(arrows.length)
})

test('an arrow the diagram Find has matched is left to Find: the Studio rule skips it', async ({ page }) => {
  await openFixture(page, 'dark')
  expect((await studioMarks(page, 'ux', 'm0'))[0].count).toBe(1)
  await page.locator('[data-diagram-find]').click()
  await page.keyboard.type('place order')
  const hit = page.locator('#card-ux g.message.search-hit')
  await expect(hit).toHaveCount(1)
  await expect(hit).toHaveAttribute('data-message-id', 'm0')
  expect((await studioMarks(page, 'ux', 'm0'))[0].count).toBe(0)
  expect((await studioMarks(page, 'ux', 'm1'))[0].count).toBe(1)
})

test('a click on an arrow\u2019s drawn label opens that message in the inspector', async ({ page }) => {
  await openFixture(page, 'dark')
  await expect(page.locator('#inspector')).toBeHidden()
  // The label is SVG text, under the button laid over the arrow; dispatch the click on it directly.
  await page.locator('#card-ux g.message[data-message-id="m1"] .msg-label').dispatchEvent('click')
  await expect(page.locator('#inspector')).toBeVisible()
  await expect(page.locator('#inspector-title')).toHaveText('insert 1')
})
