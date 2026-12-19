<script setup>
import { computed } from 'vue'
import {
  createCategoryOption,
  createTeaRankingOption,
  normalizeCategoryItems,
  normalizeTeaRankingItems,
} from '@/utils/analytics-chart'
import { formatCount } from '@/utils/analytics'
import { useAnalyticsChart } from './useAnalyticsChart.js'

const props = defineProps({
  categoryData: { type: Object, default: null },
  categoryLoading: { type: Boolean, default: false },
  categoryError: { type: String, default: '' },
  teaData: { type: Object, default: null },
  teaLoading: { type: Boolean, default: false },
  teaError: { type: String, default: '' },
  metric: { type: String, default: 'all' },
})
const emit = defineEmits(['retry-categories', 'retry-teas'])

const categoryRows = computed(() => props.categoryData?.list ?? [])
const recommendCategories = computed(() => normalizeCategoryItems(categoryRows.value, 'recommend'))
const favoriteCategories = computed(() => normalizeCategoryItems(categoryRows.value, 'favorite'))
const recommendTeas = computed(() => normalizeTeaRankingItems(props.teaData?.recommend, 'recommend'))
const favoriteTeas = computed(() => normalizeTeaRankingItems(props.teaData?.favorite, 'favorite'))

const recommendCategoryOption = computed(() => recommendCategories.value.items.length
  ? createCategoryOption(recommendCategories.value.items) : null)
const favoriteCategoryOption = computed(() => favoriteCategories.value.items.length
  ? createCategoryOption(favoriteCategories.value.items) : null)
const recommendTeaOption = computed(() => recommendTeas.value.items.length
  ? createTeaRankingOption(recommendTeas.value.items, '推荐人数') : null)
const favoriteTeaOption = computed(() => favoriteTeas.value.items.length
  ? createTeaRankingOption(favoriteTeas.value.items, '收藏人数') : null)

const recommendCategoryChart = useAnalyticsChart(recommendCategoryOption)
const favoriteCategoryChart = useAnalyticsChart(favoriteCategoryOption)
const recommendTeaChart = useAnalyticsChart(recommendTeaOption)
const favoriteTeaChart = useAnalyticsChart(favoriteTeaOption)

function totalOf(items) {
  return items.reduce((sum, item) => sum + item.value, 0)
}

function categoryLabel(items, kind) {
  return `${kind}茶类分布：` + items.map((item) => `${item.name} ${item.value} 人`).join('，')
}

function teaLabel(items, kind) {
  return `${kind}茶叶排名：` + items.map((item) => `${item.name} ${item.value} 人`).join('，')
}

function categoryEmptyText(metric) {
  if (!categoryRows.value.length) return '暂无茶类数据'
  const insufficient = categoryRows.value.some((row) =>
    metric === 'recommend' ? row.recommendInsufficientSample : row.favoriteInsufficientSample)
  return insufficient ? '样本不足，暂不显示该分布' : '暂无该视角数据'
}

function teaEmptyText(metric) {
  const rows = metric === 'recommend' ? props.teaData?.recommend : props.teaData?.favorite
  if (!Array.isArray(rows) || !rows.length) return '暂无茶叶排行'
  const insufficient = rows.some((row) =>
    metric === 'recommend' ? row.recommendInsufficientSample : row.favoriteInsufficientSample)
  return insufficient ? '样本不足，暂不显示该排名' : '暂无该视角数据'
}
</script>

