---
version: alpha
name: LSD report UI
description: Design reference for the HTML report UI in modules/lsd-mono-report-html/ui, taken from its styles and code.
---

# LSD report UI design

This describes how the report UI looks and behaves today. The values come from
`modules/lsd-mono-report-html/ui/src/styles/` (mainly `tokens.css`) and the TypeScript beside it.
When this file and the code disagree, the code is right, and this file should be updated with it.
Paths below are relative to `modules/lsd-mono-report-html/ui/src/`.

## Overview

The report is a self-contained page that developers open to read sequence and component diagrams
captured from their tests. It is dense and quiet: neutral blue-grey surfaces, one teal accent, and
status colours that always come with a glyph or a shape. It works offline, in dark, light and high
contrast themes, on phones, and on paper.

## Colors

Colours are OKLCH custom properties. Dark is the default (`:root`); `[data-theme="light"]` and
`[data-theme="contrast"]` override it. Auto follows the OS, and `prefers-contrast: more` picks high
contrast.

```yaml
colors:
  dark:
    bg: "oklch(0.16 0.02 250)"
    bg-elevated: "oklch(0.2 0.025 250)"
    surface: "oklch(0.23 0.028 250)"
    surface-2: "oklch(0.27 0.03 250)"
    border: "oklch(0.35 0.03 250 / 0.7)"
    border-strong: "oklch(0.45 0.04 250)"
    text: "oklch(0.95 0.01 250)"
    text-muted: "oklch(0.72 0.02 250)"
    text-faint: "oklch(0.68 0.02 250)"
    accent: "oklch(0.75 0.13 200)"
    accent-strong: "oklch(0.82 0.14 200)"
    success: "oklch(0.72 0.17 150)"
    warn: "oklch(0.82 0.14 85)"
    error: "oklch(0.74 0.17 25)"
    diagram-neutral: "#94a3b8"
    diagram-arrow: "#34d399"
  light:
    bg: "oklch(0.97 0.01 250)"
    bg-elevated: "#ffffff"
    surface: "#ffffff"
    surface-2: "oklch(0.96 0.01 250)"
    border: "oklch(0.88 0.015 250)"
    border-strong: "oklch(0.78 0.02 250)"
    text: "oklch(0.22 0.03 250)"
    text-muted: "oklch(0.42 0.025 250)"
    text-faint: "oklch(0.46 0.02 250)"
    accent: "oklch(0.52 0.11 200)"
    accent-strong: "oklch(0.42 0.1 200)"
    success: "oklch(0.46 0.13 150)"
    warn: "oklch(0.48 0.12 80)"
    error: "oklch(0.48 0.17 25)"
    diagram-neutral: "#64748b"
    diagram-arrow: "#047857"
  contrast:
    bg: "#ffffff"
    surface: "#ffffff"
    surface-2: "#ffffff"
    border: "#000000"
    text: "#000000"
    text-muted: "#000000"
    text-faint: "#1a1a1a"
    accent: "#000000"
    success: "#064e3b"
    warn: "#78350f"
    error: "#7f1d1d"
    diagram-neutral: "#000000"
    diagram-arrow: "#000000"
  print:
    bg: "#ffffff"
    surface: "#ffffff"
    border: "#000000"
    text: "#000000"
    text-muted: "#111111"
    text-faint: "#222222"
    accent: "#000000"
    success: "#064e3b"
    warn: "#78350f"
    error: "#7f1d1d"
```

Roles:

- **Background and surfaces:** `--bg` is the page, `--bg-elevated` the top bar and sidebar,
  `--surface` cards and the diagram, `--surface-2` inner cards and neutral badges.
- **Text:** `--text` for body and headings, `--text-muted` for secondary text and message labels,
  `--text-faint` for small captions, durations and section labels.
- **Accent:** links, focus rings, selected tabs, hover and selection. Links and small accent text use
  `--accent-strong`.
