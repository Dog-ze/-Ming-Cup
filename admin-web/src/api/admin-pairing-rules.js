import request from '@/utils/request'

export const getPairingRulePage = (params) => request.get('/admin/pairing-rules', { params })
export const getPairingRule = (id) => request.get(`/admin/pairing-rules/${id}`)
export const createPairingRule = (data, adminSession) => request.post('/admin/pairing-rules', data, { adminSession })
export const updatePairingRule = (id, data, adminSession) => request.put(`/admin/pairing-rules/${id}`, data, { adminSession })
export const deletePairingRule = (id, adminSession) => request.delete(`/admin/pairing-rules/${id}`, { adminSession })
