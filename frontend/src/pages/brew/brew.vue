<template>
  <view class="page">
    <view class="sheet">
      <view v-if="!task">
        <input v-model="form.teaName" class="title" maxlength="64" placeholder="输入茶叶名称" />
        <view class="row">
          <picker :range="types" @change="selectType"><view class="field">{{ form.category || '茶类（选填）' }} ›</view></picker>
          <input v-model="form.temperature" type="number" maxlength="3" class="field" placeholder="水温 ℃（选填）" />
        </view>
        <view class="row">首泡时间（秒）<input v-model="form.baseSeconds" type="number" maxlength="5" class="field" /></view>
      </view>
      <view v-else>
        <view class="title">{{ task.teaName }}</view>
        <view class="muted">{{ task.category || '未选茶类' }}</view>
        <view class="row">
          <view>建议水温　{{ task.temperature ? task.temperature + '℃' : '未设置' }}</view>
          <view>{{ roundName(task.currentRound) }} · {{ task.totalSeconds }}秒</view>
        </view>
      </view>

      <view class="ring" :style="{ backgroundImage: ring }">
        <view class="dial">
          <text class="muted">{{ labels[timer.status] }}</text>
          <text class="time">{{ formatBrewTime(left) }}</text>
        </view>
      </view>
      <view v-if="timer.status !== 'FINISHED'" class="controls">
        <button @tap="adjust(-10)">−10 秒</button>
        <button @tap="adjust(10)">+10 秒</button>
      </view>

      <button v-if="timer.status === 'IDLE'" class="primary" @tap="start">开始冲泡</button>
      <button v-else-if="timer.status === 'RUNNING'" class="primary" @tap="timer.pause()">暂停计时</button>
      <button v-else-if="timer.status === 'PAUSED'" class="primary" @tap="timer.resume()">继续计时</button>
      <view v-else>
        <button class="primary" @tap="timer.next()">开始{{ roundName(task.currentRound + 1) }} · {{ suggested(task, task.currentRound + 1) }}秒</button>
        <button @tap="record">记录茶记</button>
      </view>
      <view class="row">
        <text>每泡增加时间</text>
        <picker :range="options" @change="changeIncrement">
          <view class="field">{{ increment ? increment + ' 秒' : '不递增' }} ›</view>
        </picker>
      </view>
      <view v-if="custom" class="row">
        <input v-model="manual" class="field" type="number" maxlength="5" placeholder="自定义秒数" />
        <button @tap="applyIncrement">应用</button>
      </view>
      <view v-if="task" class="controls">
        <button v-if="timer.status !== 'FINISHED'" @tap="timer.reset()">重置当前泡</button>
        <button @tap="finish">结束品饮</button>
      </view>
    </view>
    <view v-if="task && task.rounds.length" class="sheet">
      <view class="heading">本次冲泡记录</view>
      <view v-for="r in task.rounds" :key="r.round" class="row">
        <text>{{ roundName(r.round) }}</text>
        <text>{{ r.temperature ? r.temperature + '℃' : '—' }}</text>
        <text>{{ r.seconds }} 秒</text>
      </view>
    </view>
  </view>
</template>

<script setup>
import { computed, ref, watch } from 'vue'
import { onShow } from '@dcloudio/uni-app'
import { useBrewTimer, startBrewTask } from '@/store/brewTimer.js'
import { categories, clamp, formatBrewTime, incrementOK, isValidBrewTime, roundName, suggested } from '@/utils/brew-timer.mjs'

const timer = useBrewTimer()
const task = computed(() => timer.task)
const form = ref({})
const types = ['不选择', ...categories]
const labels = { IDLE: '准备冲泡', RUNNING: '正在冲泡', PAUSED: '已暂停', FINISHED: '茶已泡好' }
const options = ['不递增', '5 秒', '10 秒', '15 秒', '自定义']
const custom = ref(false)
const manual = ref('')
const increment = computed(() => (task.value || form.value).incrementSeconds)
const total = computed(() => task.value?.totalSeconds ?? clamp(Number(form.value.baseSeconds) || 1))
const left = computed(() => task.value?.remainingSeconds ?? total.value)
const ring = computed(() => 'conic-gradient(#175b43 ' + (360 * left.value / total.value) + 'deg, #e4ece3 0deg)')
watch(() => timer.draft, d => {
  form.value = { ...d, temperature: String(d.temperature ?? ''), baseSeconds: String(d.baseSeconds) }
  custom.value = false
}, { immediate: true })
onShow(() => timer.sync())

