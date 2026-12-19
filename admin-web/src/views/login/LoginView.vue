<script setup>
import { onScopeDispose, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { login } from '@/api/admin-auth'
import { useAdminStore } from '@/stores/admin'
import { resolveAdminRedirect } from '@/router/admin-session-guard'
import { isCanceledAdminRequest } from '@/utils/request'

const router = useRouter()
const route = useRoute()
const adminStore = useAdminStore()
const formRef = ref()
const loading = ref(false)
const form = reactive({ username: '', password: '' })
const rules = {
  username: [
    { required: true, message: '请输入管理员账号', trigger: 'blur' },
    { max: 32, message: '管理员账号不能超过 32 个字符', trigger: 'blur' },
  ],
  password: [
    { required: true, message: '请输入密码', trigger: 'blur' },
    { min: 6, max: 72, message: '密码长度应为 6 至 72 个字符', trigger: 'blur' },
  ],
}

let active = true
onScopeDispose(() => { active = false })

async function submit() {
  if (loading.value || !formRef.value) return
  loading.value = true
  let session
  try {
    session = await adminStore.captureSession()
    if (!active || (adminStore.hasSession && !adminStore.isExpired)) return

    const valid = await formRef.value.validate().catch(() => false)
    if (!valid || !active) return
    const result = await login({ username: form.username.trim(), password: form.password }, session)
    if (!active || !await adminStore.setSession(result?.token, result, session)) return
  } catch (error) {
    if (!active || isCanceledAdminRequest(error)) return

    // If storage failed, keep the password intact and let the user retry.
    if (session) {
      try {
        if (!await adminStore.isCurrentSession(session)) return
        form.password = ''
      } catch {
        ElMessage.error('暂时无法读取本地登录状态，请重试')
        return
      }
    }

    const code = Number(error.businessCode)
    if (code === 42902 || error.response?.status === 429) {
      ElMessage.warning(error.response?.data?.msg
        || (code === 42902 ? error.message : '登录请求过于频繁，请稍后再试'))
    } else {
      ElMessage.error(code === 40103
        ? '账号已停用，请联系管理员'
        : error.message || '登录失败，请稍后重试')
    }
    return
  } finally {
    loading.value = false
  }

  if (!active) return
  ElMessage.success('登录成功')
  await router.replace(resolveAdminRedirect(route.query.redirect))
}
</script>

<template>
  <main class="login-page">
    <section class="login-card">
      <div class="identity"><span>茗</span><p>一盏茗 · 管理后台</p></div>
      <h1>管理员登录</h1>
      <p class="hint">用于管理用户、茶叶、茶食规则、店铺与推广数据。</p>
      <el-form ref="formRef" :model="form" :rules="rules" :disabled="loading" label-position="top" @submit.prevent="submit">
        <el-form-item label="管理员账号" prop="username"><el-input v-model="form.username" autocomplete="username" placeholder="请输入管理员账号" /></el-form-item>
        <el-form-item label="密码" prop="password"><el-input v-model="form.password" type="password" show-password autocomplete="current-password" placeholder="请输入密码" /></el-form-item>
        <el-button type="primary" native-type="submit" class="login-button" :loading="loading">{{ loading ? '登录中…' : '登录' }}</el-button>
      </el-form>
    </section>
  </main>
</template>

<style scoped>
.login-page { min-height: 100vh; display: grid; place-items: center; padding: 24px; background: radial-gradient(circle at top right, #dceee2, transparent 42%), #f5f7f4; }
.login-card { width: 430px; padding: 42px; border-radius: 18px; background: #fff; box-shadow: 0 18px 50px rgb(23 63 49 / 12%); }
.identity { display: flex; align-items: center; gap: 10px; color: #567063; }.identity span { display: grid; width: 34px; height: 34px; place-items: center; color: #fff; border-radius: 50%; background: #176244; font-weight: 700; }.identity p { margin: 0; font-size: 14px; }
h1 { margin: 28px 0 8px; color: #173f31; font-size: 28px; }.hint { margin: 0 0 28px; color: #7a9184; font-size: 14px; line-height: 1.7; }.login-button { width: 100%; margin-top: 8px; background: #176244; border-color: #176244; }.notice { margin: 22px 0 0; color: #99aa9f; text-align: center; font-size: 12px; line-height: 1.6; }
</style>
