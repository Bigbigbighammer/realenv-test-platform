<script setup>
import ModelInsights from './ModelInsights.vue'
import EvidenceSummary from './EvidenceSummary.vue'
import ReportCharts from './ReportCharts.vue'
import { computed } from 'vue'
import { downloadText, modes } from './phases.js'
const props = defineProps({
  plan: Object,
  catalog: Object,
  scope: Object,
  state: Object,
  parts: Array,
  error: String,
})
const emit = defineEmits(['open', 'inspect', 'retry'])
const caseName = (id) => props.plan.cases.find((c) => c.id === id)?.code || id
function exportReport() {
  downloadText(
    props.plan.id + '-summary.json',
    JSON.stringify(
      {
        planId: props.plan.id,
        revision: props.scope.scope.localStage?.revision ?? props.plan.revision,
        groups: props.scope.scope.localStage?.groups,
        ...props.state,
        generatedAt: new Date().toISOString(),
        cases: props.plan.cases.map(({ id, code, title }) => ({ id, code, title })),
        scope: props.scope.scope.samples,
        envId: props.scope.envId,
        environment: props.scope.scope.target,
        parts: props.parts,
        excluded: excluded.value.map((c) => c.code),
      },
      null,
      2,
    ),
  )
}
const excluded = computed(() =>
  props.plan.cases.filter((c) => !props.catalog.cases.some((s) => s.id === c.id && s.functional)),
)
</script>
<template>
  <div v-if="error" role="alert">
    {{ error }}
    <button @click="emit('retry')">重新核对</button>
  </div>
  <div v-else-if="!parts.length">正在核对阶段证据…</div>
  <section v-else>
    <div class="line">
      <h2>{{ state.final ? '最终报告' : '汇总草稿' }}</h2>
      <button @click="exportReport">导出{{ state.final ? '最终报告' : '草稿' }} JSON</button>
    </div>
    <p>
      仅汇总当前计划、同一环境和样例（{{
        scope.scope.samples[0]
      }}）各阶段的最新批次。重测中或证据缺失时暂存草稿。
    </p>
    <strong class="conclusion" :class="{ warn: !state.final || parts.some((p) => p.failed) }">
      {{ state.verdict }} · {{ parts.reduce((n, p) => n + p.failed, 0) }} 项失败
    </strong>
    <p>
      {{ scope.scope.target?.name || '内置隔离样例' }} · 配置版本
      {{ scope.scope.target?.revision ?? 0 }}
    </p>
    <ReportCharts
      :results="parts.flatMap((p) => p.results)"
      :rows="
        parts
          .filter((p) => p.summary)
          .map((p) => ({
            ...p.summary,
            name: p.index == null ? modes[p.mode] : '阶段 ' + (p.index + 1),
          }))
      "
    />
    <p v-if="parts.some((p) => p.originalOnly)">
      部分阶段缺少本机核验快照，这些阶段仅统计原始断言和已有观测。
    </p>
    <EvidenceSummary
      :plan="plan"
      :results="parts.flatMap((p, i) => p.results.map((r) => ({ ...r, stage: i + 1 })))"
    />
    <article v-for="part in parts" :key="part.index ?? part.mode">
      <div class="line">
        <b>
          <template v-if="part.index != null">第 {{ part.index + 1 }} 阶段 ·</template>
          {{ modes[part.mode] }} · {{ part.state }}
        </b>
        <button v-if="part.runId && part.state !== '执行中'" @click="emit('open', part.runId)">
          阶段报告 · {{ part.runId.slice(0, 8) }}
        </button>
      </div>
      <p>有效判定 {{ part.verified }} / {{ part.required }} 条 · 失败 {{ part.failed }} 条</p>
      <p v-if="part.missing.length">待核验 · {{ part.missing.map(caseName).join('、') }}</p>
      <div v-if="part.summary" class="facts">
        <span>{{ part.summary.count }} 次采样</span>
        <span>P95 {{ part.summary.p95Ms }} ms</span>
        <span>{{ part.summary.throughput }} 次/秒</span>
        <span>采样错误率 {{ (100 * part.summary.errorRate).toFixed(2) }}%</span>
      </div>
      <ModelInsights
        v-if="part.runId"
        :run-id="part.runId"
        :results="part.results"
        @refresh="emit('retry')"
      />
      <button
        v-for="r in part.results.filter((r) => r.verdict !== 'PASS')"
        :key="r.caseId"
        @click="emit('inspect', r.caseId)"
      >
        {{ caseName(r.caseId) }} · {{ r.reason }}
      </button>
    </article>
    <p v-if="excluded.length">本机范围外或已暂缓　{{ excluded.map((c) => c.code).join('、') }}</p>
    <p>未设性能达标阈值。负载指标仅代表当前环境采样，不推断生产容量。</p>
  </section>
</template>
<style scoped>
.line,
.facts {
  flex-wrap: wrap;
}
article {
  border-top: 1px solid var(--border);
  margin-top: 16px;
  padding: 15px 0 4px;
}
.facts {
  display: flex;
  gap: 14px;
  color: #255460;
  font-weight: 600;
}
.conclusion {
  color: var(--teal);
}
.warn {
  color: #ae5012;
}
p {
  color: var(--muted);
  font-size: 13px;
}
button {
  font-size: 13px;
  padding: 7px 10px;
}
</style>
