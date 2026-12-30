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
  const snapshots = computed(() =>
    Object.keys(modes).map((mode) => group.value.find((r) => r.snapshot.mode === mode)),
  )
  const state = computed(() => finalStatus(parts.value))
  const key = computed(() => JSON.stringify(snapshots.value.map((r) => [r?.runId, r?.status])))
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
          Object.keys(modes).map(async (mode, index) => {
            const run = snapshots.value[index]
            if (!run || run.status === 'RUNNING') return summarizePhase(props.catalog, mode, run)
            const [report, progress] = await Promise.all(
              ['report', 'progress'].map((s) => request('runs/' + run.runId + '/' + s)),
            )
            return summarizePhase(props.catalog, mode, run, report, progress)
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
