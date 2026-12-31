<script setup>
import ModelInsights from './ModelInsights.vue'
import EvidenceSummary from './EvidenceSummary.vue'
import { originalOnly, reportForRun } from './evidence.js'
import ReportCharts from './ReportCharts.vue'
import ScriptMap from './ScriptMap.vue'
import { modes, downloadText, targetLabel } from './phases.js'
import { comparable, rates } from './review.js'
import { computed, onMounted, ref } from 'vue'
import { request } from './planning.js'
const props = defineProps({
  project: String,
  plan: Object,
  run: Object,
  history: Array,
  approvals: Array,
})
const emit = defineEmits(['inspect'])
const byId = computed(() => new Map(props.plan.cases.map((c) => [c.id, c])))
const report = ref(null)
const progress = ref(null)
const coverage = computed(() => rates(props.plan, report.value))
const baseline = ref('')
const prior = ref(null)
const error = ref('')
const busy = ref(false)
const action = ref('')
const note = ref('')
const candidate = ref('')
const entries = ref([])
const chosen = ref('')
const adopted = ref(true)
const detected = ref(false)
const feedback = ref('')
const saved = ref(false)
const labels = { PASS: '通过', FAIL: '失败', INSUFFICIENT: '证据不足', SKIPPED: '跳过' }
const actual = (data) => data?.results.find((row) => row.actual?.summary)?.actual
const batch = computed(() => actual(report.value))
const chartRows = computed(() =>
  progress.value?.phases?.length
    ? progress.value.phases.map((r) => ({
        ...r,
        name: approved.value.load ? '负载段 ' + r.phase : '本批次',
      }))
    : batch.value
      ? [{ ...batch.value.summary, name: '本批次' }]
      : [],
)
const snapshot = (run) => props.approvals.find((a) => a.id === run.approvalId)?.snapshot
const approved = computed(() => snapshot(props.run))
const matches = computed(() =>
  props.history.filter((item) => {
    const other = snapshot(item)
    const current = approved.value
    return (
      other &&
      current &&
      item.runId !== props.run.runId &&
      item.status === 'COMPLETED' &&
      comparable(current, other)
    )
  }),
)
const metrics = {
  count: '采样数',
  errors: '断言错误数',
  errorRate: '错误率',
  meanMs: '平均 ms',
  p95Ms: 'P95 ms',
  throughput: '每秒采样',
  durationMs: '耗时 ms',
}
const value = (data, key) => (key === 'errorRate' ? (data[key] * 100).toFixed(2) + '%' : data[key])
function delayed(data) {
  const stages = approved.value?.load?.stages
  return stages && data.durationMs > 2000 * stages.reduce((sum, s) => sum + s.durationSeconds, 0)
}
async function perform(fn) {
  busy.value = true
  error.value = ''
  try {
    await fn()
  } catch (e) {
    error.value = e.message
  } finally {
    busy.value = false
  }
}
async function compare() {
  prior.value = null
  if (!baseline.value) return
  const [current, other] = await Promise.all(
    [props.run.runId, baseline.value].map((id) => request('runs/' + id + '/progress')),
  )
  if (JSON.stringify(current.profile) !== JSON.stringify(other.profile)) {
    baseline.value = ''
    throw Error('用例顺序、权重或执行预算不一致，请选择相同方案')
  }
  prior.value = actual(await request('runs/' + baseline.value + '/report'))?.summary
}
async function download(kind, id) {
  const response = await fetch('/api/v1/evidence/' + id, { headers: { 'X-RealEnv': 'workbench' } })
  if (!response.ok) throw Error('无法取得证据')
  const a = document.createElement('a')
  a.href = URL.createObjectURL(await response.blob())
  a.download = props.run.runId + '.' + (kind === 'summary' ? 'json' : kind)
  a.click()
  setTimeout(() => URL.revokeObjectURL(a.href), 1000)
}
async function submit() {
  const result = await request('knowledge', {
    runId: props.run.runId,
    action: action.value,
    evidenceIds: Object.values(batch.value.files),
    content: { note: note.value },
  })
  candidate.value = result.id
}
async function record() {
  await request('knowledge/' + chosen.value + '/feedback', {
    runId: props.run.runId,
    adopted: adopted.value,
    detected: detected.value,
    reason: feedback.value,
  })
  saved.value = true
}
onMounted(() =>
  perform(async () => {
    report.value = reportForRun(
      props.plan,
      await request('runs/' + props.run.runId + '/report'),
      props.run.runId,
    )
    progress.value = await request('runs/' + props.run.runId + '/progress')
    entries.value = (await request('projects/' + props.project + '/knowledge')).items
  }),
)
</script>
<template>
  <section class="report">
    <div class="line">
      <h3>
        <template v-if="approved.scope.localStage">
          第 {{ approved.scope.localStage.index + 1 }} 阶段 ·
        </template>
        {{ modes[approved.mode] }} · 阶段报告
      </h3>
      <button
        v-if="report && progress"
        @click="
          downloadText(
            run.runId + '-report.json',
            JSON.stringify({ planId: plan.id, approval: approved, report, progress }, null, 2),
          )
        "
      >
        导出阶段报告
      </button>
    </div>
    <p v-if="error" role="alert">{{ error }}</p>
    <p v-if="run.status !== 'COMPLETED' && run.reason" role="alert">{{ run.reason }}</p>
    <template v-if="report">
      <p>
        {{ approved.scope.target?.name || '内置隔离样例' }} ·
        {{ targetLabel(approved.scope.target) }} · 配置版本
        {{ approved.scope.target?.revision ?? 0 }}
      </p>
      <ReportCharts :rows="chartRows" :results="report.results" />
      <p v-if="report.originalOnly">{{ originalOnly }}</p>
      <ModelInsights
        :results="report.results"
        :run-id="run.runId"
        @refresh="report = reportForRun(plan, $event, run.runId)"
      />
      <EvidenceSummary :plan="plan" :results="report.results" />
      <p v-if="progress?.cleanup?.gatewayOnly">
        仅确认本机网关清理。目标服务的数据需单独核对，页面可见时间没有通过真实页面观测。
      </p>
      <p>
        已判定 {{ report.verified }} / {{ report.applicable }} 条 · 验证覆盖率
        {{ coverage.coverage }} · 业务通过率 {{ coverage.pass }} · 仅适用于所选测试环境
      </p>
      <div
        v-for="row in report.results.filter(
          (r) => !approved.scope.localStage || r.verdict !== 'SKIPPED',
        )"
        :key="row.caseId"
        class="result"
      >
        <button
          class="case-link"
          v-if="byId.has(row.caseId)"
          :aria-label="'查看计划用例 ' + byId.get(row.caseId).code"
          @click="emit('inspect', row.caseId)"
        >
          <code>{{ byId.get(row.caseId).code }}</code>
          <span>{{ byId.get(row.caseId).title }}</span>
        </button>
        <span v-else>用例不可用</span>
        <strong :class="row.verdict">{{ labels[row.verdict] }}</strong>
        <span>
          {{ row.reason }}
          <template v-if="row.actual?.httpStatus?.length">
            · HTTP {{ row.actual.httpStatus.join(' → ') }}
          </template>
          <template v-if="row.actual?.limitMs">
            · {{ row.actual.visibleDelayMs ?? '未观测' }} / {{ row.actual.limitMs }} ms
          </template>
        </span>
      </div>
      <ScriptMap
        v-if="progress?.mapping"
        :mapping="progress.mapping"
        :plan="plan"
        @inspect="emit('inspect', $event)"
      />
      <template v-if="approved.load">
        <h4>负载阶段明细</h4>
        <div class="scroll" v-if="progress?.phases?.length">
          <table>
            <thead>
              <tr>
                <th>阶段</th>
                <th>目标 RPS</th>
                <th>并发</th>
                <th>采样</th>
                <th>P95 ms</th>
                <th>实测次/秒</th>
                <th>错误率</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="p in progress.phases" :key="p.phase">
                <td>{{ p.phase }}</td>
                <td>{{ approved.load.stages[p.phase - 1].targetRps }}</td>
                <td>{{ approved.load.stages[p.phase - 1].concurrency }}</td>
                <td>{{ p.count }}</td>
                <td>{{ p.p95Ms }}</td>
                <td>{{ p.throughput }}</td>
                <td>{{ (100 * p.errorRate).toFixed(2) }}%</td>
              </tr>
            </tbody>
          </table>
        </div>
        <p v-else>缺少分阶段采样证据，无法核对各阶段指标。</p>
      </template>
      <template v-if="batch">
        <h4>批次指标与原始证据</h4>
        <select
          v-if="matches.length"
          aria-label="对比批次"
          v-model="baseline"
          :disabled="busy"
          @change="perform(compare)"
        >
          <option value="">选择同方案对比批次</option>
          <option v-for="item in matches" :key="item.runId" :value="item.runId">
            {{ item.planId === plan.id ? '本版' : '历史版' }} · {{ item.runId.slice(0, 8) }} ·
            {{ snapshot(item).scope.samples[0] }}
          </option>
        </select>
        <p v-if="delayed(batch.summary) || (prior && delayed(prior))" role="alert">
          实测耗时超过计划两倍。请检查采样间隔并重新测试。
        </p>
        <table>
          <thead>
            <tr>
              <th>指标</th>
              <th>当前</th>
              <th v-if="prior">对比</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="(label, key) in metrics" :key="key">
              <td>{{ label }}</td>
              <td>{{ value(batch.summary, key) }}</td>
              <td v-if="prior">{{ value(prior, key) }}</td>
            </tr>
          </tbody>
        </table>
        <button
          v-for="(id, kind) in batch.files"
          :key="kind"
          :disabled="busy"
          @click="perform(() => download(kind, id))"
        >
          下载 {{ kind }}
        </button>
        <p>在项目根目录导出可编辑报告。</p>
        <code>
          python planner/lab_report.py {{ run.runId
          }}{{ baseline ? ' --baseline ' + baseline : '' }}
        </code>
        <details>
          <summary>提交复测经验</summary>
          <form @submit.prevent="perform(submit)" v-if="!candidate">
            <input v-model.trim="action" required maxlength="160" placeholder="适用操作" />
            <textarea
              v-model.trim="note"
              required
              maxlength="500"
              placeholder="根据本批次证据填写经验，不要包含敏感信息"
            ></textarea>
            <button :disabled="busy">提交审核</button>
          </form>
          <p v-else>
            请审核人执行
            <code>python tools/review.py {{ candidate }} --project {{ project }}</code>
          </p>
        </details>
        <details v-if="entries.length">
          <summary>已审核经验与反馈</summary>
          <form @submit.prevent="perform(record)">
            <select v-model="chosen" required @change="saved = false">
              <option value="">选择经验</option>
              <option v-for="e in entries" :key="e.id" :value="e.id">
                {{ e.action }} · {{ e.note }}
              </option>
            </select>
            <label>
              <input type="checkbox" v-model="adopted" />
              已采用
            </label>
            <label>
              <input type="checkbox" v-model="detected" />
              发现问题
            </label>
            <input v-model.trim="feedback" required maxlength="500" placeholder="反馈依据" />
            <button :disabled="busy || saved">{{ saved ? '已记录' : '记录反馈' }}</button>
          </form>
        </details>
      </template>
    </template>
  </section>