- **Status:** `success`, `warn` and `error` colour dots, chips, badges and the scenario card's left
  border. **Skipped** and **aborted** are neutral (`--text-faint` and `--text-muted` for dots,
  `--surface-2` with `--text-muted` for badges), so a scenario that did not run never reads as a pass
  or a failure.
- **Soft variants:** `--accent-soft`, `--success-soft`, `--warn-soft` and `--error-soft` are the same
  hue at 12–16% alpha, used as fills behind status text. `--note-bg` is an opaque mix of `--warn`
  into `--surface`.

Contrast minimums: 4.5:1 for text, 3:1 for UI parts and meaningful graphics. The approved pairings in
`styles/tokens.css` record, for example, light accent 5.1:1 on `--surface` and 4.7:1 on `--bg`, dark
accent 9.2:1 on `--bg`, and light `--diagram-neutral` 4.8:1 on white. Use a colour only on the
backgrounds listed there. Status is never shown by colour alone: dots, chips and the status bar carry
✓ (success), ! (warn), ✕ (error), » (skipped) and ■ (aborted).

**High contrast** turns everything black on white with thick borders, and tells statuses apart by
shape and border style: chips and badges are solid (success), dashed (warn, aborted), double (error)
or dotted (skipped); dots are a filled circle, a square, an outlined square, a dotted ring or a dashed
ring.

**Forced colours** (Windows contrast themes) use system colours: `CanvasText` for arrows and
participant outlines, `Canvas` for fills, `Highlight` for the selected tab, `Mark`/`MarkText` for
`<mark>`. Keyboard focus gets `2px solid Highlight` inside the control. An error arrow loses its red
and is drawn heavier (3.5) with its ✕ kept.

**Print** always uses the light palette above, whatever the screen theme, with no shadows.

### Diagram palette

- One accent plus neutrals. A participant or message with its own producer colour (`--pc`) uses it,
  darkened by mixing in black (`--ink-black`: 0% dark, 35% light, 45% contrast) so a pale colour keeps
  3:1 against the diagram.
- With no producer colour: participant outlines and reply arrows use `--diagram-neutral`, call arrows
  `--diagram-arrow`, and activation bars `--accent`. An uncoloured message with an error status uses
  `--error`.
- Participant kinds differ by shape: a rounded rectangle (component), a stick figure (actor), an
  upright cylinder (database), a cylinder on its side (queue), a circle (entity), and a circle with a
  bar on its left (boundary).
- Message kinds differ by line and tip: a call is solid with a filled tip; a reply is long-dashed
  (`5 4`) with a filled tip; an async message is dotted (`2 4`) with a larger open chevron; a lost
  message ends in an ✕; a bi-directional message is heavier (2.2) with tips at both ends.
- Stroke weights: lifelines 1.5, dashed `3 5` (visual guide; no contrast minimum); participant outlines 2; message arrows 2; activation
  bars 1; notes 1 (1.6 on the right); section bands 1; delay lines 1.5; component edges 1.8 (async
  edges dashed `6 4`), with a 14-wide invisible hit stroke; edge count badges 1.2.

## Typography

```yaml
typography:
  body:
    fontFamily: Inter
    fontSize: 15px
    lineHeight: 1.5
  hero-title:
    fontFamily: Inter
    fontSize: clamp(1.4rem, 3vw, 1.9rem)
  scenario-title:
    fontFamily: Inter
    fontSize: 1.05rem
  ui-control:
    fontFamily: Inter
    fontSize: 12px
    fontWeight: 600
  caption:
    fontFamily: Inter
    fontSize: 11px
  participant-label:
    fontFamily: Inter
    fontSize: 13px
    fontWeight: 650
  message-label:
    fontFamily: Inter
    fontSize: 11.5px
    fontWeight: 550
  message-duration:
    fontFamily: JetBrains Mono
    fontSize: 10px
  payload-marker:
    fontFamily: JetBrains Mono
    fontSize: 10.5px
    fontWeight: 700
  print-payload:
    fontFamily: JetBrains Mono
    fontSize: 10.5px
    lineHeight: 1.45
```

