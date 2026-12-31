<script setup>
import { writeRules, runKey } from './evidence.js'
import { sameSchedule } from './phases.js'
import { usePhaseReports } from './usePhaseReports.js'
import { casesFor, stageConfig, modes, requestCount } from './phases.js'
import ScriptMap from './ScriptMap.vue'
import RunActivity from './RunActivity.vue'
import FinalReport from './FinalReport.vue'
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { ChevronDown, ShieldCheck } from 'lucide-vue-next'
import RunReport from './RunReport.vue'
import { request } from './planning.js'

const custom = ref({})
const stages = defineModel('stages', { required: true })
const finalView = ref(false)
function batchName(item) {
  const snapshot = allApprovals.value.find((a) => a.id === item.approvalId)?.snapshot
  const local = snapshot?.scope.localStage
  return (local ? '第 ' + (local.index + 1) + ' 阶段 · ' : '') + modes[snapshot?.mode]
}
const counters = ref(null)
const loadCases = computed(() => scenarios.value.filter((c) => routes.value.includes(c.steps[0])))
const props = defineProps({
  stage: Number,
  rules: Object,
  groups: Array,
  environments: Array,
  executionEnv: Object,
  catalog: Object,
  plan: { type: Object, required: true },
  project: { type: String, required: true },
})
const open = ref(false)
const emit = defineEmits(['progress', 'report', 'execute', 'inspect', 'settings', 'registered'])
const busy = ref(false)
const error = ref('')
const environments = computed(() => props.environments)
const engine = ref('jmeter-local-v1')
const lab = computed(() => engine.value === 'jmeter-local-v1')
const environment = computed(
  () =>
    (lab.value && props.executionEnv) || environments.value.find((e) => e.adapter === engine.value),
)
const realBatch = computed(() => approval.value?.jmeter)
const sample = ref('demo-file')
const loadTest = ref(false)

