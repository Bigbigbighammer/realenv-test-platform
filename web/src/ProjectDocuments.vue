<script setup>
import { computed, onMounted, ref, watch } from 'vue'
import { request } from './planning.js'
import { downloadText } from './phases.js'

const props = defineProps({ project: String, names: Object, current: String })
defineEmits(['revise', 'close'])
const root = 'projects/' + props.project
const versions = ref([])
const selected = ref('')
const documents = ref([])
const active = ref(null)
const error = ref('')
const loading = ref(true)
const query = ref('')
const filtered = computed(() =>
  documents.value.filter((d) =>
    (props.names[d.kind] + d.path).toLowerCase().includes(query.value.trim().toLowerCase()),
  ),
)
onMounted(async () => {
  try {
    versions.value = (await request(root + '/resources?kind=SOURCE')).items
    selected.value = versions.value[0]?.id || ''
  } catch (e) {
    error.value = e.message
  } finally {
    if (!selected.value) loading.value = false
  }
})
watch(selected, async (id, _, cleanup) => {
  let live = true
  cleanup(() => {
    live = false
  })
  query.value = error.value = ''
  active.value = null
  documents.value = []
  loading.value = true
  try {
    const data = await request(root + '/sources/' + id + '/documents')
    if (!live) return
    documents.value = data.items
    active.value = documents.value.find((d) => d.kind === 'PRD') || documents.value[0]
  } catch (e) {
    if (live) error.value = e.message
  } finally {
    if (live) loading.value = false
  }
})
</script>

<template>
  <section class="library">
    <div class="docbar">
      <h1>项目文档</h1>
      <button @click="$emit('close')">返回工作台</button>
      <button class="primary" @click="$emit('revise', [])">导入新版</button>
    </div>
    <p>
      查看已上传的 Markdown 正文。基于某一版新增、替换或移除文件后生成新计划，历史版本保持不变。
    </p>
    <div class="docbar" v-if="versions.length">
      <select v-model="selected" aria-label="资料版本">
        <option v-for="v in versions" :key="v.id" :value="v.id">
          资料 v{{ v.version }}{{ v.id === current ? ' · 当前计划' : '' }}
        </option>
      </select>
      <span>共 {{ documents.length }} 份</span>
      <button :disabled="!documents.length" @click="$emit('revise', documents)">
        基于此版修改
      </button>
    </div>
    <p v-if="error" role="alert">{{ error }}</p>
    <p v-else-if="loading">正在读取文档…</p>
    <p v-else-if="!documents.length">暂无文档，可导入产品需求和接口契约。</p>
    <div class="documents" v-else>
      <div class="doclist">
        <input placeholder="搜索文件名或类型" v-model="query" aria-label="搜索项目文档" />
        <button
          v-for="doc in filtered"
          :key="doc.path"
          :aria-pressed="doc === active"
          @click="active = doc"
        >
          <small>{{ names[doc.kind] }}</small>
          {{ doc.path.split('/').pop() }}
        </button>
        <p v-if="!filtered.length">未找到匹配的文件</p>
      </div>
      <article v-if="active">
        <div class="docbar">
          <b>{{ active.path }}</b>
          <button @click="downloadText(active.path.split('/').pop(), active.content)">
            下载正文
          </button>
        </div>
        <pre :key="active.path">{{ active.content }}</pre>
      </article>
    </div>
  </section>
</template>
<style scoped>
.library .docbar {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
}
.library h1,
.library b {
  margin-right: auto;
  overflow-wrap: anywhere;
}
.library p,
.library span,
small {
  color: var(--muted);
  font-size: 13px;
}
.documents {
  display: grid;
  grid-template-columns: minmax(200px, 28%) minmax(0, 1fr);
  background: white;
  border: 1px solid var(--border);
  border-radius: 12px;
  margin-top: 18px;
  overflow: hidden;
}
.documents .doclist,
.documents article {
  padding: 16px;
  min-width: 0;
}
.documents .doclist {
  background: #f7f9fa;
  border-right: 1px solid var(--border);
  max-height: 65vh;
  overflow: auto;
}
.doclist input,
.doclist button {
  width: 100%;
  margin-bottom: 8px;
}
.doclist button {
  display: block;
  text-align: left;
  overflow-wrap: anywhere;
  white-space: normal;
}
small {
  display: block;
  margin-bottom: 4px;
}
button[aria-pressed='true'] {
  background: #e1f4ef;
  border-color: var(--teal);
}
pre {
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  line-height: 1.75;
  max-height: 56vh;
  overflow: auto;
  color: #223c49;
  background: white;
  font-size: 14px;
}
@media (max-width: 740px) {
  .documents {
    grid-template-columns: 1fr;
  }
  .documents .doclist {
    max-height: 200px;
  }
}
</style>
