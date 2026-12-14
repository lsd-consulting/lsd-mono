import { escapeAttr, escapeHtml } from '../lib/escape'
import { statusGlyph } from '../lib/format'

/** A status dot in the sidebar, with its glyph inside so the status is not colour alone (#158). */
export function statusDotHtml(s: string): string {
  return `<span class="dot ${escapeAttr(s)}" aria-hidden="true">${escapeHtml(statusGlyph(s))}</span>`
}

/**
 * One segment of the status bar, labelled with its glyph and count like the chips (#158). The bar
 * stays aria-hidden: the chips and sidebar title already give the counts in words.
 */
export function histSegmentHtml(cls: string, status: string, count: number, width: number): string {
  const label = count ? `<span class="hist-label">${escapeHtml(statusGlyph(status))} ${count}</span>` : ''
  return `<span class="${escapeAttr(cls)}" style="width:${width}%">${label}</span>`
}
