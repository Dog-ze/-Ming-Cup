<template>
  <view v-if="items.length" class="follow-up-panel">
    <text class="follow-up-title">{{ items[0]?.question?.startsWith('调整推荐：') ? '只选一项，确认后发送' : '你可能还想问' }}</text>
    <view class="follow-up-list">
      <button v-for="item in items" :key="item.question" class="follow-up-button"
              hover-class="follow-up-active" :disabled="disabled" @tap="selectItem(item)">
        {{ item.label }}
      </button>
    </view>
  </view>
</template>

<script setup>
const props = defineProps({
  items: { type: Array, default: () => [] },
  disabled: { type: Boolean, default: false }
})
const emit = defineEmits(['select'])

function selectItem(item) {
  if (!props.disabled && item?.question) emit('select', item)
}
</script>

<style scoped>
.follow-up-panel { margin-top: 18rpx; white-space: normal; }
.follow-up-title { display: block; margin-bottom: 12rpx; color: #586f60; font-size: 23rpx; line-height: 1.5; }
.follow-up-list { display: flex; flex-wrap: wrap; align-items: center; gap: 12rpx; }
.follow-up-button {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  box-sizing: border-box;
  width: auto;
  max-width: 100%;
  min-height: 60rpx;
  margin: 0;
  padding: 10rpx 22rpx;
  border: 1rpx solid #d6e6d9;
  border-radius: 32rpx;
  background: #f1f7f1;
  color: #286348;
  font-size: 24rpx;
  font-weight: 400;
  line-height: 1.5;
  white-space: normal;
  overflow-wrap: anywhere;
  text-align: left;
}
.follow-up-button::after { border: none; }
.follow-up-active { background: #dcecdf; border-color: #bcd8c3; color: #175b43; }
</style>

