<template>
  <view class="overlay">
    <view class="backdrop" @tap="emit('close')" @touchmove.stop.prevent="noop" />
    <view class="sheet" role="dialog" aria-label="为什么推荐">
      <view class="header" @touchmove.stop.prevent="noop">
        <text>为什么推荐</text>
        <button @tap="emit('close')">关闭</button>
      </view>
      <scroll-view scroll-y class="body">
        <view class="content">
          <text class="title">{{ info.name }}</text>
          <text class="subtitle">{{ info.category }} · {{ info.flavors.join('、') || '风味待补充' }}</text>
          <view v-for="item in info.details" :key="item.code" class="entry">
            <text class="label" :style="item.style">{{ item.title }}</text>
            <text class="description">{{ item.description }}</text>
          </view>
          <text v-if="!info.details.length" class="description">这款茶暂无详细推荐依据。</text>
          <view class="brew">
            <text>冲泡建议</text>
            <text class="description">{{ info.brew || '暂无冲泡参数，请参考茶叶包装说明。' }}</text>
          </view>
        </view>
      </scroll-view>
    </view>
  </view>
</template>

<script setup>
import { computed } from 'vue'
import { describeTea } from '@/utils/recommend-reasons.mjs'

const props = defineProps({ tea: { type: Object, required: true } })
const emit = defineEmits(['close'])
const info = computed(() => describeTea(props.tea))
function noop() {}
</script>

<style scoped>
.overlay, .backdrop { position: fixed; inset: 0; }
.overlay { z-index: 2000; display: flex; align-items: flex-end; }
.backdrop { background: rgba(21, 40, 31, .42); }
.sheet { position: relative; width: 100%; background: #fffefa; border-radius: 36rpx 36rpx 0 0;
  padding-bottom: calc(28rpx + env(safe-area-inset-bottom)); animation: rise .2s ease-out; }
@keyframes rise { from { transform: translateY(100%); } to { transform: translateY(0); } }
.header { display: flex; align-items: center; justify-content: space-between; color: #175b43;
  padding: 22rpx 34rpx; font-size: 32rpx; font-weight: 600; border-bottom: 1px solid #e4ebe3; }
button { margin: 0; padding: 0 22rpx; line-height: 72rpx; font-size: 26rpx; color: #175b43; background: #e9f2eb; }
button::after { border: none; }
.body { height: 62vh; overscroll-behavior: contain; }
.body :deep(.uni-scroll-view) { overscroll-behavior: contain; }
.content { padding: 30rpx 36rpx; word-break: break-all; }
.title { display: block; font-size: 36rpx; font-weight: 600; }
.subtitle, .description { display: block; margin-top: 12rpx; font-size: 27rpx; color: #516759; line-height: 1.65; }
.entry, .brew { margin-top: 30rpx; }
.label { display: inline-block; padding: 7rpx 16rpx; font-size: 25rpx; border-radius: 12rpx; }
.brew { padding: 22rpx; background: #f5f3ea; color: #69502e; font-size: 28rpx; border-radius: 16rpx; }
</style>
