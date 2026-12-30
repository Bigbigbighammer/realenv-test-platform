<script setup>
import { computed, ref, onMounted } from 'vue'
import {
  Layers3,
  FolderOpen,
  ArrowRight,
  Plus,
  FileUp,
  GitBranch,
  Check,
  FileText,
  CheckCircle2,
  CircleDashed,
  AlertCircle,
  X,
  LoaderCircle,
  ChevronDown,
  FlaskConical,
  Search,
} from 'lucide-vue-next'
import { request, createPlan, downloadPlan, strategies } from './planning.js'
import StrategyPicker from './StrategyPicker.vue'
import CaseSteps from './CaseSteps.vue'
import SimulationPanel from './SimulationPanel.vue'
import prd from '../../samples/prd.md?raw'
import api from '../../samples/api.md?raw'
import model from '../../samples/model.md?raw'
import code from '../../samples/code.md?raw'

const names = { PRD: '产品需求', API: '接口契约', MODEL: '数据模型', CODE: '参考代码' }
const labels = {
  DRAFT: '草案',
  ACTIVE: '生效中',
  ARCHIVED: '已归档',
  READY: '已覆盖',
  PENDING: '待确认',
  DEFERRED: '已暂缓',
}
const projects = ref([]),
  project = ref(''),
  versions = ref([]),
  plan = ref(null)
const busy = ref(''),
  problem = ref(''),
  title = ref(''),
  dialog = ref(null),
  files = ref({})
const opened = ref(''),
  reason = ref(''),
  query = ref(''),
  filter = ref('ALL')
const current = computed(() => projects.value.find((p) => p.id === project.value))
const number = computed(() => versions.value.find((v) => v.id === plan.value?.id)?.version)
const covered = computed(() => plan.value?.matrix.filter((m) => m.covered).length || 0)
const pending = computed(() => plan.value?.issues.filter((i) => i.status === 'PENDING').length || 0)
const visible = computed(
  () =>
    plan.value?.cases.filter(
      (c) =>
        (filter.value === 'ALL' || filter.value === c.status) &&
        (c.code + c.title + (c.criterionTitle || '') + c.action + c.role)
          .toLowerCase()
          .includes(query.value.trim().toLowerCase()),
    ) || [],
)
const strategy = ref('A')
const reuse = ref(false)
const hints = ref([])
const entryIds = ref([])
const inputKinds = computed(() =>
  strategy.value === 'B' ? { PRD: names.PRD, API: names.API } : names,
)
const mode = computed(() => plan.value?.strategy || 'A')
async function run(message, fn) {
  if (busy.value) return
  busy.value = message
  problem.value = ''
  try {
    await fn()
  } catch (err) {
    problem.value = err.message
  } finally {
    busy.value = ''
  }
}
async function loadPlan(id) {
  const data = id ? await request('plans/' + id) : null
  plan.value = data
  opened.value = ''
  query.value = ''
  reason.value = ''
  filter.value = 'ALL'
}
async function selectProject(id, target) {
  project.value = id
  plan.value = null
  versions.value = []
  if (!id) return
  localStorage.setItem('realenv.project', id)
  versions.value = (await request('projects/' + id + '/resources?kind=PLAN')).items
  await loadPlan(target || versions.value[0]?.id)
}
onMounted(() =>
  run('读取项目', async () => {
    projects.value = (await request('projects')).items
    const last = localStorage.getItem('realenv.project')
    await selectProject(projects.value.find((p) => p.id === last)?.id || projects.value[0]?.id)
  }),
)
async function openImport(fresh, sameSource = false) {
  reuse.value = sameSource
  strategy.value = sameSource ? (mode.value === 'B' ? 'C' : 'B') : 'A'
  dialog.value.querySelector('form').reset()
  title.value = fresh ? '' : current.value?.name || ''
  files.value = {}
  problem.value = ''
  dialog.value.showModal()
  hints.value = []
  entryIds.value = []
  if (sameSource) {
    const id = project.value
    try {
      const result = await request('projects/' + id + '/knowledge')
      if (id === project.value && reuse.value) hints.value = result.items
    } catch (err) {
      problem.value = err.message
    }
  }
}
function startDemo() {
  strategy.value = 'A'
  reuse.value = false
  title.value = '文件服务示例'
  files.value = Object.fromEntries(
    Object.entries({ prd, api, model, code }).map(([key, text]) => [
      key.toUpperCase(),
      [new File([text], key + '.md', { type: 'text/markdown' })],
    ]),
  )
  submit()
}
async function uploadSources() {
  const name = title.value.trim()
  if (!name) throw Error('请填写项目名称')
  const data = new FormData(),
    manifest = []
  for (const [kind, label] of Object.entries(inputKinds.value)) {
    if (!files.value[kind]?.length) throw Error('请添加' + label)
    for (const file of files.value[kind]) {
      manifest.push({ kind, path: kind + '/' + file.name })
      data.append('files', file)
    }
  }
  data.append('manifest', JSON.stringify(manifest))
  let selected = projects.value.find((p) => p.name === name)
  if (!selected) {
    selected = await request('projects', { name })
    projects.value.unshift(selected)
  }
  await selectProject(selected.id)
  return (await request('projects/' + selected.id + '/sources', data)).versionId
}
function submit() {
  run('正在准备资料', async () => {
    const chosen = strategy.value
    const version = reuse.value ? plan.value.versionId : await uploadSources()
    dialog.value.close()
    busy.value =
      chosen + ' 组 · ' + (chosen === 'A' ? '核对验收条件' : '正在关联资料和生成用例，请勿重复提交')
    const id = await createPlan(
      project.value,
      version,
      chosen,
      reuse.value && chosen === 'C' ? entryIds.value : [],
    )
    await selectProject(project.value, id)
  })
}
function toggleCase(id) {
  opened.value = opened.value === id ? '' : id
  reason.value = ''
}
function publish() {
  run('正在发布', async () => {
    const id = plan.value.id
    await request('plans/' + id + '/publish', { revision: plan.value.revision })
    await selectProject(project.value, id)
  })
}
function resolveIssue(c, expected) {
  run('保存审阅意见', async () => {
    plan.value = await request('plans/' + plan.value.id + '/issues/' + c.id + '/resolve', {
      revision: plan.value.revision,
      decision: expected ? 'CONFIRM' : 'DEFER',
      ...(expected ? { expected: { text: expected }, sourceId: c.sourceId } : {}),
      reason: reason.value.trim(),
    })
    reason.value = ''
  })
}
</script>

