<script setup>
import { formatAnalyticsRate, formatCount } from '@/utils/analytics'

defineProps({
  pageData: { type: Object, default: null },
  loading: { type: Boolean, default: false },
  error: { type: String, default: '' },
})
const emit = defineEmits(['page-change', 'retry'])
</script>

<template>
  <section class="conversion-table" aria-label="推荐效果">
    <header class="section-head">
      <div>
        <h2>推荐效果</h2>
        <p>按推荐日期归属，归因收藏用户去重；样本不足时隐藏转化明细。</p>
      </div>
    </header>

    <el-alert v-if="error" type="error" title="推荐效果加载失败" :closable="false" show-icon>
      {{ error }}
      <el-button type="primary" link @click="emit('retry')">重新加载</el-button>
    </el-alert>
    <el-skeleton v-else-if="loading && !pageData" :rows="5" animated />
    <template v-else-if="pageData">
      <el-table v-loading="loading" :data="pageData.list" stripe empty-text="暂无推荐效果数据或样本不足" class="conversion-data">
        <el-table-column label="茶叶" min-width="160" show-overflow-tooltip>
          <template #default="{ row }">{{ row.teaName || '—' }}</template>
        </el-table-column>
        <el-table-column label="茶类" width="110" show-overflow-tooltip>
          <template #default="{ row }">{{ row.category || '—' }}</template>
        </el-table-column>
        <el-table-column label="推荐用户" width="120" align="right">
          <template #default="{ row }">{{ formatCount(row.recommendUsers) }}</template>
        </el-table-column>
        <el-table-column label="归因收藏用户" width="140" align="right">
          <template #default="{ row }">{{ formatCount(row.convertedUsers) }}</template>
        </el-table-column>
        <el-table-column label="转化率" width="110" align="right">
          <template #default="{ row }">{{ formatAnalyticsRate(row.conversionRate) }}</template>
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
    <el-empty v-else description="暂无推荐效果数据" :image-size="88" />
  </section>
</template>

<style scoped>
.conversion-table { min-width: 0; }
.section-head { margin-bottom: 16px; }
h2 { margin: 0; font-size: 17px; color: #263f32; }
p { margin: 6px 0 0; font-size: 13px; line-height: 1.5; color: #62766a; }
.el-alert :deep(.el-alert__content) { line-height: 1.7; }
.conversion-data { width: 100%; }
.pager { justify-content: flex-end; margin-top: 16px; }
</style>
