<script setup lang="ts">
/**
 * 服务指标详情（§3.5）：单服务 QPS 曲线 + 汇总指标 + 工具级明细
 * 响应形状：{service, toolCount, total, success, fail, successRate, avgLatencyMs, maxLatencyMs, tools, instances, qpsSeries}
 * toolCount 与大盘/工具目录同口径：在线实例已注册清单（{service}_tools_{tool}），非「有调用的工具数」
 */
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { monitorApi } from '@/api/monitor'
import { useChart, chartPalette, chartGrid, chartAxis, chartTooltip, hexAlpha } from '@/utils/chart'
import { abbrNumber, formatNumber, latencyText, percent } from '@/utils/format'
import type { ServiceMetrics } from '@/types'

const route = useRoute()
const router = useRouter()
const name = computed(() => String(route.params.name ?? ''))

const loading = ref(true)
const data = ref<ServiceMetrics | null>(null)
const loadError = ref('')

async function load() {
  loading.value = true
  loadError.value = ''
  try {
    data.value = await monitorApi.service(name.value)
  } catch {
    data.value = null
    loadError.value = '读取服务指标失败'
  } finally {
    loading.value = false
  }
}
onMounted(load)

const series = computed(() => data.value?.qpsSeries ?? [])
const toolRows = computed(() => data.value?.tools ?? [])
const failRate = computed(() => {
  const t = data.value?.total ?? 0
  return t > 0 ? ((data.value?.fail ?? 0) / t) * 100 : 0
})
const healthy = computed(() => (data.value?.successRate ?? 100) >= 99)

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
  <div class="console">
    <div class="head">
      <div>
        <div style="font-family: var(--font-mono); font-size: var(--fs-2xs); color: var(--c-dim)">
          <a style="cursor: pointer" @click="router.push('/monitor')">仪表盘</a> / 服务指标
        </div>
        <h1>服务指标 · {{ name }}</h1>
        <div class="sub">单服务调用量、成功率与延迟 · 近 1 小时</div>
      </div>
      <div class="acts">
        <button class="btn" type="button" :disabled="loading" @click="load">
          {{ loading ? '加载中…' : '刷新' }}
        </button>
        <button class="btn pri" type="button" @click="router.push(`/service/${encodeURIComponent(name)}`)">
          查看服务详情
        </button>
      </div>
    </div>

    <div v-if="loadError" class="alert">
      <span class="d"></span>
      <b>{{ loadError }}</b>
      <em>确认管理服务可访问后重试</em>
      <button class="btn" type="button" @click="load">重试</button>
    </div>

    <template v-if="data">
      <div class="metrics">
        <div class="metric">
          <div class="lb">调用量<span>近 1h</span></div>
          <div class="val">{{ abbrNumber(data.total) }}<small>次</small></div>
          <div class="ft">成功 {{ formatNumber(data.success) }} · 失败 {{ formatNumber(data.fail) }}</div>
        </div>
        <div class="metric">
          <div class="lb">成功率<span>success</span></div>
          <div class="val" :style="{ color: healthy ? 'var(--success-text)' : 'var(--danger-text)' }">
            {{ percent(data.successRate) }}
          </div>
          <div class="ft">{{ healthy ? '错误预算内' : `失败率 ${failRate.toFixed(2)}%` }}</div>
        </div>
        <div class="metric">
          <div class="lb">平均 / 最大耗时<span>ms</span></div>
          <div class="val">{{ latencyText(data.avgLatencyMs) }}<small>/ {{ latencyText(data.maxLatencyMs) }}</small></div>
          <div class="ft">网关侧统计，不含客户端网络</div>
        </div>
        <div class="metric">
          <div class="lb">工具数<span>tools</span></div>
          <div class="val">{{ data.toolCount ?? '--' }}<small>个</small></div>
          <div class="ft">{{ data.instances?.length ? `${data.instances.length} 个网关实例提供` : '暂无实例' }}</div>
        </div>
      </div>
    </template>

    <!-- chart host 必须始终渲染：useChart 在 onMounted 时初始化，v-if 会导致拿不到 DOM -->
    <div class="card">
      <div class="ch pad">
        <h2>QPS 趋势</h2>
        <span class="hint">每分钟聚合 · 鼠标悬停查看具体值</span>
      </div>
      <div class="chart-wrap" style="padding: 4px 8px 12px">
        <div ref="chartHost" class="chart" style="height: 300px"></div>
        <div v-if="!series.length && !loading" class="chart-empty">
          <div>
            <b>{{ data ? '暂无趋势数据' : '服务无指标数据' }}</b>
            <div class="dim" style="font-size: var(--fs-xs); margin-top: 4px">
              {{ data ? '该服务近一小时无调用。' : '该服务近一小时无调用，或网关实例离线。' }}
            </div>
          </div>
        </div>
      </div>
    </div>

    <div v-if="toolRows.length" class="card">
      <div class="ch pad">
        <h2>工具明细</h2>
        <span class="hint">按调用量排序 · 失败率高的工具建议先排查上游</span>
        <div class="r"><span>{{ toolRows.length }} 个</span></div>
      </div>
      <div class="tblwrap">
        <table>
          <thead>
            <tr>
              <th>工具</th>
              <th style="text-align: right">调用</th>
              <th style="text-align: right">失败</th>
              <th style="text-align: right">成功率</th>
              <th style="text-align: right">平均耗时</th>
              <th style="text-align: right">最大耗时</th>
              <th>最近错误</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="row in toolRows" :key="row.toolName">
              <td class="sname">{{ row.toolName }}</td>
              <td class="num">{{ formatNumber(row.total) }}</td>
              <td class="num" :style="{ color: row.fail ? 'var(--danger-text)' : undefined }">{{ formatNumber(row.fail) }}</td>
              <td class="num">{{ percent(row.successRate) }}</td>
              <td class="num">{{ latencyText(row.avgLatencyMs) }}</td>
              <td class="num">{{ latencyText(row.maxLatencyMs) }}</td>
              <td class="dim wrap">{{ row.lastError || '--' }}</td>
            </tr>
          </tbody>
        </table>
      </div>
    </div>
  </div>
</template>

<style scoped>
.chart-wrap {
  position: relative;
}
.chart-empty {
  position: absolute;
  inset: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  text-align: center;
  color: var(--c-muted);
  font-size: var(--fs-xs);
}
</style>
