package dev.realenv;

import static dev.realenv.SimulationPolicy.*;
import static java.nio.charset.StandardCharsets.UTF_8;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
class RunService {
  @org.springframework.beans.factory.annotation.Value("${REALENV_LOCAL_STAGES:false}")
  private boolean localStages;

  record StageStart(
      String planId, String mode, LocalStage stage, Load load, String envId, Integer envRevision) {
    StageStart(String planId, String mode, LocalStage stage, Load load) {
      this(planId, mode, stage, load, null, null);
    }
  }

  @Transactional(isolation = Isolation.READ_COMMITTED)
  Object startStage(String key, StageStart input) {
    if (!localStages) throw Fault.conflict("请配置 JMETER_HOME 并通过本机启动器启动");
    String project = plans.projectOf(input.planId());
    var submission = keys.lock(project, "local-stage", key, store.json(input));
    var replay = keys.replay(submission);
    if (replay != null) return replay;
    if (!store
        .db
        .queryForList(
            "select id from test_run where plan_id=? and status='RUNNING'", input.planId())
        .isEmpty()) throw Fault.conflict("已有批次正在执行");
    var auth =
        approvals.localStage(
            input.planId(),
            input.stage(),
            input.mode(),
            input.load(),
            input.envId(),
            input.envRevision());
    var run = create(new Start(input.planId(), auth.id()), project);
    var response = Map.of("approvalId", auth.id(), "runId", run.runId());
    keys.save(submission, run.runId(), response);
    return response;
  }

  record Start(String planId, String approvalId) {}

  record Stop(String reason) {}

  record Action(String caseId, String route) {}

  record Snapshot(String project, SimulationPolicy.Request authorization, List<Action> actions) {}

  @JsonInclude(JsonInclude.Include.NON_NULL)
  record Run(String runId, String status, long usedCount, int inflight, String reason) {}

  private final Store store;
  private final PlanService plans;
  private final ApprovalService approvals;
  private final RequestKeys keys;
  private final Clock clock;
  private static final int LEASE_SECONDS = 15;

  RunService(
      Store store, PlanService plans, ApprovalService approvals, RequestKeys keys, Clock clock) {
    this.store = store;
    this.plans = plans;
    this.approvals = approvals;
    this.keys = keys;
    this.clock = clock;
  }

  @Transactional(isolation = Isolation.READ_COMMITTED)
  Object start(String key, Start request) {
    String project = plans.projectOf(request.planId());
    var submission = keys.lock(project, "run", key, store.json(request));
    var replay = keys.replay(submission);
    if (replay != null) return replay;
    var run = create(request, project);
    keys.save(submission, run.runId(), run);
    return run;
  }

  private Run create(Start request, String project) {
    var auth = approvals.authorize(request.approvalId(), request.planId(), project);
    if (!store
        .db
        .queryForList("select id from test_run where approval_id=?", request.approvalId())
        .isEmpty()) throw Fault.conflict("本审批单已用于一次模拟，请重新申请");
    var cases = select(plans.detail(request.planId()), auth.scope());
    var actions = new ArrayList<Action>();
    for (var scenario : cases)
      if (scenario.included()) {
        for (String route : scenario.routes()) actions.add(new Action(scenario.caseId(), route));
      }
    boolean lab = approvals.lab(request.approvalId());
    String id = store.id();
    LocalDateTime now = now();
    store.db.update(
        """
insert into test_run(id,approval_id,plan_id,status,snapshot,revision,lease_epoch,lease_until)
values(?,?,?,'RUNNING',?,1,1,?)
""",
        id,
        request.approvalId(),
        request.planId(),
        store.json(new Snapshot(project, auth, actions)),
        now.plusSeconds(LEASE_SECONDS));
    for (var scenario : cases) {
      store.db.update(
          """
          insert into run_scope(id,run_id,case_id,decision,reason) values(?,?,?,?,?)
          """,
          store.id(),
          id,
          scenario.caseId(),
          scenario.included() ? "ALLOW" : "SKIP",
          scenario.included() ? null : "NOT_IN_SCOPE");
    }
    store.db.update(
        """
insert into run_budget(id,run_id,route_key,used_count,used_bytes,inflight,window_at,window_count,closed)
values(?,?,?,0,0,0,?,0,false)
""",
        store.id(),
        id,
        lab ? "JMETER" : "TOTAL",
        now);
    if (lab) store.db.update("insert into lab_run(run_id) values(?)", id);
    Run response = new Run(id, "RUNNING", 0, 0, null);

    approvals.audit(project, "local", "START", id, Map.of("approvalId", request.approvalId()));
    return response;
  }

  Run get(String id) {
    var row =
        store.one(
            """
select r.status,b.used_count,b.inflight,
  (select a.detail from audit_event a where a.resource_id=r.id and a.action='FINISH') as result
from test_run r join run_budget b on r.id=b.run_id
where r.id=?
""",
            id);
    String reason =
        row.get("result") == null ? null : store.read(row.get("result")).path("reason").asText();
    return new Run(
        id,
        (String) row.get("status"),
        ((Number) row.get("used_count")).longValue(),
        ((Number) row.get("inflight")).intValue(),
        reason);
  }

