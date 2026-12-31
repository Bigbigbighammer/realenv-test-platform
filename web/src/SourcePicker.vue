<script setup>
import { ref } from 'vue'
import { requiredSource, appendFiles, fileProblem, fileSize, prdLimitMB } from './apiSources.js'
defineProps({ label: String, kind: String, disabled: Boolean })
const files = defineModel({ default: () => [] })
const notice = ref('')
function add(event) {
  const result = appendFiles(files.value, event.target.files)
  files.value = result.files
  notice.value = result.conflicts.length
    ? '已保留原文件，同名文件未追加 · ' +
      result.conflicts.join('、') +
      '。如需替换，请先移除原文件。'
    : ''
  event.target.value = ''
}
function remove(index) {
  files.value = files.value.filter((_, i) => i !== index)
  notice.value = ''
}
</script>
<template>
  <section class="picker">
    <label class="upload">
      <span>
        {{ label }}
        <small>{{ kind }} · {{ requiredSource(kind) ? '必填' : '选填' }}</small>
      </span>
      <input
        type="file"
        :disabled="disabled"
        multiple
        :required="requiredSource(kind) && !files.length"
        :aria-label="label"
        @change="add"
      />
    </label>
    <small v-if="kind === 'PRD'">
      Markdown 每份最多 {{ prdLimitMB }} MB。仅上传正文和图片说明，内嵌图片在本机移除。
    </small>
    <small v-if="kind === 'API'">可分次追加接口文档 · 已选 {{ files.length }} 份</small>
    <div v-for="(file, i) in files" :key="file.name" class="file">
      <span>{{ file.name }}</span>
      <small :class="{ orange: fileProblem(file, kind) }">
        {{ fileProblem(file, kind) || fileSize(file.size) }}
      </small>
      <button
        type="button"
        :disabled="disabled"
        :aria-label="'移除 ' + file.name"
        @click="remove(i)"
      >
        移除
      </button>
    </div>
    <p v-if="notice" role="alert">{{ notice }}</p>
  </section>
</template>
<style scoped>
.upload span small {
  display: block;
  margin-top: 3px;
  font-size: 12px;
}
input[type='file'] {
  font-size: 0;
  min-width: 0;
  width: 100%;
}
input::file-selector-button {
  font-size: 13px;
  cursor: pointer;
}
.picker {
  border-bottom: 1px solid var(--border);
  padding-bottom: 8px;
  overflow-wrap: anywhere;
}
.file {
  display: flex;
  align-items: center;
  gap: 8px;
  background: #f5f8fa;
  padding: 4px 8px;
  border-radius: 6px;
  margin: 4px 0;
  font-size: 13px;
}
.file span {
  flex: 1;
}
.file button {
  font-size: 12px;
  padding: 3px 6px;
}
small {
  color: var(--muted);
}
p,
.orange {
  color: #aa501a;
}
</style>
