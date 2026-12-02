/** Top-level SPA routes shared with the static server. The app owns everything under /app. */
export const appPath = '/app'
export const accessPaths = {
  login: '/login',
  register: '/register',
  forgotPassword: '/forgot-password',
  resetPassword: '/reset-password/:token',
  verifyEmail: '/verify-email/:token',
  confirmEmail: '/confirm-email-change/:token',
  confirmDeletion: '/confirm-account-deletion/:token',
  unsubscribe: '/unsubscribe/:token',
  invite: '/invite/:token',
} as const
