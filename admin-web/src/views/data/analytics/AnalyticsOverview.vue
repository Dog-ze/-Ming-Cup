<script setup>
import { computed } from 'vue'
import { Document, Star, TrendCharts, User } from '@element-plus/icons-vue'
import { displayRate, formatCount } from '@/utils/analytics'

const props = defineProps({
  data: { type: Object, default: null },
  loading: { type: Boolean, default: false },
  error: { type: String, default: '' },
})
const emit = defineEmits(['retry'])

const cards = computed(() => {
  const data = props.data
  if (!data) return []
  const rate = displayRate(data.conversionRate, {
    insufficientSample: data.conversionInsufficientSample,
    recommendUsers: data.recommendUsers,
  })
  return [
    {
      key: 'recommendUsers',
      title: '推荐用户',
      value: formatCount(data.recommendUsers),
      icon: User,
      theme: 'green',
      description: `推荐量 ${formatCount(data.recommendCount)} 次`,
    },
    {
      key: 'favoriteUsers',
      title: '收藏用户',
      value: formatCount(data.favoriteUsers),
      icon: Star,
      theme: 'blue',
      description: `有效收藏 ${formatCount(data.validFavoriteCount)} 次 · 取消收藏 ${formatCount(data.cancelFavoriteCount)} 次`,
    },
    {
      key: 'recommendCount',
      title: '推荐量',
      value: formatCount(data.recommendCount),
      icon: Document,
      theme: 'orange',
      description: '按推荐日期统计',
    },
    {
      key: 'conversionRate',
      title: '推荐收藏转化率',
      value: rate,
      icon: TrendCharts,
      theme: 'purple',
      description: data.recommendUsers === 0
        ? '当前条件下暂无推荐数据'
        : data.conversionInsufficientSample
          ? '样本不足，暂不展示转化率'
          : `归因收藏 ${formatCount(data.convertedUsers)} 人`,
    },
  ]
})
</script>

<template>
  <section class="overview" aria-label="地区偏好数据概览">
    <header class="section-head">
      <h2>数据概览</h2>
      <span v-if="data">统计范围：{{ data.startDate }} 至 {{ data.endDate }}</span>
    </header>

    <el-alert v-if="error" type="error" title="数据概览加载失败" :closable="false" show-icon>
      {{ error }}
      <el-button type="primary" link @click="emit('retry')">重新加载</el-button>
    </el-alert>
    <el-skeleton v-else-if="loading && !data" :rows="4" animated />
    <template v-else-if="data">
      <div class="cards">
        <article v-for="card in cards" :key="card.key" class="stat-card" :class="card.theme">
          <span class="title">
            {{ card.title }}
            <el-icon :size="21" aria-hidden="true"><component :is="card.icon" /></el-icon>
          </span>
          <strong>{{ card.value }}</strong>
          <span class="description">{{ card.description }}</span>
        </article>
      </div>

      <el-alert
        v-if="data.captureFailedRequestsSinceStartup > 0"
        type="warning"
        :title="'服务本次启动以来有 ' + formatCount(data.captureFailedRequestsSinceStartup) + ' 次推荐统计采集失败'"
        :closable="false"
        show-icon
        class="notice"
      >可能存在数据缺失。此计数不受日期筛选影响，服务重启后重新计数。</el-alert>
      <el-alert
        v-if="[data.recommendUsers, data.favoriteUsers, data.cancelFavoriteCount].some(value => value === null)"
        type="info" title="部分指标样本不足，已隐藏具体数值" :closable="false" show-icon class="notice"
      />
      <el-alert
        v-if="data.observationPending"
        type="warning"
        title="最近一天仍在统计观察期"
        :closable="false"
        show-icon
        class="notice"
      >
        最新一天的归因收藏可能仍会变化，请以观察期结束后的数据为准。
      </el-alert>
      <el-alert
        v-if="data.recommendUsers === 0 && data.favoriteUsers === 0"
        type="info"
        title="当前条件下暂无推荐或收藏记录"
        :closable="false"
        show-icon
        class="notice"
      />
    </template>
    <el-empty v-else description="暂无概览数据" :image-size="88" />
  </section>
</template>

<style scoped>
.overview { min-width: 0; container-type: inline-size; }
.section-head { display: flex; align-items: center; justify-content: space-between; flex-wrap: wrap; gap: 10px; margin-bottom: 16px; }
h2 { margin: 0; font-size: 17px; color: #263f32; }
.section-head span { font-size: 13px; color: #62766a; }
.cards { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 16px; }
.stat-card { display: flex; flex-direction: column; min-width: 0; padding: 20px; border: 1px solid #e1eae4; border-radius: 12px; background: #fff; }
.stat-card .title { display: flex; align-items: center; justify-content: space-between; gap: 8px; font-size: 14px; color: #50695b; }
.title .el-icon { flex-shrink: 0; width: 40px; height: 40px; border-radius: 11px; }
.green .title .el-icon { color: #246047; background: #eaf5ee; }
.blue .title .el-icon { color: #3977b9; background: #eaf2fc; }
.orange .title .el-icon { color: #ae6e1a; background: #fff3e5; }
.purple .title .el-icon { color: #7a5ca8; background: #f2edf9; }
strong { display: block; margin: 14px 0 10px; font-size: clamp(22px, 3cqw, 30px); font-weight: 650; font-variant-numeric: tabular-nums; overflow-wrap: anywhere; }
.description { font-size: 13px; line-height: 1.5; color: #62766a; overflow-wrap: anywhere; }
.notice { margin-top: 14px; }
.el-alert :deep(.el-alert__content) { line-height: 1.7; }
@container (max-width: 900px) {
  .cards { grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 12px; }
  .stat-card { padding: 16px; }
}
@container (max-width: 440px) {
  .cards { grid-template-columns: 1fr; }
}
</style>
