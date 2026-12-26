<template>
  <view v-if="timer.task" class="brew-float" @tap.stop="openBrew">
    <text class="name">🍵 {{ timer.task.teaName }}</text>
    <text>{{ label }}{{ timer.status === 'FINISHED' ? '' : formatBrewTime(timer.task.remainingSeconds) }}</text>
  </view>
</template>

<script setup>
import { computed } from 'vue'
import { useBrewTimer, openBrew } from '@/store/brewTimer.js'
import { formatBrewTime } from '@/utils/brew-timer.mjs'
const timer = useBrewTimer()
const label = computed(() => ({ FINISHED: '茶已泡好', PAUSED: '暂停 ', IDLE: '待开始 ' }[timer.status] || ''))
</script>

<style scoped>
.brew-float { position: fixed; right: 24rpx; bottom: calc(184rpx + env(safe-area-inset-bottom)); z-index: 38; display: flex; gap: 22rpx; align-items: center; padding: 20rpx 28rpx; border-radius: 60rpx; color: #fffaf0; background: #175b43; box-shadow: 0 8rpx 24rpx #163d302b; font-size: 26rpx; font-variant-numeric: tabular-nums; }
.name { max-width: 260rpx; overflow: hidden; white-space: nowrap; text-overflow: ellipsis; }
</style>
