import request from '../utils/request.js'

export const login = (data, adminSession) =>
  request.post('/admin/auth/login', data, { adminSession, adminAuthMode: 'login' })

export const getCurrentAdmin = (adminSession) =>
  request.get('/admin/auth/me', { adminSession, adminAuthMode: 'validate' })

export const logout = (adminSession) =>
  request.post('/admin/auth/logout', undefined, { adminSession, adminAuthMode: 'logout' })
