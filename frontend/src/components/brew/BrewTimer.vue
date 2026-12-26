<template>
  <view v-if="available" class="brew-timer">
    <button v-if="!expanded && status === 'idle'" class="timer-entry" @tap="openTimer">
      开始冲泡计时
    </button>
    <view v-else class="timer-panel">
      <view class="timer-header">
        <text class="timer-title">{{ statusText }}</text>
        <text v-if="status === 'idle' && !starting" class="timer-close" @tap="expanded = false">收起</text>
      </view>
      <view class="timer-display">
        <button v-if="status === 'idle'" class="adjust-button"
                :disabled="starting || displaySeconds <= 1" @tap="adjustTime(-1)">−10秒</button>
        <text class="timer-number">{{ displayTime }}</text>
        <button v-if="status === 'idle'" class="adjust-button"
                :disabled="starting || displaySeconds >= 86400" @tap="adjustTime(1)">+10秒</button>
      </view>
      <view v-if="status !== 'idle'" class="progress-track">
        <view class="progress-bar" :style="{ width: progress + '%' }" />
      </view>
      <text v-if="status === 'finished'" class="finish-tip">茶已泡好，可以出汤了。</text>
      <text v-else-if="status === 'idle'" class="timer-hint">可根据个人口味调整浸泡时间</text>
      <view class="timer-actions">
        <button v-if="status === 'idle'" class="primary-button"
                :disabled="starting" @tap="startTimer">开始计时</button>
        <button v-if="status === 'running'" class="primary-button" @tap="pauseTimer">暂停</button>
        <button v-if="status === 'paused'" class="primary-button" @tap="resumeTimer">继续计时</button>
        <button v-if="status === 'finished'" class="primary-button" @tap="timer.next()">下一泡</button>
        <button v-else class="secondary-button" :disabled="starting" @tap="resetTimer">重置</button>
      </view>
      <button v-if="isCurrent" class="timer-entry" @tap="openBrew">智能冲泡 · 查看记录</button>
    </view>
  </view>
</template>

<script setup>
import { computed, ref, watch } from 'vue'
import { clamp, formatBrewTime, isValidBrewTime, sameTea } from '@/utils/brew-timer.mjs'
import { useBrewTimer, startBrewTask, openBrew } from '@/store/brewTimer.js'

const props = defineProps({
  card: { type: Object, required: true },
  teaName: { type: String, required: true },
  brewTime: { type: Number, required: true }
})
const timer = useBrewTimer()
const expanded = ref(false)
const starting = ref(false)
const selectedSeconds = ref(props.brewTime)
const available = computed(() => Boolean(timer) && isValidBrewTime(props.brewTime) && Boolean(props.teaName?.trim()))
const isCurrent = computed(() => sameTea(timer.task, props.card))
const status = computed(() => isCurrent.value ? timer.status.toLowerCase() : 'idle')
const labels = { idle: '冲泡计时', running: '正在冲泡', paused: '已暂停', finished: '冲泡完成' }
const statusText = computed(() => labels[status.value])
const displaySeconds = computed(() => isCurrent.value ? timer.task.remainingSeconds : selectedSeconds.value)
const displayTime = computed(() => formatBrewTime(displaySeconds.value))
const progress = computed(() => {
  if (!isCurrent.value || !timer.task.totalSeconds) return 0
  return Math.min(100, Math.max(0, timer.task.remainingSeconds / timer.task.totalSeconds * 100))
})

watch(() => props.brewTime, value => { selectedSeconds.value = value })
watch(isCurrent, (current, previous) => {
  if (previous && !current) {
    selectedSeconds.value = props.brewTime
    if (timer.task) expanded.value = false
  }
})

function openTimer() {
  selectedSeconds.value = props.brewTime
  expanded.value = true
}

function adjustTime(direction) {
  if (status.value === 'idle' && !starting.value) {
    if (isCurrent.value) return timer.adjust(direction * 10)
    selectedSeconds.value = clamp(selectedSeconds.value + 10 * direction)
  }
}

async function startTimer() {
  if (!available.value || starting.value) return
  starting.value = true
  try {
    if (await startBrewTask({ ...props.card, baseSeconds: selectedSeconds.value }, true)) {
      expanded.value = true
    }
  } finally {
    starting.value = false
  }
}

function pauseTimer() { timer.pause() }
function resumeTimer() { timer.resume() }
function resetTimer() {
  if (isCurrent.value) {
    if (timer.task.currentRound === 1) timer.end()
    else timer.reset()
  }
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
