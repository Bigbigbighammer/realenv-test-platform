<script setup>
import { computed, ref } from 'vue'
const props = defineProps({ rows: Array, results: Array })
const metrics = {
  p95Ms: ['P95 响应时间', 'ms'],
  throughput: ['吞吐量', '次/秒'],
  errorRate: ['采样错误率', '%'],
  count: ['采样数', '次'],
}
const metric = ref('p95Ms')
const series = computed(() =>
  props.rows
    .filter((r) => Number.isFinite(r[metric.value]))
    .map((r) => ({
      name: r.name,
      value: r[metric.value] * (metric.value === 'errorRate' ? 100 : 1),
    })),
)
const max = computed(() => Math.max(1, ...series.value.map((s) => s.value)))
const counts = computed(() => {
  const active = props.results.filter((r) => r.verdict !== 'SKIPPED')
  const pass = active.filter((r) => r.verdict === 'PASS').length
  const fail = active.filter((r) => r.verdict === 'FAIL').length
  return { pass, fail, total: active.length, unknown: active.length - pass - fail }
})
const color = computed(() => {
  const unit = 100 / (counts.value.total || 1)
  const start = counts.value.pass * unit,
    end = start + counts.value.fail * unit
  return (
    'conic-gradient(#078674 0 ' +
    start +
    '%,#db6937 ' +
    start +
    '% ' +
    end +
    '%,#cdd9e1 ' +
    end +
    '% 100%)'
  )
})
</script>
<template>
  <div class="charts">
    <section>
      <b>用例判定</b>
      <div class="distribution">
        <div class="ring" :style="{ background: color }">
          <strong>{{ counts.total }} 条</strong>
        </div>
        <div>
          <p>通过　{{ counts.pass }}</p>
          <p>失败　{{ counts.fail }}</p>
          <p>证据不足　{{ counts.unknown }}</p>
        </div>
      </div>
    </section>
    <section>
      <div class="title">
        <b>采样指标</b>
        <select v-model="metric" aria-label="图表指标">
          <option v-for="([name], key) in metrics" :key="key" :value="key">{{ name }}</option>
        </select>
      </div>
      <div class="bars" v-if="series.length">
        <div class="bar-row" v-for="(r, i) in series" :key="i">
          <span>{{ r.name }}</span>
          <div class="track">
            <i
              :style="{
                width: (r.value / max) * 100 + '%',
                background: metric === 'errorRate' ? '#db6937' : '#118474',
              }"
            ></i>
          </div>
          <b>{{ +r.value.toFixed(2) }} {{ metrics[metric][1] }}</b>
        </div>
      </div>
      <p v-else>暂无有效采样</p>
    </section>
  </div>
</template>
<style scoped>
.charts {
  display: grid;
  grid-template-columns: minmax(220px, 2fr) minmax(0, 3fr);
  gap: 12px;
  margin: 15px 0;
  font-size: 13px;
}
section {
  border: 1px solid var(--border);
  padding: 14px;
  border-radius: 12px;
  min-width: 0;
  background: #fbfdfd;
}
.distribution,
.title,
.bar-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}
.distribution {
  justify-content: space-evenly;
  margin-top: 12px;
}
.ring,
.ring strong {
  width: 92px;
  height: 92px;
  border-radius: 50%;
  display: grid;
  place-items: center;
}
.ring strong {
  width: 68px;
  height: 68px;
  background: white;
  font-size: 16px;
}
p {
  margin: 6px 0;
  color: var(--muted);
}
.distribution p:before {
  content: '';
  display: inline-block;
  width: 9px;
  height: 9px;
  border-radius: 3px;
  margin-right: 6px;
  background: #078674;
}
.distribution p:nth-child(2):before {
  background: #db6937;
}
.distribution p:nth-child(3):before {
  background: #cdd9e1;
}
select {
  width: auto;
  max-width: 100%;
  font-size: 12px;
  padding: 5px;
}
.bars {
  max-height: 210px;
  overflow: auto;
}
.bar-row {
  margin: 16px 0;
  font-size: 12px;
}
.track {
  flex: 1;
  min-width: 34px;
  background: #e2edea;
  border-radius: 3px;
  overflow: hidden;
}
.track i {
  border-radius: 0;
  display: block;
  height: 13px;
}
@media (max-width: 950px) {
  .charts {
    grid-template-columns: 1fr;
  }
}
</style>
