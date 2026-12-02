import { mkdir, writeFile } from 'node:fs/promises'
import { fileURLToPath } from 'node:url'
import type { Page } from '@playwright/test'
import { prepareSolo } from '../support/demo-sets'
import { create, expect, teamDate, test } from '../support/e2e'

const publicDir = new URL('../../public/', import.meta.url)
const asset = (name: string) => fileURLToPath(new URL(name, publicDir))

async function saveWebp(page: Page, name: string) {
  const png = (await page.screenshot({ animations: 'disabled' })).toString('base64')
  const webp = await page.evaluate(async source => {
    const image = new Image()
    image.src = `data:image/png;base64,${source}`
    await image.decode()
    const canvas = document.createElement('canvas')
    canvas.width = image.naturalWidth
    canvas.height = image.naturalHeight
    canvas.getContext('2d')!.drawImage(image, 0, 0)
    return canvas.toDataURL('image/webp', 0.84).split(',')[1]!
  }, png)
  await writeFile(asset(`screenshots/${name}.webp`), Buffer.from(webp, 'base64'))
  return png
}

test('capture the public product images from a disposable instance', async ({ page }) => {
  await mkdir(asset('screenshots/'), { recursive: true })
  await page.addInitScript(() => localStorage.setItem('hourforge:theme', 'dark'))
  const { team, projects } = await prepareSolo(page)
  await create(page.request, '/api/time-entries', {
    teamId: team.id,
    projectId: projects[0]!.id,
    workDate: teamDate(0, 'Europe/Warsaw'),
    durationSeconds: 5400,
    description: 'Przygotowanie wersji mobilnej',
  })
  await page.goto('/app/work')
  await expect(page.getByRole('heading', { name: 'Moja praca', exact: true })).toBeVisible()
  await expect(page.getByText('Przygotowanie wersji mobilnej', { exact: true })).toBeVisible()
  await saveWebp(page, 'work')

  await page.getByRole('button', { name: 'Uruchom timer', exact: true }).click()
  const measure = page.getByRole('article', { name: 'Mierz czas' })
  await measure.getByRole('button', { name: 'Rozpocznij', exact: true }).click()
  await expect(measure.getByRole('timer')).toBeVisible()
  await saveWebp(page, 'timer')

  await page.goto('/app/reports')
  await expect(page.getByRole('heading', { name: 'Mój raport', exact: true })).toBeVisible()
  await expect(page.getByRole('region', { name: 'Według projektów' })).toContainText('Strona dla piekarni')
  const report = await saveWebp(page, 'report')

  await page.setViewportSize({ width: 1200, height: 630 })
  await page.goto('about:blank')
  await page.setContent(`<!doctype html>
    <style>
      * { box-sizing: border-box }
      body { margin: 0; height: 630px; overflow: hidden; background: #111219; color: #fff;
        font: 29px system-ui, sans-serif; padding: 66px 56px }
      h1 { margin: 0 0 7px; font-size: 80px; letter-spacing: -.06em }
      h1 span { color: #ffba51 }
      p { margin: 0; color: #e2dce8 }
      img { display: block; width: 940px; margin: 38px auto 0; border: 2px solid #49414f; border-radius: 20px }
    </style>
    <h1>Hour<span>Forge</span></h1>
    <p>Free, open-source time tracking for small teams</p>
    <img alt="" src="data:image/png;base64,${report}">
  `)
  await page.evaluate(() => document.images[0]?.decode())
  await page.screenshot({ path: asset('hourforge-preview.png') })
})
