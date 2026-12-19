import { isCanceledAdminRequest } from '../../../utils/request.js'
import { onScopeDispose, ref, shallowRef } from 'vue'

// 各地区偏好模块各自管理请求。取消或过期的响应不能覆盖当前筛选结果。
export function useLatestRequest(fetchData) {
  const data = shallowRef(null)
  const error = ref('')
  const loading = ref(false)
  let active

  function clear() {
    active?.abort()
    active = null
    data.value = null
    error.value = ''
    loading.value = false
  }

  async function load(input) {
    active?.abort()
    const current = new AbortController()
    active = current
    loading.value = true
    error.value = ''
    data.value = null
    try {
      const result = await fetchData(input, current.signal)
      if (active === current) data.value = result
    } catch (cause) {
      if (active !== current || isCanceledAdminRequest(cause)) return
      data.value = null
      error.value = cause?.message || '加载失败，请重试'
    } finally {
      if (active === current) {
        loading.value = false
        active = null
      }
    }
  }

  onScopeDispose(clear)
  return { data, error, loading, load, clear }
}
