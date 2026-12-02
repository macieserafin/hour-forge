import { mkdir, readFile, writeFile } from 'node:fs/promises'
import { join, resolve } from 'node:path'
import type { Plugin } from 'vite'
import { escapeHtml, renderHome } from './home-copy.ts'
import { accessPaths, appPath } from './src/app/paths.ts'
import { instance } from './src/content/instance.ts'
import { legalDocument, legalKinds, legalPaths } from './src/content/legal.ts'
import { legacyPages } from './src/lib/navigation.ts'

const originTemplate = 'https://[[env `HOURFORGE_DOMAIN`]]'
const repo = 'https://github.com/macieserafin/hour-forge'
const languages = { pl: '/', en: '/en/', 'x-default': '/' } as const
const home = {
  pl: {
    title: 'HourForge - Darmowa ewidencja czasu pracy dla małych zespołów',
    description: 'HourForge to darmowa, otwartoźródłowa ewidencja czasu pracy dla małych zespołów.',
  },
  en: {
    title: 'HourForge - Free Open-Source Time Tracking for Small Teams',
    description: 'HourForge is free, open-source time tracking for small teams.',
  },
}

function metadata(origin: string, path: string, locale: 'pl' | 'en', title: string, description: string) {
  const url = origin + path
  const image = `${origin}/hourforge-preview.png`
  return [
    `<title>${escapeHtml(title)}</title>`,
    `<meta name="description" content="${escapeHtml(description)}" />`,
    `<link rel="canonical" href="${url}" />`,
    `<meta property="og:url" content="${url}" />`,
    '<meta property="og:type" content="website" />',
    '<meta property="og:site_name" content="HourForge" />',
    `<meta property="og:locale" content="${locale === 'pl' ? 'pl_PL' : 'en_US'}" />`,
    `<meta property="og:title" content="${escapeHtml(title)}" />`,
    `<meta property="og:description" content="${escapeHtml(description)}" />`,
    `<meta property="og:image" content="${image}" />`,
    '<meta property="og:image:width" content="1200" />',
    '<meta property="og:image:height" content="630" />',
    '<meta name="twitter:card" content="summary_large_image" />',
  ].join('\n    ')
}

function homeMetadata(origin: string, locale: 'pl' | 'en') {
  const { title, description } = home[locale]
  const url = origin + languages[locale]
  const alternate = Object.entries(languages)
    .map(([language, path]) => `<link rel="alternate" hreflang="${language}" href="${origin + path}" />`)
    .join('\n    ')
  const graph = {
    '@context': 'https://schema.org',
    '@graph': [
      ...(locale === 'pl' ? [{ '@type': 'WebSite', name: 'HourForge', url, inLanguage: ['pl', 'en'] }] : []),
      {
        '@type': 'WebApplication',
        name: 'HourForge',
        url,
        description,
        inLanguage: locale,
        applicationCategory: 'BusinessApplication',
        operatingSystem: 'Any',
        isAccessibleForFree: true,
        offers: { '@type': 'Offer', price: 0, priceCurrency: 'PLN' },
        license: `${repo}/blob/main/LICENSE`,
        sameAs: repo,
        author: { '@type': 'Person', name: 'Maciej Serafin' },
      },
    ],
  }
  return [
    metadata(origin, languages[locale], locale, title, description),
    alternate,
    `<script type="application/ld+json">${JSON.stringify(graph).replaceAll('<', '\\u003c')}</script>`,
  ].join('\n    ')
}

export function publicHtml(): Plugin {
  let dist: string
  let building: boolean
  const homepage = (html: string, locale: 'pl' | 'en', origin: string) =>
    renderHome(html, locale).replace('<!-- public metadata -->', homeMetadata(origin, locale))

  return {
    name: 'hourforge-public-html',
    configResolved(config) {
      dist = resolve(config.root, config.build.outDir)
      building = config.command === 'build'
    },
    transformIndexHtml: {
      order: 'post',
      handler(html, { path, originalUrl }) {
        if (building || path !== '/home.html') return html
        const locale = /^\/en\/?$/.test(originalUrl?.split('?')[0] ?? '') ? 'en' : 'pl'
        return homepage(html, locale, '')
      },
    },
    async closeBundle() {
      if (!building) return
      const [shell, template] = await Promise.all([
        readFile(join(dist, 'index.html'), 'utf8'),
        readFile(join(dist, 'home.html'), 'utf8'),
      ])
      await Promise.all([
        writeFile(join(dist, 'home.html'), homepage(template, 'pl', originTemplate)),
        writeFile(join(dist, 'home-en.html'), homepage(template, 'en', originTemplate)),
      ])
      const pages = join(dist, '__pages')
      await mkdir(pages, { recursive: true })
      await Promise.all(
        legalKinds.map(kind => {
          const { title, intro } = legalDocument('pl', kind, instance)
          const head = metadata(originTemplate, legalPaths[kind], 'pl', `${title} | HourForge`, intro)
          const html = shell
            .replace(/<title>[^<]+<\/title>/, () => head)
            .replace(
              '<div id="root"></div>',
              `<div id="root"><main><h1>${escapeHtml(title)}</h1><p>${escapeHtml(intro)}</p></main></div>`,
            )
          return writeFile(join(pages, `${kind}.html`), html)
        }),
      )
      const routes = [
        ...legalKinds.map(kind => `~^${legalPaths[kind]}$ /__pages/${kind}.html;`),
        ...[...Object.values(legalPaths), ...Object.values(accessPaths), ...legacyPages].map(path => {
          const pattern = path.replace(/[.*+?^${}()|[\]\\]/g, '\\$&').replace(':token', '[^/]+')
          return `~*^${pattern}/?$ /index.html;`
        }),
        `~*^${appPath}(?:/|$) /index.html;`,
      ]
      await writeFile(join(pages, 'spa-routes.conf'), `${routes.join('\n')}\n`)
    },
  }
}