<template>
  <section class="tea-preference" aria-label="茶类偏好与茶叶排名">
    <header class="section-head">
      <h2>茶类偏好与茶叶排名</h2>
      <p>每个茶类内的用户去重。占比为该茶类人数 ÷ 各展示茶类人数之和；同一用户可以出现在多个茶类中，不是全体用户占比。</p>
    </header>

    <div class="chart-grid">
      <article class="chart-panel" aria-label="茶类偏好">
        <div class="panel-head"><h3>茶类偏好</h3></div>
        <el-alert v-if="categoryError" type="error" title="茶类偏好加载失败" :closable="false" show-icon>
          {{ categoryError }}
          <el-button type="primary" link @click="emit('retry-categories')">重新加载</el-button>
        </el-alert>
        <el-skeleton v-else-if="categoryLoading && !categoryData" :rows="5" animated />
        <template v-else-if="categoryData">
          <div class="distributions" :class="{ 'single-metric': metric !== 'all' }">
            <div v-if="metric === 'all' || metric === 'recommend'" class="distribution">
              <h4>推荐分布</h4>
              <template v-if="recommendCategories.items.length">
                <div class="ring">
                  <div ref="recommendCategoryChart" class="chart" role="img"
                    :aria-label="categoryLabel(recommendCategories.items, '推荐')" />
                </div>
                <ul>
                  <li v-for="item in recommendCategories.items" :key="item.name">
                    <span class="dot" aria-hidden="true" :style="{ backgroundColor: item.color }" />
                    <span class="item-name">{{ item.name }}</span>
                    <b>{{ formatCount(item.value) }} 人</b>
                    <em>{{ (item.value / totalOf(recommendCategories.items) * 100).toFixed(2) }}%</em>
                  </li>
                </ul>
                <p v-if="recommendCategories.hiddenCount" class="note">部分茶类样本不足，未展示具体分布。</p>
              </template>
              <el-empty v-else :description="categoryEmptyText('recommend')" :image-size="64" />
            </div>
            <div v-if="metric === 'all' || metric === 'favorite'" class="distribution">
              <h4>收藏分布</h4>
              <template v-if="favoriteCategories.items.length">
                <div class="ring">
                  <div ref="favoriteCategoryChart" class="chart" role="img"
                    :aria-label="categoryLabel(favoriteCategories.items, '收藏')" />
                </div>
                <ul>
                  <li v-for="item in favoriteCategories.items" :key="item.name">
                    <span class="dot" aria-hidden="true" :style="{ backgroundColor: item.color }" />
                    <span class="item-name">{{ item.name }}</span>
                    <b>{{ formatCount(item.value) }} 人</b>
                    <em>{{ (item.value / totalOf(favoriteCategories.items) * 100).toFixed(2) }}%</em>
                  </li>
                </ul>
                <p v-if="favoriteCategories.hiddenCount" class="note">部分茶类样本不足，未展示具体分布。</p>
              </template>
              <el-empty v-else :description="categoryEmptyText('favorite')" :image-size="64" />
            </div>
          </div>
        </template>
        <el-empty v-else description="暂无茶类偏好数据" :image-size="88" />
      </article>

      <article class="chart-panel" aria-label="茶叶排名">
        <div class="panel-head"><h3>茶叶排名</h3></div>
        <el-alert v-if="teaError" type="error" title="茶叶排行加载失败" :closable="false" show-icon>
          {{ teaError }}
          <el-button type="primary" link @click="emit('retry-teas')">重新加载</el-button>
        </el-alert>
        <el-skeleton v-else-if="teaLoading && !teaData" :rows="6" animated />
        <template v-else-if="teaData">
          <div class="distributions" :class="{ 'single-metric': metric !== 'all' }">
            <div v-if="metric === 'all' || metric === 'recommend'" class="distribution">
              <h4>推荐人数 TOP10</h4>
              <template v-if="recommendTeas.items.length">
                <div ref="recommendTeaChart" class="bars" role="img"
                  :style="{ minHeight: Math.max(220, recommendTeas.items.length * 36 + 40) + 'px' }"
                  :aria-label="teaLabel(recommendTeas.items, '推荐')" />
                <p v-if="recommendTeas.hiddenCount" class="note">部分茶叶样本不足，未展示具体排名。</p>
              </template>
              <el-empty v-else :description="teaEmptyText('recommend')" :image-size="64" />
            </div>
            <div v-if="metric === 'all' || metric === 'favorite'" class="distribution">
              <h4>收藏人数 TOP10</h4>
              <template v-if="favoriteTeas.items.length">
                <div ref="favoriteTeaChart" class="bars" role="img"
                  :style="{ minHeight: Math.max(220, favoriteTeas.items.length * 36 + 40) + 'px' }"
                  :aria-label="teaLabel(favoriteTeas.items, '收藏')" />
                <p v-if="favoriteTeas.hiddenCount" class="note">部分茶叶样本不足，未展示具体排名。</p>
              </template>
              <el-empty v-else :description="teaEmptyText('favorite')" :image-size="64" />
            </div>
          </div>
        </template>
        <el-empty v-else description="暂无茶叶排行数据" :image-size="88" />
      </article>
    </div>
  </section>
</template>

<style scoped>
.tea-preference { min-width: 0; container-type: inline-size; }
.section-head { margin-bottom: 16px; }
h2 { margin: 0; font-size: 17px; color: #263f32; }
p { margin: 6px 0 0; font-size: 13px; line-height: 1.5; color: #62766a; }
.chart-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 18px; }
.chart-panel { min-width: 0; padding: 18px; border: 1px solid #e1eae4; border-radius: 10px; background: #fbfdfb; }
.panel-head { margin-bottom: 12px; }
h3 { margin: 0; font-size: 15px; color: #263f32; }
.distributions { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 16px; }
.distributions.single-metric { grid-template-columns: minmax(0, 1fr); }
.distribution { min-width: 0; }
h4 { margin: 0 0 8px; font-size: 13px; color: #496656; }
.ring { position: relative; height: 200px; }
.chart { width: 100%; height: 100%; }
.bars { width: 100%; }
ul { padding: 0; margin: 4px 0 0; display: grid; gap: 7px; }
li { list-style: none; display: grid; grid-template-columns: 9px minmax(0, 1fr) auto 54px; align-items: center; gap: 8px; color: #50695b; font-size: 12px; font-variant-numeric: tabular-nums; overflow-wrap: anywhere; }
.dot { width: 9px; height: 9px; border-radius: 50%; background: #246047; }
.item-name { min-width: 0; }
b { color: #294c38; font-weight: 500; }
em { text-align: right; color: #62766a; font-style: normal; }
.note { margin: 10px 0 0; font-size: 12px; color: #8a6a36; }
.el-alert :deep(.el-alert__content) { line-height: 1.7; }
@container (max-width: 760px) {
  .chart-grid { grid-template-columns: 1fr; }
}
@container (max-width: 520px) {
  .distributions { grid-template-columns: 1fr; }
  .chart-panel { padding: 14px; }
}
</style>