- **Families:** Inter for UI and diagram text (`--font`), JetBrains Mono for code-like text
  (`--mono`). Both are embedded Latin variable fonts; other scripts fall back to system fonts.
- **Monospace** is used for message durations, the `{}` payload marker and its legend, delay labels,
  message type cues, payload and JSON blocks, key/value values, error messages, ids and counts, the
  zoom readout, and keyboard keys.
- **Scale:** body 15px; most controls, chips and legends 12px; captions and uppercase labels 11px;
  13px for list titles and card text. The smallest UI text is 9–10px (status glyphs in dots, chip
  counts).
- **Diagram labels:** participant names 13px, message labels 11.5px, durations 10px. The default fit
  never goes below 95% (`FIT_MIN_ZOOM`), which keeps message labels above about 10 CSS px. 1:1
  (`READABLE_ZOOM`) is the readable size; Overview may shrink to 10%.
- **Print:** a wide sequence diagram prints at full size in strips rather than shrinking to the page,
  and small diagrams grow at most 1.5×, so printed labels stay at least their authored size. The
  component diagram fits within a single page when it can, at most 1.5× its natural size.

## Layout

```yaml
spacing:
  sidebar-width: 300px
  sidebar-collapsed-width: 60px
  inspector-width: 380px
  topbar-row-height: 56px
  card-gap: 12px
  scenario-card-gap: 20px
breakpoints:
  stacked: 860px
  phone: 560px
```

- **Desktop (861px and up):** sticky top bar, a 300px scenario sidebar (collapsible to a 60px icon
  rail), the report, and an optional 380px side panel on the right.
- **Stacked (860px and below):** the sidebar moves above the report as a grid of scenario cards and
  folds to the selected scenario; the side panel sits inline below the report; keyboard hints hide.
- **Phone (560px and below):** the top bar wraps onto two rows, with search and the status chips on
  the second (the chips scroll sideways). The diagram toolbar wraps, and only its last row (zoom and
  Find) stays stuck under the top bar.
- **Breakpoints:** only 860px and 560px are used in `@media` width rules, matching `STACKED_MAX_PX`
  and `PHONE_MAX_PX` in `lib/media.ts`; `styles/breakpoints.test.ts` fails on any other width.
  Toolbar crowding uses container queries on the toolbar (880px, 720px, 249.98px).
- **Sticky bars:** the top bar sticks to the top; the diagram toolbar sticks below it; the diagram
  scrollport and participant header stick below the toolbar. In-page jumps stop below the top bar.
- **Horizontal scrolling:** wide sequence diagrams scroll sideways inside the panel and show a
  "More lanes" cue while lanes remain to the right (on a phone, a toolbar button and an edge tab).
  The component diagram scrolls both ways. On phones the timing chips scroll sideways in one row.
- **Spacing:** scenario cards are padded 16px 18px with 20px between them; inner cards 12px 14px with
  a 12px gap; chips 4px 12px; the main area 24px clamp(16px, 3vw, 36px) 64px.

## Elevation & Depth

```yaml
elevation:
  dark:
    shadow: "0 1px 2px oklch(0 0 0 / 0.35), 0 16px 40px oklch(0 0 0 / 0.35)"
    shadow-pop: "0 8px 40px oklch(0.5 0.11 200 / 0.25)"
  light:
    shadow: "0 1px 2px oklch(0.4 0.02 250 / 0.08), 0 12px 32px oklch(0.4 0.02 250 / 0.1)"
    shadow-pop: "0 8px 32px oklch(0.52 0.11 200 / 0.2)"
```

Surfaces are separated mostly by 1px borders and background tone. `--shadow` lifts scenario cards,
the selected scenario and floating cues; `--shadow-pop` is for popovers. High contrast and print
remove shadows. Edges with more content off-screen get a soft inset shade, replaced by a dashed
system-colour border in forced colours.

