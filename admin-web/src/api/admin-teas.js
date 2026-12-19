import request from '@/utils/request'

export const getTeaPage = (params) => request.get('/admin/teas', { params })
export const getTeaDetail = (id) => request.get(`/admin/teas/${id}`)
export const createTea = (data, adminSession) => request.post('/admin/teas', data, { adminSession })
export const updateTea = (id, data, adminSession) => request.put(`/admin/teas/${id}`, data, { adminSession })
export const updateTeaStatus = (id, status, adminSession) => request.put(`/admin/teas/${id}/status`, { status }, { adminSession })
export const deleteTea = (id, adminSession) => request.delete(`/admin/teas/${id}`, { adminSession })
export const getTeaCategories = () => request.get('/admin/teas/categories')
