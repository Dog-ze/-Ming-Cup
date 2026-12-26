<template>
  <view v-if="tags.length" class="tags">
    <text v-for="tag in tags" :key="tag.code" class="tag" :style="tag.style">{{ tag.title }}</text>
  </view>
</template>

<script setup>
defineProps({ tags: { type: Array, required: true } })
</script>

<style scoped>
.tags { display: flex; flex-wrap: wrap; gap: 12rpx; margin-top: 24rpx; }
.tag { padding: 7rpx 16rpx; border-radius: 12rpx; font-size: 23rpx; line-height: 1.45; }
</style>