</template>
<style scoped>
.scroll {
  overflow: auto;
  white-space: nowrap;
}
.line {
  flex-wrap: wrap;
}
.report {
  margin-top: 20px;
  border-top: 1px solid #dae3ee;
  overflow-wrap: anywhere;
  color: #304359;
}
.result {
  display: grid;
  grid-template-columns: minmax(160px, 1fr) 80px minmax(0, 1.3fr);
  align-items: center;
  border-bottom: 1px solid var(--border);
  gap: 10px;
  padding: 8px 0;
}
.PASS {
  color: #087559;
}
.FAIL,
[role='alert'] {
  color: #ba3926;
}
table {
  width: 100%;
  border-collapse: collapse;
  font-variant-numeric: tabular-nums;
}
td,
th {
  padding: 7px;
  text-align: right;
  border-bottom: 1px solid #e4ebf3;
}
td:first-child,
th:first-child {
  text-align: left;
}
button,
select,
input,
textarea {
  padding: 7px;
  border: 1px solid #d1dce8;
  border-radius: 6px;
  margin: 6px 6px 0 0;
  max-width: 100%;
  background: white;
}
button,
summary {
  cursor: pointer;
  color: #1456b9;
}
details {
  margin: 14px 0;
}
form {
  display: grid;
}
.case-link {
  color: var(--teal);
  padding: 4px 2px;
  border: 0;
  justify-content: flex-start;
  text-align: left;
  margin: 0;
}
.case-link:hover span {
  text-decoration: underline;
}
.case-link code {
  flex-shrink: 0;
}
@media (max-width: 650px) {
  .result {
    grid-template-columns: minmax(0, 1fr) auto;
  }
  .result > span:last-child {
    grid-column: 1/-1;
    font-size: 13px;
  }
}
</style>
