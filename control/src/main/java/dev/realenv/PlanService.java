package dev.realenv;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
class PlanService {
  private final Store store;

  PlanService(Store store) {
    this.store = store;
  }

  record Summary(String id, int version, int revision, String status, String strategy) {}

  record Issue(String id, String status, String reason) {}

  record Coverage(String criterion, String caseId, List<String> caseIds, boolean covered) {}

  record Detail(
      String id,
      int revision,
      String status,
      String strategy,
      String versionId,
      List<ObjectNode> cases,
      List<Coverage> matrix,
      List<Issue> issues) {}

  List<Summary> list(String project) {
    return store.db.query(
        """
        select p.id,p.version,p.revision,p.status,j.config
        from plan_version p join job j on p.job_id=j.id
        where p.project_id=? order by p.version desc
        """,
        (r, index) ->
            new Summary(
                r.getString("id"),
                r.getInt("version"),
                r.getInt("revision"),
                r.getString("status"),
                strategy(r.getString("config"))),
        project);
  }

  private String strategy(Object config) {
    return store.read(config).path("strategy").asText("A");
  }

  String projectOf(String id) {
    return (String)
        store.one("select project_id from plan_version where id=?", id).get("project_id");
  }

  void lockLocalStage(String id, int revision) {
    var row = store.one("select status,revision from plan_version where id=? for update", id);
    if (!Set.of("ACTIVE", "DRAFT").contains(row.get("status"))
        || ((Number) row.get("revision")).intValue() != revision)
      throw Fault.conflict("计划已归档或已修改，请刷新");
  }

  void lockActive(String id) {
    if (!"ACTIVE"
        .equals(
            store.one("select status from plan_version where id=? for update", id).get("status")))
      throw Fault.conflict("计划未生效或已归档，请重新选择计划");
  }

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public Detail detail(String id) {
    var plan =
        store.one(
            "select p.revision,p.status,j.config,j.version_id from plan_version p join job j"
                + " on j.id=p.job_id where p.id=?",
            id);
    var cases = new ArrayList<ObjectNode>();
    var issues = new ArrayList<Issue>();
    var rows =
        store.db.queryForList(
            """
            select c.id,c.fixture,c.status,r.decision from test_case c
            left join review_issue r on r.id=c.id where c.plan_id=? order by c.code
            """,
            id);
    for (var row : rows) {
      var item = (ObjectNode) store.read(row.get("fixture"));
      String caseId = (String) row.get("id");
      String status = (String) row.get("status");
      cases.add(item.put("id", caseId).put("status", status));
      if (!"READY".equals(status)) {
        String reason = Objects.toString(row.get("decision"), item.path("issue").asText());
        issues.add(new Issue(caseId, status, reason));
      }
    }
    return new Detail(
        id,
        ((Number) plan.get("revision")).intValue(),
        (String) plan.get("status"),
        strategy(plan.get("config")),
        (String) plan.get("version_id"),
        cases,
        coverage(cases),
        issues);
  }

  private List<Coverage> coverage(List<ObjectNode> cases) {
    Map<String, List<String>> byCriterion = new LinkedHashMap<>();
    var covered = new HashSet<String>();
    for (var item : cases) {
      String criterion = item.path("criterionCode").asText(item.path("code").asText());
      byCriterion.computeIfAbsent(criterion, k -> new ArrayList<>()).add(item.path("id").asText());
      if ("READY".equals(item.path("status").asText())) covered.add(criterion);
    }
    var matrix = new ArrayList<Coverage>();
    // Keep caseId for readers of plans created before multi-scenario generation.
    byCriterion.forEach(
        (criterion, ids) ->
            matrix.add(new Coverage(criterion, ids.get(0), ids, covered.contains(criterion))));
    return matrix;
  }

  private void lockDraft(String id, int revision) {
    var row = store.one("select status,revision from plan_version where id=? for update", id);
    if (!"DRAFT".equals(row.get("status")) || ((Number) row.get("revision")).intValue() != revision)
      throw Fault.conflict("计划已更新或冻结，请刷新");
  }

