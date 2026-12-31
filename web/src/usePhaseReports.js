import { reportForRun } from './evidence.js'
import { stageList } from './localStages.js'
import { computed, ref, watch } from 'vue'
import { request } from './planning.js'
import { modes, phaseBundle, summarizePhase, finalStatus } from './phases.js'
export function usePhaseReports(props, history, approvals, anchor) {
  const retry = ref(0)
  const parts = ref([]),
    error = ref('')
  const group = computed(() =>
    phaseBundle(props.plan.id, history.value, approvals.value, anchor.value),
  )
  const schedule = computed(() => {
    const stage = group.value[0]?.snapshot.scope.localStage
    if (!stage)
      return Object.keys(modes).map((mode) => ({
        mode,
        catalog: props.catalog,
        run: group.value.find((r) => r.snapshot.mode === mode),
      }))
    return stageList(props.catalog, stage.groups).map(({ mode, ids }, index) => ({
      mode,
      index,
      catalog: { cases: props.catalog.cases.filter((c) => ids.includes(c.id)) },
      run: group.value.find((r) => r.snapshot.scope.localStage.index === index),
    }))
  })
  const state = computed(() => finalStatus(parts.value))
  const key = computed(() =>
    JSON.stringify(schedule.value.map(({ run: r }) => [r?.runId, r?.status])),
  )
  watch(
    [key, retry],
    async (_, __, onCleanup) => {
      let active = true
      onCleanup(() => {
        active = false
      })
      parts.value = []
      if (!anchor.value) return
      error.value = ''
      try {
        const entries = await Promise.all(
          schedule.value.map(async ({ mode, run, catalog, index }) => {
            if (!run || run.status === 'RUNNING')
              return { ...summarizePhase(catalog, mode, run), index }
            const [report, progress] = await Promise.all(
              ['report', 'progress'].map((s) => request('runs/' + run.runId + '/' + s)),
            )
            return {
              ...summarizePhase(
                catalog,
                mode,
                run,
                reportForRun(props.plan, report, run.runId),
                progress,
              ),
              index,
            }
          }),
        )
        if (active) parts.value = entries
      } catch (e) {
        if (active) error.value = e.message
      }
    },
    { immediate: true },
  )
  return { parts, state, error, retry, scope: computed(() => group.value[0]?.snapshot) }
}
