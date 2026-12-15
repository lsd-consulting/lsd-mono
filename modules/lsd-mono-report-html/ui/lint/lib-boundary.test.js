import { ESLint } from 'eslint'
import tseslint from 'typescript-eslint'
import { beforeAll, describe, expect, it } from 'vitest'

// The lib boundary in eslint.config.js (R7): src/lib uses no DOM globals or APIs and imports
// nothing from src/ui or src/app, apart from the listed lib modules that already use the DOM.
// Each case lints a snippet as if it were the file at [filePath], so the config's file patterns decide.
let eslint

// ESLint loads its config, the TypeScript parser and the type-aware program on the first lint, which
// can take longer than vitest's 5 s default when the coverage run loads the machine. Do that once
// here, and give the cases a longer timeout.
beforeAll(async () => {
  // Type-aware rules are off: the boundary rules need no types, and a type-aware rule crashed on CI
  // (a TypeError inside TypeScript while linting the import case). The project's own config still
  // decides which files the boundary applies to.
  eslint = new ESLint({
    cwd: new URL('..', import.meta.url).pathname,
    overrideConfig: [tseslint.configs.disableTypeChecked],
  })
  await eslint.lintText('export const warm = 1\n', { filePath: 'src/lib/format.ts' })
}, 60000)

async function rules(code, filePath) {
  const [result] = await eslint.lintText(code, { filePath })
  const boundary = ['no-restricted-globals', 'no-restricted-properties', 'no-restricted-imports']
  return result.messages.map((m) => m.ruleId).filter((id) => boundary.includes(id))
}

describe('lib boundary', { timeout: 30000 }, () => {
  it.each([
    ['document', 'export const title = document.title\n'],
    ['window', 'export const width = window.innerWidth\n'],
    ['globalThis.document', 'export const title = globalThis.document.title\n'],
    ['getComputedStyle', 'export const style = (el) => getComputedStyle(el)\n'],
    ['localStorage', "export const saved = localStorage.getItem('k')\n"],
  ])('rejects %s in a lib module', async (_name, code) => {
    expect(await rules(code, 'src/lib/format.ts')).toContain(
      _name === 'globalThis.document' ? 'no-restricted-properties' : 'no-restricted-globals',
    )
  })

  it('rejects a lib module importing from ui or app', async () => {
    expect(
      await rules(
        "import { statusDotHtml } from '../ui/format'\nexport const f = statusDotHtml\n",
        'src/lib/format.ts',
      ),
    ).toContain('no-restricted-imports')
    expect(
      await rules("import { x } from '../app/nav'\nexport const f = x\n", 'src/lib/diagram/geometry.ts'),
    ).toContain('no-restricted-imports')
  })

  it('accepts pure lib code, including timers', async () => {
    expect(
      await rules(
        'export const later = (f: () => void): void => setTimeout(f, 0)\nexport const label = (s: string): string => s.trim()\n',
        'src/lib/format.ts',
      ),
    ).toEqual([])
  })

  it('leaves the listed lib modules, lib tests and ui alone', async () => {
    const dom = 'export const title = document.title\n'
    expect(await rules(dom, 'src/lib/payloads.ts')).toEqual([])
    expect(await rules(dom, 'src/lib/status.test.ts')).toEqual([])
    expect(await rules(dom, 'src/ui/format.ts')).toEqual([])
  })
})
