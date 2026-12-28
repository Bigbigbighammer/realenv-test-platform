package dev.realenv;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/plans")
class Plans {
  private final Store s;

  Plans(Store s) {
    this.s = s;
  }

  @GetMapping("/{id}")
  @Transactional(readOnly = true)
  public Object detail(@PathVariable String id) {
    var plan =
        s.one(
            "select p.id,p.revision,p.status,j.config,j.version_id from plan_version p join job j"
                + " on j.id=p.job_id where p.id=?",
            id);
    var cases = new ArrayList<Object>();
    Map<String, List<String>> byCriterion = new LinkedHashMap<>();
    var covered = new HashSet<String>();
    var issues = new ArrayList<Object>();
    for (var row :
        s.db.queryForList(
            """
            select c.id,c.fixture,c.status,r.decision from test_case c
            left join review_issue r on r.id=c.id where c.plan_id=? order by c.code
            """,
            id)) {
      var item = (ObjectNode) s.read(row.get("fixture"));
      String cid = (String) row.get("id"), state = (String) row.get("status");
      item.put("id", cid).put("status", state);
      cases.add(item);
      String criterion = item.path("criterionCode").asText(item.path("code").asText());
      byCriterion.computeIfAbsent(criterion, k -> new ArrayList<>()).add(cid);
      if ("READY".equals(state)) covered.add(criterion);
      if (!"READY".equals(state))
        issues.add(
            Map.of(
                "id",
                cid,
                "status",
                state,
                "reason",
                Objects.toString(row.get("decision"), item.path("issue").asText())));
    }
    var matrix =
        byCriterion.entrySet().stream()
            .map(
                entry ->
                    Map.of(
                        "criterion",
                        entry.getKey(),
                        "caseId",
                        entry.getValue().get(0),
                        "caseIds",
                        entry.getValue(),
                        "covered",
                        covered.contains(entry.getKey())))
            .toList();
    return Map.of(
        "id",
        id,
        "revision",
        plan.get("revision"),
        "status",
        plan.get("status"),
        "strategy",
        s.read(plan.get("config")).path("strategy").asText("A"),
        "versionId",
        plan.get("version_id"),
        "cases",
        cases,
        "matrix",
        matrix,
        "issues",
        issues);
  }

  private void editable(String id, JsonNode request) {
    var row = s.one("select status,revision from plan_version where id=? for update", id);
    if (!"DRAFT".equals(row.get("status"))
        || ((Number) row.get("revision")).intValue() != request.path("revision").asInt(-1))
      throw Fault.conflict("计划已更新或冻结，请刷新");
  }

  @PostMapping("/{id}/issues/{issueId}/resolve")
  @Transactional
  public Object defer(
      @PathVariable String id, @PathVariable String issueId, @RequestBody JsonNode body) {
    editable(id, body);
    String reason = body.path("reason").asText("").strip();
    if (!"DEFER".equals(body.path("decision").asText())
        || reason.isEmpty()
        || reason.length() > 500) throw Fault.bad("当前仅支持填写理由后暂缓，确认请修订原文再生成");
    if (s.db.update(
            "update test_case set status='DEFERRED' where id=? and plan_id=? and status='PENDING'",
            issueId,
            id)
        != 1) throw Fault.conflict("当前问题不可重复处理");
    s.db.update(
        "update review_issue set status='DEFERRED',decision=?,reviewer_id='local' where id=?",
        reason,
        issueId);
    s.db.update("update plan_version set revision=revision+1 where id=?", id);
    return detail(id);
  }

  @PostMapping("/{id}/publish")
  @Transactional
  public Object publish(@PathVariable String id, @RequestBody JsonNode body) {
    String project =
        (String) s.one("select project_id from plan_version where id=?", id).get("project_id");
    s.lockProject(project);
    editable(id, body);
    var states =
        s.db.queryForList("select status from test_case where plan_id=?", String.class, id);
    if (states.contains("PENDING") || !states.contains("READY"))
      throw Fault.conflict("必须有有效用例，并处理全部待确认项");
    s.db.update(
        "update plan_version set status='ARCHIVED',active_key=null where active_key=?", project);
    s.db.update(
        "update plan_version set"
            + " status='ACTIVE',active_key=?,published_at=current_timestamp,revision=revision+1"
            + " where id=?",
        project,
        id);
    return detail(id);
  }
}