## Shapes

```yaml
rounded:
  sm: 10px
  md: 14px
  pill: 999px
```

- `--radius` (14px): scenario cards and large panels.
- `--radius-sm` (10px): inner cards, scenario list items and small controls.
- `--radius-pill` (999px): chips, badges, section links and the "More lanes" pill.
- Smaller fixed radii: 4px on participant boxes and marks, 6–9px on tabs and small buttons.

## Motion & Micro-interaction

Hover and state changes use short transitions (about 150ms); the side panel width glides over 160ms;
a scenario card rises in over 350ms. With `prefers-reduced-motion: reduce`, all animations and
transitions are turned off and scrolling jumps instead of gliding.

## Voice & Content Strategy

- **Control names:** icon-only buttons have an `aria-label` that says the action, such as "Show
  keyboard help", "Zoom in", "Show more lanes to the right" or "What the statuses mean". When a label
  is hidden to save room (Overview, Find, phone chips), the accessible name stays.
- **Messages:** each message's open button names the message, its participants, kind and duration.
  The sequence diagram's SVG is hidden from assistive technology, and a visually hidden ordered list
  gives the messages in order.
- **Empty states:** "No scenarios match your search and status filters." with a **Clear filters**
  button; the component diagram says "Nothing to draw".
- **Hints:** a fitted diagram below readable size says "Too small to read: press Shift+0", or on a
  touch screen "Too small to read: tap 1:1". Legends say "click" or "tap" to match the pointer.
- Keep wording short, sentence case, and specific about what happens next.

## Components

- **Top bar:** brand, search, status filter chips, theme menu (Auto, Light, Dark, High contrast) and
  keyboard help. Sticky, translucent with a blur on desktop, opaque on phones.
- **Status chips:** pill, 12px/600, glyph plus label plus count. Pressed chips take the status soft
  fill and border; unpressed chips are transparent with a dashed border and a strike line.
- **Scenario list:** status dot with glyph, title, and a status histogram. The current scenario has a
  surface fill, border and shadow.
- **Scenario card:** surface, 1px border, 14px radius, shadow, and a 4px left border in the status
  colour (dashed for skipped and aborted).
- **Diagram toolbar:** sticky; Sequence | Components tabs, participant filter, Metrics, zoom, Find.
  The selected tab has a soft accent fill and a 2px underline.
- **Side panel:** message details, payloads and metrics; a bottom sheet for keyboard help on narrow
  screens.
- **Focus:** most controls use `--focus`, a 2px gap in `--bg` and a 2px `--accent` ring; others use a
  2px solid `--accent` outline. High contrast uses a 3px white gap and a 3px black ring.

## Do's and Don'ts

- Do keep text at 4.5:1 or more, and UI parts and meaningful graphics at 3:1 or more.
- Do pair every status colour with its glyph, and in high contrast with its shape or border style.
- Do tell participant and message kinds apart by shape, line or tip, not colour alone.
- Do keep pointer targets at least 24×24 px (`MIN_HIT_CSS`), and 44×44 px on touch screens
  (`TOUCH_HIT_CSS`, the `pointer: coarse` rules).
- Do close dialogs, menus, popovers and the side panel with Esc, one layer per press, and return
  focus to the control that opened them.
- Do keep keyboard focus visible, including in forced colours and inside scrolling containers.
- Do keep keyboard Tab order aligned with visual order at every breakpoint.
- Do respect reduced motion.
- Do keep print free of blank pages, and avoid splitting a participant box, node or label across
  pages or strips.
- Don't add `@media` widths other than 860px and 560px.
- Don't use `--diagram-neutral` for text, or the light accent on the dark theme's navy for text.
- Don't nest cards beyond the single level of `--surface-2` inner cards inside a scenario card, or add chips that repeat what a nearby label already says.
