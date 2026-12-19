<script setup>
import { ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { resolveAdminRedirect } from '@/router/admin-session-guard'

const route = useRoute()
const router = useRouter()
const loading = ref(false)

async function retry() {
  if (loading.value) return
  loading.value = true
  try {
    await router.replace(resolveAdminRedirect(route.query.redirect))
  } finally {
    loading.value = false
  }
}
</script>

<template>
  <main class="session-check">
    <section>
      <h1>暂时无法验证管理员身份</h1>
      <p>登录会话已保留，请检查网络连接后重试。</p>
      <el-button type="primary" :loading="loading" @click="retry">重新验证</el-button>
    </section>
  </main>
</template>

<style scoped>
.session-check { min-height: 100vh; display: grid; place-items: center; padding: 24px; background: #f5f7f4; }
section { width: min(100%, 480px); padding: 32px; border-radius: 18px; background: #fff; }
h1 { margin: 0; color: #173f31; font-size: 24px; }
p { margin: 16px 0 24px; color: #567063; }
</style>
