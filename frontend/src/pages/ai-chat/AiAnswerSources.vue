<template>
  <view v-if="items.length" class="answer-sources">
    <text class="source-title">参考依据</text>
    <view class="source-list">
      <view v-for="item in items" :key="item.code" class="source-tag"
            :class="{ 'source-general': item.code === 'AI_GENERAL' }">
        <view class="source-dot" />
        <text>{{ item.label }}</text>
      </view>
    </view>
  </view>
</template>

<script setup>
import { computed } from 'vue'
import { normalizeAnswerSources, getAnswerSourceLabel } from '@/utils/ai-answer-sources.mjs'

const props = defineProps({ sources: { type: Array, default: () => [] } })
const items = computed(() => normalizeAnswerSources(props.sources).map(code => ({
  code, label: getAnswerSourceLabel(code)
})))
</script>

<style scoped>
.answer-sources { margin-top: 20rpx; padding-top: 16rpx; border-top: 1rpx solid #e4ede5; white-space: normal; }
.source-title { display: block; margin-bottom: 10rpx; color: #607467; font-size: 22rpx; line-height: 1.5; }
.source-list { display: flex; flex-wrap: wrap; align-items: center; gap: 10rpx; }
.source-tag {
  display: inline-flex;
  align-items: center;
  gap: 7rpx;
  padding: 6rpx 12rpx;
  border-radius: 10rpx;
  background: #edf4ed;
  color: #42684e;
  font-size: 22rpx;
  line-height: 1.5;
}
.source-dot { width: 8rpx; height: 8rpx; border-radius: 50%; background: #719779; }
.source-general { background: #f2f3ef; color: #5e695b; }
.source-general .source-dot { background: #929b8c; }
</style>
