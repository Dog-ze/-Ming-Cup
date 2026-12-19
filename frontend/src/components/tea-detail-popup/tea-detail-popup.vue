<template>
  <view v-if="visible && tea" class="tea-detail-mask" @tap="close">
    <view class="tea-detail-dialog" @tap.stop>
      <view class="tea-detail-header">
        <text class="tea-detail-title">茶叶详情</text>
        <text class="tea-detail-close" @tap="close">×</text>
      </view>

      <scroll-view scroll-y class="tea-detail-content">
        <view class="tea-detail-hero">
          <image
            v-if="imageSrc && !imageFailed"
            class="tea-detail-image"
            :src="imageSrc"
            mode="aspectFill"
            @error="handleImageError"
          />
          <view v-else class="tea-detail-image tea-detail-placeholder">
            <text>茶</text>
          </view>
          <text class="tea-detail-name">{{ tea.name }}</text>
        </view>

        <view class="detail-row">
          <text class="detail-label">类别</text>
          <text class="detail-value">{{ tea.category || '暂无资料' }}</text>
        </view>
        <view class="detail-row">
          <text class="detail-label">风味特点</text>
          <text class="detail-value">{{ flavorsText }}</text>
        </view>
        <view class="detail-row">
          <text class="detail-label">咖啡因等级</text>
          <text class="detail-value">{{ tea.caffeine || '暂无资料' }}</text>
        </view>
        <view class="detail-row">
          <text class="detail-label">建议水温</text>
          <text class="detail-value">{{ tea.brewTemp == null ? '暂无资料' : `${tea.brewTemp}℃` }}</text>
        </view>
        <view class="detail-row">
          <text class="detail-label">建议冲泡时间</text>
          <text class="detail-value">{{ tea.brewTime == null ? '暂无资料' : `${tea.brewTime} 秒` }}</text>
        </view>
      </scroll-view>

      <button class="tea-detail-confirm" @tap="close">知道了</button>
    </view>
  </view>
</template>

<script setup>
import { computed, ref, watch } from 'vue'
import { resolveImageUrl } from '@/utils/image-url.js'

const props = defineProps({
  visible: { type: Boolean, default: false },
  tea: { type: Object, default: null }
})
const emit = defineEmits(['close'])
const imageFailed = ref(false)
const imageSrc = computed(() => resolveImageUrl(props.tea?.imageUrl || ''))
const flavorsText = computed(() => {
  const flavors = Array.isArray(props.tea?.flavors)
    ? props.tea.flavors.filter(Boolean)
    : []
  return flavors.length ? flavors.join('、') : '暂无资料'
})

watch(() => [props.visible, props.tea?.imageUrl], () => {
  imageFailed.value = false
})

function close() {
  emit('close')
}

function handleImageError() {
  imageFailed.value = true
}
</script>

<style scoped>
.tea-detail-mask {
  position: fixed;
  z-index: 20;
  top: 0;
  right: 0;
  bottom: 0;
  left: 0;
  display: flex;
  align-items: flex-end;
  background: rgba(24, 37, 30, .45);
}
.tea-detail-dialog {
  box-sizing: border-box;
  width: 100%;
  max-height: 82vh;
  padding: 36rpx 32rpx calc(32rpx + env(safe-area-inset-bottom));
  border-radius: 32rpx 32rpx 0 0;
  background: #ffffff;
  white-space: normal;
}
.tea-detail-header { display: flex; align-items: center; justify-content: space-between; }
.tea-detail-title { color: #175b43; font-size: 32rpx; font-weight: 600; }
.tea-detail-close { padding: 0 10rpx; color: #718578; font-size: 48rpx; line-height: 1; }
.tea-detail-content { max-height: 760rpx; margin-top: 24rpx; }
.tea-detail-hero { display: flex; align-items: center; gap: 24rpx; padding: 24rpx; border-radius: 16rpx; background: #f2f7f2; }
.tea-detail-image { flex-shrink: 0; width: 160rpx; height: 160rpx; border-radius: 16rpx; background: #e4efe5; }
.tea-detail-placeholder { display: flex; align-items: center; justify-content: center; color: #8daa98; font-size: 44rpx; }
.tea-detail-name { color: #21533e; font-size: 34rpx; font-weight: 600; }
.detail-row { display: flex; gap: 24rpx; padding: 20rpx 4rpx; border-bottom: 1rpx solid #edf2ed; }
.detail-label { flex-shrink: 0; width: 190rpx; color: #586b60; font-size: 25rpx; }
.detail-value { flex: 1; color: #26342d; font-size: 25rpx; line-height: 1.6; }
.tea-detail-confirm { margin-top: 24rpx; border: 0; border-radius: 14rpx; color: #ffffff; background: #175b43; font-size: 27rpx; line-height: 76rpx; }
.tea-detail-confirm::after { border: 0; }
</style>
