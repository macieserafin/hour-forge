import type { Page } from '@playwright/test'
import { sql } from '../support/demo-sets'
import { expect, fillRegistration, mailLink, submitLogin, test } from '../support/e2e'

const email = 'new-account@hourforge-e2e.test'
const password = 'E2E-registration-password-2026!'

async function registerAndReadLink(page: Page) {
  await page.goto('/register')
  await fillRegistration(page, email, password)
  await page.getByRole('button', { name: 'Utwórz konto', exact: true }).click()
  await expect(page).toHaveURL(/\/login(?:\?|$)/)
  await expect(page.getByRole('status').filter({ hasText: 'wpisz hasło ustawione przy rejestracji' })).toBeVisible()
  return mailLink(page.request, email, 'verify-email')
}

async function confirmAddress(page: Page, secret: string) {
  await page.getByLabel('Hasło', { exact: true }).fill(secret)
  await page.getByRole('button', { name: 'Potwierdź adres', exact: true }).click()
}

test('a new user corrects a mistyped password and signs in after confirming their address', async ({ page }) => {
  const link = await registerAndReadLink(page)
  await page.goto(link)
  await confirmAddress(page, 'E2E-mistyped-registration-password!')
  await expect(page.getByRole('alert')).toHaveText('Nieprawidłowe hasło do tego konta.')
  await confirmAddress(page, password)
  await expect(page).toHaveURL(/\/app\/start$/)
  const response = await page.request.get('/api/me')
  expect(response.ok()).toBe(true)
  expect(await response.json()).toMatchObject({ email })
})

test('an expired confirmation link leads to sign-in and lets the user request a replacement', async ({ page }) => {
  const link = await registerAndReadLink(page)
  sql(`
    UPDATE email_tokens SET expires_at = now() - interval '1 minute'
    WHERE purpose = 'VERIFY_EMAIL' AND user_id IN (SELECT id FROM users WHERE email_verified_at IS NULL);
  `)
  await page.goto(link)
  await confirmAddress(page, password)
  await expect(page.getByRole('alert')).toContainText('Link jest nieprawidłowy albo wygasł.')
  await page.getByRole('link', { name: 'Przejdź do logowania' }).click()
  await expect(page).toHaveURL(/\/login$/)
  await submitLogin(page, email, password)
  await page.getByRole('button', { name: 'Wyślij link potwierdzający ponownie' }).click()
  await expect.poll(() => mailLink(page.request, email, 'verify-email')).not.toBe(link)
})
