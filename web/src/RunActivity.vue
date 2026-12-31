<script setup>
import { runRules, originalOnly, channels } from './evidence.js'
import { computed, onUnmounted, ref, watch } from 'vue'
const props = defineProps({
  run: Object,
  progress: Object,
  approval: Object,
  plan: Object,
  total: Number,
})
const checks = computed(() => {
  const rules = runRules(props.run.runId)
  if (!rules) return null
  const { scope, load } = props.approval
  const ids = load
    ? Object.keys(load.weights)
    : scope.localStage?.groups[scope.localStage.index] ||
      props.plan.cases
        .filter((c) => c.status === 'READY' && c.routes?.every((r) => scope.routes.includes(r)))
        .map((c) => c.id)
  return ids.flatMap((id) =>
    Object.entries(rules[id] || {}).map(([key, expected]) => ({ id, key, expected })),
  )
})
const now = ref(Date.now())
let timer
watch(
  () => props.run.status,
  (status) => {
    clearInterval(timer)
    if (status === 'RUNNING')
      timer = setInterval(() => {
        now.value = Date.now()
      }, 1000)
  },
  { immediate: true },
)
onUnmounted(() => clearInterval(timer))
const seconds = computed(() =>
  Math.max(0, Math.floor((now.value - Date.parse(props.progress.startedAt)) / 1000)),
)
const limit = computed(() => props.approval.budget)
const completed = computed(() => props.progress.requests.filter((r) => r.finished).length)
const codes = computed(() => new Map(props.plan.cases.map((c) => [c.id, c.code])))
const phase = computed(() => {
  let n = props.run.usedCount
  const stages = props.approval.load?.stages || []
  for (const [index, s] of stages.entries()) {
    n -= s.durationSeconds * s.targetRps
    if (n <= 0) return { index: index + 1, ...s }
  }
  return null
})
</script>
<template>
  <div class="activity" aria-live="polite">
    <p>
      {{ approval.scope.target?.name || '内置隔离样例' }} ·
      {{ new Date(progress.startedAt).toLocaleString() }} · 批次 {{ run.runId.slice(0, 8) }}
    </p>
    <p v-if="run.status === 'RUNNING'">
      已用 {{ seconds }} 秒 ·
      {{
        !progress.claimed
          ? '等待执行器领取'
          : run.usedCount === 0
            ? '正在准备 JMeter 脚本'
            : completed === total
              ? '正在整理采样证据'
              : '正在采样'
      }}
    </p>
    <p v-if="phase">
      负载段 {{ phase.index }} / {{ approval.load.stages.length }} · 目标 {{ phase.targetRps }} RPS
      · 并发 {{ phase.concurrency }}
    </p>
    <div class="stats">
      <div>
        已完成请求
        <b>{{ completed }} / {{ total }}</b>
      </div>
      <div>
        在途请求
        <b>{{ run.inflight }} / {{ limit.concurrency }}</b>
      </div>
      <div>
        请求错误
        <b>{{ progress.errors }} / {{ limit.errorLimit }}</b>
      </div>
      <div>
        已用预算
        <b>{{ progress.bytes }} B</b>
      </div>
    </div>
    <progress :value="completed" :max="total" />
    <p>原始断言 · {{ run.status === 'RUNNING' ? '等待采样结束' : '见阶段报告' }}</p>
    <p v-if="!checks">{{ originalOnly }}</p>
    <p v-for="c in checks" :key="c.id + c.key">
      {{ codes.get(c.id) }} · {{ channels[c.key] }} · 未接入 · {{ c.expected }}
    </p>
    <div class="requests">
      <div v-for="r in [...progress.requests].reverse()" :key="r.ordinal">
        <span>#{{ r.ordinal + 1 }} · {{ codes.get(r.caseId) }}</span>
        <code>{{ r.route }}</code>
        <span>{{ r.finished ? '已结束' : '进行中' }}</span>
      </div>
    </div>
    <p v-if="run.reason">{{ run.reason }}</p>
  </div>
</template>
<style scoped>
.activity {
  font-size: 13px;
  color: var(--muted);
}
.stats {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(115px, 1fr));
  gap: 8px;
}
.stats div {
  padding: 12px;
  background: #f1f7f6;
  border-radius: 8px;
}
.stats b {
  display: block;
  font-size: 18px;
  color: #16443e;
  margin-top: 5px;
}
progress {
  width: 100%;
  margin: 12px 0;
}
.requests {
  max-height: 185px;
  overflow: auto;
  margin-bottom: 12px;
}
.requests div {
  display: flex;
  gap: 10px;
  justify-content: space-between;
  flex-wrap: wrap;
  border-top: 1px solid var(--border);
  padding: 9px 0;
}
code {
  overflow-wrap: anywhere;
}
</style>
