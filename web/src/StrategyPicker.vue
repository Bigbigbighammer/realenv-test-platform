<script setup>
import { strategies } from './planning.js'
const strategy = defineModel({ type: String, required: true })
</script>
<template>
  <fieldset>
    <legend>规划策略</legend>
    <label v-for="(mode, id) in strategies" :key="id" :class="{ active: id === strategy }">
      <input type="radio" v-model="strategy" :value="id" name="strategy" />
      <b>{{ id }} · {{ mode.title }}</b>
      <small>{{ mode.description }}</small>
    </label>
  </fieldset>
  <p v-if="strategy !== 'A'" role="note">
    确认生成后，将把{{
      strategy === 'B' ? '需求与接口' : '本版已提供资料'
    }}的候选片段发送至配置的模型服务，可能产生费用。请先移除隐私和凭据。
  </p>
</template>
<style scoped>
fieldset {
  margin: 14px 0;
  padding: 0;
  border: 0;
  display: flex;
  gap: 6px;
}
label {
  display: flex;
  flex-direction: column;
  gap: 3px;
  position: relative;
  cursor: pointer;
  flex: 1;
  padding: 10px 6px;
  border: 1px solid var(--border);
  border-radius: 8px;
  margin: 4px 0;
  text-align: center;
  font-size: 13px;
}
input {
  position: absolute;
  inset: 0;
  opacity: 0;
  cursor: pointer;
}
.active {
  border-color: var(--teal);
  background: #e7f7ef;
  color: var(--teal);
}
label:focus-within {
  outline: 2px solid var(--teal);
}
small {
  color: var(--muted);
}
</style>
