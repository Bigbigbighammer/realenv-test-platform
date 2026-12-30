package dev.realenv;

import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class SimulationWorker {
  private final Store store;
  private final RunService runs;

  SimulationWorker(Store store, RunService runs) {
    this.store = store;
    this.runs = runs;
  }

  @Scheduled(fixedDelay = 500)
  void poll() {
    for (String id :
        store.db.queryForList(
            "select r.id from test_run r join run_budget b on r.id=b.run_id where"
                + " r.status='RUNNING' and b.route_key='TOTAL'",
            String.class)) {
      try {
        runs.tick(id);
      } catch (RuntimeException ex) {
        runs.fail(id);
        LoggerFactory.getLogger(getClass())
            .warn("Simulation {} rolled back: {}", id, ex.getClass().getSimpleName());
      }
    }
  }
}
