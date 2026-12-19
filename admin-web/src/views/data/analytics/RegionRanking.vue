<script setup>
import { displaySampleCount, displayTopTea } from '@/utils/analytics'

const props = defineProps({
  pageData: { type: Object, default: null },
  loading: { type: Boolean, default: false },
  error: { type: String, default: '' },
  level: { type: String, default: 'city' },
  metric: { type: String, default: 'recommend' },
  rankOrder: { type: String, default: 'desc' },
  citySelected: { type: Boolean, default: false },
})
const emit = defineEmits(['change-level', 'page-change', 'retry'])

function provinceLabel(row) {
  return row.provinceName || (row.provinceCode === 'UNKNOWN' ? '未知地区' : '—')
}

function cityLabel(row) {
  if (props.level === 'province') return '—'
  return row.cityName || (row.cityCode === 'UNKNOWN' ? '未知地区' : '—')
}
</script>

<template>
  <section class="region-ranking" aria-label="地区排行榜">
    <header class="section-head">
      <div>
        <h2>地区排行榜</h2>
        <p>按{{ metric === 'favorite' ? '收藏人数' : '推荐人数' }}{{ rankOrder === 'asc' ? '升序' : '降序' }}展示；暂无数据的指标显示为 0 或 —。</p>
      </div>
      <el-radio-group :model-value="level" size="small" aria-label="地区层级" @change="emit('change-level', $event)">
        <el-radio-button value="city">城市</el-radio-button>
        <el-radio-button value="province" :disabled="citySelected">省份</el-radio-button>
      </el-radio-group>
    </header>

    <el-alert v-if="error" type="error" title="地区排行加载失败" :closable="false" show-icon>
      {{ error }}
      <el-button type="primary" link @click="emit('retry')">重新加载</el-button>
    </el-alert>
    <el-skeleton v-else-if="loading && !pageData" :rows="5" animated />
    <template v-else-if="pageData">
      <el-table v-loading="loading" :data="pageData.list" stripe empty-text="暂无地区统计数据或样本不足" class="region-table">
        <el-table-column label="省份" min-width="110">
          <template #default="{ row }">{{ provinceLabel(row) }}</template>
        </el-table-column>
        <el-table-column label="城市" min-width="110">
          <template #default="{ row }">{{ cityLabel(row) }}</template>
        </el-table-column>
        <el-table-column label="推荐人数" width="110" align="right">
          <template #default="{ row }">{{ displaySampleCount(row.recommendUsers, row.recommendInsufficientSample) }}</template>
        </el-table-column>
        <el-table-column label="收藏人数" width="110" align="right">
          <template #default="{ row }">{{ displaySampleCount(row.favoriteUsers, row.favoriteInsufficientSample) }}</template>
        </el-table-column>
        <el-table-column label="最常推荐茶" min-width="150" show-overflow-tooltip>
          <template #default="{ row }">{{ displayTopTea(row.topRecommendTeaName, row.recommendInsufficientSample) }}</template>
        </el-table-column>
        <el-table-column label="收藏最多茶" min-width="150" show-overflow-tooltip>
          <template #default="{ row }">{{ displayTopTea(row.topFavoriteTeaName, row.favoriteInsufficientSample) }}</template>
        </el-table-column>
      </el-table>
      <el-pagination
        v-if="pageData.total > 0"
        :current-page="pageData.page"
        :page-size="pageData.pageSize"
        :total="pageData.total"
        layout="total, prev, pager, next"
        class="pager"
        @current-change="emit('page-change', $event)"
      />
    </template>
    <el-empty v-else description="暂无地区统计数据" :image-size="88" />
  </section>
</template>

<style scoped>
.region-ranking { min-width: 0; }
.section-head { display: flex; align-items: flex-start; justify-content: space-between; flex-wrap: wrap; gap: 12px; margin-bottom: 16px; }
h2 { margin: 0; font-size: 17px; color: #263f32; }
p { margin: 6px 0 0; font-size: 13px; line-height: 1.5; color: #62766a; }
.el-alert :deep(.el-alert__content) { line-height: 1.7; }
.region-table { width: 100%; }
.pager { justify-content: flex-end; margin-top: 16px; }
</style>
