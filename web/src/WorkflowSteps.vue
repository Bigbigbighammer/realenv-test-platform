<script setup>
import { Check } from 'lucide-vue-next'
defineProps({ selected: Number, states: Array })
defineEmits(['select'])
const names = ['解析需求', '生成测试计划', '执行测试', '测试报告']
</script>
<template>
  <nav aria-label="测试流程">
    <button
      v-for="(name, index) in names"
      :key="name"
      type="button"
      :aria-pressed="selected === index"
      :aria-label="name"
      :class="{ complete: states[index].done }"
      @click="$emit('select', index)"
    >
      <span class="circle">
        <Check v-if="states[index].done" stroke-width="3" />
        <template v-else>{{ index + 1 }}</template>
      </span>
      <b>{{ name }}</b>
      <small>{{ states[index].text }}</small>
    </button>
  </nav>
</template>
<style scoped>
nav {
  --line: #dae4e7;
  display: grid;
  grid-template-columns: repeat(4, 1fr);
  padding: 17px 2.5% 14px;
  background: white;
  border: 1px solid var(--border);
  border-radius: 14px;
  margin: 18px 0 24px;
}
button {
  position: relative;
  display: flex;
  flex-direction: column;
  gap: 3px;
  background: transparent;
  border: 0;
  color: #60727c;
  padding: 5px 0;
}
button::after {
  content: '';
  position: absolute;
  top: 23px;
  height: 3px;
  border-radius: 3px;
  left: calc(50% + 29px);
  width: calc(100% - 58px);
  background: var(--line);
}
button:last-child::after {
  display: none;
}
button.complete::after {
  background: #3ab69b;
}
button:hover:not(:disabled) {
  background: transparent;
  color: var(--teal);
}
.circle {
  display: grid;
  place-items: center;
  width: 38px;
  height: 38px;
  border: 2px solid var(--line);
  color: #70818a;
  background: #fff;
  border-radius: 50%;
  font: 600 16px Arial;
  margin-bottom: 6px;
}
.complete .circle {
  background: #e3f6ef;
  color: var(--teal);
  border-color: #b6e5d6;
}
button[aria-pressed='true'] .circle {
  color: white;
  background: var(--teal);
  border-color: var(--teal);
  box-shadow: 0 0 0 5px #d8f4ea;
}
button[aria-pressed='true'] b,
.complete b {
  color: var(--teal);
}
button:hover .circle {
  border-color: var(--teal);
}
b {
  font-size: 15px;
}
small {
  font-size: 12px;
  color: #657780;
}
@media (max-width: 650px) {
  nav {
    margin: 12px 0 18px;
    padding: 10px 0;
  }
  b {
    font-size: 12px;
  }
  small {
    font-size: 10px;
  }
  .circle {
    width: 30px;
    height: 30px;
    font-size: 14px;
  }
  button::after {
    top: 19px;
    left: calc(50% + 21px);
    width: calc(100% - 42px);
  }
}
</style>
