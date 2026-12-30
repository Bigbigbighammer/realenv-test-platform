<script setup>
import { ref } from 'vue'
import { targetLabel } from './phases.js'
import { request } from './planning.js'
import { Settings2, Server, Plus, Radio } from 'lucide-vue-next'
const props = defineProps({ project: String, items: Array })
const emit = defineEmits(['refresh', 'close'])
const form = ref(null),
  editing = ref(null),
  error = ref(''),
  busy = ref(false),
  feedback = ref({})
const modes = { none: '无认证', bearer: 'Bearer Token', basic: 'Basic', apiKey: 'X-API-Key' }
function cancel() {
  form.value = null
  error.value = ''
}
function edit(item) {
  editing.value = item
  error.value = ''
  const data = item?.target || {
    name: item?.name || '',
    revision: 0,
    protocol: 'fixture',
    address: '127.0.0.1',
    port: 0,
    basePath: '',
    headers: {},
    variables: {},
    auth: 'none',
    credential: '',
  }
  form.value = {
    ...data,
    headers: Object.entries(data.headers),
    variables: Object.entries(data.variables),
  }
}
function entries(rows) {
  const data = Object.fromEntries(rows)
  if (Object.keys(data).length !== rows.length) throw Error('配置项名称不能重复')
  return data
}
async function action(type, item) {
  if (busy.value) return
  if (type === 'delete' && !confirm('删除环境「' + item.name + '」？历史报告将保留。')) return
  busy.value = true
  error.value = ''
  try {
    const project = 'projects/' + props.project
    const root = project + '/environments/' + item?.id + '/'
    if (type === 'save') {
      const data = form.value
      const config = { ...data, headers: entries(data.headers), variables: entries(data.variables) }
      if (data.auth === 'none') config.credential = ''
      if (data.protocol === 'fixture')
        Object.assign(config, { address: '127.0.0.1', port: 0, basePath: '' })
      await request(item ? root + 'edit' : project + '/targets', config)
      form.value = null
    } else if (type === 'test') {
      feedback.value[item.id] = await request(root + 'test', {})
      return
    } else
      await request(
        root + type + (type === 'delete' ? '?revision=' + (item.target?.revision || 0) : ''),
        {},
      )
    feedback.value = {}
    emit('refresh')
  } catch (e) {
    error.value = e.message
  } finally {
    busy.value = false
  }
}
</script>
<template>
  <section class="env">
    <div class="line">
      <h1>
        <Settings2 />
        环境配置
      </h1>
      <button @click="emit('close')">返回工作台</button>
    </div>
    <p>按项目管理连接。修改仅用于新的批次，历史记录保留当时的配置。</p>
    <div v-if="!form" class="line">
      <b>{{ items.length }} 个环境</b>
      <button class="primary" @click="edit(null)">
        <Plus />
        新增环境
      </button>
    </div>
    <p v-if="error" role="alert" class="error">{{ error }}</p>
    <form v-if="form" @submit.prevent="action('save', editing)">
      <div class="line">
        <strong>{{ editing ? '编辑环境' : '新增环境' }}</strong>
        <span>配置版本 {{ form.revision + 1 }}</span>
      </div>
      <div class="fields">
        <label>
          环境名称
          <input
            v-model.trim="form.name"
            required
            maxlength="160"
            placeholder="例如：回归测试环境"
          />
        </label>
        <label>
          连接方式
          <select v-model="form.protocol" :disabled="editing?.adapter === 'file-demo-v1'">
            <option value="fixture">内置隔离样例 · 动态端口</option>
            <option value="http">HTTP</option>
            <option value="https">HTTPS</option>
          </select>
        </label>
        <template v-if="form.protocol === 'fixture'">
          <label>
            测试地址
            <input disabled value="127.0.0.1" />
          </label>
          <label>
            端口
            <input disabled value="运行时分配" />
          </label>
        </template>
        <template v-else>
          <label>
            测试地址
            <input v-model.trim="form.address" required placeholder="主机名或 IP，不含协议" />
          </label>
          <label>
            端口
            <input v-model.number="form.port" type="number" min="1" max="65535" required />
          </label>
          <label>
            基础路径
            <input v-model.trim="form.basePath" placeholder="/api/v1" />
          </label>
        </template>
        <label>
          认证方式
          <select v-model="form.auth">
            <option v-for="(label, key) in modes" :value="key" :key="key">{{ label }}</option>
          </select>
        </label>
        <label v-if="form.auth !== 'none'">
          密钥引用
          <input
            v-model.trim="form.credential"
            pattern="REALENV_AUTH_[A-Z0-9_]{1,64}"
            required
            placeholder="REALENV_AUTH_TEST"
          />
        </label>
      </div>
      <p v-if="form.auth !== 'none'">
        填写服务端环境变量名。{{
          form.auth === 'basic' ? '变量内容为 用户名:密码。' : '变量内容为令牌原文。'
        }}请勿粘贴真实凭据。
      </p>
      <p v-if="form.protocol !== 'fixture'">
        仅允许 REALENV_LAB_TARGETS 中授权的隔离服务。连接测试发送
        HEAD，执行会向目标发送所选用例请求。
      </p>
      <fieldset v-for="(label, key) in { variables: '环境变量', headers: '请求头' }" :key="key">
        <div class="line">
          <strong>{{ label }}</strong>
          <button type="button" @click="form[key].push(['', ''])">添加{{ label }}</button>
        </div>
        <div v-for="(pair, i) in form[key]" :key="i" class="pair">
          <input
            v-model.trim="pair[0]"
            :aria-label="label + '名称' + (i + 1)"
            required
            :placeholder="key === 'headers' ? 'X-Team' : 'TEAM'"
          />
          <input
            v-model.trim="pair[1]"
            :aria-label="label + '值' + (i + 1)"
            required
            placeholder="值"
          />
          <button type="button" @click="form[key].splice(i, 1)">移除</button>
        </div>
      </fieldset>
      <p v-pre>
        基础路径和请求头支持 ${TEAM}
        形式的引用。普通变量和请求头会保存在项目记录中，仅填写非敏感内容。
      </p>
      <div class="line">
        <button type="button" @click="cancel" :disabled="busy">取消</button>
        <button class="primary" :disabled="busy">保存环境</button>
      </div>
    </form>
    <template v-else>
      <p v-if="!items.some((e) => e.defaultLab)">
        未设置默认环境时，可在执行页选择环境或使用内置样例。
      </p>
      <article v-for="e in items" :key="e.id">
        <div class="line">
          <b>
            <Server />
            {{ e.name }}
          </b>
          <span v-if="e.defaultLab" class="tag ACTIVE">默认执行环境</span>
        </div>
        <p>
          {{ e.adapter === 'file-demo-v1' ? '本地模拟' : targetLabel(e.target) }}　·　{{
            modes[e.target?.auth || 'none']
          }}
        </p>
        <p>
          {{ Object.keys(e.target?.headers || {}).length }} 个请求头 ·
          {{ Object.keys(e.target?.variables || {}).length }} 个变量 ·
          {{ e.limit.maxRequests }} 次请求上限 · {{ e.limit.maxRps }} RPS · 并发
          {{ e.limit.concurrency }}
        </p>
        <div class="tools">
          <button
            v-if="e.adapter === 'jmeter-local-v1'"
            @click="action('test', e)"
            :disabled="busy"
          >
            <Radio />
            连接测试
          </button>
          <button
            v-if="!e.defaultLab && e.adapter === 'jmeter-local-v1'"
            @click="action('default', e)"
            :disabled="busy"
          >
            设为默认
          </button>
          <button @click="edit(e)" :disabled="busy">编辑</button>
          <button class="danger" @click="action('delete', e)" :disabled="busy">删除</button>
        </div>
        <p v-if="feedback[e.id]" role="status" :class="{ danger: !feedback[e.id].ok }">
          {{ feedback[e.id].ok ? '连接成功' : '连接未通过' }} ·
          {{
            feedback[e.id].message ||
            'HTTP ' + feedback[e.id].status + ' · ' + feedback[e.id].elapsedMs + ' ms'
          }}
        </p>
      </article>
    </template>
  </section>
</template>
<style scoped>
.line,
.tools,
b {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}
form,
article {
  background: white;
  padding: 20px;
  border: 1px solid var(--border);
  border-radius: 12px;
  margin: 16px 0;
  overflow-wrap: anywhere;
}
.fields,
.pair {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
  margin: 15px 0;
}
.pair {
  grid-template-columns: minmax(0, 1fr) minmax(0, 1fr) auto;
}
label {
  display: grid;
  gap: 6px;
}
input,
select,
fieldset,
label {
  min-width: 0;
  width: 100%;
}
fieldset {
  padding: 12px 0;
  border: 0;
  border-top: 1px solid var(--border);
}
p,
label,
span {
  font-size: 13px;
  color: var(--muted);
}
button {
  font-size: 13px;
}
.danger,
.error {
  color: #b54421;
}
@media (max-width: 620px) {
  .fields,
  .pair {
    grid-template-columns: 1fr;
  }
}
</style>
