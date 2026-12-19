import { isCanceledAdminRequest } from '../../utils/request.js'
import { onScopeDispose, reactive, ref, shallowRef } from 'vue'
import { buildFilters, emptyFilters } from '../../utils/ai-log.js'

// 列表与抽屉各自管理一个请求。即使取消后仍收到旧响应，也不能覆盖当前页面。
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
  return { data, loading, error, load, clear }
}

export function useAiLogs(fetchPage, {
  createFilters = emptyFilters, serializeFilters = buildFilters, initialFilters = {},
} = {}) {
  const form = reactive({ ...createFilters(), ...initialFilters, dateRange: [...(initialFilters.dateRange ?? [])] })
  const page = ref(1)
  const pageSize = ref(10)
  // 翻页和刷新沿用最后一次提交的条件。
  // 首次刷新直接查询概览对应的明细，不先请求无条件列表。
  const appliedFilters = shallowRef(serializeFilters(form))

  const request = useLatestRequest(async (params, signal) => {
    let current = params.page
    while (!signal.aborted) {
      const result = await fetchPage({ ...params, page: current }, signal)
      if (signal.aborted) return
      if (!Array.isArray(result?.list) || !Number.isSafeInteger(result.total) || result.total < 0) {
        throw new Error('问答记录返回格式异常')
      }
      const last = Math.max(1, Math.ceil(result.total / params.pageSize))
      if (current <= last) {
        page.value = current
        return result
      }
      current = last
    }
  })

  function refresh() {
    return request.load({ ...appliedFilters.value, page: page.value, pageSize: pageSize.value })
  }

  function search() {
    appliedFilters.value = serializeFilters(form)
    page.value = 1
    return refresh()
  }

  function reset() {
    Object.assign(form, createFilters())
    return search()
  }

  function changePage(next) {
    if (page.value === next) return
    page.value = next
    return refresh()
  }

  function changeSize(next) {
    if (pageSize.value === next) return
    pageSize.value = next
    page.value = 1
    return refresh()
  }

  const { data, error, loading } = request
  function patchApplied(patch) {
    const next = { ...appliedFilters.value, ...patch }
    for (const key of Object.keys(patch)) if (!next[key]) delete next[key]
    appliedFilters.value = next
    page.value = 1
    return refresh()
  }

  return { form, page, pageSize, data, loading, error, refresh, search, reset, changePage, changeSize,
    appliedFilters, patchApplied }
}
