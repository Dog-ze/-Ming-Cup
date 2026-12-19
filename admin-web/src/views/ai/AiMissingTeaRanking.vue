<script setup>
import { formatCount } from '@/utils/ai-overview'
import { ArrowRight } from '@element-plus/icons-vue'

defineProps({ rows: { type: Array, required: true } })
const emit = defineEmits(['select-missing-tea'])
</script>

<template>
  <section>
    <h3>茶库未命中 TOP10</h3>
    <p>按未命中次数排名，点击一行查看该茶的未命中记录</p>
    <template v-if="rows.length">
      <div class="head"><span>排名</span><span>茶叶名称</span><span>未命中次数</span></div>
      <ol>
        <li v-for="(item, index) in rows" :key="item.teaName">
          <button type="button" class="ranking-button" :disabled="!item.count"
            :aria-label="'查看' + item.teaName + '的未命中记录，共' + item.count + '次'"
            @click="emit('select-missing-tea', item.teaName)">
            <b>{{ index + 1 }}</b>
            <span class="tea">
              <el-tooltip :content="item.teaName" placement="top">
                <span>{{ item.teaName }}</span>
              </el-tooltip>
              <span class="track" aria-hidden="true">
                <span :style="{ width: item.count / rows[0].count * 100 + '%' }" />
              </span>
            </span>
            <span class="count"><strong>{{ formatCount(item.count) }}</strong> 次</span>
            <el-icon aria-hidden="true"><ArrowRight /></el-icon>
          </button>
        </li>
      </ol>
    </template>
    <el-empty v-else description="当前统计周期内暂无茶库未命中记录" :image-size="88" />
  </section>
</template>

<style scoped>
ol { margin: 0; padding: 0; list-style: none; }
.head, .ranking-button { display: grid; grid-template-columns: 32px minmax(0, 1fr) 78px 14px; gap: 10px;
  align-items: center; padding: 9px 6px; font-size: 13px; color: #354e40; }
.head { color: #617568; background: #f6f9f7; border-radius: 6px; font-size: 12px; }
.head span:last-child, .count { text-align: right; }
.ranking-button { width: 100%; border: none; background: transparent; text-align: left; cursor: pointer; font-family: inherit; }
.ranking-button:hover { background: #f6f9f7; }
.ranking-button:focus-visible { outline: 2px solid #246047; }
li + li { border-top: 1px solid #edf1ee; }
b { width: 25px; line-height: 25px; border-radius: 7px; text-align: center; color: #63796d; background: #f4f7f5; }
li:first-child b { color: #97600b; background: #fff0d6; }
li:nth-child(2) b { color: #536985; background: #edf0f5; }
li:nth-child(3) b { color: #995930; background: #f8e7dc; }
.tea { min-width: 0; }
.tea span { display: block; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.track { margin-top: 6px; height: 5px; background: #f1f3f1; border-radius: 5px; }
.track span { height: 100%; border-radius: inherit; background: #dfa056; }
strong { color: #ac671c; font-size: 15px; font-variant-numeric: tabular-nums; }
</style>
