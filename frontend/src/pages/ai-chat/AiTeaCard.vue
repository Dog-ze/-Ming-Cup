<template>
  <view class="tea-card">
    <view class="tea-main">
      <image
        v-if="imageSrc && !imageFailed"
        class="tea-image"
        :src="imageSrc"
        mode="aspectFill"
        @error="handleImageError"
      />
      <view v-else class="tea-image tea-image-placeholder">
        <text>茶</text>
      </view>

      <view class="tea-info">
        <view class="tea-title-row">
          <text class="tea-name">{{ card.name }}</text>
          <button
            class="favorite-button"
            :class="{ 'favorite-active': favorite }"
            :disabled="favoriteDisabled"
            @tap.stop="toggleFavorite"
          >
            {{ favoriteLabel }}
          </button>
        </view>
        <view class="tea-meta">
          <text v-if="card.category" class="tea-category">{{ card.category }}</text>
          <text v-for="flavor in card.flavors" :key="flavor" class="tea-flavor">{{ flavor }}</text>
        </view>
        <text v-if="card.brewTemp != null" class="tea-temp">建议水温 {{ card.brewTemp }}℃</text>
      </view>
    </view>

    <view class="tea-actions">
      <button class="tea-action tea-action-detail" @tap="openDetails">查看茶叶详情</button>
      <button class="tea-action tea-action-brew" @tap="askBrew">查看冲泡方法</button>
    </view>
    <view v-if="loggedIn" class="feedback-actions">
      <button v-if="!feedbackReady" class="feedback-button" :disabled="feedbackBusy"
              @tap.stop="emit('feedback-retry')">{{ feedbackBusy ? '加载中' : '重试加载反馈' }}</button>
      <template v-else>
        <button class="feedback-button" :class="{ 'feedback-like': feedback === 1 }"
                :disabled="feedbackBusy" @tap.stop="sendFeedback(1)">{{ feedback === 1 ? '✓ 感兴趣' : '感兴趣' }}</button>
        <button class="feedback-button" :class="{ 'feedback-dislike': feedback === -1 }"
                :disabled="feedbackBusy" @tap.stop="sendFeedback(-1)">{{ feedback === -1 ? '✓ 不感兴趣' : '不感兴趣' }}</button>
      </template>
    </view>
  </view>
</template>

<script setup>
import { computed, ref, watch } from 'vue'
import { resolveImageUrl } from '@/utils/image-url.js'

const props = defineProps({
  card: { type: Object, required: true },
  favorite: { type: Boolean, default: false },
  favoritePending: { type: Boolean, default: false },
  favoriteBusy: { type: Boolean, default: false },
  favoriteLoading: { type: Boolean, default: false },
  favoriteReady: { type: Boolean, default: true },
  loggedIn: { type: Boolean, default: false },
  feedback: { type: Number, default: 0 },
  feedbackReady: { type: Boolean, default: false },
  feedbackBusy: { type: Boolean, default: false }
})
const emit = defineEmits(['details', 'brew', 'favorite', 'feedback', 'feedback-retry'])
const imageFailed = ref(false)
const imageSrc = computed(() => resolveImageUrl(props.card.imageUrl))
const favoriteLabel = computed(() => {
  if (props.favoritePending) return '保存中'
  if (!props.loggedIn) return '☆ 收藏'
  if (!props.favoriteReady) return props.favoriteLoading ? '加载中' : '重试'
  return props.favorite ? '★ 已收藏' : '☆ 收藏'
})
const favoriteDisabled = computed(() =>
  props.favoritePending || props.favoriteBusy || (props.loggedIn && props.favoriteLoading)
)

watch(() => props.card.imageUrl, () => {
  imageFailed.value = false
})

function handleImageError() {
  imageFailed.value = true
}

function openDetails() {
  emit('details', props.card)
}

function askBrew() {
  emit('brew', props.card)
}

function toggleFavorite() {
  if (favoriteDisabled.value) return
  emit('favorite', props.card)
}
function sendFeedback(value) {
  if (props.feedbackBusy || !props.feedbackReady) return
  emit('feedback', { teaId: props.card.teaId, value })
}
</script>

<style scoped>
.tea-card {
  padding: 18rpx;
  border: 1rpx solid #dce9de;
  border-radius: 16rpx;
  background: #f2f7f2;
  white-space: normal;
}
.tea-card + .tea-card { margin-top: 12rpx; }
.tea-main { display: flex; align-items: center; gap: 18rpx; }
.tea-image { flex-shrink: 0; width: 132rpx; height: 132rpx; border-radius: 12rpx; background: #e4efe5; }
.tea-image-placeholder { display: flex; align-items: center; justify-content: center; color: #8daa98; font-size: 40rpx; }
.tea-info { min-width: 0; flex: 1; }
.tea-title-row { display: flex; align-items: flex-start; gap: 8rpx; }
.tea-name { display: block; min-width: 0; flex: 1; color: #21533e; font-size: 28rpx; font-weight: 600; }
.favorite-button {
  flex-shrink: 0;
  margin: 0;
  padding: 0 12rpx;
  border: 1rpx solid #cfe0d3;
  border-radius: 999rpx;
  color: #4c6f5c;
  background: #ffffff;
  font-size: 21rpx;
  line-height: 38rpx;
}
.favorite-button::after { border: 0; }
.favorite-button.favorite-active { color: #8f6944; border-color: #efdfc8; background: #fff8ed; }
.favorite-button[disabled] { opacity: .55; }
.tea-meta { display: flex; flex-wrap: wrap; gap: 8rpx; margin-top: 8rpx; }
.tea-category, .tea-flavor { display: block; color: #586b60; font-size: 21rpx; line-height: 34rpx; }
.tea-category { padding: 0 10rpx; border-radius: 8rpx; background: #e1efe5; color: #4c6f5c; }
.tea-temp { display: block; margin-top: 8rpx; color: #175b43; font-size: 23rpx; }
.tea-actions { display: flex; gap: 14rpx; margin-top: 16rpx; }
.tea-action { flex: 1; margin: 0; padding: 0 8rpx; border-radius: 12rpx; font-size: 23rpx; line-height: 56rpx; }
.tea-action::after { border: 0; }
.tea-action-detail { color: #175b43; border: 1rpx solid #cfe0d3; background: #ffffff; }
.tea-action-brew { color: #ffffff; border: 0; background: #175b43; }
.feedback-actions { display: flex; gap: 14rpx; margin-top: 12rpx; }
.feedback-button { flex: 1; margin: 0; padding: 0 12rpx; border: 1rpx solid #dce9de; border-radius: 12rpx; background: #fff; color: #60786a; font-size: 23rpx; line-height: 48rpx; }
.feedback-button::after { border: 0; }
.feedback-button.feedback-like { background: #e1efe5; border-color: #8eb9a0; color: #175b43; }
.feedback-button.feedback-dislike { background: #f1e7e4; border-color: #d9b6af; color: #96564c; }
.feedback-button[disabled] { opacity: .55; }
</style>
