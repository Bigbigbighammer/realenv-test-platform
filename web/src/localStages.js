import { casesFor, stageConfig } from './phases.js'

export function functionalGroups(catalog, saved = []) {
  const ids = casesFor(catalog, 'VERIFY').map((c) => c.id)
  if (
    Array.isArray(saved) &&
    saved.every((g) => Array.isArray(g) && g.length) &&
    saved.flat().length === ids.length &&
    ids.every((id) => saved.flat().includes(id))
  )
    return saved
  return [ids.slice(0, 1), ids.slice(1)].filter((g) => g.length)
}

export function stageList(catalog, groups) {
  const load = casesFor(catalog, 'LOAD').map((c) => c.id)
  return [
    ...groups.map((ids) => ({ mode: 'VERIFY', ids })),
    ...(load.length ? [{ mode: 'LOAD', ids: load }] : []),
  ]
}
export function stageSpec(plan, catalog, groups, levels, index) {
  const { mode, ids } = stageList(catalog, groups)[index]
  return {
    mode,
    stage: { revision: plan.revision, groups, index },
    ...(mode === 'LOAD' ? { load: stageConfig(levels, ids, {}, catalog.limits) } : {}),
  }
}

export const readinessLabels = {
  local: '可生成脚本',
  adapter: '接口待适配',
  manual: '手工核验',
  incomplete: '缺少步骤',
}

export function executionReadiness(cases, catalog) {
  const local = new Set(casesFor(catalog, 'VERIFY').map((c) => c.id))
  const byId = new Map()
  const counts = Object.fromEntries(Object.keys(readinessLabels).map((key) => [key, 0]))
  for (const item of cases) {
    let key = 'incomplete'
    if (local.has(item.id)) key = 'local'
    else if (item.status === 'READY' && item.steps?.length) key = 'adapter'
    else if (item.reviewSteps?.length) key = 'manual'
    byId.set(item.id, key)
    counts[key]++
  }
  return { byId, counts }
}
