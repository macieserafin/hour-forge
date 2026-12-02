import { execFile } from 'node:child_process'
import { mkdtemp, readFile, rm } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join, resolve } from 'node:path'
import { promisify } from 'node:util'
import { afterAll, beforeAll, describe, expect, it } from 'vitest'

const root = resolve(__dirname, '../..')
const vite = join(root, 'node_modules/vite/bin/vite.js')
const run = promisify(execFile)
const instanceOrigin = 'https://[[env `HOURFORGE_DOMAIN`]]'
let output: string

beforeAll(async () => {
  output = await mkdtemp(join(tmpdir(), 'hourforge-public-build-'))
  await run(process.execPath, [vite, 'build', '--outDir', output, '--logLevel', 'error'], { cwd: root })
})

afterAll(async () => {
  if (output) await rm(output, { recursive: true, force: true })
})

async function documentAt(file: string) {
  const html = await readFile(join(output, file), 'utf8')
  return new DOMParser().parseFromString(html, 'text/html')
}

describe('the production HTML build', () => {
  it.each([
    ['pl', 'home.html', '/', 'Darmowa ewidencja czasu pracy dla małych zespołów'],
    ['en', 'home-en.html', '/en/', 'Free Open-Source Time Tracking for Small Teams'],
  ])('builds a complete static %s home page at an absolute output path', async (locale, file, path, title) => {
    const page = await documentAt(file)
    const address = instanceOrigin + path
    expect(page.documentElement.lang).toBe(locale)
    expect(page.title).toBe(`HourForge - ${title}`)
    expect(page.querySelector('#root')).toBeNull()
    expect(page.querySelector('.hero .stage .window')).not.toBeNull()
    expect(page.querySelector('main')?.firstElementChild?.classList.contains('gallery')).toBe(true)
    expect(page.querySelector('link[rel="canonical"]')?.getAttribute('href')).toBe(address)
    for (const [language, otherPath] of [
      ['pl', '/'],
      ['en', '/en/'],
      ['x-default', '/'],
    ]) {
      expect(page.querySelector(`link[hreflang="${language}"]`)?.getAttribute('href')).toBe(instanceOrigin + otherPath)
    }

    const graph = JSON.parse(page.querySelector('script[type="application/ld+json"]')?.textContent ?? '')['@graph']
    expect(graph).toContainEqual(
      expect.objectContaining({ '@type': 'WebApplication', name: 'HourForge', url: address, inLanguage: locale }),
    )
    expect(page.documentElement.outerHTML).not.toContain('{{')
    const gallery = [...page.querySelectorAll('.gallery img')]
    expect(gallery).toHaveLength(3)
    for (const image of gallery) {
      expect(image.getAttribute('alt')?.trim()).toBeTruthy()
      expect(image.getAttribute('src')).toMatch(/^\/screenshots\/[a-z]+\.webp$/)
      const bytes = await readFile(join(output, image.getAttribute('src')!))
      expect(bytes.toString('ascii', 8, 12)).toBe('WEBP')
    }
  })

  it('builds legal pages with their own fallback heading and canonical URL', async () => {
    const titles = new Set<string>()
    for (const kind of ['privacy', 'terms', 'subprocessors']) {
      const page = await documentAt(`__pages/${kind}.html`)
      const heading = page.querySelector('#root h1')?.textContent
      expect(heading).toBeTruthy()
      expect(page.title).toBe(`${heading} | HourForge`)
      expect(page.querySelector('link[rel="canonical"]')?.getAttribute('href')).toBe(`${instanceOrigin}/${kind}`)
      expect(page.querySelector('meta[name="description"]')?.getAttribute('content')).toBeTruthy()
      titles.add(page.title)
    }
    expect(titles.size).toBe(3)
    const spa = await documentAt('index.html')
    expect(spa.querySelector('link[rel="canonical"]')).toBeNull()
    expect(spa.querySelector('#root')?.textContent).toBe('')
  })
})
