package dev.realenv;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
class PlanWriter {
  private final Store store;

  PlanWriter(Store store) {
    this.store = store;
  }

  @Transactional
  public void save(String project, String version, String job, JsonNode cases, String strategy) {
    store.lockProject(project);
    // Claim completion before inserting any rows. A late response cannot revive a failed job.
    int completed =
        store.db.update(
            """
            update job set status='SUCCEEDED',updated_at=current_timestamp
            where id=? and version_id=? and status='RUNNING'
            and exists (select 1 from source_version where id=? and project_id=?)
            """,
            job,
            version,
            version,
            project);
    if (completed != 1) throw Fault.conflict("任务已结束或资料版本不匹配");
    String plan = store.id();
    Integer next =
        store.db.queryForObject(
            "select coalesce(max(version),0)+1 from plan_version where project_id=?",
            Integer.class,
            project);
    store.db.update(
        "insert into plan_version(id,project_id,job_id,version,revision,status)"
            + " values(?,?,?,?,1,'DRAFT')",
        plan,
        project,
        job,
        next);
    for (JsonNode item : cases) saveCase(plan, version, item, strategy);
  }

  private void saveCase(String plan, String version, JsonNode item, String strategy) {
    String source = item.path("sourceId").asText();
    String code = item.path("code").asText();
    String criterionCode = item.path("criterionCode").asText(code);
    String expected = item.path("expected").asText();
    String issue = item.path("issue").asText();
    boolean valid = issue.isBlank();
    String text =
        (String)
            store
                .one(
                    "select content from source_unit where id=? and version_id=? and kind='PRD'",
                    source,
                    version)
                .get("content");
    if (!criterionCode.matches("(AC|AUTO)-[0-9]{1,10}")
        || !code.matches(criterionCode + "(-[0-9]{2})?")
        || !hasSourceAnchor(text, criterionCode, item)
        || (valid
            && (item.path("action").asText().isBlank()
                || expected.isBlank()
                || !text.contains(expected)
                || item.path("routes").isEmpty()))) throw Fault.bad("原文依据不完整");
    if (valid && !"A".equals(strategy) && item.path("steps").isEmpty()) throw Fault.bad("模型用例缺少步骤");
    var found =
        store.db.queryForList(
            "select id from criterion where unit_id=? and code=?",
            String.class,
            source,
            criterionCode);
    String criterion = found.isEmpty() ? store.id() : found.get(0);
    if (found.isEmpty())
      store.db.update(
          "insert into criterion(id,unit_id,code,rule_text,expected) values(?,?,?,?,?)",
          criterion,
          source,
          criterionCode,
          item.path("criterionTitle").asText(item.path("title").asText()),
          store.json(expected));

    String caseId = store.id();
    store.db.update(
        "insert into test_case(id,plan_id,code,role,risk,fixture,preconditions,status)"
            + " values(?,?,?,?,?,?,?,?)",
        caseId,
        plan,
        code,
        item.path("role").asText(),
        item.path("risk").asText(),
        store.json(item),
        item.has("preconditions") ? store.json(item.get("preconditions")) : "[]",
        valid ? "READY" : "PENDING");
    store.db.update(
        "insert into criterion_case(id,criterion_id,case_id,valid) values(?,?,?,?)",
        store.id(),
        criterion,
        caseId,
        valid);
    insertSteps(caseId, item, valid);
    if (!valid)
      store.db.update(
          "insert into review_issue(id,version_id,left_id,kind,affected,status)"
              + " values(?,?,?,?,?,'OPEN')",
          caseId,
          version,
          source,
          "REQUIRES_REVIEW",
          store.json(List.of(caseId)));
  }

  private boolean hasSourceAnchor(String text, String code, JsonNode item) {
    if (code.startsWith("AC-")) return text.contains(code);
    JsonNode ref = item.at("/refs/0");
    int line = ref.path("line").asInt();
    if (line < 1
        || !"PRD".equals(ref.path("kind").asText())
        || !item.path("sourceId").equals(ref.path("sourceId"))) return false;
    String heading = text.lines().skip(line - 1L).findFirst().orElse("").strip();
    return heading.startsWith("#")
        && heading.replaceFirst("^#{1,6}\\s+", "").equals(ref.path("title").asText());
  }

  private void insertSteps(String caseId, JsonNode item, boolean valid) {
    JsonNode steps = item.path("steps");
    String lastId = "";
    List<Integer> required = new ArrayList<>();
    if (steps.isEmpty()) {
      lastId = store.id();
      required.add(1);
      var params = Map.of("action", item.path("action"), "routes", item.path("routes"));
      store.db.update(
          "insert into case_step(id,case_id,step_no,action,params,deps)"
              + " values(?,?,1,'manual.review',?,'[]')",
          lastId,
          caseId,
          store.json(params));
    } else {
      for (JsonNode step : steps) {
        int number = required.size() + 1;
        if (!"http.request".equals(step.path("action").asText())
            || step.path("stepNo").asInt() != number) throw Fault.bad("无效的用例步骤");
        for (JsonNode dep : step.path("dependsOn"))
          if (!required.contains(dep.asInt())) throw Fault.bad("无效前序步骤");
        lastId = store.id();
        required.add(number);
        store.db.update(
            "insert into case_step(id,case_id,step_no,action,params,deps)"
                + " values(?,?,?,'http.request',?,?)",
            lastId,
            caseId,
            number,
            store.json(step),
            store.json(step.get("dependsOn")));
      }
    }
    JsonNode check = item.path("assertion");
    store.db.update(
        """
        insert into assertion(id,step_id,source_id,metric,operator,expected,required_steps,enabled)
        values(?,?,?,?,?,?,?,?)
        """,
        store.id(),
        lastId,
        item.path("sourceId").asText(),
        check.path("metric").asText("business"),
        check.path("operator").asText("matches"),
        store.json(check.has("value") ? check.get("value") : item.get("expected")),
        store.json(required),
        valid);
  }
}
