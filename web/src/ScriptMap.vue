<script setup>
import { computed, ref, watch } from 'vue'
import { request } from './planning.js'
import { downloadText } from './phases.js'
const props = defineProps({ plan: Object, config: Object, mapping: Array })
const emit = defineEmits(['inspect'])
const codes = computed(() => new Map(props.plan.cases.map((c) => [c.id, c.code])))
const script = ref(null),
  error = ref(''),
  waiting = ref(false)
const rows = computed(() => props.mapping || script.value?.mapping || [])
const signature = computed(() => JSON.stringify([props.plan.id, props.plan.revision, props.config]))
watch(signature, () => {
  script.value = null
  error.value = ''
})
async function preview() {
  const key = signature.value
  waiting.value = true
  error.value = ''
  try {
    const data = await request('plans/' + props.plan.id + '/script', props.config)
    if (key === signature.value) script.value = data
  } catch (e) {
    if (key === signature.value) error.value = e.message
  } finally {
    waiting.value = false
  }
}
</script>
<template>
  <div class="map">
    <div class="actions" v-if="config">
      <button type="button" :disabled="waiting" @click="preview">
        {{ waiting ? '编译中…' : '预览 JMeter 脚本' }}
      </button>
      <button
        type="button"
        v-if="script"
        @click="downloadText(plan.id + '-' + config.mode + '.jmx', script.jmx)"
      >
        下载 JMX
      </button>
    </div>
    <p v-if="error" role="alert">{{ error }}</p>
    <details v-if="rows.length" :open="!!config">
      <summary>用例与 JMeter 采样器映射 · {{ rows.length }} 次请求</summary>
      <div class="scroll">
        <table>
          <thead>
            <tr>
              <th>阶段</th>
              <th>用例</th>
              <th>采样器</th>
              <th>请求</th>
              <th>预期 HTTP</th>
              <th>线程</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="r in rows" :key="r.label">
              <td>{{ r.phase }}</td>
              <td>
                <button type="button" @click="emit('inspect', r.caseId)">
                  {{ codes.get(r.caseId) }}
                </button>
              </td>
              <td>{{ r.label }}</td>
              <td>{{ r.route }}</td>
              <td>{{ r.http }}</td>
              <td>{{ r.thread }}</td>
            </tr>
          </tbody>
        </table>
      </div>
      <details v-if="script">
        <summary>查看 JMX 源码</summary>
        <pre>{{ script.jmx }}</pre>
      </details>
    </details>
  </div>
</template>
<style scoped>
.map {
  min-width: 0;
  margin: 10px 0;
}
.scroll,
pre {
  overflow: auto;
  max-height: 330px;
}
table {
  width: 100%;
  white-space: nowrap;
  font-size: 13px;
  border-collapse: collapse;
}
td,
th {
  padding: 7px;
  text-align: left;
  border-bottom: 1px solid var(--border);
}
.actions {
  flex-wrap: wrap;
}
button {
  font-size: 13px;
  padding: 6px 10px;
  color: var(--teal);
}
summary {
  margin: 12px 0;
}
p {
  color: #b64424;
}
</style>