const variants = {
  'demo-file': '正常',
  slow: '延迟',
  interrupted: '中断观测',
  'bad-state': '预览状态异常',
  'denied-bypass': '权限异常',
}
const allApprovals = ref([])
const history = ref([])
const routes = ref([])
const requests = ref(1)
const approvals = ref([])
const selected = ref('')
const approval = computed(() => approvals.value.find((a) => a.id === selected.value))
const run = ref(null)
const plannedCount = computed(() => {
  const { mode, scope, load } = approval.value.snapshot
  if (load) return requestCount(load.stages)
  return casesFor(props.catalog, mode)
    .filter(
      (c) => !scope.localStage || scope.localStage.groups[scope.localStage.index].includes(c.id),
    )
    .filter((c) => c.steps.every((route) => scope.routes.includes(route)))
    .reduce((n, c) => n + c.steps.length, 0)
})
const reportId = ref('')
const reportRuns = computed(() =>
  history.value.filter(
    (item) =>
      item.planId === props.plan.id &&
      item.status !== 'RUNNING' &&
      approvals.value.some((a) => a.id === item.approvalId && a.jmeter),
  ),
)
const reportRun = computed(
  () => reportRuns.value.find((item) => item.runId === reportId.value) || reportRuns.value[0],
)
const {
  parts,
  state,
  scope,
  error: summaryError,
  retry,
} = usePhaseReports(props, history, allApprovals, reportRun)
function openStage(id) {
  finalView.value = false
  reportId.value = id
}
function viewReport() {
  openStage(run.value.runId)
  emit('report')
}
const batches = computed(() => {
  const env = props.executionEnv
  const result = {}
  for (const r of history.value) {
    const s = approvals.value.find((a) => a.id === r.approvalId)?.snapshot
    const local = s?.scope.localStage
    if (
      local &&
      s.envId === env?.id &&
      s.scope.target?.revision === env?.target?.revision &&
      sameSchedule(local, { revision: props.plan.revision, groups: props.groups })
    )
      result[local.index] ??= r
  }
  return result
})
watch([run, approval, reportRuns, state, batches, busy], () => {
  if (!disposed)
    emit('progress', {
      status: run.value?.status || approval.value?.status,
      reports: reportRuns.value.length,
      batches: batches.value,
      busy: busy.value,
      localReady: props.groups.length > 0,
      complete:
        state.value.final &&
        (!scope.value?.scope.localStage ||
          (scope.value.envId === props.executionEnv?.id &&
            scope.value.scope.target?.revision === props.executionEnv?.target?.revision &&
            sameSchedule(scope.value.scope.localStage, {
              revision: props.plan.revision,
              groups: props.groups,
            }))),
    })
})
onMounted(() => perform(load))
watch(
  () => props.stage,
  (stage) => {
    if (stage === 2 || stage === 3) {
      if (approval.value?.snapshot.scope.localStage || follow) open.value = false
      perform(refresh)
    }
  },
)
const stopReason = ref('')
const active = computed(() => props.plan.status === 'ACTIVE')
const labels = {
  PENDING: '等待审核',
  APPROVED: '已批准',
  REJECTED: '已拒绝',
  EXPIRED: '已过期',
  RUNNING: '执行中',
  ABORTED: '已中止',
  FAILED: '未完成',
  COMPLETED: '已完成',
}
const scenarios = computed(() => casesFor(props.catalog, loadTest.value ? 'LOAD' : 'VERIFY'))
function chooseMode(mode) {
  open.value = true
  engine.value = 'jmeter-local-v1'
  loadTest.value = mode === 'LOAD'
  selectDefaults()
}
function showStage(id) {
  openStage(id)
  emit('report')
}
let follow = ''
function startLocal(spec) {
  open.value = false
  perform(async () => {
    const snapshot = spec.mode === 'LOAD' ? {} : props.rules
    const result = await request(
      'local-stages',
      { planId: props.plan.id, ...spec },
      { 'Idempotency-Key': crypto.randomUUID() },
    )
    selected.value = result.approvalId
    follow = result.runId
    recordChecks(result.runId, snapshot)
    reportId.value = ''
    emit('registered')
    await refresh()
  })
}
defineExpose({ startLocal, showStage })
const options = computed(() => {
  if (!environment.value) return []
  const used = new Set(scenarios.value.flatMap((c) => c.steps))
  return Object.entries(environment.value.actions)
    .filter(([route]) => used.has(route))
    .sort()
})
const resources = (kind) =>
  request('projects/' + props.project + '/resources?kind=' + kind).then((data) => data.items)
let timer
let disposed = false
onUnmounted(() => {
  disposed = true
  clearTimeout(timer)
})

async function perform(action) {
  if (busy.value) return
  clearTimeout(timer)
  busy.value = true
  error.value = ''
  try {
    await action()
  } catch (err) {
    error.value = err.message
  } finally {
    busy.value = false
    if (!disposed && !error.value) {
      if (run.value?.status === 'RUNNING') timer = setTimeout(() => perform(checkRun), 700)
      else if (approval.value?.status === 'PENDING')
        timer = setTimeout(() => perform(refresh), 3000)
    }
  }
}

