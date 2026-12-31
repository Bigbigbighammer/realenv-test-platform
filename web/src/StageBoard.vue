<script setup>
import { channels } from './evidence.js'
import { computed, ref } from 'vue'
import { stageList, stageSpec } from './localStages.js'
import { modes, requestCount } from './phases.js'
import ScriptMap from './ScriptMap.vue'
const props = defineProps({
  plan: Object,
  catalog: Object,
  levels: Array,
  execution: Object,
  environment: Object,
  planning: Boolean,
  rules: Object,
})
const groups = defineModel({ required: true })
const emit = defineEmits(['start', 'report', 'inspect'])
const preview = ref(-1)
const cases = computed(() => new Map(props.plan.cases.map((c) => [c.id, c])))
const rows = computed(() =>
  stageList(props.catalog, groups.value).map((item, index) => {
    const run = props.execution.batches?.[index]
    const row = { ...item, index, run }
    try {
      return {
        ...row,
        spec: {
          ...stageSpec(props.plan, props.catalog, groups.value, props.levels, index),
          envId: props.environment?.id,
        },
      }
    } catch (e) {
      return { ...row, error: e.message }
    }
  }),
)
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
    <p v-if="planning">每组独立生成阶段报告。待确认项不参与测试。</p>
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
          <small v-if="!planning && r.ids.some((id) => rules[id])" class="orange">
            补充核验未接入 ·
            {{
              Object.entries(channels)
                .filter(([key]) => r.ids.some((id) => rules[id]?.[key]))
                .map(([, name]) => name)
                .join('、')
            }}。缺少证据时无法判定通过。
          </small>
          <small v-if="r.error" class="error">{{ r.error }}</small>
        </div>
        <button v-if="r.spec" @click="preview = preview === r.index ? -1 : r.index">脚本</button>
        <span v-if="!planning && r.run?.status === 'RUNNING'">
          执行中 · {{ r.run.usedCount }} 次
        </span>
        <template v-else-if="!planning">
          <button v-if="r.run" @click="emit('report', r.run.runId)">
            {{ r.run.status === 'COMPLETED' ? '阶段报告' : '未完成 · 报告' }}
          </button>
          <button
            :class="{ primary: r === next }"
            :disabled="locked || !r.spec"
            @click="emit('start', r.spec)"
          >
            {{ r.run ? '重跑' : '执行第 ' + (r.index + 1) + ' 阶段' }}
          </button>
        </template>
      </div>
      <ScriptMap
        v-if="preview === r.index && r.spec"
        :plan="plan"
        :config="r.spec"
        @inspect="emit('inspect', $event)"
      />
    </template>
  </section>
</template>
<style scoped>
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
