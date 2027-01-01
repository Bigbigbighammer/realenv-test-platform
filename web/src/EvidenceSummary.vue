<script setup>
import { computed } from 'vue'
import { sourceLabels, evidenceLabels } from './evidence.js'
const props = defineProps({ results: Array, plan: Object })
const codes = computed(() => new Map(props.plan.cases.map((c) => [c.id, c.code])))
const checks = computed(() =>
  props.results.flatMap((r) =>
    (r.checks || []).map((c) => ({ ...c, caseId: r.caseId, stage: r.stage, traceId: r.traceId })),
  ),
)
const totals = computed(() =>
  Object.entries(sourceLabels).map(([key, name]) => {
    const all = checks.value.filter((c) => c.source === key)
    const verified = all.filter((c) => ['PASS', 'FAIL'].includes(c.status)).length
    return {
      key,
      name,
      verified,
      total: all.length,
      missing: all.some((c) => c.status === 'UNAVAILABLE'),
    }
  }),
)
</script>
<template>
  <section class="evidence">
    <b>核验依据 · 已判定 / 应核验</b>
    <div class="sources">
      <div v-for="v in totals" :key="v.key">
        <span>{{ v.name }}</span>
        <strong>{{ v.total ? v.verified + ' / ' + v.total : '不适用' }}</strong>
        <progress :max="v.total || 1" :value="v.verified" />
        <small v-if="v.missing">含未接入项</small>
      </div>
    </div>
    <details v-if="checks.length" :open="checks.some((c) => c.traceId || c.status !== 'PASS')">
      <summary>核对预期与实际 · {{ checks.length }} 项</summary>
      <div v-for="(c, i) in checks" :key="i" class="record">
        <b>
          {{ c.stage ? '阶段 ' + c.stage + ' · ' : '' }}{{ codes.get(c.caseId) }} ·
          {{ sourceLabels[c.source] }}
        </b>
        <div>
          预期　{{ c.expected }}
          <span v-if="c.target">· {{ c.target }}</span>
          <br />
          实际　{{ c.actual }}
          <small v-if="c.observedAt">· {{ new Date(c.observedAt).toLocaleString() }}</small>
          <small v-if="c.traceId && c.source === 'base'">· 追踪编号 {{ c.traceId }}</small>
          <small v-if="c.evidenceId">· 证据 {{ c.evidenceId }}</small>
        </div>
        <strong :class="{ warn: c.status !== 'PASS' }">{{ evidenceLabels[c.status] }}</strong>
      </div>
    </details>
  </section>
</template>
<style scoped>
.evidence {
  margin: 14px 0;
  border: 1px solid var(--border);
  border-radius: 12px;
  padding: 15px;
  font-size: 13px;
}
.sources {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 14px;
  margin: 12px 0;
}
span,
small {
  color: var(--muted);
}
.sources strong {
  display: block;
  margin: 6px 0;
}
progress {
  width: 100%;
  height: 7px;
}
.record {
  display: grid;
  grid-template-columns: 1fr 2fr auto;
  gap: 10px;
  border-top: 1px solid var(--border);
  padding: 12px 0;
  overflow-wrap: anywhere;
  line-height: 1.65;
}
summary {
  margin-bottom: 10px;
}
strong {
  color: var(--teal);
}
.warn {
  color: #aa501a;
}
@media (max-width: 700px) {
  .sources {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
  .record {
    grid-template-columns: 1fr;
  }
}
</style>