async function checkRun() {
  run.value = { ...(await request('runs/' + run.value.runId)), approvalId: selected.value }
  const latest = run.value
  const updated = { ...latest, planId: props.plan.id }
  const known = history.value.some((item) => item.runId === latest.runId)
  history.value = known
    ? history.value.map((item) => (item.runId === latest.runId ? updated : item))
    : [updated, ...history.value]
  counters.value = realBatch.value ? await request('runs/' + run.value.runId + '/progress') : null
  if (!disposed && latest.status !== 'RUNNING' && latest.runId === follow) {
    follow = ''
    if (props.stage === 2) showStage(latest.runId)
  }
}
async function refresh() {
  const list = await resources('APPROVAL')
  allApprovals.value = list
  approvals.value = list.filter((item) => item.snapshot.planId === props.plan.id)
  if (!approval.value && !selected.value) selected.value = approvals.value[0]?.id || ''
  counters.value = null
  run.value = null
  if (approval.value) {
    history.value = await resources('RUN')
    run.value = history.value.find((item) => item.approvalId === selected.value)
    if (run.value) await checkRun()
  }
}
async function load() {
  if (!routes.value.length) selectDefaults()
  await refresh()
}
function selectDefaults() {
  if (!lab.value) loadTest.value = false
  if (!environment.value) {
    routes.value = []
    return
  }
  routes.value = [
    ...new Set(
      scenarios.value
        .filter(({ steps }) => steps.every((route) => environment.value.actions[route] === 'READ'))
        .flatMap((c) => c.steps),
    ),
  ]
  requests.value = environment.value?.limit.maxRequests || 1
}
function loadProfile() {
  const ids = loadCases.value.map((c) => c.id)
  return stageConfig(stages.value, ids, custom.value, {
    ...environment.value.limit,
    maxRequests: requests.value,
  })
}
const selectedConfig = computed(() => {
  if (!lab.value || !routes.value.length) return null
  try {
    return {
      mode: loadTest.value ? 'LOAD' : 'VERIFY',
      routes: routes.value,
      envId: environment.value?.id,
      ...(loadTest.value ? { load: loadProfile() } : {}),
    }
  } catch (e) {
    return { error: e.message }
  }
})
function toggle() {
  open.value = !open.value
  if (open.value) perform(load)
}
watch(environment, selectDefaults)
async function apply() {
  const env = environment.value
  const now = Date.now()
  const created = await request('approvals', {
    planId: props.plan.id,
    envId: env.id,
    mode: loadTest.value ? 'LOAD' : 'VERIFY',
    ...(loadTest.value ? { load: loadProfile() } : {}),
    scope: {
      ...env.identity,
      samples: [lab.value ? sample.value : 'demo-file'],
      routes: routes.value,
    },
    budget: { ...env.limit, maxRequests: requests.value },
    startsAt: new Date(now).toISOString(),
    expiresAt: new Date(now + 600000).toISOString(),
  })
  selected.value = created.id
  await refresh()
}
const snapshotError = ref('')
function recordChecks(id, snapshot) {
  snapshotError.value = ''
  try {
    if (localStorage.getItem(runKey(id)) === null) writeRules(runKey(id), snapshot)
  } catch (e) {
    snapshotError.value = e.message + '。本批次只能查看原始判定。'
  }
}
async function start() {
  const snapshot = approval.value.snapshot.mode === 'LOAD' ? {} : props.rules
  reportId.value = ''
  run.value = await request(
    'runs',
    { planId: props.plan.id, approvalId: selected.value },
    { 'Idempotency-Key': selected.value },
  )
  recordChecks(run.value.runId, snapshot)
  await checkRun()
}
function stopLocal() {
  stopReason.value = '用户停止本机阶段'
  perform(stop)
}
async function stop() {
  run.value = await request('runs/' + run.value.runId + '/stop', {
    reason: stopReason.value.trim(),
  })
  await checkRun()
  stopReason.value = ''
}
</script>

