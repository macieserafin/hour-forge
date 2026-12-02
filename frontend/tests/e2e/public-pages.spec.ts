import { expect, test } from '@playwright/test'

test('public home pages switch language and keep their app and registration links', { tag: '@responsive' }, async ({
  page,
}) => {
  const errors: string[] = []
  page.on('pageerror', error => errors.push(error.message))
  await page.goto('/')
  await expect(page.getByRole('heading', { level: 1 })).toHaveText(/HourForge.*Ewidencja czasu pracy/)
  const main = page.locator('main')
  const stages = await main.locator(':scope > *').evaluateAll(elements => elements.map(element => element.className))
  await expect(page.locator('.hero .stage .window')).toBeVisible()
  await expect(main.locator(':scope > .gallery img')).toHaveCount(3)
  const english = page.getByRole('link', { name: 'English' })
  await english.focus()
  await page.keyboard.press('Enter')
  await expect(page).toHaveURL(/\/en\/$/)
  await expect(page.locator('html')).toHaveAttribute('lang', 'en')
    await expect(page).toHaveTitle('HourForge - Free Open-Source Time Tracking for Small Teams')
  await expect(page.getByRole('link', { name: 'Create a free account' }).first()).toHaveAttribute('href', '/register')
  await expect(page.getByRole('link', { name: 'Open the app' })).toHaveAttribute('href', '/app')
  await expect(page.locator('.hero .stage .window')).toBeVisible()
  await expect(main.locator(':scope > .gallery img')).toHaveCount(3)
  expect(await main.locator(':scope > *').evaluateAll(elements => elements.map(element => element.className))).toEqual(
    stages,
  )
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(
    page.viewportSize()!.width,
  )
  await page.getByRole('button', { name: 'Switch to light theme' }).click()
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'light')
  await page.getByRole('link', { name: 'Polski', exact: true }).click()
  await expect(page).toHaveURL(/\/$/)
  await expect(page.locator('html')).toHaveAttribute('lang', 'pl')
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(
    page.viewportSize()!.width,
  )
  expect(errors).toEqual([])
})

test('legal titles follow the selected language without waiting for a session', async ({ page }) => {
  await page.route('**/api/me', route => route.abort())
  await page.goto('/privacy')
  await expect(page).toHaveTitle('Polityka prywatności | HourForge')
  await page.getByRole('button', { name: 'English' }).click()
  await expect(page).toHaveTitle('Privacy policy | HourForge')
  await page.getByRole('link', { name: 'Terms of service' }).click()
  await expect(page).toHaveTitle('Terms of service | HourForge')
})