<template>
  <header>
    <div class="brand">
      <span class="logo"><Layers3 /></span>
      RealEnv
    </div>
    <span class="subtitle">测试规划台</span>
    <span class="connection">
      <i></i>
      本地工作区
    </span>
  </header>
  <div class="shell">
    <aside>
      <div class="line">
        <strong>项目</strong>
        <button
          class="icon"
          aria-label="新建项目"
          title="新建项目"
          @click="openImport(true)"
          :disabled="!!busy"
        >
          <Plus />
        </button>
      </div>
      <select
        v-if="projects.length"
        :value="project"
        :disabled="!!busy"
        @change="run('载入项目', () => selectProject($event.target.value))"
        aria-label="切换项目"
      >
        <option v-for="p in projects" :key="p.id" :value="p.id">{{ p.name }}</option>
      </select>
      <div class="muted" v-else>暂无项目</div>
      <div class="section-title">
        <GitBranch />
        计划版本
      </div>
      <select
        class="mobile-versions"
        v-if="versions.length"
        aria-label="切换版本"
        :disabled="!!busy"
        :value="plan?.id"
        @change="run('切换计划', () => loadPlan($event.target.value))"
      >
        <option v-for="v in versions" :value="v.id" :key="v.id">
          {{ v.strategy }} v{{ v.version }} · {{ labels[v.status] }}
        </option>
      </select>
      <button
        class="version"
        v-for="v in versions"
        :key="v.id"
        :class="{ chosen: plan?.id === v.id }"
        :disabled="!!busy"
        @click="run('切换计划', () => loadPlan(v.id))"
      >
        <FileText />
        {{ v.strategy }} 组 · v{{ v.version }}
        <span class="tag" :class="v.status">{{ labels[v.status] }}</span>
      </button>
      <div class="muted" v-if="!versions.length">导入后可查看版本记录</div>
      <div class="foot">
        <FlaskConical />
        {{ mode }} 组 · {{ strategies[mode].title }}
      </div>
    </aside>
    <main>
      <div class="bar" v-if="busy">
        <LoaderCircle class="spin" />
        {{ busy }}
      </div>
      <div class="error" role="alert" v-if="problem">
        {{ problem }}
        <button class="icon" @click="problem = ''"><X /></button>
      </div>
      <section v-if="!plan && !busy" class="empty">
        <div class="eyebrow">REALENV　 /　 PLANNING</div>
        <h1>从项目资料生成测试计划</h1>
        <p>用规则或模型关联需求与接口，审阅每个场景的步骤和依据。</p>
        <div class="actions">
          <button class="primary" @click="openImport(false)">
            <FileUp />
            导入项目资料
          </button>
          <button @click="startDemo">
            试用文件服务示例
            <ArrowRight />
          </button>
        </div>
        <div class="example">
          <div class="line">
            <strong>示例流程</strong>
            <span class="muted">AC-07</span>
          </div>
          <div class="flow">
            <span>上传测试文件</span>
            <ArrowRight />
            <span>生成预览</span>
            <ArrowRight />
            <span>核对可见时间</span>
          </div>
          <p>示例含 3 条验收条件，其中 1 条超长文件名规则需要人工确认。</p>
        </div>
      </section>
      <template v-if="plan">
        <div class="crumb">
          <FolderOpen />
          {{ current?.name }}
          <span>/</span>
          总计划 v{{ number }}
          <span>/</span>
          {{ mode }} 组 · {{ plan.cases[0]?.model || '规则基线' }}
        </div>
        <div class="line heading">
          <h1>
            计划审阅
            <span class="tag" :class="plan.status">{{ labels[plan.status] }}</span>
          </h1>
          <div class="actions plan-actions">
            <button @click="downloadPlan(plan)">导出 JSON</button>
            <button @click="openImport(false, true)" :disabled="!!busy">同版重跑</button>
            <button @click="openImport(false)" :disabled="!!busy">
              <FileUp />
              导入新版
            </button>
            <button
              class="primary"
              v-if="plan.status === 'DRAFT'"
              @click="publish"
              :disabled="!!busy || pending > 0 || !covered"
            >
              <Check />
              发布计划
            </button>
          </div>
        </div>
        <div class="summary">
          <div>
            <span>验收条件</span>
            <b>{{ plan.matrix.length }}</b>
          </div>
          <div>
            <span>有效覆盖</span>
            <b>{{ covered }}</b>
          </div>
          <div>
            <span>待确认</span>
            <b class="orange">{{ pending }}</b>
          </div>
          <div class="ratio">
            <span>计划覆盖率</span>
            <b>{{ ((100 * covered) / plan.matrix.length).toFixed(1) }}%</b>
            <progress :value="covered" :max="plan.matrix.length" />
          </div>
        </div>
        <SimulationPanel
          v-if="plan.status !== 'DRAFT'"
          :key="plan.id"
          :plan="plan"
          :project="project"
        />
        <div class="line toolbar">
          <h2>测试用例（{{ plan.cases.length }}）</h2>
          <div class="actions">
            <label class="search">
              <Search />
              <input placeholder="搜索编号、角色或操作" v-model="query" />
            </label>
            <select v-model="filter" aria-label="覆盖状态">
              <option value="ALL">全部状态</option>
              <option value="READY">已覆盖</option>
              <option value="PENDING">待确认</option>
              <option value="DEFERRED">已暂缓</option>
            </select>
          </div>
        </div>
        <section class="matrix">
          <div class="grid cols">
            <span>编号</span>
            <span>场景与验收条件</span>
            <span>角色</span>
            <span>覆盖状态</span>
          </div>
          <article v-for="c in visible" :key="c.id">
            <button class="grid row" @click="toggleCase(c.id)" :aria-expanded="opened === c.id">
              <code>{{ c.code }}</code>
              <strong>
                {{ c.title }}
                <small v-if="c.criterionTitle" class="case-title">{{ c.criterionTitle }}</small>
              </strong>
              <span>{{ c.role || '未指定' }}</span>
              <span :class="c.status" class="tag">
                <CheckCircle2 v-if="c.status === 'READY'" />
                <AlertCircle v-else-if="c.status === 'PENDING'" />
                <CircleDashed v-else />
                {{ labels[c.status] }}
              </span>
              <ChevronDown class="down" />
            </button>
            <div class="detail" v-if="opened === c.id">
              <div>
                <small>操作</small>
                {{ c.action || '待补充' }}
              </div>
              <div>
                <small>预期</small>
                {{ c.expected || '待补充' }}
              </div>
              <div>
                <small>关联接口</small>
                <code v-for="r in c.routes" :key="r">{{ r }}</code>
                {{ c.risk === 'WRITE' ? '含写操作' : '副作用未核实' }}
              </div>
              <CaseSteps :item="c" />
              <form v-if="c.status === 'PENDING'" @submit.prevent="resolveIssue(c)">
                <strong>{{ c.issue }}</strong>
                · 补充原文后重新导入，或暂缓并排除此条。
                <div class="actions">
                  <input placeholder="填写复核理由" v-model="reason" maxlength="500" />
                  <button :disabled="!!busy || !reason.trim()">暂缓此项</button>
                  <button
                    v-for="choice in c.alternatives"
                    type="button"
                    :key="choice.text"
                    :disabled="!!busy || !reason.trim()"
                    @click="resolveIssue(c, choice.text)"
                  >
                    确认 {{ choice.text }}
                  </button>
                </div>
              </form>
              <p v-if="c.status === 'DEFERRED'">
                暂缓原因 · {{ plan.issues.find((i) => i.id === c.id)?.reason }}
              </p>
            </div>
          </article>
          <p v-if="!visible.length" class="zero">没有符合当前筛选条件的条目</p>
        </section>
        <p class="hint">
          {{
            pending ? '展开待确认项，处理后即可发布。' : '计划覆盖率仅统计有明确预期的有效条目。'
          }}
          本地规划不会向被测应用发送请求。
        </p>
      </template>
    </main>
  </div>
  <dialog ref="dialog">
    <form @submit.prevent="submit">
      <div class="line">
        <h2>{{ reuse ? '同一资料版本重新规划' : '导入项目资料' }}</h2>
        <button type="button" class="icon" @click="dialog.close()"><X /></button>
      </div>
      <StrategyPicker v-model="strategy" />
      <fieldset v-if="reuse && strategy === 'C' && hints.length">
        <legend>选用已审核经验（最多五条）</legend>
        <label v-for="hint in hints" :key="hint.id">
          <input
            type="checkbox"
            v-model="entryIds"
            :value="hint.id"
            :disabled="entryIds.length >= 5 && !entryIds.includes(hint.id)"
          />
          {{ hint.action }} · {{ hint.note }}
        </label>
      </fieldset>
      <p v-if="reuse">
        复用「{{ current.name }}」总计划 v{{ number }} 的原始资料。新草案不会覆盖现有计划。
      </p>
      <template v-else>
        <p>使用 UTF-8 Markdown，按「## AC-07 标题」组织。PRD 中分行写明角色、操作和预期。</p>
        <label>
          项目名称
          <input v-model="title" maxlength="160" required placeholder="同名项目将新增资料版本" />
        </label>
        <label class="upload" v-for="(label, kind) in inputKinds" :key="kind">
          {{ label }}
          <input
            type="file"
            multiple
            required
            @change="files[kind] = Array.from($event.target.files)"
          />
        </label>
      </template>
      <p class="error" v-if="problem">{{ problem }}</p>
      <button class="primary" :disabled="!!busy">
        {{ busy || (strategy === 'A' ? '生成测试计划' : '调用模型并生成') }}
        <ArrowRight />
      </button>
    </form>
  </dialog>
</template>
