import request from '@/utils/request'

export const getStorePage = (params) => request.get('/admin/pairing-stores', { params })
export const getStoreDetail = (id) => request.get(`/admin/pairing-stores/${id}`)
export const createStore = (data, adminSession) => request.post('/admin/pairing-stores', data, { adminSession })
export const updateStore = (id, data, adminSession) => request.put(`/admin/pairing-stores/${id}`, data, { adminSession })
export const updateStoreStatus = (id, status, adminSession) => request.put(`/admin/pairing-stores/${id}/status`, { status }, { adminSession })
export const updateStorePromotion = (id, data, adminSession) => request.put(`/admin/pairing-stores/${id}/promotion`, data, { adminSession })
export const deleteStore = (id, adminSession) => request.delete(`/admin/pairing-stores/${id}`, { adminSession })

export function uploadStoreImage(file, adminSession) {
  const formData = new FormData()
  formData.append('file', file)
  return request.post('/admin/pairing-stores/images', formData, { adminSession })
}