  @Transactional
  public Detail confirm(
      String id, String issueId, int revision, String source, String expected, String reason) {
    lockDraft(id, revision);
    if (reason.isBlank() || reason.length() > 500 || expected.isBlank())
      throw Fault.bad("确认时需要预期和理由");
    var row =
        store.one(
            """
            select c.fixture,u.content from test_case c join review_issue i on i.id=c.id
            join source_unit u on u.id=i.left_id and u.version_id=i.version_id
            where c.plan_id=? and c.id=? and u.id=? and c.status='PENDING' and i.status='OPEN'
            """,
            id,
            issueId,
            source);
    var item = (ObjectNode) store.read(row.get("fixture"));
    // Only a precomputed alternative anchored in this draft can become executable.
    if (!row.get("content").toString().contains(expected)) throw Fault.bad("未找到原文依据");
    var choice = item.path("alternatives").findValues("text");
    if (choice.size() < 2) throw Fault.bad("请修订资料后重新生成");
    var check =
        java.util.stream.StreamSupport.stream(item.path("alternatives").spliterator(), false)
            .filter(a -> a.path("text").asText().equals(expected))
            .findFirst()
            .orElseThrow(() -> Fault.bad("请选择原文预期"))
            .path("assertion");
    item.put("expected", expected)
        .put("issue", "")
        .put("reviewReason", reason.strip())
        .set("assertion", check);
    store.db.update(
        "update test_case set fixture=?,status='READY' where id=?", store.json(item), issueId);
    store.db.update("update criterion_case set valid=true where case_id=?", issueId);
    int enabled =
        store.db.update(
            """
            update assertion set metric=?,operator=?,expected=?,enabled=true
            where source_id=? and step_id in (select id from case_step where case_id=?)
            """,
            check.path("metric").asText(),
            check.path("operator").asText(),
            store.json(check.get("value")),
            source,
            issueId);
    if (enabled != 1) throw Fault.conflict("断言无法唯一定位");
    store.db.update(
        "update review_issue set status='CONFIRMED',decision=?,reviewer_id='local' where id=?",
        reason.strip(),
        issueId);
    store.db.update("update plan_version set revision=revision+1 where id=?", id);
    return detail(id);
  }

  @Transactional
  public Detail defer(String id, String issueId, int revision, String decision, String rawReason) {
    lockDraft(id, revision);
    String reason = rawReason == null ? "" : rawReason.strip();
    if (!"DEFER".equals(decision) || reason.isEmpty() || reason.length() > 500)
      throw Fault.bad("请选择有效操作并填写复核理由");

    int cases =
        store.db.update(
            "update test_case set status='DEFERRED' where id=? and plan_id=? and status='PENDING'",
            issueId,
            id);
    if (cases != 1) throw Fault.conflict("当前问题不可重复处理");
    int issues =
        store.db.update(
            "update review_issue set status='DEFERRED',decision=?,reviewer_id='local' where id=?"
                + " and status='OPEN'",
            reason,
            issueId);
    if (issues != 1) throw Fault.conflict("当前问题不在待复核状态");
    store.db.update("update plan_version set revision=revision+1 where id=?", id);
    return detail(id);
  }

  // A review can commit between the project lookup and the draft lock.
  @Transactional(isolation = Isolation.READ_COMMITTED)
  public Detail publish(String id, int revision) {
    String project = projectOf(id);
    store.lockProject(project);
    lockDraft(id, revision);
    var states =
        store.db.queryForList(
            "select status from test_case where plan_id=? for update", String.class, id);
    if (states.contains("PENDING") || !states.contains("READY"))
      throw Fault.conflict("必须有有效用例，并处理全部待确认项");
    store.db.update(
        "update plan_version set status='ARCHIVED',active_key=null where active_key=?", project);
    store.db.update(
        "update plan_version set"
            + " status='ACTIVE',active_key=?,published_at=current_timestamp,revision=revision+1"
            + " where id=?",
        project,
        id);
    return detail(id);
  }
}
