<script setup>
import { requestCount } from './phases.js'
const stages = defineModel({ required: true })
defineProps({ limits: Object })
function update(i, key, value) {
  stages.value = stages.value.map((s, j) => (i === j ? { ...s, [key]: Number(value) } : s))
}
</script>
<template>
  <div class="editor">
    <div class="line">
      <b>分级负载</b>
      <button
        type="button"
        :disabled="stages.length >= 4"
        @click="stages = [...stages, { ...stages.at(-1) }]"
      >
        ＋ 添加阶段
      </button>
    </div>
    <div class="levels">
      <span>阶段</span>
      <span>时长 / 秒</span>
      <span>目标 RPS</span>
      <span>并发</span>
      <span></span>
    </div>
    <div v-for="(s, i) in stages" :key="i" class="levels">
      <b>{{ i + 1 }}</b>
      <input
        v-for="[key, title, max] in [
          ['durationSeconds', '时长', 60],
          ['targetRps', '目标 RPS', limits.maxRps],
          ['concurrency', '并发', limits.concurrency],
        ]"
        :key="key"
        type="number"
        :aria-label="'阶段' + (i + 1) + title"
        min="1"
        :max="max"
        :value="s[key]"
        @input="update(i, key, $event.target.value)"
      />
      <button
        type="button"
        :aria-label="'删除阶段' + (i + 1)"
        :disabled="stages.length === 1"
        @click="stages = stages.filter((_, j) => i !== j)"
      >
        ×
      </button>
    </div>
    <p :class="{ orange: requestCount(stages) > limits.maxRequests }">
      合计 {{ requestCount(stages) }} 次 / 上限 {{ limits.maxRequests }} 次 · 每阶段最多 60
      秒。草稿保存在当前浏览器，已审批批次不变。
    </p>
  </div>
</template>
<style scoped>
.editor {
  margin: 12px 0;
  padding: 12px;
  background: #f6f9fa;
  border-radius: 9px;
  font-size: 13px;
}
.levels {
  display: grid;
  grid-template-columns: 32px repeat(3, minmax(0, 1fr)) 26px;
  align-items: center;
  gap: 6px;
  margin-top: 8px;
}
input,
button {
  padding: 5px;
  width: 100%;
}
.line button {
  width: auto;
}
p {
  margin: 8px 0 0;
}
</style>
