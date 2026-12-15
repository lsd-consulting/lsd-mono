// ESLint flat config for the report UI (#30). `npm run lint` runs it; Gradle's reportLint
// task runs it on `check`. Formatting is Prettier's job, so eslint-config-prettier turns
// off the stylistic rules that would fight it.
import js from '@eslint/js'
import prettier from 'eslint-config-prettier'
import { defineConfig } from 'eslint/config'
import globals from 'globals'
import tseslint from 'typescript-eslint'
import lsd from './lint/eslint-plugin-lsd.js'

/**
 * Hand-rolled HTML escaping, which only src/lib/escape.ts may do: escaping entities
 * (`&lt;`, `&#39;`, or `&#` built up by hand) and replacing a markup character or a
 * class of them (`.replace(/[<>&]/g, ...)`, `.replaceAll('<', ...)`).
 */
const ENTITY = '/&(lt|gt|amp|quot|apos|#0*39|#x0*27);|^&#x?$/'
const MARKUP_CHARS = `/^(\\[[<>&"'\\\\]+\\]|[<>&"'])$/`
const ESCAPING = 'Hand-rolled HTML escaping. Use escapeHtml or escapeAttr from src/lib/escape.ts.'
const handRolledEscaping = [
  { selector: `Literal[value=${ENTITY}]`, message: ESCAPING },
  { selector: `TemplateElement[value.raw=${ENTITY}]`, message: ESCAPING },
  {
    selector: `CallExpression[callee.property.name=/^replace(All)?$/][arguments.0.regex.pattern=${MARKUP_CHARS}]`,
    message: ESCAPING,
  },
  {
    selector: `CallExpression[callee.property.name=/^replace(All)?$/][arguments.0.value=${MARKUP_CHARS}]`,
    message: ESCAPING,
  },
]

/**
 * DOM globals and APIs that src/lib must not use. Browser globals that are not the DOM, such as
 * timers, performance, fetch, URL and CSS.escape with its fallback, are left alone.
 */
const DOM_GLOBALS = [
  'window',
  'document',
  'navigator',
  'location',
  'history',
  'localStorage',
  'sessionStorage',
  'getComputedStyle',
  'matchMedia',
  'requestAnimationFrame',
  'cancelAnimationFrame',
  'MutationObserver',
  'ResizeObserver',
  'IntersectionObserver',
  'customElements',
  'DOMParser',
  'Node',
  'Element',
  'HTMLElement',
  'SVGElement',
  'DocumentFragment',
  'ShadowRoot',
  'Event',
  'CustomEvent',
  'KeyboardEvent',
  'MouseEvent',
  'PointerEvent',
]
const DOM_GLOBAL_OBJECTS = ['window', 'document', 'globalThis']
const DOM_PROPERTIES = ['document', 'location', 'localStorage', 'sessionStorage', 'getComputedStyle', 'matchMedia']
const LIB_DOM_MESSAGE = 'src/lib is DOM-free: keep DOM work in src/ui, src/app, or a lib module that already does it.'
const LIB_IMPORT_MESSAGE = 'src/lib must not import from src/ui or src/app: lib is the layer below them.'

/** Existing lib modules that use the DOM. Remove an entry when its module stops using the DOM; never add one. */
const LIB_DOM = [
  'src/lib/component-view.ts',
  'src/lib/component-zoom.ts',
  'src/lib/diagram/diagram-keys.ts',
  'src/lib/diagram/find-binding.ts',
  'src/lib/diagram/invalidate.ts',
  'src/lib/diagram/page-scroll.ts',
  'src/lib/diagram/print-hooks.ts',
  'src/lib/diagram/print-slices.ts',
  'src/lib/diagram/search-reveal.ts',
  'src/lib/diagram/viewport.ts',
  'src/lib/diagram/window.ts',
  'src/lib/diagram/zoom-controls.ts',
  'src/lib/diagram/zoom-readout.ts',
  'src/lib/diagram/zoom.ts',
  'src/lib/filter/head-actions.ts',
  'src/lib/filter/input.ts',
  'src/lib/media.ts',
  'src/lib/payloads.ts',
  'src/lib/report-index.ts',
  'src/lib/reveal.ts',
  'src/lib/topbar-height.ts',
  'src/lib/usage-ping.ts',
]

