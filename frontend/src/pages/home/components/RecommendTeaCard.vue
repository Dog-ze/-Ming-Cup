<template>
  <view class="card">
    <view class="head">
      <image v-if="imageUrl && !failed" :src="imageUrl" class="photo" mode="aspectFill" @error="failed = true" />
      <view v-else class="photo placeholder">茶</view>
      <view class="identity">
        <text class="name">{{ info.name }}</text>
        <text class="meta">{{ info.category }}{{ info.flavors.length ? ' · ' + info.flavors[0] : '' }}</text>
      </view>
      <button class="save" :class="{ active: favorite }" :disabled="disabled" @tap.stop="emit('favorite')">
        {{ saving ? '保存中' : checking ? (loading ? '加载中' : '重试') : favorite ? '★ 已收藏' : '☆ 收藏' }}
      </button>
    </view>
    <RecommendReasonTags :tags="info.tags" />
    <text v-if="info.summary" class="summary">{{ info.summary }}</text>
    <text v-if="info.brew" class="brew">{{ info.brew }}</text>
    <button class="why" @tap.stop="startBrewTask(tea)">开始冲泡</button>
    <button class="why" @tap="emit('explain')">为什么推荐 ›</button>
  </view>
</template>

<script setup>
import { startBrewTask } from '@/store/brewTimer.js'
import { computed, ref, watch } from 'vue'
import { resolveImageUrl } from '@/utils/image-url.js'
import { describeTea } from '@/utils/recommend-reasons.mjs'
import RecommendReasonTags from './RecommendReasonTags.vue'

const props = defineProps({
  tea: { type: Object, required: true },
  favorite: Boolean, disabled: Boolean, checking: Boolean, loading: Boolean, saving: Boolean
})
const emit = defineEmits(['favorite', 'explain'])
const info = computed(() => describeTea(props.tea))
const imageUrl = computed(() => resolveImageUrl(props.tea.imageUrl))
const failed = ref(false)
watch(imageUrl, () => { failed.value = false })
</script>

<style scoped>
.card { margin-top: 28rpx; padding: 26rpx; border: 1px solid #e7ece4; border-radius: 24rpx; background: #fffefa; }
.head { display: flex; align-items: center; gap: 18rpx; }
.photo { width: 106rpx; height: 106rpx; flex: none; border-radius: 20rpx; }
.placeholder { text-align: center; line-height: 106rpx; background: #e4efe6; color: #175b43; font-size: 40rpx; }
.identity { flex: 1; min-width: 0; }
.name, .meta { display: block; overflow: hidden; white-space: nowrap; text-overflow: ellipsis; }
.name { font-size: 32rpx; font-weight: 600; color: #234333; }
.meta { margin-top: 8rpx; font-size: 24rpx; color: #617366; }
button { margin: 0; padding: 0; font-size: 25rpx; color: #175b43; }
button::after { border: 0; }
.save { flex: none; width: 148rpx; line-height: 68rpx; border: 1px solid #abc7b8; border-radius: 36rpx; background: white; }
.active { background: #e5f3ea; }
.summary, .brew { display: block; font-size: 26rpx; line-height: 1.65; margin-top: 18rpx; word-break: break-all; }
.brew { padding: 16rpx 18rpx; background: #f5f3ea; color: #69502e; border-radius: 14rpx; }
.why { margin-top: 20rpx; background: #e9f2eb; line-height: 80rpx; border-radius: 16rpx; }
</style>
