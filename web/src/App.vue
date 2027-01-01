<script setup>
import ProjectDocuments from './ProjectDocuments.vue'
import SourcePicker from './SourcePicker.vue'
import ApiSources from './ApiSources.vue'
import { automaticChecks } from './verification.js'
import { prepareSource, textLimit, requiredSource } from './apiSources.js'
import { channels } from './evidence.js'
import StageBoard from './StageBoard.vue'
import EnvironmentSettings from './EnvironmentSettings.vue'
import { functionalGroups, executionReadiness, readinessLabels } from './localStages.js'
import { defaultStages, stageConfig, targetLabel } from './phases.js'
import WorkflowSteps from './WorkflowSteps.vue'
import RequirementsView from './RequirementsView.vue'
import { workflowStates } from './workflow.js'
import { moduleOf, changes } from './review.js'
import { computed, ref, onMounted, nextTick } from 'vue'
import {
  Layers3,
  FolderOpen,
  Monitor,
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
  Search,
} from 'lucide-vue-next'
import { request, createPlan, downloadPlan } from './planning.js'
import CaseSteps from './CaseSteps.vue'
import SimulationPanel from './SimulationPanel.vue'
import prd from '../../samples/prd.md?raw'
import api from '../../samples/api.md?raw'
import model from '../../samples/model.md?raw'
import code from '../../samples/code.md?raw'

const stage = ref(0)
const catalog = ref(null)
const settings = ref(false)
const environments = ref([])
const groups = ref([])
const selectedEnv = ref('')
const labs = computed(() => environments.value.filter((e) => e.adapter === 'jmeter-local-v1'))
const executionEnv = computed(
  () =>
    labs.value.find((e) => e.id === selectedEnv.value) ||
    labs.value.find((e) => e.defaultLab) ||
    labs.value[0],
)
async function refreshEnvironments() {
  const id = project.value
  const data = await request('projects/' + id + '/resources?kind=ENV')
  if (id === project.value) environments.value = data.items
}
function regroup(value) {
  groups.value = value
  try {
    localStorage.setItem('realenv.groups.' + plan.value.id, JSON.stringify(value))
  } catch {
    problem.value = '无法保存阶段分组，刷新后使用默认分组'
  }
}
function restoreGroups() {
  const id = plan.value.id
  try {
    const saved = JSON.parse(localStorage.getItem('realenv.groups.' + id) || '[]')
    groups.value = functionalGroups(catalog.value, saved)
  } catch {
    groups.value = functionalGroups(catalog.value)
    problem.value = '分组读取失败，已恢复默认分组'
  }
}
function startLocal(spec) {
  executionPanel.value.startLocal({
    ...spec,
    envRevision: executionEnv.value?.target?.revision ?? 0,
  })
}
const draftStages = ref(defaultStages())
const draftKey = (id) => 'realenv.load.' + id
const loadStages = computed({
  get: () => draftStages.value,
  set: (value) => {
    draftStages.value = value
    try {
      localStorage.setItem(draftKey(plan.value.id), JSON.stringify(value))
    } catch {
      problem.value = '浏览器无法保存负载参数，本次修改在刷新后将丢失。'
    }
  },
})
function restoreDraft(id) {
  draftStages.value = defaultStages()
  if (!id) return
  try {
    const raw = localStorage.getItem(draftKey(id))
    if (raw === null) return
    const saved = JSON.parse(raw)
    if (
      !Array.isArray(saved) ||
      saved.length < 1 ||
      saved.length > 4 ||
      saved.some(
        (s) =>
          !['targetRps', 'durationSeconds', 'concurrency'].every((k) => Number.isInteger(s[k])),
      )
    )
      throw Error()
    draftStages.value = saved
  } catch {
    problem.value = '无法读取本机负载草稿，已恢复默认阶段。'
  }
}
const rules = computed(() => automaticChecks(plan.value?.cases || []))
const apiFiles = ref([])
const omittedImages = ref(0)
function exportPlan() {
  const { cases, limits } = catalog.value
  const ids = cases.filter((c) => c.performance).map((c) => c.id)
  const load = ids.length ? stageConfig(loadStages.value, ids, {}, limits) : null
  downloadPlan({
    ...plan.value,
    supplementalChecks: rules.value,
    phases: { cases, groups: groups.value, loadDraft: load },
  })
}
const executionPanel = ref(null)
const execution = ref({})
const isNew = ref(false)
const stages = computed(() => workflowStates(plan.value, execution.value))
function inspect(id) {
  stage.value = 1
  filterCases('ALL')
  opened.value = id
  nextTick(() => document.getElementById('case-' + id)?.scrollIntoView({ block: 'center' }))
}
const roleFilter = ref('')
const moduleFilter = ref('')
const previous = ref(null)
const differences = computed(() => changes(plan.value?.cases || [], previous.value?.cases || []))
const omitted = computed(
  () => plan.value?.matrix.filter((row) => !row.covered).map((row) => row.criterion) || [],
)
const modelNotice =
  '生成时会将本版全部文档正文发送至已配置的大模型服务，可能产生费用。请勿上传敏感信息。'
