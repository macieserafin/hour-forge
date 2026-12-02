import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { describe, expect, it } from 'vitest'
import { renderHome } from '../../home-copy'

// The public home page is plain HTML served under the same Content-Security-Policy as the app
// (docker/security-headers.conf): scripts and styles only from files of this site, nothing inline.
const template = readFileSync(resolve(__dirname, '../../home.html'), 'utf8')

describe.each(['pl', 'en'] as const)('public home page (%s)', locale => {
  const html = renderHome(template, locale)
  const document = new DOMParser().parseFromString(html, 'text/html')
  it('has no inline script, style or event handler', () => {
    const scripts = [...document.querySelectorAll('script')]
    expect(scripts.map(script => script.getAttribute('src'))).toEqual(['/home-theme.js'])
    expect(scripts.every(script => script.textContent?.trim() === '')).toBe(true)
    expect(document.querySelectorAll('style')).toHaveLength(0)
    const attributes = [...document.querySelectorAll('*')].flatMap(element => element.getAttributeNames())
    expect(attributes.filter(name => name === 'style' || name.startsWith('on'))).toEqual([])
  })

  it('links to no instance address, so any domain can serve it', () => {
    // Canonical and sitemap addresses come from HOURFORGE_DOMAIN in Caddy (deploy/Caddyfile). The text may name
    // hourforge.pl as the author's instance, but no link or meta tag points there.
    const hrefs = [...document.querySelectorAll('[href]')].map(element => element.getAttribute('href') ?? '')
    expect(hrefs.filter(href => href.includes('hourforge.pl'))).toEqual([])
    expect(document.querySelector('link[rel="canonical"], meta[property="og:url"]')).toBeNull()
  })

  it('has no dashes or hidden characters in its text', () => {
    // En and em dashes, no-break and zero-width spaces, soft hyphens and the byte order mark.
    expect(html).not.toMatch(/[\u2013\u2014\u00a0\u200b-\u200d\u2060\ufeff\u00ad]/)
  })

  it('says what the product is in the only main heading', () => {
    const headings = document.querySelectorAll('h1')
    expect(headings).toHaveLength(1)
    expect(headings[0]!.textContent).toBe(
      locale === 'pl'
        ? 'HourForge: Ewidencja czasu pracy dla Ciebie i zespołu.'
        : 'HourForge: Time tracking for you and the team.',
    )
    expect(document.documentElement.lang).toBe(locale)
    expect(html).not.toContain('{{')
  })
})
