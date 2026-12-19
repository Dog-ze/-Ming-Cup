import { createRouter, createWebHistory } from 'vue-router'
import AdminLayout from '@/layouts/AdminLayout.vue'
import LoginView from '@/views/login/LoginView.vue'
import SessionCheckView from '@/views/login/SessionCheckView.vue'
import { pinia } from '@/stores'
import { sameAdminSession, useAdminStore } from '@/stores/admin'
import { ADMIN_SESSION_EVENT_KEY } from '@/stores/admin-session-storage'
import { createAdminSessionGuard } from './admin-session-guard.js'
import { adminSessionExpiredEvent } from '@/utils/request'

const router = createRouter({
  history: createWebHistory(),
  routes: [
    { path: '/', redirect: '/dashboard' },
    { path: '/login', component: LoginView, meta: { title: '管理员登录' } },
    { path: '/session-check', component: SessionCheckView, meta: { title: '重新验证管理员身份' } },
    {
      path: '/',
      component: AdminLayout,
      meta: { requiresAuth: true },
      children: [
        { path: '/dashboard', component: () => import('@/views/dashboard/DashboardView.vue'), meta: { title: '工作台', requiresAuth: true } },
        { path: '/users', component: () => import('@/views/users/UserListView.vue'), meta: { title: '用户管理', requiresAuth: true } },
        { path: '/tea-knowledge', component: () => import('@/views/tea/TeaKnowledgeView.vue'), meta: { title: '茶叶知识库', requiresAuth: true } },
        { path: '/pairing-rules', component: () => import('@/views/pairing/PairingRuleView.vue'), meta: { title: '茶食规则', requiresAuth: true } },
        { path: '/stores', component: () => import('@/views/stores/StoreManagementView.vue'), meta: { title: '店铺与推广', requiresAuth: true } },
        { path: '/user-data', component: () => import('@/views/data/UserDataOverviewView.vue'), meta: { title: '用户数据', requiresAuth: true } },
        { path: '/regional-analytics', component: () => import('@/views/data/RegionalAnalyticsView.vue'), meta: { title: '地区偏好分析', requiresAuth: true } },
        { path: '/tea-records', redirect: '/user-data' },
        { path: '/questionnaires', redirect: '/user-data' },
        { path: '/ai-management', component: () => import('@/views/ai/AiManagementView.vue'), meta: { title: 'AI 问答管理', requiresAuth: true } },
        { path: '/operation-logs', component: () => import('@/views/logs/OperationLogView.vue'), meta: { title: '操作日志', requiresAuth: true } },
      ],
    },
    { path: '/:pathMatch(.*)*', redirect: '/dashboard' },
  ],
})

const store = useAdminStore(pinia)
router.beforeEach(createAdminSessionGuard(store))

let renderedSession
router.afterEach((to, _from, failure) => {
  if (!failure) renderedSession = to.meta.adminSession ?? store.sessionSnapshot()
})

window.addEventListener(adminSessionExpiredEvent, () => {
  const current = router.currentRoute.value
  if (current.path !== '/login') {
    void router.replace({ path: '/login', query: { redirect: current.fullPath } })
  }
})

async function syncSession() {
  try {
    const current = await store.restore()
    if (renderedSession && !sameAdminSession(renderedSession, current)) window.location.reload()
  } catch {
    // Navigation and requests check storage again before using the session.
  }
}

window.addEventListener('storage', (event) => {
  if (event.key === ADMIN_SESSION_EVENT_KEY) void syncSession()
})
window.addEventListener('focus', () => { void syncSession() })

export default router
