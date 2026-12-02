import { defineConfig } from '@playwright/test'
import config from './playwright.config'

export default defineConfig({
  ...config,
  testDir: './tests/screenshots',
  testMatch: '**/*.capture.ts',
  projects: config.projects?.filter(project => project.name === 'desktop'),
})
