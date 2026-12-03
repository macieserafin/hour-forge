import { it, expect, vi } from 'vitest'
import {
  confirmEmail,
  ApiError,
  getUser,
  getTeams,
  getTimeEntryHistory,
  login,
  logout,
  startTimer,
  stopTimer,
  changeTimerState,
  createManualTimeEntry,
  updateTimeEntry,
  deleteTimeEntry,
  createTeam,
  createProject,
  updateProject,
  archiveProject,
  createInvitation,
  acceptInvitation,
  register,
  getTags,
  uploadAvatar,
  changePassword,
  unlinkGoogle,
} from '../../src/lib/api'
import { mockApi, json, team, project, timer, entry, history } from '../support/api'

it('treats an unauthenticated session as signed out', async () => {
  mockApi({ 'GET /api/me': () => json(null, 401) })
  expect(await getUser()).toBeNull()
})
it('normalizes network failures and preserves cancellation', async () => {
  vi.stubGlobal('fetch', vi.fn().mockRejectedValue(new TypeError('offline')))
  await expect(getTeams()).rejects.toMatchObject({ status: 0 })
  const abort = new DOMException('cancelled', 'AbortError')
  vi.stubGlobal('fetch', vi.fn().mockRejectedValue(abort))
  await expect(getTeams()).rejects.toBe(abort)
})
it('sends history filters, pagination and cancellation to the server', async () => {
  const fetcher = mockApi()
  const controller = new AbortController()
  await getTimeEntryHistory('team /', { projectId: 'p /', from: '2026-01-01', to: '' }, 2, controller.signal)
  const [path, options] = fetcher.mock.calls[0]!
  const url = new URL(String(path), window.location.origin)
  expect(Object.fromEntries(url.searchParams)).toEqual({
    teamId: 'team /',
    projectId: 'p /',
    from: '2026-01-01',
    page: '2',
    size: '20',
  })
  expect(options).toMatchObject({ signal: controller.signal, credentials: 'include', cache: 'no-store' })
})
it('reports rate-limited login, registration and creation with the retry time', async () => {
  const limited = (seconds: string | null) => () =>
    new Response(null, { status: 429, headers: seconds ? { 'Retry-After': seconds } : {} })
  mockApi({
    'POST /api/auth/login': limited('900'),
    'POST /api/auth/register': limited('3600'),
    'POST /api/teams': limited('61'),
    [`POST /api/teams/${team.id}/projects`]: limited(null),
  })
  await expect(login({ email: 'actor@example.test', password: 'secret' })).rejects.toMatchObject({
    status: 429,
    message: 'Zbyt wiele prób. Spróbuj ponownie za 15 min.',
  })
  await expect(
    register({ displayName: 'Actor', email: 'actor@example.test', password: 'Long-password-1' }),
  ).rejects.toMatchObject({ status: 429, message: 'Zbyt wiele prób. Spróbuj ponownie za 60 min.' })
  await expect(createTeam({ name: 'Team', timezone: 'UTC' })).rejects.toMatchObject({
    status: 429,
    message: 'Zbyt wiele prób. Spróbuj ponownie za 2 min.',
  })
  await expect(createProject(team.id, { name: 'Project', description: null })).rejects.toMatchObject({
    status: 429,
    message: 'Zbyt wiele prób. Spróbuj ponownie później.',
  })
})
it('logs in using a fresh CSRF token and trimmed email', async () => {
  const fetcher = mockApi({ 'POST /api/auth/login': () => json(null, 204) })
  await login({ email: ' actor@example.test ', password: 'secret' })
  const [, options] = fetcher.mock.calls[1]!
  expect(options?.headers).toMatchObject({ 'X-CSRF-TOKEN': 'csrf' })
  expect(String(options?.body)).toBe('email=actor%40example.test&password=secret')
})
it.each([400, 401, 403, 404, 500])('maps history HTTP %s into a typed error', async status => {
  mockApi({ 'GET /api/time-entries': () => json({}, status) })
  await expect(getTimeEntryHistory(team.id, { projectId: '', from: '', to: '' }, 0)).rejects.toBeInstanceOf(ApiError)
})
const writes = [
  ['POST /api/teams', () => createTeam({ name: 'Team', timezone: 'UTC' }), team],
  ['POST /api/teams/team/projects', () => createProject(team.id, { name: 'Work', description: null }), project],
  [
    'PUT /api/teams/team/projects/project',
    () => updateProject(team.id, project.id, { name: 'Work', description: null }),
    project,
  ],
  ['POST /api/teams/team/projects/project/archive', () => archiveProject(team.id, project.id), project],
  [
    'POST /api/teams/team/invites',
    () => createInvitation({ teamId: team.id, expiresAt: '2026-12-01T00:00:00Z', maxUses: 1 }),
    {},
  ],
  ['POST /api/invites/token/accept', () => acceptInvitation('token'), team],
  ['POST /api/timer/start', () => startTimer({ teamId: team.id, projectId: project.id, description: null }), timer],
  ['POST /api/timer/stop', () => stopTimer({ entryId: entry.id, description: null }), timer],
  ['POST /api/timer/pause', () => changeTimerState({ action: 'pause', entryId: entry.id, description: null }), timer],
  [
    'POST /api/time-entries',
    () =>
      createManualTimeEntry({
        teamId: team.id,
        projectId: project.id,
        workDate: entry.workDate,
        durationSeconds: 60,
        description: null,
      }),
    timer,
  ],
  [
    'PATCH /api/time-entries/entry',
    () =>
      updateTimeEntry({
        id: entry.id,
        projectId: project.id,
        workDate: entry.workDate,
        durationSeconds: 60,
        description: null,
      }),
    timer,
  ],
  ['DELETE /api/time-entries/entry', () => deleteTimeEntry(entry.id), null],
  ['POST /api/auth/logout', () => logout(), null],
] as const
it.each(writes)('protects %s with CSRF and session cookies', async (key, operation, result) => {
  const fetcher = mockApi({ [key]: () => json(result, result === null ? 204 : 200) })
  await operation()
  expect(fetcher).toHaveBeenCalledTimes(2)
  expect(fetcher.mock.calls[1]![1]).toMatchObject({ credentials: 'include', headers: { 'X-CSRF-TOKEN': 'csrf' } })
})
it('returns history response metadata without discarding pagination', async () => {
  mockApi()
  expect(await getTimeEntryHistory(team.id, { projectId: '', from: '', to: '' }, 0)).toEqual(history())
})
it('reads without asking for a CSRF token', async () => {
  const fetcher = mockApi()
  await getTags(team.id, false)
  expect(fetcher).toHaveBeenCalledTimes(1)
  expect(fetcher.mock.calls[0]![1]).not.toHaveProperty('headers')
})
it('uploads a picture as multipart form data, not as JSON', async () => {
  const fetcher = mockApi({ 'PUT /api/account/avatar': () => json(null, 204) })
  await uploadAvatar(new Blob(['jpeg'], { type: 'image/jpeg' }))
  const [, options] = fetcher.mock.calls[1]!
  expect(options?.body).toBeInstanceOf(FormData)
  expect(options?.headers).toEqual({ 'X-CSRF-TOKEN': 'csrf' })
})
it('keeps the server refusal codes the pages act on', async () => {
  mockApi({
    'POST /api/account/password': () => json({ code: 'PASSWORD_NOT_SET' }, 400),
    'POST /api/account/google/unlink': () => json({ code: 'LAST_SIGN_IN_METHOD' }, 409),
  })
  await expect(changePassword({ currentPassword: 'old', newPassword: 'Long-password-1' })).rejects.toMatchObject({
    status: 400,
    code: 'PASSWORD_NOT_SET',
  })
  await expect(unlinkGoogle('secret')).rejects.toMatchObject({
    status: 409,
    code: 'LAST_SIGN_IN_METHOD',
    message: 'Nie możesz odłączyć Google, dopóki nie ustawisz hasła.',
  })
})
it('tells every request about an ended session, and the rate limit in the interface language', async () => {
  mockApi({
    [`GET /api/teams/${team.id}/tags`]: () => json(null, 401),
    'POST /api/teams': () => new Response(null, { status: 429, headers: { 'Retry-After': '120' } }),
  })
  await expect(getTags(team.id, false)).rejects.toMatchObject({
    status: 401,
    message: 'Sesja wygasła. Zaloguj się ponownie.',
  })
  document.documentElement.lang = 'en'
  try {
    await expect(createTeam({ name: 'Team', timezone: 'UTC' })).rejects.toMatchObject({
      status: 429,
      message: 'Too many attempts. Try again in 2 min.',
    })
  } finally {
    document.documentElement.lang = 'pl'
  }
})

it('confirms an address only with the password and tells a wrong password from a dead link', async () => {
  const fetcher = mockApi({ 'POST /api/auth/email-verification/confirm': () => json({ email: 'person@example.test' }) })
  await expect(confirmEmail({ token: 'link', password: 'Secret-2026' })).resolves.toBe('person@example.test')
  expect(JSON.parse(fetcher.mock.calls[1]![1]!.body as string)).toEqual({ token: 'link', password: 'Secret-2026' })

  mockApi({ 'POST /api/auth/email-verification/confirm': () => json({ code: 'WRONG_PASSWORD' }, 400) })
  await expect(confirmEmail({ token: 'link', password: 'wrong' })).rejects.toMatchObject({
    status: 400,
    code: 'WRONG_PASSWORD',
    message: 'Nieprawidłowe hasło do tego konta.',
  })
  mockApi({ 'POST /api/auth/email-verification/confirm': () => json({ status: 400 }, 400) })
  await expect(confirmEmail({ token: 'dead', password: 'Secret-2026' })).rejects.toMatchObject({
    status: 400,
    code: undefined,
    message: 'Link jest nieprawidłowy albo wygasł. Poproś o nowy link.',
  })
})
