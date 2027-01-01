package dev.realenv;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.*;
import java.util.*;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class LabService {
  record Lease(String workerId, int epoch) {}

  record Permit(String workerId, int ordinal, String caseId, String route, int bytes) {}

  record Event(
      String eventId,
      String opId,
      int attemptNo,
      int epoch,
      String status,
      JsonNode observations) {}

  private final Store store;
  private final RunService runs;
  private final ApprovalService approvals;
  private final PlanService plans;
  private final Clock clock;
  private final ApplicationEventPublisher events;

  LabService(
      Store store,
      RunService runs,
      ApprovalService approvals,
      PlanService plans,
      Clock clock,
      ApplicationEventPublisher events) {
    this.events = events;
    this.store = store;
    this.runs = runs;
    this.approvals = approvals;
    this.plans = plans;
    this.clock = clock;
  }

  private LocalDateTime now() {
    return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
  }

  List<String> queue() {
    return store.db.queryForList(
        """
        select r.id from test_run r join lab_run l on r.id=l.run_id
        where r.status='RUNNING' and l.worker_id is null order by r.created_at limit 1
        """,
        String.class);
  }

  // A lost worker is never replaced on the same approval. A write may already have happened.
  @Scheduled(fixedDelay = 1000)
  void expire() {
    for (String id :
        store.db.queryForList(
            """
            select r.id from test_run r join lab_run l on r.id=l.run_id
            where r.status='RUNNING' and r.lease_until<=?
            """,
            String.class,
            now())) runs.expire(id);
  }

  private void owner(String id, String worker) {
    if (worker == null
        || !worker.equals(
            store.one("select worker_id from lab_run where run_id=?", id).get("worker_id")))
      throw Fault.conflict("执行器租约无效");
  }

  private boolean authorized(String id, RunService.Active run) {
    try {
      var snapshot = run.snapshot();
      var auth =
          approvals.authorize(
              run.approvalId(), snapshot.authorization().planId(), snapshot.project());
      if (!auth.equals(snapshot.authorization())
          || !now().isBefore(run.leaseUntil())
          || !clock.instant().isBefore(auth.expiresAt())) throw Fault.conflict("授权或租约已失效");
      return true;
    } catch (Fault ex) {
      runs.finish(id, run, "FAILED", ex.getMessage());
      return false;
    }
  }

  @Transactional
  Map<String, Object> lease(String id, Lease lease) {
    if (lease.workerId() == null
        || !lease.workerId().matches("[a-zA-Z0-9-]{1,40}")
        || lease.epoch() != 1) throw Fault.conflict("执行器或租约版本无效");
    var run = runs.lock(id);
    var response = new HashMap<String, Object>();
    response.put("runId", id);
    response.put("epoch", 1);
    response.put("stop", true);
    response.put("leaseUntil", clock.instant());
    if (run == null) return response;
    boolean first =
        store.db.update(
                "update lab_run set worker_id=? where run_id=? and worker_id is null",
                lease.workerId(),
                id)
            == 1;
    owner(id, lease.workerId());
    if (!authorized(id, run)) return response;
    Instant until = clock.instant().plusSeconds(15);
    store.db.update(
        "update test_run set lease_until=? where id=?",
        LocalDateTime.ofInstant(until, ZoneOffset.UTC),
        id);
    response.put("stop", false);
    response.put("leaseUntil", until);
    if (first) {
      var snap = run.snapshot();
      var plan = plans.detail(snap.authorization().planId());
      response.put("steps", steps(plan, snap.authorization(), snap.actions()));
    }
    return response;
  }

  static List<Map<String, Object>> steps(
      PlanService.Detail plan,
      SimulationPolicy.Request authorization,
      List<RunService.Action> actions) {
    var steps = new ArrayList<Map<String, Object>>();
    for (var item : plan.cases()) {
      String caseId = item.path("id").asText();
      var routes =
          actions.stream()
              .filter(a -> a.caseId().equals(caseId))
              .map(RunService.Action::route)
              .toList();
      if (routes.isEmpty()) continue;
      steps.add(
          Map.of(
              "caseId",
              caseId,
              "criterion",
              item.path("criterionCode").asText(item.path("code").asText()),
              "routes",
              routes,
              "requests",
              item.path("steps"),
              "checks",
              item.path("checks"),
              "signals",
              item.path("signals"),
              "assertion",
              item.path("assertion"),
              "expected",
              item.path("expected").asText(),
              "authorization",
              authorization));
    }
    return steps;
  }

  @Transactional
  String admit(String id, Permit request) {
    var run = runs.lock(id);
    owner(id, request.workerId());
    if (run == null || !authorized(id, run)) return "STOP";
    var auth = run.snapshot().authorization();
    var steps = run.snapshot().actions();
    if (request.ordinal() < 0
        || request.ordinal() >= auth.budget().maxRequests()
        || (auth.load() != null && request.ordinal() >= auth.load().requests())
        || request.bytes() < 0
        || request.bytes() > auth.budget().maxBytes()) return "STOP";
    var action = new RunService.Action(request.caseId(), request.route());
    if (!auth.scope().routes().contains(action.route()) || !steps.contains(action)) return "STOP";
    if (auth.load() == null
        && (request.ordinal() >= steps.size() || !steps.get(request.ordinal()).equals(action)))
      return "STOP";
    if (!store
        .db
        .queryForList(
            "select ordinal from lab_request where run_id=? and ordinal=?", id, request.ordinal())
        .isEmpty()) return "STOP";
    var cap = auth.budget();
    var gate =
        store.one("select * from run_budget where run_id=? and route_key='JMETER' for update", id);
    int used = ((Number) gate.get("used_count")).intValue();
    if (Boolean.TRUE.equals(gate.get("closed"))
        || used >= cap.maxRequests()
        || ((Number) gate.get("used_bytes")).longValue() + request.bytes() > cap.maxBytes()
        || store.db.queryForObject(
                "select error_count from lab_run where run_id=?", Integer.class, id)
            >= cap.errorLimit()) return "STOP";
    if (auth.load() == null && used != request.ordinal()) return "STOP";
    LocalDateTime last =
        store.db.queryForObject(
            "select window_at from run_budget where run_id=?", LocalDateTime.class, id);
    boolean reset = !now().isBefore(last.plusSeconds(1));
    int count = reset ? 0 : ((Number) gate.get("window_count")).intValue();
    if (count >= cap.maxRps() || ((Number) gate.get("inflight")).intValue() >= cap.concurrency())
      return "WAIT";
    store.db.update(
        """
        insert into lab_request(run_id,ordinal,case_id,route) values(?,?,?,?)
        """,
        id,
        request.ordinal(),
        action.caseId(),
        action.route());
    store.db.update(
        """
        update run_budget set used_count=used_count+1,used_bytes=used_bytes+?,inflight=inflight+1,
        window_at=?,window_count=? where run_id=?
        """,
        request.bytes(),
        reset ? now() : last,
        count + 1,
        id);
    return "ALLOW";
  }

  @Transactional
  void release(String id, String worker, int ordinal, boolean error) {
    runs.lock(id);
    owner(id, worker);
    if (store.db.update(
            """
            update lab_request set finished=true where run_id=? and ordinal=? and not finished
            """,
            id,
            ordinal)
        == 1) {
      store.db.update(
          "update run_budget set inflight=inflight-1 where run_id=? and inflight>0", id);
      if (error) store.db.update("update lab_run set error_count=error_count+1 where run_id=?", id);
    }
  }

  @Transactional
  boolean record(String id, Event event) {
    var run = runs.lock(id);
    owner(id, event.opId());
    if (event.epoch() != 1
        || event.attemptNo() != 1
        || event.observations() == null
        || !event.observations().isObject()
        || !id.equals(event.eventId())) return false;
    com.fasterxml.jackson.databind.node.ObjectNode data = event.observations().deepCopy();
    data.remove("analysis");
    String body = store.json(data);
    if (body.length() > 2000000) throw Fault.bad("观测数据超限");
    if (store.db.update("update lab_run set outcome=? where run_id=? and outcome is null", body, id)
        != 1) return false;
    for (String kind : List.of("jmx", "jtl", "summary")) {
      if (data.hasNonNull(kind))
        store.db.update(
            "insert into lab_evidence(id,run_id,kind,body) values(?,?,?,?)",
            store.id(),
            id,
            kind,
            data.get(kind).isTextual() ? data.get(kind).asText() : store.json(data.get(kind)));
    }
    if (run == null || !authorized(id, run)) return false;
    var state = runs.get(id);
    boolean ok =
        "SUCCEEDED".equals(event.status())
            && data.path("cleaned").asBoolean()
            && state.inflight() == 0
            && state.usedCount() > 0
            && data.at("/summary/count").asLong(-1) == state.usedCount()
            && state.usedCount()
                == (run.snapshot().authorization().load() == null
                    ? run.snapshot().actions().size()
                    : run.snapshot().authorization().load().requests());
    if (ok
        && data.hasNonNull("jtl")
        && "C".equals(plans.detail(run.snapshot().authorization().planId()).strategy())) {
      data.putObject("analysis").put("status", "PENDING").put("requestedAt", clock.millis());
      store.db.update("update lab_run set outcome=? where run_id=?", store.json(data), id);
      events.publishEvent(new ReportAnalysis.Completed(id));
    }
    runs.finish(
        id,
        run,
        ok ? "COMPLETED" : "FAILED",
        ok ? "采样完成，结论见报告" : data.path("reason").asText("采样不完整或隔离清理失败"));
    return true;
  }
}
