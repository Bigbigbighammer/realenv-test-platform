package dev.realenv;

import static dev.realenv.SimulationPolicy.*;

import dev.realenv.SimulationPolicy.Request;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class ApprovalService {
  record Environment(String name, String kind, Map<String, String> policy, String secretRef) {}

  record Approval(String id, String status, Request snapshot) {}

  record Decision(String decision, String reason) {}

  private final Store store;
  private final PlanService plans;
  private final Clock clock;

  ApprovalService(Store store, PlanService plans, Clock clock) {
    this.store = store;
    this.plans = plans;
    this.clock = clock;
  }

  @Transactional
  Map<String, String> register(String project, Environment env) {
    if (!"SIM".equals(env.kind())
        || !"none".equals(env.secretRef())
        || !Map.of("adapter", ADAPTER).equals(env.policy())
        || env.name() == null
        || env.name().isBlank()
        || env.name().length() > 160) throw Fault.bad("仅支持本地文件服务模拟环境，无需凭据");
    store.lockProject(project);
    var found =
        store.db.queryForList(
            "select id from environment where project_id=? and name=?",
            String.class,
            project,
            env.name());
    if (!found.isEmpty()) {
      requireEnvironment(project, found.get(0));
      return Map.of("id", found.get(0));
    }
    String id = store.id();
    store.db.update(
        """
        insert into environment(id,project_id,name,kind,policy,secret_ref)
        values(?,?,?,'SIM',?,'none')
        """,
        id,
        project,
        env.name(),
        store.json(env.policy()));
    return Map.of("id", id);
  }

  private void requireEnvironment(String project, String id) {
    var env =
        store.one(
            "select kind,policy,secret_ref from environment where project_id=? and id=?",
            project,
            id);
    if (!"SIM".equals(env.get("kind"))
        || !"none".equals(env.get("secret_ref"))
        || !store
            .read(env.get("policy"))
            .equals(store.mapper.valueToTree(Map.of("adapter", ADAPTER))))
      throw Fault.conflict("模拟环境不匹配");
  }

  List<?> environments(String project) {
    return store
        .db
        .queryForList(
            "select id,name,policy from environment where project_id=? and kind='SIM' and"
                + " secret_ref='none'",
            project)
        .stream()
        .filter(
            row ->
                store
                    .read(row.get("policy"))
                    .equals(store.mapper.valueToTree(Map.of("adapter", ADAPTER))))
        .map(
            row ->
                Map.of(
                    "id",
                    row.get("id"),
                    "name",
                    row.get("name"),
                    "kind",
                    "SIM",
                    "actions",
                    ACTIONS,
                    "identity",
                    IDENTITY,
                    "limit",
                    LIMIT))
        .toList();
  }

  @Transactional
  Approval apply(Request request) {
    validate(request);
    String project = plans.projectOf(request.planId());
    plans.lockActive(request.planId());
    requireEnvironment(project, request.envId());
    select(plans.detail(request.planId()), request.scope());
    Instant start = request.startsAt().truncatedTo(ChronoUnit.MILLIS);
    Instant end = request.expiresAt().truncatedTo(ChronoUnit.MILLIS);
    if (!end.isAfter(clock.instant()) || !end.isAfter(start)) throw Fault.bad("申请时间范围无效或已过期");
    String id = store.id();
    store.db.update(
        """
insert into approval(id,plan_id,env_id,mode,scope,budget,starts_at,expires_at,applicant_id,status)
values(?,?,?,?,?,?,?,?,'local','PENDING')
""",
        id,
        request.planId(),
        request.envId(),
        request.mode(),
        store.json(request.scope()),
        store.json(request.budget()),
        LocalDateTime.ofInstant(start, ZoneOffset.UTC),
        LocalDateTime.ofInstant(end, ZoneOffset.UTC));
    audit(project, "local", "APPLY", id, Map.of("planId", request.planId()));
    return get(id);
  }

  Approval get(String id) {
    return read(id, false);
  }

  private Approval read(String id, boolean lock) {
    var rows =
        store.db.query(
            "select * from approval where id=?" + (lock ? " for update" : ""),
            this::mapApproval,
            id);
    if (rows.isEmpty()) throw new Fault(404, "NOT_FOUND", "审批单不存在");
    return rows.get(0);
  }

  private Approval mapApproval(ResultSet r, int index) throws SQLException {
    Request snapshot =
        new Request(
            r.getString("plan_id"),
            r.getString("env_id"),
            r.getString("mode"),
            store.mapper.convertValue(store.read(r.getString("scope")), Scope.class),
            store.mapper.convertValue(store.read(r.getString("budget")), Budget.class),
            r.getObject("starts_at", LocalDateTime.class).toInstant(ZoneOffset.UTC),
            r.getObject("expires_at", LocalDateTime.class).toInstant(ZoneOffset.UTC));
    String status = r.getString("status");
    if (!"REJECTED".equals(status) && !clock.instant().isBefore(snapshot.expiresAt()))
      status = "EXPIRED";
    return new Approval(r.getString("id"), status, snapshot);
  }

  List<Approval> list(String project) {
    return store.db.query(
        """
        select a.* from approval a join environment e on e.id=a.env_id
        where e.project_id=? and e.kind='SIM' and e.secret_ref='none'
        order by a.created_at desc,a.id
        """,
        this::mapApproval,
        project);
  }

  static String reason(String text) {
    if (text == null || text.isBlank() || text.length() > 500) throw Fault.bad("请填写 1 至 500 字的理由");
    return text.strip();
  }

  @Transactional(noRollbackFor = Denied.class)
  Approval review(String id, String actor, Decision decision) {
    Approval approval = read(id, true);
    Request request = approval.snapshot();
    String project = plans.projectOf(request.planId());
    if (!"reviewer".equals(actor)) {
      throw new Denied(audit(project, actor, "REVIEW_DENIED", id, Map.of()));
    }
    if (!"PENDING".equals(approval.status())) throw Fault.conflict("审批已处理或已过期");
    String status =
        switch (Objects.toString(decision.decision(), "")) {
          case "APPROVE" -> "APPROVED";
          case "REJECT" -> "REJECTED";
          default -> throw Fault.bad("请选择批准或拒绝");
        };
    if ("APPROVED".equals(status)) {
      plans.lockActive(request.planId());
      requireEnvironment(project, request.envId());
    }
    int updated =
        store.db.update(
            """
            update approval set status=?,reason=?,reviewer_id=?
            where id=? and status='PENDING' and applicant_id<>?
            """,
            status,
            reason(decision.reason()),
            actor,
            id,
            actor);
    if (updated != 1) throw Fault.conflict("审批状态或审核人无效");
    audit(project, actor, status, id, Map.of());
    return get(id);
  }

  private static class Denied extends Fault {
    Denied(String requestId) {
      super(403, "FORBIDDEN", "申请人不得审核，请在独立审核端处理", requestId);
    }
  }

  Request authorize(String id, String planId, String project) {
    Approval approval = read(id, true);
    Request request = approval.snapshot();
    if (!"APPROVED".equals(approval.status())
        || !request.planId().equals(planId)
        || clock.instant().isBefore(request.startsAt())) throw Fault.conflict("审批未通过、计划不匹配或不在授权时窗");
    plans.lockActive(planId);
    requireEnvironment(project, request.envId());
    validate(request);
    return request;
  }

  String audit(String project, String actor, String action, String resource, Object detail) {
    String requestId = store.id();
    store.db.update(
        """
        insert into audit_event(id,project_id,actor_id,action,resource_id,request_id,detail)
        values(?,?,?,?,?,?,?)
        """,
        store.id(),
        project,
        actor,
        action,
        resource,
        requestId,
        store.json(detail));
    return requestId;
  }
}
