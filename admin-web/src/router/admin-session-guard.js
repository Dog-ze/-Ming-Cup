import { getCurrentAdmin } from '../api/admin-auth.js'
import { sameAdminSession } from '../stores/admin.js'
import { expireAdminSession, isAdminSessionInvalid } from '../utils/request.js'

const loginRoute = (redirect) => ({ path: '/login', query: { redirect } })
const retryRoute = (redirect) => ({ path: '/session-check', query: { redirect }, replace: true })

export function resolveAdminRedirect(value) {
  if (typeof value !== 'string' || !/^\/(?![\/\\])/.test(value)) return '/dashboard'

  const path = value.split(/[?#]/, 1)[0].replace(/\/+$/, '')
  return ['/login', '/session-check'].includes(path) ? '/dashboard' : value
}

export function createAdminSessionGuard(store, validate = getCurrentAdmin) {
  let validating = null

  function validateSession(session) {
    if (sameAdminSession(validating?.session, session)) return validating.promise

    const entry = { session, promise: null }
    entry.promise = Promise.resolve()
      .then(() => validate(session))
      .finally(() => {
        if (validating === entry) validating = null
      })
    validating = entry
    return entry.promise
  }

  return async (to) => {
    let session
    try {
      session = await store.captureSession()
    } catch {
      return to.meta.requiresAuth ? retryRoute(to.fullPath) : true
    }

    if (to.path === '/login') {
      return store.hasSession && !store.isExpired ? resolveAdminRedirect(to.query.redirect) : true
    }
    if (to.path === '/session-check') {
      const redirect = resolveAdminRedirect(to.query.redirect)
      return store.token ? true : loginRoute(redirect)
    }
    if (!to.meta.requiresAuth) return true

    if (!store.hasSession || store.isExpired) {
      try {
        return await store.clearSession(session) ? loginRoute(to.fullPath) : false
      } catch {
        return retryRoute(to.fullPath)
      }
    }

    try {
      const profile = await validateSession(session)
      if (!await store.updateProfile(profile, session)) return false
      to.meta.adminSession = session
      return true
    } catch (error) {
      try {
        if (!await store.isCurrentSession(session)) return false
        if (isAdminSessionInvalid(error)) {
          return await expireAdminSession(store, session, error) ? loginRoute(to.fullPath) : false
        }
      } catch {
        // A storage failure must not expose a protected route.
      }
      return retryRoute(to.fullPath)
    }
  }
}
