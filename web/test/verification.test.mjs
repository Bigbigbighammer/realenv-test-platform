import test from 'node:test'
import assert from 'node:assert/strict'
import { automaticChecks, verificationTarget } from '../src/verification.js'

const upload = {
  id: 'upload',
  status: 'READY',
  risk: 'WRITE',
  expected: '上传后 5 秒内显示预览',
  assertion: { metric: 'visibleDelayMs' },
}
const visitor = {
  id: 'visitor',
  status: 'READY',
  expected: '禁止下载，返回 403',
  assertion: { metric: 'http.status' },
}

test('reuse native checks without treating write access or implementation details as acceptance rules', () => {
  const refs = [
    { kind: 'CODE', lines: ['后端日志应记录访问事件'] },
    { kind: 'MODEL', lines: ['数据库状态：READY'] },
    { kind: 'PRD', lines: ['操作：查看页面', '预期：上传后 5 秒内显示预览'] },
  ]
  assert.deepEqual(automaticChecks([{ ...upload, refs }, visitor]), {})
  assert.match(verificationTarget(upload), /前端显示.*5 秒/)
  assert.match(verificationTarget(visitor), /接口响应.*403/)
})
test('derive distinct evidence from the current criterion, ignoring pending and deferred cases', () => {
  const refs = [
    {
      kind: 'PRD',
      lines: [
        '页面应显示缩略图',
        '后端日志应记录上传成功',
        '数据库应保存文件编号',
        '页面应显示缩略图',
      ],
    },
  ]
  const cases = [
    { ...upload, refs },
    ...['PENDING', 'DEFERRED'].map((status) => ({ ...visitor, status, refs })),
  ]
  assert.deepEqual(automaticChecks(cases), {
    upload: { ui: '页面应显示缩略图', log: '后端日志应记录上传成功', db: '数据库应保存文件编号' },
  })
})
test('identify affirmative and negative expectations while skipping unnecessary checks', () => {
  const expected = '无需检查数据库，页面不得显示错误；不得生成审计日志'
  assert.deepEqual(automaticChecks([{ ...visitor, expected }]), {
    visitor: { ui: '页面不得显示错误', log: '不得生成审计日志' },
  })
  assert.deepEqual(
    automaticChecks([{ ...upload, expected: upload.expected + '，数据库状态为 READY' }]),
    { upload: { db: '数据库状态为 READY' } },
  )
})

test('explicit model checks take precedence even when empty', () => {
  const item = { ...upload, expected: '页面应显示结果', assertion: null }
  assert.deepEqual(automaticChecks([{ ...item, checks: {} }]), {})
  const checks = { log: '记录完成事件' }
  assert.deepEqual(automaticChecks([{ ...item, checks }]), { upload: checks })
})
