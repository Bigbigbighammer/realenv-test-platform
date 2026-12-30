<script setup>
import { computed, onUnmounted, ref } from 'vue'
import { ChevronDown, ShieldCheck } from 'lucide-vue-next'
import { request } from './planning.js'

const props = defineProps({
  plan: { type: Object, required: true },
  project: { type: String, required: true },
})
const open = ref(false)
const busy = ref(false)
const error = ref('')
const environment = ref(null)
const routes = ref([])
const requests = ref(1)
const approvals = ref([])
const selected = ref('')
const approval = computed(() => approvals.value.find((a) => a.id === selected.value))
const run = ref(null)
const stopReason = ref('')
const active = computed(() => props.plan.status === 'ACTIVE')
const labels = {
  PENDING: '等待审核',
  APPROVED: '已批准',
  REJECTED: '已拒绝',
  EXPIRED: '已过期',
  RUNNING: '模拟中',
  ABORTED: '已中止',
  FAILED: '未完成',
  COMPLETED: '模拟完成',
}
const sequences = computed(() =>
  props.plan.cases
    .filter((c) => c.status === 'READY')
    .map((c) =>
      props.plan.strategy === 'A' ? c.routes : (c.steps || []).map((s) => s.method + ' ' + s.path),
    )
    .filter((steps) => steps.every((route) => environment.value?.actions[route])),
)
const options = computed(() => {
  if (!environment.value) return []
  const used = new Set(sequences.value.flat())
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
    if (!disposed && open.value && !error.value) {
      if (run.value?.status === 'RUNNING') timer = setTimeout(() => perform(checkRun), 700)
      else if (approval.value?.status === 'PENDING')
        timer = setTimeout(() => perform(refresh), 3000)
    }
  }
}

async function checkRun() {
  run.value = await request('runs/' + run.value.runId)
}
async function refresh() {
  const list = await resources('APPROVAL')
  approvals.value = list.filter((item) => item.snapshot.planId === props.plan.id)
  if (!approval.value && !selected.value) selected.value = approvals.value[0]?.id || ''
  run.value = null
  if (approval.value) {
    run.value = (await resources('RUN')).find((item) => item.approvalId === selected.value)
    if (run.value) await checkRun()
  }
}
async function load() {
  environment.value = (await resources('ENV'))[0]
  if (environment.value && !routes.value.length) {
    const readOnly = sequences.value.filter((steps) =>
      steps.every((route) => environment.value.actions[route] === 'READ'),
    )
    routes.value = [...new Set(readOnly.flat())]
    requests.value = environment.value.limit.maxRequests
  }
  await refresh()
}
function toggle() {
  open.value = !open.value
  if (open.value) perform(load)
  else clearTimeout(timer)
}
async function register() {
  await request('projects/' + props.project + '/environments', {
    name: '文件服务 · 本地模拟',
    kind: 'SIM',
    policy: { adapter: 'file-demo-v1' },
    secretRef: 'none',
  })
  await load()
}
async function apply() {
  const env = environment.value
  const now = Date.now()
  const created = await request('approvals', {
    planId: props.plan.id,
    envId: env.id,
    mode: 'VERIFY',
    scope: { ...env.identity, routes: routes.value },
    budget: { ...env.limit, maxRequests: requests.value },
    startsAt: new Date(now).toISOString(),
    expiresAt: new Date(now + 600000).toISOString(),
  })
  selected.value = created.id
  await refresh()
}
async function start() {
  run.value = await request(
    'runs',
    { planId: props.plan.id, approvalId: selected.value },
    { 'Idempotency-Key': selected.value },
  )
  await checkRun()
}
async function stop() {
  run.value = await request('runs/' + run.value.runId + '/stop', {
    reason: stopReason.value.trim(),
  })
  stopReason.value = ''
}
</script>

<template>
  <section class="simulation">
    <button class="toggle" :aria-expanded="open" @click="toggle">
      <ShieldCheck />
      执行预检
      <span>本地模拟</span>
      <ChevronDown :class="{ up: open }" />
    </button>
    <div v-if="open" class="body">
      <p>只记录模拟动作和预算，不发送网络请求。模拟完成不代表业务测试通过。</p>
      <p v-if="error" role="alert" class="error">{{ error }}</p>
      <div class="columns">
        <div v-if="active">
          <strong>申请范围</strong>
          <button v-if="!environment" :disabled="busy" @click="perform(register)">
            登记文件服务模拟环境
          </button>
          <form v-else-if="options.length" @submit.prevent="perform(apply)">
            <label v-for="[route, type] in options" :key="route" class="choice">
              <input type="checkbox" v-model="routes" :value="route" />
              <code>{{ route }}</code>
              <span :class="{ write: type === 'WRITE' }">
                {{ type === 'WRITE' ? '模拟写入' : '模拟只读' }}
              </span>
            </label>
            <p>仅选完整用例。预览依赖上传时，请同时勾选上传，或只申请下载。</p>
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
            <p>10 分钟内有效 · 每秒最多 1 次 · {{ environment.limit.maxBytes }} 字节</p>
            <button type="submit" :disabled="busy || !routes.length || run?.status === 'RUNNING'">
              提交模拟申请
            </button>
          </form>
          <p v-else>没有匹配文件服务模拟目录的有效动作。</p>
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
                {{ a.id.slice(0, 8) }} · {{ labels[a.status] }} ·
                {{ new Date(a.snapshot.startsAt).toLocaleString() }}
              </option>
            </select>
            <p>
              {{ approval.snapshot.scope.routes.join('、') }} · 上限
              {{ approval.snapshot.budget.maxRequests }} 次
            </p>
            <p>有效至 {{ new Date(approval.snapshot.expiresAt).toLocaleString() }}</p>
            <div v-if="run" aria-live="polite">
              <strong>{{ labels[run.status] }} · 已模拟 {{ run.usedCount }} 次</strong>
              <p v-if="run.reason">{{ run.reason }}</p>
            </div>
            <form v-if="run?.status === 'RUNNING'" @submit.prevent="perform(stop)" class="actions">
              <input
                aria-label="中止理由"
                v-model="stopReason"
                maxlength="500"
                placeholder="填写中止理由"
                required
              />
              <button :disabled="busy || !stopReason.trim()">中止模拟</button>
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
              启动模拟
            </button>
          </template>
        </div>
      </div>
    </div>
  </section>
</template>

<style scoped>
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
