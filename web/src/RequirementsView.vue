<script setup>
import ApiSources from './ApiSources.vue'
import { computed } from 'vue'
import { ArrowRight, FileText } from 'lucide-vue-next'
const props = defineProps({ plan: Object, files: Array })
defineEmits(['inspect'])
const requirements = computed(() => {
  const cases = new Map(props.plan.cases.map((c) => [c.id, c]))
  return props.plan.matrix.map((row) => {
    const related = (row.caseIds || [row.caseId]).map((id) => cases.get(id)).filter(Boolean)
    const item = related.find((c) => c.status === 'READY') || related[0]
    return { code: row.criterion, item, source: item.refs.find((r) => r.kind === 'PRD') }
  })
})
</script>
<template>
  <div class="line heading">
    <h1>解析需求</h1>
    <span class="muted">共 {{ requirements.length }} 条验收条件</span>
  </div>
  <ApiSources :plan="plan" :files="files" @inspect="$emit('inspect', $event)" />
  <section class="matrix">
    <article v-for="{ code, item, source } in requirements" :key="code">
      <div class="line">
        <strong>
          <code>{{ code }}</code>
          {{ item.criterionTitle || item.title }}
        </strong>
        <button @click="$emit('inspect', item.id)">
          查看用例
          <ArrowRight />
        </button>
      </div>
      <p>{{ item.role || '角色待确认' }} · {{ item.action || '操作待补充' }}</p>
      <div>预期结果　{{ item.expected || '待确认' }}</div>
      <p v-if="item.issue" class="orange">{{ item.issue }}</p>
      <details v-if="source">
        <summary>
          <FileText />
          {{ source.file }} · 第 {{ source.line }} 行
        </summary>
        <pre>{{ source.lines.join('\n') }}</pre>
      </details>
    </article>
  </section>
</template>
<style scoped>
article {
  padding: 18px 24px;
  overflow-wrap: anywhere;
}
article + article {
  border-top: 1px solid var(--border);
}
button {
  padding: 6px 9px;
  color: var(--teal);
  flex-shrink: 0;
}
summary {
  display: flex;
  align-items: center;
  gap: 6px;
  margin: 12px 0 0;
  font-size: 13px;
  color: var(--muted);
}
p {
  margin: 8px 0;
}
@media (max-width: 650px) {
  article {
    padding: 12px;
  }
  .line {
    flex-wrap: wrap;
  }
}
</style>
