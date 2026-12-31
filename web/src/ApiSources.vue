<script setup>
import { computed } from 'vue'
import { apiSources } from './apiSources.js'
const props = defineProps({ plan: Object, files: Array })
const emit = defineEmits(['inspect'])
const docs = computed(() => apiSources(props.plan.cases, props.files))
</script>
<template>
  <details class="sources" v-if="docs.length" :open="docs.length > 1">
    <summary>接口文档 · {{ docs.length }} 份{{ files.length ? '' : '（按用例引用统计）' }}</summary>
    <p>按原文定位到关联用例。相同请求可能被多个场景复用，需结合上下文核对。</p>
    <details v-for="doc in docs" :key="doc.file">
      <summary>
        {{ doc.file }}　{{ doc.entries.length }} 处引用
        <span v-if="doc.shared.length">· {{ doc.shared.length }} 个跨文档同名接口</span>
      </summary>
      <p v-if="!doc.entries.length">本版用例未引用此文件。</p>
      <div v-for="entry in doc.entries" :key="entry.ref.line">
        <small>第 {{ entry.ref.line }} 行 · {{ entry.ref.title }}</small>
        <code
          v-for="route in entry.routes"
          :key="route"
          :class="{ shared: doc.shared.includes(route) }"
        >
          {{ route }}
        </code>
        <button v-for="item in entry.cases" :key="item.id" @click="emit('inspect', item.id)">
          {{ item.code }} · {{ item.title }} {{ item.issue || '' }}
        </button>
      </div>
    </details>
  </details>
</template>
<style scoped>
.sources {
  padding: 14px 18px;
  border: 1px solid var(--border);
  background: white;
  border-radius: 12px;
  margin: 14px 0;
  font-size: 14px;
  overflow-wrap: anywhere;
}
details details,
div {
  border-top: 1px solid var(--border);
  margin-top: 10px;
  padding: 10px 0 0;
}
code {
  display: block;
  font-size: 13px;
  margin: 4px 0;
}
button {
  font-size: 13px;
  padding: 5px 9px;
  margin: 4px 6px 0 0;
  white-space: normal;
  text-align: left;
}
p,
small {
  font-size: 13px;
  color: var(--muted);
}
span,
.shared {
  color: #ad5318;
}
</style>
