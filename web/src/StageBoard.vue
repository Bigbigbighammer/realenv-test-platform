<script setup>
import StageEditor from './StageEditor.vue'
import { verificationTarget } from './verification.js'
import { channels } from './evidence.js'
import { computed, ref } from 'vue'
import { stageList, stageSpec } from './localStages.js'
import { modes, requestCount } from './phases.js'
import ScriptMap from './ScriptMap.vue'
const props = defineProps({
  plan: Object,
  catalog: Object,
  execution: Object,
  environment: Object,
  planning: Boolean,
  rules: Object,
})
const levels = defineModel('levels', { required: true })
const groups = defineModel({ required: true })
const emit = defineEmits(['start', 'report', 'inspect'])
const preview = ref(-1)
const cases = computed(() => new Map(props.plan.cases.map((c) => [c.id, c])))
const rows = computed(() =>
  stageList(props.catalog, groups.value).map((item, index) => {
    const run = props.execution.batches?.[index]
    const row = { ...item, index, run }
    const business = props.catalog.cases.some((c) => c.business && item.ids.includes(c.id))
    row.needsTarget = business && !['http', 'https'].includes(props.environment?.target?.protocol)
    try {
      return {
        ...row,
        spec: {
          ...stageSpec(props.plan, props.catalog, groups.value, levels.value, index),
          envId: props.environment?.id,
        },
      }
    } catch (e) {
      return { ...row, error: e.message }
    }
  }),
)
const allFunctional = computed(() => ({
  mode: 'VERIFY',
  envId: props.environment?.id,
  stage: { revision: props.plan.revision, groups: [groups.value.flat()], index: 0 },
}))
const next = computed(() => rows.value.find((r) => r.run?.status !== 'COMPLETED'))
const locked = computed(() => props.execution.busy || props.execution.status === 'RUNNING')
function move(id, index) {
  const updated = groups.value.map((ids) => ids.filter((x) => x !== id))
  if (!updated[index]) updated.push([])
  updated[index].push(id)
  groups.value = updated.filter((ids) => ids.length)
  preview.value = -1
}
</script>
<template>
  <section class="board" v-if="rows.length">
    <div class="line">
      <strong v-if="planning">阶段安排 · 共 {{ rows.length }} 个阶段</strong>
      <strong v-else>
        分阶段执行 · {{ rows.filter((r) => r.run?.status === 'COMPLETED').length }} /
        {{ rows.length }}
      </strong>
    </div>
    <p v-if="!planning && plan.strategy === 'C'">
      采样完成后，模型会根据汇总指标与断言计数生成复测建议。原始请求和日志不会发送。
    </p>
    <p v-if="planning">
      每个阶段单独出报告。平台根据验收要求自动选择核验方式，待确认项不参与测试。
    </p>
    <details v-if="planning && groups.flat().length > 1">
      <summary>调整功能用例分组</summary>
      <label v-for="id in groups.flat()" :key="id" class="line">
        {{ cases.get(id)?.code }} · {{ cases.get(id)?.title }}
        <select
          :value="groups.findIndex((g) => g.includes(id))"
          :disabled="locked"
          @change="move(id, Number($event.target.value))"
        >
          <option v-for="(_, i) in groups" :key="i" :value="i">阶段 {{ i + 1 }}</option>
          <option v-if="groups.find((g) => g.includes(id)).length > 1" :value="groups.length">
            新建阶段
          </option>
        </select>
      </label>
      <p>分组变更后单独汇总。历史批次仍可在测试报告中查看。</p>
    </details>
    <template v-for="r in rows" :key="r.index">
      <div class="row">
        <b>{{ r.index + 1 }}</b>
        <div class="info">
          <strong>
            {{ modes[r.mode] }} ·
            {{ r.ids.length === 1 ? cases.get(r.ids[0])?.title : r.ids.length + ' 条用例' }}
          </strong>
          <small>
            {{ r.ids.map((id) => cases.get(id)?.code).join('、') }} ·
            {{
              r.mode === 'LOAD'
                ? requestCount(levels) + ' 次采样'
                : r.ids.reduce(
                    (n, id) => n + catalog.cases.find((c) => c.id === id).steps.length,
                    0,
                  ) + ' 个请求'
            }}
          </small>
          <small v-if="r.mode === 'LOAD'">统计响应时间、吞吐量与错误率，仅采样单步只读请求。</small>
          <template v-else v-for="id in r.ids" :key="id">
            <small v-if="planning">
              {{ r.ids.length > 1 ? cases.get(id).code + ' · ' : ''
              }}{{ verificationTarget(cases.get(id)) }}
            </small>
            <small v-for="(expected, key) in rules[id]" :key="key">
              {{ r.ids.length > 1 ? cases.get(id).code + ' · ' : '' }}
              {{ channels[key] }} · {{ expected }}
            </small>
          </template>
          <small class="unavailable" v-if="r.mode === 'VERIFY' && r.ids.some((id) => rules[id])">
            执行时按用例采集补充证据。未接入或证据不足时不会判定通过。
          </small>
          <small v-if="!planning && r.needsTarget" class="error">
            请选择已授权的 HTTP 或 HTTPS 测试环境。
          </small>
          <small v-if="r.error" class="error">{{ r.error }}</small>
        </div>
        <button v-if="r.spec" @click="preview = preview === r.index ? -1 : r.index">
          {{ preview === r.index ? '收起脚本' : planning ? '查看 JMeter 脚本' : '脚本' }}
        </button>
        <span v-if="!planning && r.run?.status === 'RUNNING'">
          执行中 · {{ r.run.usedCount }} 次
        </span>
        <template v-else-if="!planning">
          <button v-if="r.run" @click="emit('report', r.run.runId)">
            {{ r.run.status === 'COMPLETED' ? '阶段报告' : '未完成 · 报告' }}
          </button>
          <button
            :class="{ primary: r === next }"
            :disabled="locked || !r.spec || r.needsTarget"
            @click="emit('start', r.spec)"
          >
            {{ r.run ? '重跑' : '执行第 ' + (r.index + 1) + ' 阶段' }}
          </button>
        </template>
      </div>
      <details v-if="planning && r.mode === 'LOAD'" class="load-plan">
        <summary>
          调整性能参数 · {{ levels.length }} 段负载 · {{ requestCount(levels) }} 次请求
        </summary>
        <StageEditor v-model="levels" :limits="catalog.limits" />
      </details>
      <ScriptMap
        v-if="preview === r.index && r.spec"
        :plan="plan"
        :config="r.spec"
        @inspect="emit('inspect', $event)"
      />
    </template>
    <details v-if="planning && groups.length > 1" class="combined">
      <summary>预览全部功能用例的合并脚本</summary>
      <ScriptMap :plan="plan" :config="allFunctional" @inspect="emit('inspect', $event)" />
    </details>
  </section>
</template>
<style scoped>
.unavailable {
  color: #a45013;
}
.load-plan {
  margin: 6px 0 6px 37px;
}
.load-plan summary {
  color: var(--teal);
}
.combined {
  border-top: 1px solid var(--border);
  padding-top: 12px;
  margin-top: 12px;
}
.board {
  background: white;
  border: 1px solid var(--border);
  border-radius: 12px;
  padding: 16px 20px;
  margin: 16px 0;
  font-size: 14px;
}
.row,
.line {
  display: flex;
  align-items: center;
  gap: 9px;
  flex-wrap: wrap;
}
.row {
  border-top: 1px solid var(--border);
  padding: 12px 0 4px;
  margin-top: 10px;
}
.row b {
  border-radius: 50%;
  background: #e2f5f0;
  color: var(--teal);
  width: 28px;
  height: 28px;
  display: grid;
  place-items: center;
}
.info {
  flex: 1;
  min-width: 115px;
  overflow-wrap: anywhere;
}
small {
  display: block;
  margin-top: 4px;
}
p,
small,
summary {
  font-size: 13px;
  color: var(--muted);
}
button,
select {
  font-size: 13px;
  padding: 7px 10px;
}
label {
  margin-top: 8px;
}
</style>
