import { expect, test } from '../support/e2e'

/**
 * The public home page: the first HTML carries the product description and the ways in, without the app and without
 * signing in. Its own key flow, because no lower layer serves home.html.
 */

const title = 'Ewidencja czasu pracy dla Ciebie i zespołu.'

test('the home page describes the product in its first HTML and leads to registration, sign-in and the code', {
  tag: '@responsive',
}, async ({ page, request }) => {
  const html = await (await request.get('/')).text()
  expect(html).toContain('<h1 id="title">Ewidencja czasu pracy <span class="glow">dla Ciebie i zespołu.</span></h1>')
  expect(html).not.toContain('id="root"')

  const errors: string[] = []
  page.on('console', message => {
    if (message.type() === 'error') errors.push(message.text())
  })
  page.on('pageerror', error => errors.push(error.message))
  await page.goto('/')
  await expect(page.getByRole('heading', { name: title, level: 1 })).toBeVisible()
  await expect(page.getByRole('link', { name: 'Załóż darmowe konto' }).first()).toHaveAttribute('href', '/register')
  await expect(page.getByRole('link', { name: 'Załóż konto', exact: true, includeHidden: true })).toHaveAttribute(
    'href',
    '/register',
  )
  await expect(page.getByRole('link', { name: 'Zaloguj się' })).toHaveAttribute('href', '/login')
  await expect(page.getByRole('link', { name: 'Kod na GitHubie' })).toHaveAttribute(
    'href',
    'https://github.com/macieserafin/hour-forge',
  )
  await expect(page.getByRole('link', { name: 'Instrukcja instalacji' })).toHaveAttribute(
    'href',
    /docs\/self-hosting\.md$/,
  )
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(
    page.viewportSize()!.width,
  )

  // Keyboard: the first stop skips to the content.
  await page.keyboard.press('Tab')
  await expect(page.getByRole('link', { name: 'Przejdź do treści' })).toBeFocused()
  await page.keyboard.press('Enter')
  await expect(page).toHaveURL(/#main$/)

  await page.getByRole('link', { name: 'Załóż darmowe konto' }).first().click()
  await expect(page).toHaveURL(/\/register$/)
  expect(errors).toEqual([])
})

test('the home page starts dark and remembers the theme the visitor picks', async ({ page }) => {
  await page.goto('/')
  const root = page.locator('html')
  await expect(root).toHaveAttribute('data-theme', 'dark')

  await page.getByRole('button', { name: 'Włącz jasny motyw' }).click()
  await expect(root).toHaveAttribute('data-theme', 'light')
  await page.reload()
  await expect(root).toHaveAttribute('data-theme', 'light')

  await page.getByRole('button', { name: 'Włącz ciemny motyw' }).click()
  await expect(root).toHaveAttribute('data-theme', 'dark')
})
