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

  record Approval(String id, String status, Request snapshot, boolean jmeter) {}

  record Decision(String decision, String reason) {}

  private final Store store;
  private final PlanService plans;
  private final Clock clock;

  private final ProjectService projects;
  private final TargetService targets;

  ApprovalService(
      Store store, PlanService plans, Clock clock, ProjectService projects, TargetService targets) {
    this.targets = targets;
    this.projects = projects;
    this.store = store;
    this.plans = plans;
    this.clock = clock;
  }

  @Transactional
  Map<String, String> register(String project, Environment env) {
    if (!"SIM".equals(env.kind())
        || !"none".equals(env.secretRef())
        || !allowed(env.policy())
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
      if (!adapter(project, found.get(0)).equals(env.policy().get("adapter")))
        throw Fault.conflict("环境名称重复");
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

  private boolean allowed(Map<String, String> policy) {
    return Map.of("adapter", ADAPTER).equals(policy) || Map.of("adapter", LAB).equals(policy);
  }

  private String adapter(String project, String id) {
    var env =
        store.one(
            "select policy from environment where project_id=? and id=? and kind='SIM' and"
                + " secret_ref='none'",
            project,
            id);
    var policy = store.read(env.get("policy"));
    String adapter = policy.path("adapter").asText();
    if (policy.size() != (policy.has("target") ? 2 : 1) || !allowed(Map.of("adapter", adapter)))
      throw Fault.conflict("隔离环境不可用");
    return adapter;
  }

  @Transactional
  void chooseLab(String project, String id) {
    store.lockProject(project);
    if (!LAB.equals(adapter(project, id))) throw Fault.bad("自动执行只支持 JMeter 本机隔离环境");
    if (store.db.update(
            "update project_lab_default set environment_id=? where project_id=?", id, project)
        == 0)
      store.db.update(
          "insert into project_lab_default(project_id,environment_id) values(?,?)", project, id);
  }

  private String defaultLab(String project) {
    var ids =
        store.db.queryForList(
            "select environment_id from project_lab_default where project_id=?",
            String.class,
            project);
    return ids.isEmpty() ? null : ids.get(0);
  }

  List<?> environments(String project) {
    String chosen = defaultLab(project);
    return store
        .db
        .queryForList(
            "select id,name,policy from environment where project_id=? and kind='SIM' and"
                + " secret_ref='none'",
            project)
        .stream()
        .filter(
            row ->
                allowed(Map.of("adapter", store.read(row.get("policy")).path("adapter").asText())))
        .map(
            row -> {
              String adapter = store.read(row.get("policy")).path("adapter").asText();
              boolean lab = LAB.equals(adapter);
              return Map.of(
                  "id",
                  row.get("id"),
                  "name",
                  row.get("name"),
                  "defaultLab",
                  row.get("id").equals(chosen),
                  "kind",
                  "SIM",
                  "adapter",
                  adapter,
                  "target",
                  store.read(row.get("policy")).path("target"),
                  "actions",
                  ACTIONS,
                  "identity",
                  IDENTITY,
                  "limit",
                  lab ? LAB_LIMIT : LIMIT,
                  "samples",
                  lab ? SAMPLES : IDENTITY.samples());
            })
        .toList();
  }

  boolean lab(String approval) {
    return !store
        .db
        .queryForList("select approval_id from lab_approval where approval_id=?", approval)
        .isEmpty();
  }

  @Transactional
  Approval apply(Request request) {
    if (request.scope() != null
        && (request.scope().localStage() != null || request.scope().target() != null))
      throw Fault.bad("普通申请不接受本机阶段");
    store.lockProject(plans.projectOf(request.planId()));
    plans.lockActive(request.planId());
    return save(request);
  }

  Approval localStage(
      String planId, LocalStage stage, String mode, Load load, String selected, Integer revision) {
    if (stage == null) throw Fault.bad("请选择阶段");
    plans.lockLocalStage(planId, stage.revision());
    var project = plans.projectOf(planId);
    var scope = stage.scope(plans.detail(planId), mode);
    var env = selected == null ? defaultLab(project) : selected;
    boolean business = scope.routes().stream().anyMatch(route -> !ACTIONS.containsKey(route));
    if (business && env == null) throw Fault.bad("请先配置业务接口的 HTTP 测试环境");
    if (env == null) {
      env =
          register(project, new Environment("本机自动演练", "SIM", Map.of("adapter", LAB), "none"))
              .get("id");
      chooseLab(project, env);
    }
    if (!LAB.equals(adapter(project, env))) throw Fault.conflict("请重新选择隔离环境");
    var target = targets.get(project, env);
    if (business && (target == null || "fixture".equals(target.protocol())))
      throw Fault.bad("业务接口需要选择已授权的 HTTP 测试环境");
    if (revision != null && revision != (target == null ? 0 : target.revision()))
      throw Fault.conflict("环境已更新，请刷新后执行");
    var now = clock.instant();
    var approval =
        save(new Request(planId, env, mode, scope, LAB_LIMIT, now, now.plusSeconds(600), load));
    if (store.db.update(
            "update approval set status='APPROVED',reason='LOOPBACK_ONLY' where id=? and"
                + " status='PENDING'",
            approval.id())
        != 1) throw Fault.conflict("本机阶段状态已变化");
    audit(project, "loopback-policy", "LOCAL_STAGE", approval.id(), stage);
    return get(approval.id());
  }

  private Approval save(Request request) {
    String project = plans.projectOf(request.planId());
    boolean lab = LAB.equals(adapter(project, request.envId()));
    validate(request, lab);
    var scenarios = select(plans.detail(request.planId()), request.scope());
    checkLoad(request, scenarios);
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
        store.json(request.scope().withTarget(targets.get(project, request.envId()))),
        store.json(request.budget()),
        LocalDateTime.ofInstant(start, ZoneOffset.UTC),
        LocalDateTime.ofInstant(end, ZoneOffset.UTC));
    if (lab)
      store.db.update(
          "insert into lab_approval(approval_id,load_spec) values(?,?)",
          id,
          store.json(request.load()));
    audit(project, "local", "APPLY", id, Map.of("planId", request.planId()));
    return get(id);
  }

  Approval get(String id) {
    return read(id, false);
  }

  Approval forReview(String id) {
    Approval approval = get(id);
    projects.requireReviewer(plans.projectOf(approval.snapshot().planId()));
    return approval;
  }

  Object inspect(String id) {
    Approval approval = forReview(id);
    return Map.of(
        "status",
        approval.status(),
        "snapshot",
        approval.snapshot(),
        "engine",
        lab(id) ? "JMETER_LOOPBACK" : "SIMULATION");
  }

  private Approval read(String id, boolean lock) {
    var rows =
        store.db.query(
            "select a.*,(select load_spec from lab_approval where approval_id=a.id) as load_spec"
                + " from approval a where a.id=?"
                + (lock ? " for update" : ""),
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
            r.getObject("expires_at", LocalDateTime.class).toInstant(ZoneOffset.UTC),
            r.getString("load_spec") == null
                ? null
                : store.mapper.convertValue(store.read(r.getString("load_spec")), Load.class));
    String status = r.getString("status");
    if (!"REJECTED".equals(status) && !clock.instant().isBefore(snapshot.expiresAt()))
      status = "EXPIRED";
    return new Approval(r.getString("id"), status, snapshot, r.getString("load_spec") != null);
  }

  List<Approval> list(String project) {
    return store.db.query(
        """
select a.*,(select load_spec from lab_approval where approval_id=a.id) as load_spec from approval a join environment e on e.id=a.env_id
where e.project_id=? and e.kind in ('SIM','RETIRED') and e.secret_ref='none'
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
    projects.requireReviewer(project);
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
      checkAdapter(project, id, request);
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

  private void checkAdapter(String project, String id, Request request) {
    boolean lab = lab(id);
    if (!Objects.equals(request.scope().target(), targets.get(project, request.envId())))
      throw Fault.conflict("环境配置已更新，请重新申请");
    if (lab != LAB.equals(adapter(project, request.envId()))) throw Fault.conflict("执行环境发生变化");
    validate(request, lab);
  }

  Request authorize(String id, String planId, String project) {
    Approval approval = read(id, true);
    Request request = approval.snapshot();
    if (!"APPROVED".equals(approval.status())
        || !request.planId().equals(planId)
        || clock.instant().isBefore(request.startsAt())) throw Fault.conflict("审批未通过、计划不匹配或不在授权时窗");
    var stage = request.scope().localStage();
    if (stage == null) plans.lockActive(planId);
    else {
      if (!lab(id)) throw Fault.conflict("仅支持本机 JMeter 样例");
      plans.lockLocalStage(planId, stage.revision());
    }
    checkAdapter(project, id, request);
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