const pendingSource = ref(null)
const fileCount = computed(() =>
  Object.values(files.value).reduce((total, items) => total + items.length, 0),
)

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
const readiness = computed(() =>
  plan.value && catalog.value ? executionReadiness(plan.value.cases, catalog.value) : null,
)
function showCases(key) {
  stage.value = 1
  filterCases(key)
  nextTick(() => document.getElementById('case-list')?.scrollIntoView({ block: 'start' }))
}
const visible = computed(
  () =>
    plan.value?.cases.filter(
      (c) =>
        (!roleFilter.value || roleFilter.value === c.role) &&
        (!moduleFilter.value || moduleFilter.value === moduleOf(c)) &&
        (filter.value === 'ALL' ||
          filter.value === c.status ||
          readiness.value?.byId.get(c.id) === filter.value ||
          (filter.value === 'MISSING' && omitted.value.includes(c.criterionCode || c.code))) &&
        (c.code + c.title + (c.criterionTitle || '') + c.action + c.role)
          .toLowerCase()
          .includes(query.value.trim().toLowerCase()),
    ) || [],
)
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
  omittedImages.value = 0
  settings.value = false
  const data = id ? await request('plans/' + id) : null
  const active = versions.value.find((v) => v.status === 'ACTIVE')
  previous.value = data?.status === 'DRAFT' && active ? await request('plans/' + active.id) : null
  catalog.value = data ? await request('plans/' + id + '/phases') : null
  restoreDraft(id)
  execution.value = {}
  stage.value = data ? 1 : 0
  plan.value = data
  apiFiles.value = []
  if (data) {
    restoreGroups()
    try {
      const names = JSON.parse(localStorage.getItem('realenv.apiFiles.' + data.versionId) || '[]')
      if (Array.isArray(names)) apiFiles.value = names.filter((name) => typeof name === 'string')
    } catch {
      problem.value = '无法读取本机文件清单，已按用例引用展示。'
    }
  }
  filterCases('ALL')
}
async function selectProject(id, target) {
  stage.value = 0
  execution.value = {}
  settings.value = false
  selectedEnv.value = ''
  environments.value = []
  project.value = id
  plan.value = null
  versions.value = []
  pendingSource.value = null
  omittedImages.value = 0
  if (!id) return
  await refreshEnvironments()
  localStorage.setItem('realenv.project', id)
  versions.value = (await request('projects/' + id + '/resources?kind=PLAN')).items
  if (!versions.value.length && !target) {
    const sources = await request('projects/' + id + '/resources?kind=SOURCE')
    pendingSource.value = sources.items.find((source) => source.status === 'READY')
  }
  await loadPlan(target || versions.value[0]?.id)
}
onMounted(() =>
  run('读取项目', async () => {
    projects.value = (await request('projects')).items
    const query = new URLSearchParams(location.search)
    const last = query.get('project') || localStorage.getItem('realenv.project')
    await selectProject(projects.value.find((p) => p.id === last)?.id || projects.value[0]?.id)
    if (query.get('project') === project.value) {
      if (query.get('view') === 'reports') stage.value = 3
      settings.value =
        query.get('view') === 'documents' ? 'documents' : query.get('view') === 'environments'
      history.replaceState(null, '', location.pathname)
    }
  }),
)
function openImport(fresh) {
  isNew.value = fresh || !current.value
  dialog.value.querySelector('form').reset()
  title.value = fresh ? '' : current.value?.name || ''
  files.value = {}
  problem.value = ''
  dialog.value.showModal()
}
function reviseDocuments(items) {
  openImport(false)
  const copies = {}
  for (const item of items) {
    const list = (copies[item.kind] ||= [])
    list.push(new File([item.content], item.path.split('/').pop(), { type: 'text/markdown' }))
  }
  files.value = copies
}
function startDemo() {
  isNew.value = false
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
  if (fileCount.value > 32) throw Error('四类资料合计最多 32 份，请先移除多余文件')
  let images = 0
  const data = new FormData(),
    manifest = []
  for (const [kind, label] of Object.entries(names)) {
    if (!files.value[kind]?.length) {
      if (requiredSource(kind)) throw Error('请添加' + label)
      continue
    }
    for (const file of files.value[kind]) {
      const source = await prepareSource(file, kind)
      images += source.images
      manifest.push({ kind, path: kind + '/' + file.name })
      data.append('files', source.file)
    }
  }
  data.append('manifest', JSON.stringify(manifest))
  let selected = projects.value.find((p) => p.name === name)
  if (selected && isNew.value) throw Error('已有同名项目，请更换名称或在原项目中导入新版')
  if (!selected) {
    selected = await request('projects', { name })
    isNew.value = false
    projects.value.unshift(selected)
  }
  await selectProject(selected.id)
  const { versionId } = await request('projects/' + selected.id + '/sources', data)
  try {
    localStorage.setItem(
      'realenv.apiFiles.' + versionId,
      JSON.stringify(files.value.API.map((f) => 'API/' + f.name)),
    )
  } catch {
    problem.value = '未能在本机保存文件清单，将按计划引用展示。'
  }
  return { versionId, images }
}
function submit(existingVersion) {
  run('正在准备资料', async () => {
    const { versionId, images } = existingVersion
      ? { versionId: existingVersion, images: 0 }
      : await uploadSources()
    dialog.value.close()
    if (!plan.value) pendingSource.value = { id: versionId }
    busy.value = '大模型正在分析全部文档、关联接口并生成测试计划，请勿重复提交'
    const id = await createPlan(project.value, versionId)
    await selectProject(project.value, id)
    omittedImages.value = images
  })
}
function filterCases(status) {
  moduleFilter.value = ''
  roleFilter.value = ''
  query.value = ''
  reason.value = ''
  opened.value = ''
  filter.value = status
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
    catalog.value = await request('plans/' + plan.value.id + '/phases')
    restoreGroups()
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
    <span class="subtitle">测试工作台</span>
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
          <span class="new-label">新建项目</span>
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
      <button
        v-if="project"
        class="env-nav"
        :class="{ chosen: settings === 'documents' }"
        @click="settings = settings === 'documents' ? false : 'documents'"
      >
        项目文档
      </button>
      <button
        v-if="project"
        class="env-nav"
        :class="{ chosen: settings === true }"
        @click="settings = settings !== true"
      >
        环境配置
      </button>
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
          v{{ v.version }} · {{ labels[v.status] }}
        </option>
      </select>
      <button
        class="version"
        v-for="v in versions"
        :key="v.id"
        :class="{ chosen: !settings && plan?.id === v.id }"
        :disabled="!!busy"
        @click="run('切换计划', () => loadPlan(v.id))"
      >
        <FileText />
        测试计划 v{{ v.version }}
        <span class="tag" :class="v.status">{{ labels[v.status] }}</span>
      </button>
      <div class="muted" v-if="!versions.length">导入后可查看版本记录</div>
      <div class="foot">
        <Monitor />
        大模型规划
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
      <div class="crumb">
        <FolderOpen />
        {{ current?.name || '项目工作区' }}
        <template v-if="plan && !settings">
          <span>/</span>
          总计划 v{{ number }}
        </template>
      </div>
      <ProjectDocuments
        v-if="settings === 'documents'"
        :key="project"
        :project="project"
        :names="names"
        :current="plan?.versionId"
        @revise="reviseDocuments"
        @close="settings = false"
      />
      <EnvironmentSettings
        v-if="settings === true"
        :project="project"
        :items="environments"
        @close="settings = false"
        @refresh="run('刷新环境', refreshEnvironments)"
      />
      <WorkflowSteps v-if="!settings" :states="stages" :selected="stage" @select="stage = $event" />
      <section v-if="!settings && !plan && !busy" class="empty">
        <h1>{{ ['解析需求', '生成测试计划', '执行测试', '测试报告'][stage] }}</h1>
        <p v-if="pendingSource">项目资料已上传。{{ modelNotice }}</p>
        <p v-else>
          {{
            [
              '上传产品需求和接口契约即可解析需求，可选传数据模型和参考代码。',
              '请先导入项目资料，解析需求后即可生成计划。',
              '生成计划后，可在本机隔离环境按阶段执行。',
              '完成隔离测试后，可查看用例结论和原始采样。',
            ][stage]
          }}
        </p>
        <div class="actions">
          <button v-if="pendingSource" class="primary" @click="submit(pendingSource.id)">
            用已上传资料生成计划
            <ArrowRight />
          </button>
          <button :class="{ primary: !pendingSource }" @click="openImport(!current)">
            <FileUp />
            {{ pendingSource ? '重新上传资料' : current ? '导入项目资料' : '新建项目' }}
          </button>
          <button @click="startDemo">
            试用文件服务示例
            <ArrowRight />
          </button>
        </div>
      </section>
      <template v-if="plan && !settings">
        <RequirementsView v-if="stage === 0" :files="apiFiles" :plan="plan" @inspect="inspect" />
        <template v-if="stage === 1">
          <div class="line heading">
            <h1>
              测试计划
              <span class="tag" :class="plan.status">{{ labels[plan.status] }}</span>
            </h1>
            <div class="actions plan-actions">
              <button @click="run('导出计划', exportPlan)">导出计划</button>
              <button
                @click="submit(plan.versionId)"
                :disabled="!!busy"
                title="使用大模型分析本版全部资料并生成新草案，保留当前计划"
              >
                重新生成计划
              </button>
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
          <p class="muted" v-if="plan.cases[0]?.model">
            生成模型 · {{ plan.cases[0].model }}　重新生成会再次提交本版全部资料。
          </p>
          <div class="summary">
            <div>
              <button class="stat" :aria-pressed="filter === 'ALL'" @click="filterCases('ALL')">
                <span>验收条件</span>
                <b>{{ plan.matrix.length }}</b>
              </button>
            </div>
            <div>
              <button class="stat" :aria-pressed="filter === 'READY'" @click="filterCases('READY')">
                <span>有效覆盖</span>
                <b>{{ covered }}</b>
              </button>
            </div>
            <div>
              <button
                class="stat"
                :aria-pressed="filter === 'PENDING'"
                @click="filterCases('PENDING')"
              >
                <span>待确认</span>
                <b class="orange">{{ pending }}</b>
              </button>
            </div>
            <div class="ratio">
              <span>计划覆盖率</span>
              <b>{{ ((100 * covered) / plan.matrix.length).toFixed(1) }}%</b>
              <progress :value="covered" :max="plan.matrix.length" />
            </div>
          </div>
          <p v-if="omittedImages" class="muted" role="status">
            已在本机移除 {{ omittedImages }} 处内嵌图片数据，保留图片说明。图片内容不参与需求解析。
          </p>
          <ApiSources :plan="plan" :files="apiFiles" @inspect="inspect" />
          <StageBoard
            v-if="groups.length"
            planning
            :environment="executionEnv"
            :model-value="groups"
            @update:model-value="regroup"
            :plan="plan"
            :catalog="catalog"
            :rules="rules"
            v-model:levels="loadStages"
            :execution="execution"
            @inspect="inspect"
          />
          <details v-if="plan.status === 'DRAFT'" class="review-summary">
            <summary>
              发布前核对 · {{ differences.length }} 项变更 · {{ omitted.length }} 条未覆盖
            </summary>
            <p>
              写入或风险未核实的用例　{{
                plan.cases
                  .filter((c) => c.status === 'READY' && c.risk !== 'READ')
                  .map((c) => c.code)
                  .join('、') || '无'
              }}
            </p>
            <p>遗漏条款　{{ omitted.join('、') || '无' }}</p>
            <p>
              {{ previous ? '与生效版对比' : '首次发布' }}　{{ differences.join('、') || '无变化' }}
            </p>
          </details>
          <section v-if="readiness" id="case-list" class="readiness" aria-label="用例执行方式">
            <button
              v-for="(label, key) in readinessLabels"
              :key="key"
              :disabled="!readiness.counts[key]"
              :aria-pressed="filter === key"
              @click="showCases(filter === key ? 'ALL' : key)"
            >
              {{ label }} · {{ readiness.counts[key] }}
            </button>
            <p v-if="readiness.counts.adapter">
              部分接口路径暂不支持自动编译，请核对契约中的路径格式。
            </p>
          </section>
          <div class="line toolbar">
            <h2>
              测试用例
              <span class="count">
                {{ visible.length }}
                <template v-if="visible.length !== plan.cases.length">
                  / {{ plan.cases.length }}
                </template>
              </span>
            </h2>
            <div class="actions filters">
              <label class="search">
                <Search />
                <input placeholder="搜索编号、角色或操作" v-model="query" />
              </label>
              <select v-model="filter" aria-label="覆盖状态">
                <option value="ALL">全部状态</option>
                <option value="READY">已覆盖</option>
                <option value="PENDING">待确认</option>
                <option value="MISSING">遗漏</option>
                <option value="DEFERRED">已暂缓</option>
                <option v-for="(label, key) in readinessLabels" :key="key" :value="key">
                  {{ label }}
                </option>
              </select>
              <select aria-label="按模块筛选" v-model="moduleFilter">
                <option value="">全部模块</option>
                <option v-for="m in new Set(plan.cases.map(moduleOf))" :key="m">{{ m }}</option>
              </select>
              <select aria-label="按角色筛选" v-model="roleFilter">
                <option value="">全部角色</option>
                <option
                  v-for="r in new Set(plan.cases.map((c) => c.role).filter(Boolean))"
                  :key="r"
                >
                  {{ r }}
                </option>
              </select>
            </div>
          </div>
          <section class="matrix">
            <div class="grid cols">
              <span>编号</span>
              <span>测试场景 / 角色</span>
              <span>预期结果</span>
              <span>覆盖状态</span>
            </div>
            <article v-for="c in visible" :key="c.id" :id="'case-' + c.id">
              <button class="grid row" @click="toggleCase(c.id)" :aria-expanded="opened === c.id">
                <code>{{ c.code }}</code>
                <strong>
                  {{ c.title }}
                  <small class="case-title">
                    {{ c.role || '角色待定' }} ·
                    {{
                      c.steps?.length
                        ? c.steps.length + ' 个请求'
                        : c.reviewSteps?.length
                          ? c.reviewSteps.length + ' 步手工核验'
                          : c.routes.length + ' 个关联接口'
                    }}
                    <span v-if="c.risk === 'WRITE'">· 含写入</span>
                  </small>
                </strong>
                <span class="expectation" :class="{ orange: c.status === 'PENDING' }">
                  {{ c.expected || c.issue || '暂未明确' }}
                  <small v-if="c.status === 'PENDING' && c.expected">{{ c.issue }}</small>
                </span>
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
                <div v-for="(text, key) in rules[c.id]" :key="key">
                  <small>{{ channels[key] }} · 自动识别 · 执行时核验</small>
                  {{ text }}
                </div>
                <div>
                  <small>执行顺序</small>
                  <ol class="route-list">
                    <li
                      v-for="(route, i) in c.steps?.length
                        ? c.steps.map((s) => s.method + ' ' + s.path)
                        : c.routes"
                      :key="i"
                    >
                      <code>{{ route }}</code>
                    </li>
                  </ol>
                  <span v-if="!c.routes.length">尚未匹配接口</span>
                </div>
                <div v-if="!c.steps?.length && c.assertion">
                  断言　{{ c.assertion.metric }} {{ c.assertion.operator }} {{ c.assertion.value }}
                </div>
                <p v-if="c.reviewReason">复核依据　{{ c.reviewReason }}</p>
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
            发布计划不授予执行权限，也不会向被测应用发送请求。
          </p>
        </template>
        <template v-if="stage >= 2">
          <div class="line heading">
            <h1>{{ stage === 2 ? '执行测试' : '测试报告' }}</h1>
            <button @click="stage = 1">查看测试计划</button>
          </div>
          <div class="environment-choice" v-if="stage === 2">
            <label>
              执行环境
              <select
                aria-label="执行环境"
                :disabled="execution.status === 'RUNNING' || execution.busy"
                :value="executionEnv?.id"
                @change="selectedEnv = $event.target.value"
              >
                <option v-if="!labs.length">内置隔离样例 · 自动创建</option>
                <option v-for="item in labs" :key="item.id" :value="item.id">
                  {{ item.name }}{{ item.defaultLab ? ' · 默认' : '' }}
                </option>
              </select>
            </label>
            <small>{{ targetLabel(executionEnv?.target) }}</small>
            <button @click="settings = true">管理环境</button>
            <small v-if="catalog?.cases.some((c) => c.business && c.functional)">
              业务请求将发送到所选环境，写入不会自动回滚。仅使用隔离测试数据。
            </small>
          </div>
          <StageBoard
            v-if="stage === 2 && catalog && plan.status !== 'ARCHIVED' && groups.length"
            :model-value="groups"
            :environment="executionEnv"
            :rules="rules"
            :plan="plan"
            :catalog="catalog"
            :levels="loadStages"
            :execution="execution"
            @start="startLocal"
            @report="executionPanel.showStage($event)"
            @inspect="inspect"
          />
          <section v-if="!groups.length && stage === 2 && readiness" class="readiness">
            <p>暂无可执行阶段，请检查接口映射及待确认项。</p>
            <template v-for="(label, key) in readinessLabels" :key="key">
              <button v-if="readiness.counts[key]" @click="showCases(key)">
                查看{{ label }} · {{ readiness.counts[key] }}
              </button>
            </template>
          </section>
        </template>
      </template>
      <SimulationPanel
        v-if="plan && catalog"
        :environments="environments"
        :rules="rules"
        :execution-env="executionEnv"
        :groups="groups"
        @registered="run('刷新环境', refreshEnvironments)"
        @settings="settings = true"
        ref="executionPanel"
        :catalog="catalog"
        v-model:stages="loadStages"
        v-show="!settings && stage >= 2"
        :key="plan.id + plan.revision"
        :plan="plan"
        :project="project"
        :stage="stage"
        @progress="execution = $event"
        @report="stage = 3"
        @execute="stage = 2"
        @inspect="inspect"
      />
    </main>
  </div>
  <dialog ref="dialog">
    <form @submit.prevent="submit()">
      <div class="line">
        <h2>{{ isNew ? '新建项目' : '导入新版' }}</h2>
        <button type="button" class="icon" :disabled="!!busy" @click="dialog.close()"><X /></button>
      </div>
      <p>
        产品需求和接口契约必填。数据模型和参考代码可分别选填。每类支持多份 UTF-8 Markdown 文件。
      </p>
      <label>
        项目名称
        <input
          v-model="title"
          maxlength="160"
          required
          placeholder="请输入项目名称"
          :readonly="!isNew"
        />
      </label>
      <SourcePicker
        v-for="(label, kind) in names"
        :key="kind"
        :label="label"
        :disabled="!!busy"
        :kind="kind"
        v-model="files[kind]"
        @update:model-value="problem = ''"
      />
      <p>{{ modelNotice }}</p>
      <p>共 {{ fileCount }} / 32 份 · 每份正文最多 {{ textLimit }} 字节，不含 PRD 内嵌图片</p>
      <p class="error" v-if="problem">{{ problem }}</p>
      <button class="primary" :disabled="!!busy">
        {{ busy || (isNew ? '创建项目并生成测试计划' : '导入并生成测试计划') }}
        <ArrowRight />
      </button>
    </form>
  </dialog>
</template>

<style scoped>
.review-summary {
  padding: 14px 18px;
  margin: 16px 0;
  background: #f5f8fc;
  border: 1px solid #dae3ee;
  border-radius: 10px;
  font-size: 14px;
  overflow-wrap: anywhere;
}
.review-summary summary {
  cursor: pointer;
  font-weight: 600;
}
</style>

<style scoped>
.environment-choice {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 12px;
  padding: 14px;
  background: white;
  border: 1px solid var(--border);
  border-radius: 12px;
}
.environment-choice label {
  font-size: 14px;
  max-width: 100%;
}
.environment-choice select {
  margin-left: 8px;
  max-width: 70%;
}
.environment-choice small {
  color: var(--muted);
  overflow-wrap: anywhere;
}
.environment-choice button {
  margin-left: auto;
}
.env-nav {
  justify-content: flex-start;
  font-size: 13px;
  grid-column: 1/-1;
}
.readiness {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-block: 16px;
  scroll-margin-top: 80px;
}
.readiness button[aria-pressed='true'] {
  color: white;
  background: #087969;
}
.readiness p {
  flex-basis: 100%;
  margin: 0;
  font-size: 13px;
  color: #52677a;
}
</style>
