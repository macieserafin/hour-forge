import assert from 'node:assert/strict'
import { get } from 'node:https'
import { pathToFileURL } from 'node:url'

const publicPaths = ['/', '/en/', '/privacy', '/terms', '/subprocessors']
const privatePaths = [
  '/login', '/register', '/forgot-password', '/reset-password/example', '/verify-email/example',
  '/confirm-email-change/example', '/confirm-account-deletion/example', '/unsubscribe/example',
  '/invite/example', '/app', '/app/reports', '/app/unknown', '/dashboard', '/teams', '/integrations',
]
const languages = { pl: '/', en: '/en/', 'x-default': '/' }
const screenshots = ['/screenshots/work.webp', '/screenshots/timer.webp', '/screenshots/report.webp']

function fetchPage(url, localPort) {
  const options = localPort ? {
    hostname: '127.0.0.1', port: localPort, servername: url.hostname, rejectUnauthorized: false,
    headers: { host: url.host },
  } : {}
  return new Promise((resolve, reject) => {
    const request = get(url, options, response => {
      const chunks = []
      response.on('data', chunk => chunks.push(chunk))
      response.on('error', reject)
      response.on('end', () => resolve({
        status: response.statusCode, headers: response.headers, body: Buffer.concat(chunks).toString('utf8'),
      }))
    })
    request.setTimeout(10000, () => request.destroy(new Error(`Timed out: ${url}`)))
    request.on('error', reject)
  })
}

export function checkPublicHtml(body, url, isHome) {
  const heading = /<h1\b[^>]*>([\s\S]*?)<\/h1>/i.exec(body)?.[1].replace(/<[^>]*>/g, '').trim()
  assert.ok(heading, `${url}: no heading in the first HTML`)
  assert.match(body, /<title>[^<]*HourForge[^<]*<\/title>/, `${url}: title`)
  assert.match(body, /<meta name="description" content="[^"]+"/, `${url}: description`)
  assert.ok(body.includes(`<link rel="canonical" href="${url}"`), `${url}: HTML canonical`)
  assert.ok(body.includes(`<meta property="og:url" content="${url}"`), `${url}: Open Graph URL`)
  assert.doesNotMatch(body, /<meta [^>]*(?:robots|googlebot)[^>]*noindex/i, `${url}: unexpected noindex`)
  assert.doesNotMatch(body, /\[\[env /, `${url}: unexpanded origin`)
  assert.doesNotMatch(body, /\{\{\w+\}\}/, `${url}: unexpanded translation`)
  if (isHome) assert.match(heading, /^HourForge\b/i, `${url}: home heading does not name HourForge`)
}

async function check(origin, localPort) {
  const read = path => fetchPage(new URL(path, origin), localPort)
  const robots = await read('/robots.txt')
  assert.equal(robots.status, 200, '/robots.txt')
  assert.match(robots.body, /^Disallow:\s*\/api\/\s*$/m)
  assert.doesNotMatch(robots.body, /^Disallow:\s*\/(?:app\/?)?\s*$/m, 'Crawlers must read the app noindex')
  assert.ok(robots.body.includes(`Sitemap: ${origin}/sitemap.xml`))
  const sitemap = await read('/sitemap.xml')
  assert.equal(sitemap.status, 200, '/sitemap.xml')
  assert.match(sitemap.headers['content-type'] ?? '', /application\/xml/)
  const entries = [...sitemap.body.matchAll(/<url>\s*<loc>([^<]+)<\/loc>([\s\S]*?)<\/url>/g)]
  assert.deepEqual(entries.map(([, loc]) => loc).sort(), publicPaths.map(path => origin + path).sort(), 'sitemap URLs')

  const titles = new Set()
  for (const [, url, sitemapAlternates] of entries) {
    const path = new URL(url).pathname
    const isHome = path === '/' || path === '/en/'
    const page = await read(path + '?seo=check')
    assert.equal(page.status, 200, url)
    assert.doesNotMatch(page.headers['x-robots-tag'] ?? '', /noindex/i, url)
    assert.equal(page.headers.link, `<${url}>; rel="canonical"`, url)
    assert.match(page.headers['content-security-policy'] ?? '', /script-src/, url)
    checkPublicHtml(page.body, url, isHome)
    titles.add(/<title>([^<]+)/.exec(page.body)[1])
    assert.ok(page.body.includes(`content="${origin}/hourforge-preview.png"`), `${url}: social preview`)
    if (isHome) {
      const locale = path === '/' ? 'pl' : 'en'
      assert.ok(page.body.includes(`<html lang="${locale}">`), `${url}: HTML language`)
      for (const screenshot of screenshots) {
        assert.ok(page.body.includes(`src="${screenshot}"`), `${url}: ${screenshot}`)
      }
      for (const [language, other] of Object.entries(languages)) {
        const link = `rel="alternate" hreflang="${language}" href="${origin + other}"`
        assert.ok(page.body.includes(link), `${url}: HTML hreflang ${language}`)
        assert.ok(sitemapAlternates.includes(link), `${url}: sitemap hreflang ${language}`)
      }
      const data = JSON.parse(/<script type="application\/ld\+json">([^<]+)<\/script>/.exec(page.body)?.[1] ?? '')
      const software = data['@graph'].find(item => item['@type'] === 'WebApplication')
      assert.equal(software.url, url)
      assert.equal(software.inLanguage, locale)
      assert.equal(software.offers.price, 0)
      if (path === '/') assert.equal(data['@graph'].find(item => item['@type'] === 'WebSite').url, url)
    }
  }
  assert.equal(titles.size, publicPaths.length, 'Public pages must have distinct titles')
  const og = await read('/hourforge-preview.png')
  assert.equal(og.status, 200, '/hourforge-preview.png')
  assert.match(og.headers['content-type'] ?? '', /image\/png/)
  for (const path of screenshots) {
    const screenshot = await read(path)
    assert.equal(screenshot.status, 200, path)
    assert.match(screenshot.headers['content-type'] ?? '', /image\/webp/, path)
  }
  for (const path of privatePaths) {
    const page = await read(path)
    assert.equal(page.status, 200, path)
    assert.match(page.headers['x-robots-tag'] ?? '', /noindex/i, path)
    assert.equal(page.headers.link, undefined, path)
    assert.match(page.headers['content-security-policy'] ?? '', /script-src/, path)
  }
  for (const path of ['/hourforge-page-that-does-not-exist', '/assets/hourforge-missing.js', '/__pages/spa-routes.conf']) {
    const missing = await read(path)
    assert.equal(missing.status, 404, path)
    assert.match(missing.body, /<h1>Nie znaleziono strony<\/h1>/, path)
    assert.match(missing.headers['x-robots-tag'] ?? '', /noindex/i, path)
    assert.equal(missing.headers.link, undefined, path)
  }
  for (const [path, destination] of [['/index.html', '/'], ['/home.html', '/'], ['/en', '/en/'], ['/home-en.html', '/en/']]) {
    const redirect = await read(path)
    assert.equal(redirect.status, 301, path)
    assert.equal(redirect.headers.location, destination, path)
  }
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const [base, localPort] = process.argv.slice(2)
  const origin = new URL(base)
  assert.equal(origin.protocol, 'https:', 'Use an HTTPS base URL')
  await check(origin.origin, localPort)
  console.log(`SEO checks passed for ${origin.origin}`)
}
