<template>
  <view class="brew-card">
    <text class="brew-title">{{ card.teaName }} · 冲泡建议</text>
    <view class="brew-parameters">
      <view v-if="card.brewTemp != null" class="brew-parameter">
        <text class="parameter-label">建议水温</text>
        <text class="parameter-value">{{ card.brewTemp }}℃</text>
      </view>
      <view v-if="card.brewTime != null" class="brew-parameter">
        <text class="parameter-label">建议浸泡</text>
        <text class="parameter-value">{{ card.brewTime }} 秒</text>
      </view>
    </view>
    <BrewTimer
      v-if="isValidBrewTime(card.brewTime)"
      :card="card"
      :tea-name="card.teaName"
      :brew-time="card.brewTime"
    />
    <button v-else @tap="startBrewTask(card)">设置冲泡时间</button>
  </view>
</template>

<script setup>
import { startBrewTask } from '@/store/brewTimer.js'
import BrewTimer from '@/components/brew/BrewTimer.vue'
import { isValidBrewTime } from '@/utils/brew-timer.mjs'

defineProps({
  card: { type: Object, required: true },
  messageId: { type: [Number, String], required: true }
})
</script>

<style scoped>
.brew-card {
  margin-bottom: 16rpx;
  padding: 18rpx 20rpx;
  border: 1rpx solid #dce9de;
  border-radius: 16rpx;
  background: #f2f7f2;
}
.brew-title { display: block; color: #21533e; font-size: 26rpx; font-weight: 600; }
.brew-parameters { display: flex; gap: 20rpx; margin-top: 12rpx; }
.brew-parameter { flex: 1; }
.parameter-label { display: block; color: #586b60; font-size: 22rpx; }
.parameter-value { display: block; margin-top: 3rpx; color: #175b43; font-size: 30rpx; font-weight: 600; }
</style>
