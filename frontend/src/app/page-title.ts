import { useEffect } from 'react'
import { matchPath, useLocation } from 'react-router-dom'
import { useI18n, type MessageKey } from '../content/i18n'
import { instance } from '../content/instance'
import { legalDocument, type LegalKind } from '../content/legal'
import { messages as accessMessages } from '../features/auth/AccessPages'
import { accessPaths } from './paths'

const accessTitleKeys = {
  [accessPaths.register]: 'register.title',
  [accessPaths.forgotPassword]: 'forgot.title',
  [accessPaths.resetPassword]: 'reset.title',
  [accessPaths.verifyEmail]: 'verify.title',
  [accessPaths.confirmEmail]: 'change.title',
  [accessPaths.confirmDeletion]: 'delete.title',
  [accessPaths.unsubscribe]: 'unsub.title',
  [accessPaths.invite]: 'invite.title',
} as const

const routeTitles: Record<string, MessageKey> = {
  [accessPaths.login]: 'auth.login.title',
  '/app/work': 'nav.work',
  '/app/projects': 'nav.projects',
  '/app/reports': 'nav.reports',
  '/app/teams': 'nav.teams',
  '/app/help': 'nav.help',
  '/app/operator': 'nav.operator',
  '/app/account': 'nav.settings',
  '/app/whats-new': 'nav.whatsNew',
}

export function usePageTitle(legalKind?: LegalKind) {
  const { pathname } = useLocation()
  const { locale, t } = useI18n()
  const path = pathname.toLowerCase()
  const route = path
    .split('/')
    .slice(0, path.startsWith('/app/') ? 3 : 2)
    .join('/')
  const titleKey = routeTitles[route]
  const accessTitleKey = Object.entries(accessTitleKeys).find(([pattern]) => matchPath(pattern, pathname))?.[1]
  const legal = legalKind ? legalDocument(locale, legalKind, instance) : null
  const title = legal?.title ?? (accessTitleKey ? accessMessages[locale][accessTitleKey] : titleKey ? t(titleKey) : '')
  const description = legal?.intro
  useEffect(() => {
    document.title = title ? `${title} | HourForge` : 'HourForge - Time tracking'
    if (description) {
      document.querySelector('meta[name="description"]')?.setAttribute('content', description)
      document.querySelector('meta[property="og:title"]')?.setAttribute('content', document.title)
      document.querySelector('meta[property="og:description"]')?.setAttribute('content', description)
      document.querySelector('meta[property="og:locale"]')?.setAttribute('content', locale === 'pl' ? 'pl_PL' : 'en_US')
    }
  }, [title, description, locale])
}