  List<?> list(String project) {
    return store.db.queryForList(
        """
        select r.id as "runId",r.plan_id as "planId",r.approval_id as "approvalId",r.status,
          b.used_count as "usedCount",b.inflight
        from test_run r join approval a on a.id=r.approval_id join environment e on e.id=a.env_id
        join run_budget b on b.run_id=r.id
        where e.project_id=? order by r.created_at desc,r.id
        """,
        project);
  }

  private LocalDateTime now() {
    return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
  }

  private record BudgetState(int used, long bytes, boolean closed, LocalDateTime last) {}

  record Active(String approvalId, Snapshot snapshot, LocalDateTime leaseUntil) {}

  Active lock(String id) {
    var rows =
        store.db.query(
            """
            select status,approval_id,snapshot,lease_until from test_run where id=? for update
            """,
            (r, i) ->
                "RUNNING".equals(r.getString("status"))
                    ? new Active(
                        r.getString("approval_id"),
                        store.mapper.convertValue(
                            store.read(r.getString("snapshot")), Snapshot.class),
                        r.getObject("lease_until", LocalDateTime.class))
                    : null,
            id);
    if (rows.isEmpty()) throw new Fault(404, "NOT_FOUND", "执行批次不存在");
    return rows.get(0);
  }

  @Transactional
  Run stop(String id, Stop request) {
    String reason = ApprovalService.reason(request.reason());
    Active run = lock(id);
    if (run != null) finish(id, run, "ABORTED", reason);
    return get(id);
  }

  @Transactional(isolation = Isolation.READ_COMMITTED)
  void tick(String id) {
    Active run = lock(id);
    if (run == null) return;
    Snapshot snapshot = run.snapshot();
    var auth = snapshot.authorization();
    try {
      var current = approvals.authorize(run.approvalId(), auth.planId(), snapshot.project());
      if (!current.equals(auth)) throw Fault.conflict("审批范围已变化");
    } catch (Fault rejected) {
      finish(id, run, "FAILED", rejected.getMessage());
      return;
    }
    BudgetState budget =
        store.db.queryForObject(
            """
            select used_count,used_bytes,closed,window_at from run_budget
            where run_id=? and route_key='TOTAL' for update
            """,
            (r, index) ->
                new BudgetState(
                    r.getInt("used_count"),
                    r.getLong("used_bytes"),
                    r.getBoolean("closed"),
                    r.getObject("window_at", LocalDateTime.class)),
            id);
    LocalDateTime now = now();
    if (run.leaseUntil() == null
        || !now.isBefore(run.leaseUntil())
        || !clock.instant().isBefore(auth.expiresAt())
        || budget.closed()) {
      finish(id, run, "FAILED", "租约或审批失效，模拟出口已关闭");
      return;
    }
    int used = budget.used();
    Action action = snapshot.actions().get(used);
    int bytes = action.route().getBytes(UTF_8).length;
    if (!auth.scope().routes().contains(action.route())
        || used >= auth.budget().maxRequests()
        || budget.bytes() + bytes > auth.budget().maxBytes()) {
      finish(id, run, "FAILED", "超出动作范围或模拟预算，已停止");
      return;
    }
    if (now.isBefore(budget.last().plusSeconds(1))) return;
    // Atomic local event, with no network work left in flight.
    store.db.update(
        """
update run_budget set used_count=used_count+1,used_bytes=used_bytes+?,window_at=?,window_count=1
where run_id=? and route_key='TOTAL'
""",
        bytes,
        now,
        id);
    approvals.audit(snapshot.project(), "simulator", "SIMULATE", id, action);
    if (used + 1 == snapshot.actions().size()) {
      finish(id, run, "COMPLETED", "范围内动作模拟完成，未向目标发送请求");
    } else {
      store.db.update(
          "update test_run set revision=revision+1,lease_until=? where id=?",
          now.plusSeconds(LEASE_SECONDS),
          id);
    }
  }

  @Transactional
  void expire(String id) {
    Active run = lock(id);
    if (run != null && !now().isBefore(run.leaseUntil()))
      finish(id, run, "FAILED", "执行器租约超时，未重放请求");
  }

  @Transactional
  void fail(String id) {
    Active run = lock(id);
    if (run != null) finish(id, run, "FAILED", "模拟操作异常，已停止");
  }

  void finish(String id, Active run, String status, String reason) {
    LocalDateTime now = now();
    boolean stopped = "ABORTED".equals(status);
    store.db.update("update run_budget set closed=true where run_id=?", id);
    store.db.update(
        """
        update test_run set status=?,revision=revision+1,lease_until=null,ended_at=?,stopped_at=?
        where id=? and status='RUNNING'
        """,
        status,
        now,
        stopped ? now : null,
        id);
    approvals.audit(
        run.snapshot().project(),
        stopped ? "local" : "simulator",
        "FINISH",
        id,
        Map.of("reason", reason));
  }
}
