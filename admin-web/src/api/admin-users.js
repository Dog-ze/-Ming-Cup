import request from '../utils/request.js'

export const getUsers = (params) => request.get('/admin/users', { params })
export const getUserDetail = (id) => request.get(`/admin/users/${id}`)
export const updateUserStatus = (id, status, adminSession) => request.put(`/admin/users/${id}/status`, { status }, { adminSession })
export const grantUserPoints = (id, data, adminSession) => request.post(`/admin/users/${id}/points/grant`, data, { adminSession })
export const getUserPointConsumptions = (id, params) => request.get(`/admin/users/${id}/points/consumptions`, { params })
