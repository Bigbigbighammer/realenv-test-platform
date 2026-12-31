<script setup>
import { computed, ref, watch } from 'vue'
import { request } from './planning.js'
const props = defineProps({ results: Array, runId: String })
const emit = defineEmits(['refresh'])
const analysis = computed(() => props.results.find((row) => row.actual?.analysis)?.actual.analysis)
const unavailable = ref(false)
let timer
watch(
  analysis,
  (value, _, onCleanup) => {
    unavailable.value = false
    if (value?.status !== 'PENDING') return
    let active = true
    const deadline = Math.min(Date.now(), value.requestedAt) + 65000
    async function poll() {
      if (!active) return
      if (Date.now() >= deadline) {
        unavailable.value = true
        return
      }
      try {
        const latest = await request('runs/' + props.runId + '/report')
        if (!active) return
        if (latest.results.some((row) => row.actual?.analysis?.status === 'PENDING')) {
          timer = setTimeout(poll, 2500)
        } else emit('refresh', latest)
      } catch {
        unavailable.value = true
      }
    }
    timer = setTimeout(poll, 2000)
    onCleanup(() => {
      active = false
      clearTimeout(timer)
    })
  },
  { immediate: true },
)
</script>
<template>
  <section v-if="analysis" class="insights">
    <strong>模型分析</strong>
    <span>基于采样指标与原始断言，供复测参考</span>
    <p v-if="unavailable || analysis.status === 'UNAVAILABLE'">
      暂未取得模型建议，实测数据仍可查看。
    </p>
    <p v-else-if="analysis.status === 'PENDING'" role="status">正在分析本阶段采样结果…</p>
    <div v-else class="columns">
      <div
        v-for="(label, key) in {
          observations: '观察结果',
          hypotheses: '待核查原因',
          checks: '复测建议',
        }"
        :key="key"
      >
        <b>{{ label }}</b>
        <ul>
          <li v-for="(item, index) in analysis[key]" :key="index">{{ item }}</li>
        </ul>
      </div>
    </div>
  </section>
</template>
<style scoped>
.insights {
  padding: 16px;
  margin: 14px 0;
  border-radius: 10px;
  background: #f1f8f7;
  font-size: 13px;
  line-height: 1.65;
  overflow-wrap: anywhere;
}
span {
  display: inline-block;
  margin-left: 10px;
  color: var(--muted);
}
.columns {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(200px, 100%), 1fr));
  gap: 14px;
  margin-top: 10px;
}
b {
  color: var(--teal);
}
ul {
  margin: 4px 0;
  padding-left: 18px;
}
</style>