function tip(title) { uni.showToast({ title, icon: 'none' }) }
function selectType(e) { form.value.category = types[Number(e.detail.value)] === types[0] ? '' : types[Number(e.detail.value)] }
function adjust(n) {
  if (task.value) timer.adjust(n)
  else form.value.baseSeconds = String(clamp(total.value + n))
}
function changeIncrement(e) {
  const i = Number(e.detail.value)
  custom.value = i === 4
  manual.value = String(custom.value ? increment.value : [0, 5, 10, 15][i])
  if (!custom.value) applyIncrement()
}
function applyIncrement() {
  const n = Number(manual.value)
  if (!String(manual.value).trim() || !incrementOK(n)) return tip('请输入 0 至 86400 的整数')
  if (task.value) timer.setIncrement(n)
  else form.value.incrementSeconds = n
  custom.value = false
}
function start() {
  if (task.value) {
    if (task.value.status === 'IDLE') startBrewTask(task.value, true)
    return
  }
  const d = form.value
  if (!d.teaName.trim()) return tip('请输入茶叶名称')
  if (!isValidBrewTime(Number(d.baseSeconds))) return tip('首泡时间须为 1 至 86400 秒的整数')
  if (d.temperature && (!isValidBrewTime(Number(d.temperature)) || Number(d.temperature) > 100)) return tip('水温须为 1 至 100 的整数')
  if (custom.value) applyIncrement()
  if (custom.value) return
  const teaId = d.teaName.trim() === timer.draft.teaName ? d.teaId : null
  startBrewTask({ ...d, teaId }, true)
}
function finish() {
  const id = task.value.taskId
  uni.showModal({ title: '结束品饮', content: '结束后将清除本次记录，未保存的茶记不会自动提交。',
    success: r => { if (r.confirm && task.value?.taskId === id) timer.end() } })
}
function record() {
  uni.navigateTo({ url: '/pages/record/edit?source=brew&taskId=' + task.value.taskId })
}
</script>

<style scoped>
.page { padding: 30rpx 28rpx calc(64rpx + env(safe-area-inset-bottom)); color: #214b39; }
.sheet { background: #fffef8; border-radius: 32rpx; padding: 36rpx; margin-bottom: 26rpx; box-shadow: 0 12rpx 48rpx #2346320c; text-align: center; }
.title { font-size: 44rpx; font-weight: 600; min-height: 72rpx; word-break: break-all; }
.heading { font-size: 32rpx; font-weight: 600; text-align: left; }
.muted { font-size: 25rpx; color: #657a6b; }
.row, .controls { display: flex; justify-content: space-between; align-items: center; margin-top: 24rpx; gap: 16rpx; font-size: 26rpx; }
.field { width: 248rpx; background: #f3f5eb; padding: 18rpx 12rpx; border-radius: 16rpx; min-height: 40rpx; }
.ring, .dial { display: flex; justify-content: center; align-items: center; border-radius: 50%; }
.ring { margin: 44rpx auto 32rpx; width: 396rpx; height: 396rpx; background-color: #e4ece3; }
.dial { flex-direction: column; width: 364rpx; height: 364rpx; background: #fffef8; }
.time { font-size: 76rpx; font-weight: 600; font-variant-numeric: tabular-nums; }
button { margin: 16rpx 0 0; background: #e9f1e9; color: #175b43; border-radius: 48rpx; font-size: 28rpx; line-height: 84rpx; }
button::after { border: 0; }
.controls button { flex: 1; margin: 0; }
.primary { background: #175b43; color: #fffefa; margin-top: 28rpx; font-size: 32rpx; line-height: 96rpx; }
</style>
