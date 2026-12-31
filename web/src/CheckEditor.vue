<script setup>
import { computed, ref, watch } from 'vue'
import { channels } from './evidence.js'
const props = defineProps({ plan: Object, rules: Object, disabled: Boolean })
const emit = defineEmits(['save'])
const id = ref(props.plan.cases.find((c) => c.status === 'READY')?.id || props.plan.cases[0]?.id)
const item = computed(() => props.plan.cases.find((c) => c.id === id.value))
const draft = ref({})
const saved = ref(false)
const hints = {
  ui: '例如 上传后出现预览图，错误提示消失',
  log: '例如 同一请求出现上传成功事件，无异常日志',
  db: '例如 文件记录状态为 READY，数量为 1',
}
watch(
  [id, () => props.rules],
  () => {
    draft.value = { ...props.rules[id.value] }
    saved.value = false
  },
  { immediate: true },
)
const count = computed(() => Object.keys(props.rules).length)
function toggle(source, enabled) {
  if (enabled) draft.value[source] = ''
  else delete draft.value[source]
  saved.value = false
}
function save() {
  const next = { ...props.rules }
  if (Object.keys(draft.value).length) next[id.value] = { ...draft.value }
  else delete next[id.value]
  emit('save', next, () => {
    saved.value = true
  })
}
</script>
<template>
  <section v-if="item" class="checks">
    <div class="line">
      <b>执行效果核验</b>
      <span>已配置 {{ count }} / {{ plan.cases.length }} 条用例</span>
    </div>
    <p>
      保留原始断言。勾选的补充条件必须有证据才可通过。配置仅保存在当前浏览器，暂不采集新增证据。
    </p>
    <select aria-label="核验用例" v-model="id">
      <option v-for="c in plan.cases" :key="c.id" :value="c.id">
        {{ c.code }} · {{ c.title }}{{ rules[c.id] ? ' · 已配置' : '' }}
      </option>
    </select>
    <p>原始预期　{{ item.expected || '待确认' }}</p>
    <form @submit.prevent="save">
      <fieldset :disabled="disabled">
        <div v-for="(name, key) in channels" :key="key" class="check">
          <label>
            <input
              type="checkbox"
              :checked="key in draft"
              @change="toggle(key, $event.target.checked)"
            />
            {{ name }}
          </label>
          <input
            v-if="key in draft"
            v-model.trim="draft[key]"
            required
            pattern=".*\S.*"
            maxlength="240"
            :aria-label="name + '预期'"
            :placeholder="hints[key]"
            @input="saved = false"
          />
          <span v-else>{{ hints[key] }}</span>
        </div>
        <div class="line">
          <small>仅填写预期现象，不填凭据、原始日志或 SQL。</small>
          <button class="primary" :disabled="Object.values(draft).some((v) => !v.trim())">
            保存核验条件
          </button>
        </div>
      </fieldset>
    </form>
    <p v-if="saved" role="status">已保存，用于后续批次。</p>
  </section>
</template>
<style scoped>
.checks {
  padding: 16px 18px;
  background: white;
  border: 1px solid var(--border);
  border-radius: 12px;
  margin: 16px 0;
  font-size: 14px;
}
.line {
  gap: 10px;
  flex-wrap: wrap;
}
p,
span,
small {
  color: var(--muted);
  font-size: 13px;
}
select {
  max-width: 100%;
}
fieldset {
  border: 0;
  padding: 0;
  min-width: 0;
}
.check {
  display: grid;
  grid-template-columns: 140px minmax(0, 1fr);
  align-items: center;
  gap: 6px;
  padding: 12px 0;
  border-top: 1px solid var(--border);
}
.check input:not([type='checkbox']) {
  min-width: 0;
  width: 100%;
  font-size: 13px;
}
button {
  font-size: 13px;
}
label {
  cursor: pointer;
}
@media (max-width: 650px) {
  .check {
    grid-template-columns: 1fr;
  }
}
</style>
