<script setup lang="ts">
/**
 * 服务指标详情（§3.5）：单服务 QPS 曲线 + 汇总指标
 * 响应改为 ServiceMetrics 形状：{service, toolCount, total, success, fail, successRate, avgLatencyMs, maxLatencyMs, tools, instances, qpsSeries}
 * toolCount 与大盘/工具目录同口径：在线实例已注册清单（{service}_tools_{tool}），非「有调用的工具数」
 */
import { computed, onMounted, ref } from 'vue'
import { useRoute } from 'vue-router'
import { DataLine, CircleCheck, Timer, Collection } from '@element-plus/icons-vue'
import { monitorApi } from '@/api/monitor'
import PageHeader from '@/components/PageHeader.vue'
import EmptyState from '@/components/EmptyState.vue'
import MetricCard from '@/components/MetricCard.vue'
import { useChart, chartPalette, chartGrid, chartAxis, chartTooltip, hexAlpha } from '@/utils/chart'
import { abbrNumber, formatNumber, latencyText, percent } from '@/utils/format'
import type { ServiceMetrics } from '@/types'

const route = useRoute()
const name = computed(() => String(route.params.name ?? ''))

const loading = ref(true)
const data = ref<ServiceMetrics | null>(null)

async function load() {
  loading.value = true
  try {
    data.value = await monitorApi.service(name.value)
  } catch {
    data.value = null /* 拦截器已统一提示 */
  } finally {
    loading.value = false
  }
}
onMounted(load)

const series = computed(() => data.value?.qpsSeries ?? [])
const { host: chartHost } = useChart(
  () => {
    const p = chartPalette()
    return {
      grid: chartGrid,
      tooltip: { trigger: 'axis', ...chartTooltip() },
      xAxis: { type: 'category', data: series.value.map((x) => x.time), ...chartAxis(), boundaryGap: false },
      yAxis: { type: 'value', name: 'QPS', nameTextStyle: { color: p.textTertiary }, ...chartAxis() },
      series: [
        {
          type: 'line',
          smooth: true,
          symbol: 'none',
          data: series.value.map((x) => x.qps),
          lineStyle: { color: p.accent, width: 2 },
          areaStyle: { color: hexAlpha(p.accent, 0.1) }
        }
      ]
    }
  },
  [series]
)
</script>

<template>
  <div class="page" v-loading="loading">
    <PageHeader :title="`服务指标 · ${name}`" desc="单服务调用量与延迟" />

    <template v-if="data">
      <div class="metric-grid">
        <MetricCard
          label="调用量"
          :icon="DataLine"
          :value="abbrNumber(data.total)"
          :sub="data.fail > 0 ? `成功 ${formatNumber(data.success)} · 失败 ${formatNumber(data.fail)}` : `成功 ${formatNumber(data.success)}`"
          :sub-tone="data.fail > 0 ? 'danger' : 'success'"
          style="--stagger-index: 0"
        />
        <MetricCard
          label="成功率"
          :icon="CircleCheck"
          :value="percent(data.successRate)"
          :tone="(data.successRate ?? 100) >= 99 ? 'success' : 'danger'"
          :sub="`平均耗时 ${latencyText(data.avgLatencyMs)}`"
          style="--stagger-index: 1"
        />
        <MetricCard
          label="平均 / 最大耗时"
          :icon="Timer"
          :value="`${latencyText(data.avgLatencyMs)} / ${latencyText(data.maxLatencyMs)}`"
          sub="近 1 小时"
          style="--stagger-index: 2"
        />
        <MetricCard
          label="工具数"
          :icon="Collection"
          :value="String(data.toolCount ?? '--')"
          :sub="data.instances?.length ? `${data.instances.length} 个网关实例提供` : ''"
          style="--stagger-index: 3"
        />
      </div>
    </template>

    <!-- chart host 必须始终渲染：useChart 在 onMounted 时初始化，v-if 会导致拿不到 DOM -->
    <el-card shadow="never">
      <template #header>QPS 趋势</template>
      <div class="chart-wrap">
        <div ref="chartHost" class="chart"></div>
        <EmptyState
          v-if="!series.length && !loading"
          class="chart-empty"
          :title="data ? '暂无趋势数据' : '服务无指标数据'"
          :desc="data ? '该服务近一小时无调用。' : '该服务近一小时无调用，或网关实例离线。'"
        />
      </div>
    </el-card>
  </div>
</template>

<style scoped>
.metric-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(230px, 1fr));
  gap: var(--space-6);
  margin-bottom: var(--space-6);
}
.chart-wrap {
  position: relative;
}
.chart {
  height: 320px;
}
.chart-empty {
  position: absolute;
  inset: 0;
  background: var(--bg-elevated);
  display: flex;
  align-items: center;
  justify-content: center;
  padding: var(--space-6);
}
</style>
