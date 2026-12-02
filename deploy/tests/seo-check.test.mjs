import assert from 'node:assert/strict'
import test from 'node:test'
import { checkPublicHtml } from '../seo-check.mjs'

test('the first-HTML check rejects a public home page with a missing heading', () => {
  const url = 'https://localhost/'
  const metadata = `
    <title>HourForge - Time tracking</title>
    <meta name="description" content="Free time tracking">
    <link rel="canonical" href="${url}">
    <meta property="og:url" content="${url}">`
  checkPublicHtml(metadata + '<h1>HourForge — time tracking</h1>', url, true)
  assert.throws(() => checkPublicHtml(metadata, url, true), /no heading in the first HTML/)
  assert.throws(
    () => checkPublicHtml(metadata + '<h1>HourForge {{heading}}</h1>', url, true),
    /unexpanded translation/,
  )
})
