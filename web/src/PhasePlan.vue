<script setup>
import { computed, ref } from 'vue'
import { ListChecks, Activity, ArrowRight } from 'lucide-vue-next'
import { casesFor, modes, requestCount, stageConfig } from './phases.js'
import ScriptMap from './ScriptMap.vue'
import StageEditor from './StageEditor.vue'
const props = defineProps({ plan: Object, catalog: Object })
const stages = defineModel('stages', { required: true })
const emit = defineEmits(['execute', 'inspect'])
const mode = ref('VERIFY')
const entries = computed(() => casesFor(props.catalog, mode.value))
const details = computed(() => new Map(props.plan.cases.map((c) => [c.id, c])))
const preview = computed(() => {
  const items = entries.value
  if (!items.length) return {}
  const spec = { mode: mode.value, routes: [...new Set(items.flatMap((c) => c.steps))] }
  try {
    if (mode.value === 'LOAD')
      spec.load = stageConfig(
        stages.value,
        items.map((c) => c.id),
        {},
        props.catalog.limits,
      )
    return { spec }
  } catch (e) {
    return { error: e.message }
  }
})
</script>
<template>
  <section class="phase-plan">
    <div class="phase-cards">
      <button
        v-for="(label, key) in modes"
        :key="key"
        :aria-pressed="mode === key"
        @click="mode = key"
      >
        <component :is="key === 'VERIFY' ? ListChecks : Activity" />
        <span>
          <b>{{ key === 'VERIFY' ? '01' : '02' }}　{{ label }}</b>
          <small>
            {{
              key === 'VERIFY'
                ? '核验业务流程、接口与页面断言'
                : '分级采样 · 响应时间、吞吐量与错误率'
            }}
          </small>
        </span>
        <strong>{{ casesFor(catalog, key).length }} 条</strong>
      </button>
    </div>
    <template v-if="entries.length">
      <div class="scope">
        <span>{{ mode === 'VERIFY' ? '功能范围' : '只读场景' }}</span>
        <button
          type="button"
          v-for="entry in entries"
          :key="entry.id"
          :title="details.get(entry.id)?.title"
          @click="emit('inspect', entry.id)"
        >
          {{ details.get(entry.id)?.code }}
        </button>
      </div>
      <details v-if="mode === 'LOAD'">
        <summary>
          负载方案 · {{ stages.length }} 阶段 · {{ requestCount(stages) }} 次请求 · 调整参数
        </summary>
        <StageEditor v-model="stages" :limits="catalog.limits" />
      </details>
      <div class="line">
        <span>
          {{
            mode === 'VERIFY'
              ? '此处预览全部功能用例，按阶段执行请使用上方分组。'
              : '仅单步只读用例，预览按等权分配。'
          }}脚本仅供本机隔离环境使用。
        </span>
        <button
          class="primary"
          v-if="plan.status === 'ACTIVE'"
          :disabled="!preview.spec"
          @click="emit('execute', mode)"
        >
          申请{{ modes[mode] }}
          <ArrowRight />
        </button>
      </div>
      <p v-if="preview.error" class="orange">{{ preview.error }}</p>
      <ScriptMap
        v-if="preview.spec"
        :plan="plan"
        :config="preview.spec"
        @inspect="emit('inspect', $event)"
      />
    </template>
    <p v-else>
      {{
        mode === 'LOAD'
          ? '无可独立执行的只读接口，本阶段不适用。'
          : '当前没有可映射到本机 JMeter 目录的完整用例。'
      }}
    </p>
  </section>
</template>
<style scoped>
.phase-plan {
  background: #fff;
  border: 1px solid var(--border);
  border-radius: 12px;
  margin: 16px 0;
  padding: 16px 18px 6px;
}
.phase-cards {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}
.phase-cards button {
  justify-content: flex-start;
  text-align: left;
  gap: 12px;
  padding: 13px;
}
.phase-cards button[aria-pressed='true'] {
  border-color: var(--teal);
  color: var(--teal);
  background: #effaf6;
}
.phase-cards svg {
  width: 22px;
  height: 22px;
}
strong {
  margin-left: auto;
  white-space: nowrap;
}
small {
  display: block;
  color: var(--muted);
  font-size: 12px;
  margin-top: 3px;
}
.scope,
.line {
  display: flex;
  gap: 7px;
  align-items: center;
  flex-wrap: wrap;
  color: var(--muted);
  font-size: 13px;
  margin: 12px 0;
}
.scope button {
  padding: 2px 6px;
  color: var(--teal);
  font:
    12px Consolas,
    monospace;
}
summary {
  font-size: 13px;
}
@media (max-width: 760px) {
  .phase-cards {
    grid-template-columns: 1fr;
  }
  .phase-plan {
    padding: 12px;
  }
  .phase-cards button {
    padding: 10px;
  }
}
</style>
