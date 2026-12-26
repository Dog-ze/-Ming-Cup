<template>
  <view class="favorites">
    <view class="heading">
      <text class="title">我的收藏</text>
      <text v-if="total">{{ total }} 款 · 最近收藏优先</text>
    </view>
    <view v-for="tea in items" :key="tea.teaId" class="card" @tap="detailTea = tea">
      <image v-if="tea.imageUrl && !broken[tea.teaId]" class="photo" mode="aspectFill"
        :src="resolveImageUrl(tea.imageUrl)" @error="broken[tea.teaId] = true" />
      <view v-else class="photo placeholder">茶</view>
      <view class="info">
        <text class="name">{{ tea.name }}</text>
        <text class="meta">{{ [tea.category, ...tea.flavors.slice(0, 2)].filter(Boolean).join(' · ') }}</text>
        <view v-if="tea.brewTemp || tea.brewTime" class="meta">
          <text v-if="tea.brewTemp">{{ tea.brewTemp }}℃　</text>
          <text v-if="tea.brewTime">{{ tea.brewTime }} 秒</text>
        </view>
        <button style="margin-top:12rpx" @tap.stop="startBrewTask(tea)">开始冲泡</button>
      </view>
      <button :disabled="loading || removing !== null" @tap.stop="confirmRemove(tea)">★ 已收藏</button>
    </view>
    <view v-if="loading" class="hint">正在加载…</view>
    <view v-else-if="failed" class="hint" @tap="load(page === 0)">加载失败，点击重试</view>
    <view v-else-if="!items.length" class="card empty">
      <text class="name">还没有收藏茶叶</text>
      <text class="meta">在「今日一品」点一下 ☆，就能把喜欢的茶留在这里。</text>
      <button @tap="goHome">去看看今日茶建议</button>
    </view>
    <view v-else-if="hasMore" class="hint" @tap="load(false)">加载更多</view>
    <TeaDetailPopup :visible="detailTea !== null" :tea="detailTea" @close="detailTea = null" />
    <BrewTimerFloat />
  </view>
</template>

<script setup>
import { startBrewTask } from '@/store/brewTimer.js'
import BrewTimerFloat from '@/components/brew/BrewTimerFloat.vue'
import { ref, watch } from 'vue'
import { onShow, onUnload, onReachBottom, onPullDownRefresh, onBackPress } from '@dcloudio/uni-app'
import { authToken, authSessionVersion } from '@/utils/auth-session.js'
import { fetchFavorites, setFavorite } from '@/api/favorite.js'
import { resolveImageUrl } from '@/utils/image-url.js'
import TeaDetailPopup from '@/components/tea-detail-popup/tea-detail-popup.vue'

const items = ref([])
const broken = ref({})
const detailTea = ref(null)
const total = ref(0)
const page = ref(0)
const hasMore = ref(false)
const loading = ref(false)
const failed = ref(false)
const removing = ref(null)
let version = 0

function reset() {
  version++
  items.value = []
  page.value = total.value = 0
  detailTea.value = removing.value = null
  loading.value = failed.value = hasMore.value = false
}
watch(authSessionVersion, reset, { flush: 'sync' })
onUnload(reset)
onShow(() => {
  if (!authToken.value) {
    uni.redirectTo({ url: '/pages/login/login?redirect=%2Fpages%2Fprofile%2Fprofile' })
    return
  }
  load(true)
})
onPullDownRefresh(async () => {
  try { await load(true) } finally { uni.stopPullDownRefresh() }
})
onReachBottom(() => load(false))
onBackPress(() => {
  if (!detailTea.value) return false
  detailTea.value = null
  return true
})

function goHome() {
  uni.switchTab({ url: '/pages/home/home' })
}

async function load(refresh) {
  if (!authToken.value || removing.value !== null || (!refresh && (loading.value || !hasMore.value))) return
  const current = ++version
  loading.value = true
  failed.value = false
  try {
    const result = await fetchFavorites(refresh ? 1 : page.value + 1)
    if (version !== current) return
    items.value = refresh ? result.records : items.value.concat(result.records)
    page.value = result.page
    total.value = result.total
    hasMore.value = result.hasMore
  } catch {
    if (version !== current) return
    if (refresh) reset()
    failed.value = true
  } finally {
    if (version === current) loading.value = false
  }
}

function confirmRemove(tea) {
  if (loading.value || removing.value !== null) return
  const current = version
  removing.value = tea.teaId
  uni.showModal({
    title: '取消收藏',
    content: '确定取消收藏「' + tea.name + '」吗？',
    confirmText: '取消收藏',
    cancelText: '保留',
    confirmColor: '#175b43',
    success: async ({ confirm }) => {
      if (current !== version) return
      if (!confirm) {
        removing.value = null
        return
      }
      try {
        await setFavorite(tea.teaId, false, { operationSource: 'FAVORITES' })
        if (current === version) uni.showToast({ title: '已取消收藏', icon: 'none' })
      } catch {
        // 网络超时也可能已经写入，重新查询服务端状态。
      } finally {
        if (current === version) {
          removing.value = null
          await load(true)
        }
      }
    },
    fail: () => { if (current === version) removing.value = null }
  })
}
</script>

<style scoped>
.favorites {
  min-height: 100vh;
  padding: 48rpx 32rpx;
  box-sizing: border-box;
  color: #26342d;
  background: #faf8f2 url('@/static/images/app-background-tea.png') center / cover fixed;
}
.heading, .card { display: flex; align-items: center; }
.heading { justify-content: space-between; margin-bottom: 32rpx; color: #647d70; font-size: 24rpx; }
.title { font-size: 48rpx; color: #175b43; font-weight: 600; }
.card { padding: 28rpx 24rpx; margin-bottom: 22rpx; border-radius: 24rpx; background: #fff; box-shadow: 0 10rpx 30rpx rgba(38,52,45,.05); }
.photo { width: 112rpx; height: 112rpx; border-radius: 20rpx; }
.placeholder { text-align: center; line-height: 112rpx; background: #eff5ec; color: #52806a; }
.info { flex: 1; min-width: 0; margin: 0 20rpx; }
.name { font-size: 30rpx; font-weight: 600; }
.meta, .hint { display: block; color: #687e72; font-size: 24rpx; margin-top: 10rpx; }
.hint { padding: 24rpx; text-align: center; }
button { margin: 0; border-radius: 36rpx; background: #e5f3ea; color: #175b43; font-size: 24rpx; line-height: 62rpx; }
button::after { border: none; }
.empty { flex-direction: column; padding: 80rpx 32rpx; text-align: center; }
.empty button { margin-top: 36rpx; background: #175b43; color: #fff; padding: 0 36rpx; }
</style>