const SLEEP = 'No fixed sleeps in check:ux: use expect.poll, frames or expectStable (checks/ux-helpers.ts).'

export default defineConfig(
  { ignores: ['dist/', 'coverage/', 'test-results/', 'playwright-report/', 'node_modules/'] },
  // A disable comment that no longer silences anything fails lint instead of lingering (#110).
  { linterOptions: { reportUnusedDisableDirectives: 'error' } },
  js.configs.recommended,
  tseslint.configs.recommendedTypeChecked,
  {
    languageOptions: {
      parserOptions: { project: './tsconfig.test.json', tsconfigRootDir: import.meta.dirname },
      globals: { ...globals.browser },
    },
  },
  {
    files: ['**/*.js', '**/*.mjs'],
    extends: [tseslint.configs.disableTypeChecked],
    languageOptions: { globals: { ...globals.node } },
  },
  {
    files: ['src/**/*.ts'],
    ignores: ['src/**/*.test.ts', 'src/**/*.test-util.ts'],
    plugins: { lsd },
    rules: {
      'lsd/escaped-markup': 'error',
      'no-restricted-syntax': ['error', ...handRolledEscaping],
    },
  },
  {
    files: ['src/lib/escape.ts'],
    rules: { 'no-restricted-syntax': 'off' },
  },
  // lib is the pure layer under ui and app (R7): its modules use no DOM globals or APIs, and do
  // not import from ui or app. The modules listed in LIB_DOM still touch the DOM; they are the
  // existing exceptions, and the list only shrinks. Tests may use the DOM (happy-dom).
  {
    files: ['src/lib/**/*.ts'],
    ignores: ['src/lib/**/*.test.ts', 'src/lib/**/*.test-util.ts', ...LIB_DOM],
    rules: {
      'no-restricted-globals': ['error', ...DOM_GLOBALS.map((name) => ({ name, message: LIB_DOM_MESSAGE }))],
      'no-restricted-properties': [
        'error',
        ...DOM_GLOBAL_OBJECTS.flatMap((object) =>
          DOM_PROPERTIES.map((property) => ({ object, property, message: LIB_DOM_MESSAGE })),
        ),
      ],
      'no-restricted-imports': ['error', { patterns: [{ regex: '(^|/)(ui|app)/', message: LIB_IMPORT_MESSAGE }] }],
    },
  },
  {
    files: ['*.config.ts', 'checks/**/*.ts', 'src/**/*.test.ts', 'src/**/*.test-util.ts'],
    languageOptions: { globals: { ...globals.node } },
  },
  {
    // check:ux runs in parallel: a fixed sleep races what it waits for or proves nothing (#110).
    // Wait with expect.poll, frames or expectStable (checks/ux-helpers.ts). Any mention of
    // waitForTimeout (a call, page['waitForTimeout'], a destructured or aliased one) and any
    // setTimeout or setInterval (in Node or inside page.evaluate) is rejected. A sleep that is the
    // thing being tested (a long press) takes an eslint-disable comment whose `-- reason` says so.
    files: ['checks/**/*.ts'],
    plugins: { lsd },
    rules: {
      'lsd/disable-reason': 'error',
      'no-restricted-syntax': [
        'error',
        { selector: "Identifier[name='waitForTimeout']", message: SLEEP },
        { selector: "Literal[value='waitForTimeout']", message: SLEEP },
        { selector: "TemplateElement[value.cooked='waitForTimeout']", message: SLEEP },
        { selector: 'Identifier[name=/^set(Timeout|Interval)$/]', message: SLEEP },
        { selector: 'Literal[value=/^set(Timeout|Interval)$/]', message: SLEEP },
      ],
    },
  },
  {
    // Test doubles implement async interfaces (loadPayload, clipboard.writeText) with
    // `async` stubs that have nothing to await.
    files: ['src/**/*.test.ts'],
    rules: { '@typescript-eslint/require-await': 'off' },
  },
  prettier,
)