<template>
  <section v-if="stage === 3" class="simulation report-view">
    <p v-if="snapshotError" role="alert">{{ snapshotError }}</p>
    <div class="switches" v-if="reportRun">
      <button :aria-pressed="!finalView" @click="finalView = false">阶段报告</button>
      <button :aria-pressed="finalView" @click="finalView = true">最终报告</button>
    </div>
    <p v-if="error" class="error">{{ error }}</p>
    <template v-if="reportRun">
      <div class="line">
        <label>
          隔离批次
          <select
            aria-label="报告批次"
            :value="reportRun.runId"
            @change="reportId = $event.target.value"
          >
            <option v-for="item in reportRuns" :key="item.runId" :value="item.runId">
              {{ batchName(item) }} · {{ item.runId.slice(0, 8) }} · {{ labels[item.status] }} ·
              {{ item.usedCount }} 次请求
            </option>
          </select>
        </label>
        <button @click="perform(refresh)" :disabled="busy">刷新</button>
      </div>
      <FinalReport
        v-if="finalView"
        :key="reportRun.runId"
        :plan="plan"
        :catalog="catalog"
        :parts="parts"
        :state="state"
        :scope="scope"
        :error="summaryError"
        @retry="retry++"
        @inspect="emit('inspect', $event)"
        @open="openStage"
      />
      <RunReport
        v-else
        @inspect="emit('inspect', $event)"
        :key="reportRun.runId"
        :run="reportRun"
        :project="project"
        :plan="plan"
        :approvals="allApprovals"
        :history="history"
      />
    </template>
    <div v-else class="zero">
      <p>
        {{
          run?.status === 'RUNNING'
            ? '测试执行中，结束后可查看报告。'
            : '暂无隔离测试报告。本地模拟不产生 JMeter 采样。'
        }}
      </p>
      <button @click="emit('execute')">查看执行批次</button>
    </div>
  </section>
  <section v-else class="simulation">
    <p v-if="snapshotError" role="alert">{{ snapshotError }}</p>
    <p v-if="error" role="alert" class="error">{{ error }}</p>
    <div
      v-if="
        approval?.snapshot.scope.localStage &&
        run &&
        (run.status === 'RUNNING' ||
          (approval.snapshot.envId === executionEnv?.id &&
            approval.snapshot.scope.target?.revision === executionEnv?.target?.revision))
      "
      class="local-summary"
    >
      <strong>
        第 {{ approval.snapshot.scope.localStage.index + 1 }} 阶段 · {{ labels[run.status] }}
      </strong>
      <RunActivity
        v-if="counters"
        :progress="counters"
        :run="run"
        :plan="plan"
        :approval="approval.snapshot"
        :total="plannedCount"
      />
      <button v-if="run.status === 'RUNNING'" @click="stopLocal" :disabled="busy">
        停止本阶段
      </button>
      <button v-else @click="viewReport">查看本批次报告</button>
    </div>
    <button v-if="plan.status !== 'DRAFT'" class="toggle" :aria-expanded="open" @click="toggle">
      <ShieldCheck />
      手动申请与历史批次
      <span>模拟与隔离验证</span>
      <ChevronDown :class="{ up: open }" />
    </button>
    <div v-if="open && plan.status !== 'DRAFT'" class="body">
      <select v-model="engine" aria-label="执行引擎" @change="selectDefaults" :disabled="busy">
        <option value="file-demo-v1">本地模拟</option>
        <option value="jmeter-local-v1">JMeter 本机隔离样例</option>
      </select>
      <p v-if="!lab">只记录模拟动作和预算，不发送网络请求。模拟完成不代表业务测试通过。</p>
      <p v-else>使用所选环境，执行范围和预算以本次申请为准。</p>

      <div class="columns">
        <div v-if="active">
          <strong>申请范围</strong>
          <button v-if="!environment" :disabled="busy" @click="emit('settings')">
            前往环境配置
          </button>
          <template v-else>
            <div v-if="lab">
              <label>
                故障场景
                <select v-model="sample">
                  <option v-for="v in environment.samples" :key="v" :value="v">
                    {{ variants[v] || v }}
                  </option>
                </select>
              </label>
              <div class="switches">
                <button
                  v-for="(name, key) in modes"
                  :key="key"
                  :aria-pressed="loadTest === (key === 'LOAD')"
                  @click="chooseMode(key)"
                >
                  {{ name }}
                </button>
              </div>
              <p v-if="loadTest">
                采用计划中的 {{ stages.length }} 段负载 · {{ requestCount(stages) }} 次请求
              </p>
            </div>
            <form id="apply-budget" v-if="options.length" @submit.prevent="perform(apply)">
              <template v-if="loadTest">
                <label v-for="(c, i) in loadCases" :key="c.id">
                  {{ plan.cases.find((item) => item.id === c.id)?.code }} 权重 %
                  <input
                    type="number"
                    min="1"
                    max="100"
                    :value="
                      custom[c.id] ??
                      Math.floor(100 / loadCases.length) + Number(i < 100 % loadCases.length)
                    "
                    @change="custom[c.id] = Number($event.target.value)"
                    required
                  />
                </label>
              </template>
              <label v-for="[route, type] in options" :key="route" class="choice">
                <input type="checkbox" v-model="routes" :value="route" />
                <code>{{ route }}</code>
                <span :class="{ write: type === 'WRITE' }">
                  {{ type === 'WRITE' ? '写入' : '只读' }}
                </span>
              </label>
              <p v-if="selectedConfig?.error" role="alert">{{ selectedConfig.error }}</p>
              <ScriptMap
                v-else-if="selectedConfig"
                :plan="plan"
                :config="selectedConfig"
                @inspect="emit('inspect', $event)"
              />
              <p v-if="!loadTest">仅选完整用例。预览依赖上传时，请同时勾选上传，或只申请下载。</p>
              <label>
                请求上限
                <input
                  type="number"
                  v-model.number="requests"
                  min="1"
                  :max="environment.limit.maxRequests"
                  required
                />
              </label>
              <p>
                10 分钟内有效 · 每秒最多 {{ environment.limit.maxRps }} 次 ·
                {{ environment.limit.maxBytes }} 字节
              </p>
              <button
                type="submit"
                :disabled="
                  busy || !!selectedConfig?.error || !routes.length || run?.status === 'RUNNING'
                "
              >
                提交申请
              </button>
            </form>
            <p v-else>手动演练仅适用于内置样例。业务接口请使用上方分阶段执行。</p>
          </template>
        </div>
        <div class="history">
          <div class="line">
            <strong>审批与批次</strong>
            <button @click="perform(load)" :disabled="busy">刷新</button>
          </div>
          <p v-if="!approval">暂无申请记录。每张审批单仅可启动一个批次。</p>
          <template v-else>
            <select
              v-model="selected"
              aria-label="审批记录"
              @change="perform(refresh)"
              :disabled="busy"
            >
              <option v-for="a in approvals" :key="a.id" :value="a.id">
                {{ modes[a.snapshot.mode] }} · {{ a.id.slice(0, 8) }} · {{ labels[a.status] }} ·
                {{ new Date(a.snapshot.startsAt).toLocaleString() }}
              </option>
            </select>
            <p>
              {{ realBatch ? 'JMeter' : '模拟' }} · {{ approval.snapshot.mode }} ·
              {{
                variants[approval.snapshot.scope.samples[0]] || approval.snapshot.scope.samples[0]
              }}
              · {{ approval.snapshot.scope.routes.join('、') }} · 上限
              {{ approval.snapshot.budget.maxRequests }} 次
            </p>
            <template v-if="realBatch">
              <p v-for="(level, index) in approval.snapshot.load?.stages" :key="index">
                阶段 {{ index + 1 }} · {{ level.durationSeconds }} 秒 · {{ level.targetRps }} RPS ·
                并发 {{ level.concurrency }}
              </p>
              <ScriptMap
                v-if="!run"
                :plan="plan"
                :config="{
                  mode: approval.snapshot.mode,
                  envId: approval.snapshot.envId,
                  routes: approval.snapshot.scope.routes,
                  load: approval.snapshot.load,
                }"
                @inspect="emit('inspect', $event)"
              />
            </template>
            <p>有效至 {{ new Date(approval.snapshot.expiresAt).toLocaleString() }}</p>
            <div v-if="run" aria-live="polite">
              <strong>{{ labels[run.status] }} · 已计数 {{ run.usedCount }} 次</strong>
              <p>
                剩余 {{ Math.max(0, approval.snapshot.budget.maxRequests - run.usedCount) }} 次 ·
                在途 {{ run.inflight }} / {{ approval.snapshot.budget.concurrency }}
              </p>
              <RunActivity
                v-if="counters && !approval.snapshot.scope.localStage"
                :progress="counters"
                :run="run"
                :plan="plan"
                :approval="approval.snapshot"
                :total="plannedCount"
              />
              <p v-if="counters?.cleanup?.gatewayOnly">
                已清理网关临时数据，请另行核对目标服务数据。
              </p>
              <p v-else-if="counters?.cleanup">
                样例文件 · 创建 {{ counters.cleanup.created }} · 清理
                {{ counters.cleanup.removed }} · 残留 {{ counters.cleanup.remaining }}
              </p>
              <p v-if="!counters && run.reason">{{ run.reason }}</p>
            </div>
            <form v-if="run?.status === 'RUNNING'" @submit.prevent="perform(stop)" class="actions">
              <input
                aria-label="中止理由"
                v-model="stopReason"
                maxlength="500"
                placeholder="填写中止理由"
                required
              />
              <button :disabled="busy || !stopReason.trim()">中止批次</button>
            </form>
            <template v-else-if="active && approval.status === 'PENDING'">
              <p>请审核人在项目根目录用虚拟环境的 Python 运行</p>
              <code class="command">python tools/review.py {{ approval.id }}</code>
            </template>
            <button
              class="primary"
              v-else-if="active && !run && approval.status === 'APPROVED'"
              :disabled="busy"
              @click="perform(start)"
            >
              启动批次
            </button>
          </template>
        </div>
      </div>
      <button
        v-if="realBatch && run && !approval.snapshot.scope.localStage && run.status !== 'RUNNING'"
        class="primary"
        @click="viewReport"
      >
        查看本批次报告
      </button>
    </div>
  </section>
