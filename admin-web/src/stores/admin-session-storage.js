const DB_NAME = 'admin-web-auth'
const STORE = 'sessions'
const KEY = 'current'
export const ADMIN_SESSION_EVENT_KEY = 'admin_session_changed'

let opening

function openDatabase() {
  opening ||= new Promise((resolve, reject) => {
    const request = indexedDB.open(DB_NAME, 1)
    request.onupgradeneeded = () => request.result.createObjectStore(STORE)
    request.onsuccess = () => {
      const db = request.result
      db.onversionchange = () => {
        db.close()
        opening = null
      }
      resolve(db)
    }
    request.onerror = () => reject(request.error)
  }).catch((error) => {
    opening = null
    throw error
  })
  return opening
}

const profileFields = ['id', 'username', 'displayName', 'expiresAt']

export function pickAdminProfile(profile) {
  return Object.fromEntries(profileFields.map((field) => [field, profile[field]]))
}

function readLegacySession() {
  let token = ''
  let profile = null
  try {
    const saved = JSON.parse(localStorage.getItem('admin_session') || 'null')
    if (saved) {
      token = saved.token
      profile = saved.profile
    } else {
      token = localStorage.getItem('admin_token')
      profile = JSON.parse(localStorage.getItem('admin_profile') || 'null')
    }
  } catch {
    // Unavailable or unreadable legacy data does not prevent opening IndexedDB.
  }
  return {
    token: typeof token === 'string' ? token : '',
    profile: profile && typeof profile === 'object' ? pickAdminProfile(profile) : null,
    sessionVersion: 0,
  }
}

export function sameAdminSession(a, b) {
  return Boolean(a && b && a.token === b.token && a.sessionVersion === b.sessionVersion)
}

function signalChange() {
  try {
    // The signal carries no credentials. IndexedDB remains authoritative.
    localStorage.setItem(ADMIN_SESSION_EVENT_KEY,
      crypto.getRandomValues(new Uint32Array(4)).join('-'))
  } catch {
    // Other tabs can still read the committed session on their next request or focus.
  }
}

export const adminSessionStorage = {
  async transact(change) {
    const db = await openDatabase()
    let changed = false
    let migrated = false
    const result = await new Promise((resolve, reject) => {
      // Reads, migration and conditional writes share the same transaction queue in all tabs.
      const tx = db.transaction(STORE, 'readwrite')
      const sessions = tx.objectStore(STORE)
      const get = sessions.get(KEY)
      let result
      let error

      get.onsuccess = () => {
        try {
          migrated = !get.result
          const previous = get.result ?? readLegacySession()
          const next = change?.(previous)
          result = { session: next ?? previous, applied: Boolean(next) }
          if (migrated || (next && next !== previous)) sessions.put(result.session, KEY)
          changed = Boolean(next && next !== previous)
        } catch (cause) {
          error = cause
          tx.abort()
        }
      }
      tx.oncomplete = () => resolve(result)
      tx.onabort = () => reject(error ?? tx.error ?? new Error('管理员会话存储操作已中止'))
    })

    if (migrated) {
      try {
        for (const key of ['admin_session', 'admin_token', 'admin_profile']) localStorage.removeItem(key)
      } catch {
        // The committed IndexedDB record takes precedence over legacy data.
      }
    }
    if (changed) signalChange()
    return result
  },
}
