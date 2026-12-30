<script setup>
import { ref } from 'vue'
import { request } from './planning.js'
const props = defineProps({ project: String, items: Array })
const emit = defineEmits(['refresh', 'close'])
const name = ref(''),
  adapter = ref('jmeter-local-v1'),
  error = ref(''),
  busy = ref(false)
async function save(item) {
  busy.value = true
  error.value = ''
  try {
    const root = 'projects/' + props.project + '/environments'
    if (item) await request(root + '/' + item.id + '/default', {})
    else {
      await request(root, {
        name: name.value.trim(),
        kind: 'SIM',
        policy: { adapter: adapter.value },
        secretRef: 'none',
      })
      name.value = ''
    }
    emit('refresh')
  } catch (e) {
    error.value = e.message
  } finally {
    busy.value = false
  }
}
</script>
<template>
  <section>
    <div class="line">
      <h1>环境配置</h1>
      <button @click="emit('close')">返回工作台</button>
    </div>
    <p>项目环境 · 仅运行本机隔离样例。默认环境用于新的自动阶段，历史报告保留原环境。</p>
    <form @submit.prevent="save()" class="line">
      <label>
        环境名称
        <input v-model="name" required maxlength="160" placeholder="例如：回归测试环境" />
      </label>
      <label>
        执行引擎
        <select v-model="adapter">
          <option value="jmeter-local-v1">JMeter 本机隔离</option>
          <option value="file-demo-v1">本地模拟 · 仅记录动作</option>
        </select>
      </label>
      <button class="primary" :disabled="busy || !name.trim()">新增环境</button>
    </form>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <p v-if="!items.some((e) => e.defaultLab)">
      尚未指定默认环境。首次运行将自动准备本机演练环境。
    </p>
    <article v-for="e in items" :key="e.id">
      <div class="line">
        <b>{{ e.name }}</b>
        <span v-if="e.defaultLab" class="tag ACTIVE">默认执行环境</span>
        <button v-else-if="e.adapter === 'jmeter-local-v1'" @click="save(e)" :disabled="busy">
          设为默认
        </button>
      </div>
      <p>
        {{ e.adapter === 'jmeter-local-v1' ? 'JMeter 本机隔离' : '本地模拟' }} ·
        {{ e.identity.tenantId }} · {{ e.limit.maxRequests }} 次请求上限 · {{ e.limit.maxRps }} RPS
        · 并发 {{ e.limit.concurrency }}
      </p>
      <code v-for="(type, route) in e.actions" :key="route">{{ type }}　{{ route }}</code>
    </article>
  </section>
</template>
<style scoped>
.line {
  flex-wrap: wrap;
  gap: 12px;
}
form,
article {
  background: white;
  padding: 20px;
  border-radius: 12px;
  border: 1px solid var(--border);
  margin: 16px 0;
  overflow-wrap: anywhere;
}
form.line {
  align-items: flex-end;
  justify-content: flex-start;
}
label {
  display: grid;
  gap: 6px;
  max-width: 100%;
}
input,
select {
  min-width: 0;
  width: 100%;
}
p,
code,
label {
  font-size: 13px;
  color: var(--muted);
}
code {
  display: block;
  margin: 6px 0;
}
</style>
