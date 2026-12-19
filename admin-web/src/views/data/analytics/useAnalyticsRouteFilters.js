import { shallowRef, watch } from 'vue'
import {
  readFilterQuery, buildFilterQuery, sameFilterQuery, validateAnalyticsFilter,
} from '@/utils/analytics-filter'

// 路由为已生效条件的唯一来源；筛选表单保留未提交的草稿。
export function useAnalyticsRouteFilters({ getRoute, router, applyFilters, refresh }) {
  const filters = shallowRef(readFilterQuery(getRoute().query))
  let lastAppliedQuery

  watch(() => getRoute().query, (query) => {
    if (getRoute().path !== '/regional-analytics') return
    const next = readFilterQuery(query)
    const normalized = buildFilterQuery(next)
    if (!lastAppliedQuery || !sameFilterQuery(lastAppliedQuery, normalized)) {
      filters.value = next
      lastAppliedQuery = normalized
      applyFilters(next)
    }
    // 非法、重复、失效或无关参数不能进入统计请求。
    if (!sameFilterQuery(query, normalized)) {
      void router.replace({ query: normalized }).catch(() => {})
    }
  }, { immediate: true })

  async function submit(input) {
    const next = validateAnalyticsFilter(input)
    const query = buildFilterQuery(next)
    if (sameFilterQuery(getRoute().query, query)) {
      // 同条件重置/查询也同步草稿并允许重新加载。
      filters.value = next
      refresh()
      return
    }
    await router.replace({ query })
  }

  return { filters, submit }
}