</template>

<style scoped>
.local-summary {
  padding: 18px;
}
.local-summary progress {
  display: block;
  width: 100%;
  margin: 12px 0;
}
.switches {
  display: flex;
  gap: 6px;
  padding: 5px;
  background: #f2f6f7;
  border-radius: 10px;
  margin: 12px 0;
}
.switches button {
  flex: 1;
  background: transparent;
  border: 0;
  color: var(--muted);
}
.switches button[aria-pressed='true'] {
  background: white;
  color: var(--teal);
  box-shadow: 0 1px 4px #1838471a;
  font-weight: 600;
}
progress {
  width: 100%;
}
.report-view {
  padding: 20px;
}
.report-view .line {
  flex-wrap: wrap;
}
.simulation {
  background: white;
  border: 1px solid var(--border);
  border-radius: 12px;
  margin: 18px 0;
}
.toggle {
  width: 100%;
  border: 0;
  padding: 14px 18px;
  font-weight: 600;
  justify-content: flex-start;
}
.toggle span,
.choice span {
  background: #e5f5ef;
  color: var(--teal);
  font-size: 12px;
  padding: 2px 8px;
  border-radius: 5px;
}
.toggle svg:last-child {
  margin-left: auto;
}
.up {
  transform: rotate(180deg);
}
.body {
  padding: 0 18px 20px;
}
.columns {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(100%, 320px), 1fr));
  gap: 20px;
}
.columns > div {
  min-width: 0;
}
p {
  color: var(--muted);
  font-size: 13px;
  margin: 6px 0 12px;
  overflow-wrap: anywhere;
}
.choice {
  display: flex;
  align-items: center;
  gap: 6px;
  margin: 10px 0;
  flex-wrap: wrap;
  cursor: pointer;
}
.choice input {
  accent-color: var(--teal);
}
.choice .write {
  background: #fff0dc;
  color: #964a0c;
}
.command {
  display: block;
  overflow-wrap: anywhere;
  white-space: normal;
  background: #f1f5f6;
  padding: 10px;
  border-radius: 6px;
  user-select: all;
}
select {
  width: 100%;
  margin: 8px 0;
}
.actions {
  margin-top: 8px;
}
.actions input {
  flex: 1;
}
strong + button {
  margin-left: 10px;
}
input[type='number'] {
  width: 90px;
}
</style>
