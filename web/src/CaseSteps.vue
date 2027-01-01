<script setup>
defineProps({ item: { type: Object, required: true } })
const kinds = { NORMAL: '正常', BOUNDARY: '边界', NEGATIVE: '异常', CROSS_MODULE: '跨模块' }
const operators = { eq: '=', lte: '≤', matches: '符合' }
</script>

<template>
  <section v-if="item.steps?.length" class="steps">
    <strong>{{ kinds[item.scenarioKind] }}场景 · {{ item.steps.length }} 个步骤</strong>
    <div v-if="item.preconditions.length">前置条件　{{ item.preconditions.join('、') }}</div>
    <ol>
      <li v-for="step in item.steps" :key="step.stepNo">
        <code>{{ step.method }} {{ step.path }}</code>
        {{ step.instruction }}
        <span v-if="step.dependsOn.length">· 依赖步骤 {{ step.dependsOn.join('、') }}</span>
        <div v-for="(binding, key) in step.bindings" :key="key">
          参数
          <code>{{ key }}</code>
          取自步骤 {{ binding.stepNo }} 的响应
          <code>{{ binding.responsePath }}</code>
        </div>
        <template v-if="Object.keys(step.inputs).length">
          <small>{{ step.jsonBody != null ? '路径与查询参数' : '请求参数' }}</small>
          <pre>{{ JSON.stringify(step.inputs, null, 2) }}</pre>
        </template>
        <template v-if="step.jsonBody != null">
          <small>JSON 请求体</small>
          <pre>{{ JSON.stringify(step.jsonBody, null, 2) }}</pre>
        </template>
      </li>
    </ol>
    <div v-if="item.assertion">
      断言　
      <code>
        {{ item.assertion.metric }} {{ operators[item.assertion.operator] }}
        {{ item.assertion.value }}
      </code>
      <span v-if="item.assertion.metric === 'business'">需人工核对</span>
    </div>
  </section>
  <section v-if="item.reviewSteps?.length" class="steps">
    <strong>手工核验步骤</strong>
    <ol>
      <li v-for="(step, index) in item.reviewSteps" :key="index">{{ step }}</li>
    </ol>
  </section>
  <details>
    <summary>查看 {{ item.refs.length }} 处原文依据</summary>
    <section v-for="r in item.refs" :key="r.file + r.line" class="reference">
      <b>{{ r.file }} · 第 {{ r.line }} 行</b>
      <span class="tag" v-if="r.method">
        {{ r.method === 'SEMANTIC' ? '语义关联' : '编号匹配' }}
      </span>
      <div v-if="r.reason">{{ r.reason }}</div>
      <pre
        >{{ r.title }}
{{ r.lines.join('\n') }}</pre>
    </section>
  </details>
</template>

<style scoped>
.steps {
  margin: 12px 0;
  padding: 18px;
  border: 1px solid var(--border);
  background: white;
  border-radius: 10px;
}
.steps ol {
  padding-left: 25px;
  margin: 5px 0 14px;
}
.steps span,
.reference div {
  color: var(--muted);
  font-size: 13px;
}
.reference {
  padding: 12px 0;
  line-height: 1.8;
}
.reference .tag {
  margin-left: 10px;
}
pre {
  line-height: 1.6;
  overflow-wrap: anywhere;
}
</style>
