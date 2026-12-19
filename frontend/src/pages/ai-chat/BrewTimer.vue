<template>
  <view v-if="available" class="brew-timer">
    <button v-if="!expanded && !isCurrent" class="timer-entry" @tap="openTimer">
      开始冲泡计时
    </button>
    <view v-else class="timer-panel">
      <view class="timer-header">
        <text class="timer-title">{{ statusText }}</text>
        <text v-if="status === 'idle' && !starting" class="timer-close" @tap="expanded = false">收起</text>
      </view>
      <view class="timer-display">
        <button v-if="status === 'idle'" class="adjust-button"
                :disabled="starting || selectedSeconds <= 1" @tap="adjustTime(-1)">−10秒</button>
        <text class="timer-number">{{ displayTime }}</text>
        <button v-if="status === 'idle'" class="adjust-button"
                :disabled="starting || selectedSeconds >= 86400" @tap="adjustTime(1)">+10秒</button>
      </view>
      <view v-if="status !== 'idle'" class="progress-track">
        <view class="progress-bar" :style="{ width: progress + '%' }" />
      </view>
      <text v-if="status === 'finished'" class="finish-tip">茶已泡好，可以出汤了。</text>
      <text v-else-if="status === 'idle'" class="timer-hint">可根据个人口味调整浸泡时间</text>
      <view class="timer-actions">
        <button v-if="status === 'idle' || status === 'finished'" class="primary-button"
                :disabled="starting" @tap="startTimer">{{ status === 'finished' ? '重新计时' : '开始计时' }}</button>
        <button v-if="status === 'running'" class="primary-button" @tap="pauseTimer">暂停</button>
        <button v-if="status === 'paused'" class="primary-button" @tap="resumeTimer">继续计时</button>
        <button class="secondary-button" :disabled="starting" @tap="resetTimer">重置</button>
      </view>
    </view>
  </view>
</template>

<script setup>
import { computed, inject, ref, watch } from 'vue'
import { BREW_TIMER_KEY, formatBrewTime, isValidBrewTime } from './useBrewTimer.js'

const props = defineProps({
  messageId: { type: [Number, String], required: true },
  teaName: { type: String, required: true },
  brewTime: { type: Number, required: true }
})
const timer = inject(BREW_TIMER_KEY, null)
const expanded = ref(false)
const starting = ref(false)
const selectedSeconds = ref(props.brewTime)
const available = computed(() => Boolean(timer) && isValidBrewTime(props.brewTime) && Boolean(props.teaName?.trim()))
const isCurrent = computed(() => timer?.state.messageId === props.messageId)
const status = computed(() => isCurrent.value ? timer.state.status : 'idle')
const labels = { idle: '冲泡计时', running: '正在冲泡', paused: '已暂停', finished: '冲泡完成' }
const statusText = computed(() => labels[status.value])
const displayTime = computed(() => formatBrewTime(isCurrent.value ? timer.state.remaining : selectedSeconds.value))
const progress = computed(() => {
  if (!isCurrent.value || !timer.state.totalSeconds) return 0
  return Math.min(100, Math.max(0, timer.state.remaining / timer.state.totalSeconds * 100))
})

watch(() => props.brewTime, value => { selectedSeconds.value = value })
watch(isCurrent, (current, previous) => {
  if (previous && !current) {
    selectedSeconds.value = props.brewTime
    if (timer.state.messageId !== null) expanded.value = false
  }
})

function openTimer() {
  selectedSeconds.value = props.brewTime
  expanded.value = true
}

function adjustTime(direction) {
  if (status.value === 'idle' && !starting.value) {
    selectedSeconds.value = timer.adjust(selectedSeconds.value, direction)
  }
}

async function startTimer() {
  if (!available.value || starting.value) return
  starting.value = true
  try {
    if (await timer.start(props.messageId, props.teaName, props.brewTime, selectedSeconds.value)) {
      expanded.value = true
    }
  } finally {
    starting.value = false
  }
}

function pauseTimer() { timer.pause(props.messageId) }
function resumeTimer() { timer.resume(props.messageId) }
function resetTimer() {
  timer.reset(props.messageId)
  selectedSeconds.value = props.brewTime
  expanded.value = true
}
</script>

<style scoped>
.brew-timer { margin-top: 18rpx; padding-top: 16rpx; border-top: 1rpx solid #dce8de; }
.brew-timer button { margin: 0; padding: 0; border: none; font-weight: 500; }
.brew-timer button::after { border: none; }
.timer-entry { width: 100%; height: 66rpx; line-height: 66rpx; border-radius: 16rpx; background: #e1eee4; color: #175b43; font-size: 25rpx; }
.timer-panel { width: 100%; }
.timer-header { display: flex; align-items: center; justify-content: space-between; }
.timer-title { color: #21533e; font-size: 25rpx; font-weight: 600; }
.timer-close { padding: 6rpx 0 6rpx 20rpx; color: #667e6e; font-size: 23rpx; }
.timer-display { display: flex; align-items: center; justify-content: center; gap: 10rpx; margin: 22rpx 0; }
.timer-number { flex: 1; min-width: 0; text-align: center; color: #175b43; font-size: 46rpx; font-weight: 600; line-height: 1.3; font-variant-numeric: tabular-nums; }
.adjust-button { flex: 0 0 86rpx; height: 54rpx; line-height: 54rpx; border-radius: 14rpx; background: #e3eee5; color: #38684c; font-size: 21rpx; white-space: nowrap; }
.progress-track { height: 8rpx; overflow: hidden; border-radius: 8rpx; background: #dce9de; }
.progress-bar { height: 100%; border-radius: 8rpx; background: #39805c; transition: width 0.25s linear; }
.timer-hint { display: block; margin: 12rpx 0; color: #627668; font-size: 21rpx; text-align: center; }
.finish-tip { display: block; margin-top: 18rpx; color: #356c49; font-size: 25rpx; text-align: center; }
.timer-actions { display: flex; gap: 14rpx; margin-top: 20rpx; }
.primary-button, .secondary-button { flex: 1; height: 66rpx; line-height: 66rpx; border-radius: 16rpx; font-size: 25rpx; }
.primary-button { background: #175b43; color: #fff; }
.secondary-button { background: #e2eee4; color: #175b43; }
.brew-timer button[disabled] { opacity: 0.5; }
</style>
