package dev.realenv;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class ReportService {
  private final Store store;

  ReportService(Store store) {
    this.store = store;
  }

  String project(String runId) {
    return (String)
        store
            .one(
                """
                select e.project_id from lab_run l join test_run r on l.run_id=r.id
                join approval a on r.approval_id=a.id join environment e on a.env_id=e.id
                where l.run_id=?
                """,
                runId)
            .get("project_id");
  }

  @Transactional(
      readOnly = true,
      isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
  Map<String, Object> progress(String id) {
    var row =
        store.one(
            """
select r.plan_id,r.snapshot,r.created_at,l.worker_id,l.error_count,l.outcome,b.used_bytes,b.closed
from test_run r join lab_run l on l.run_id=r.id join run_budget b on b.run_id=r.id
where r.id=?
""",
            id);
    var result = new LinkedHashMap<String, Object>();
    result.put("startedAt", ((java.sql.Timestamp) row.get("created_at")).toInstant());
    result.put("claimed", row.get("worker_id") != null);
    result.put(
        "requests",
        store.db.queryForList(
            "select ordinal,case_id as \"caseId\",route,finished from lab_request where run_id=?"
                + " order by ordinal",
            id));
    result.put("bytes", row.get("used_bytes"));
    result.put("errors", row.get("error_count"));
    result.put("closed", row.get("closed"));
    result.put("projectId", project(id));
    result.put("planId", row.get("plan_id"));
    var snapshot = store.read(row.get("snapshot"));
    var auth = snapshot.path("authorization");
    var weights = auth.path("load").path("weights");
    var codes = new HashMap<String, String>();
    store
        .db
        .queryForList("select id,code from test_case where plan_id=?", row.get("plan_id"))
        .forEach(c -> codes.put((String) c.get("id"), (String) c.get("code")));
    var actions = new ArrayList<Object>();
    for (var action : snapshot.path("actions")) {
      String key = action.path("caseId").asText();
      actions.add(
          List.of(codes.get(key), action.path("route").asText(), weights.path(key).asInt()));
    }
    // Stable codes survive a new publication. UUIDs and fault injection vary by run.
    result.put(
        "profile",
        List.of(
            auth.path("envId"),
            auth.path("mode"),
            auth.path("budget"),
            auth.path("load").path("stages"),
            actions,
            auth.at("/scope/target/revision").asInt(0)));
    var outcome =
        row.get("outcome") == null
            ? store.mapper.createObjectNode()
            : store.read(row.get("outcome"));
    result.put("cleaned", outcome.path("cleaned").asBoolean());
    result.put("cleanup", outcome.path("cleanup"));
    result.put("mapping", outcome.path("mapping"));
    result.put("phases", outcome.path("phases"));
    return result;
  }

  record Evidence(String kind, String body) {}

  Evidence evidence(String id) {
    var row = store.one("select kind,body from lab_evidence where id=?", id);
    return new Evidence((String) row.get("kind"), (String) row.get("body"));
  }

  Map<String, String> links(String id) {
    var links = new LinkedHashMap<String, String>();
    store
        .db
        .queryForList("select kind,id from lab_evidence where run_id=? order by kind", id)
        .forEach(row -> links.put((String) row.get("kind"), (String) row.get("id")));
    return links;
  }

  @Transactional(readOnly = true)
  Map<String, Object> report(String id) {
    var row =
        store.one(
            """
            select r.status,l.outcome from test_run r left join lab_run l on l.run_id=r.id
            where r.id=?
            """,
            id);
    var refs = links(id);
    JsonNode data =
        row.get("outcome") == null
            ? store.mapper.createObjectNode()
            : store.read(row.get("outcome"));
    boolean completed = "COMPLETED".equals(row.get("status"));
    var decisions = new HashMap<String, JsonNode>();
    for (var result : data.path("results")) decisions.put(result.path("caseId").asText(), result);
    var results = new ArrayList<ObjectNode>();
    var applicable = new HashSet<String>();
    var verified = new HashSet<String>();
    for (var scope :
        store.db.queryForList(
            "select s.case_id,s.decision,m.criterion_id from run_scope s join criterion_case m on"
                + " s.case_id=m.case_id where s.run_id=? order by s.case_id",
            id)) {
      String caseId = (String) scope.get("case_id");
      boolean allowed = "ALLOW".equals(scope.get("decision"));
      String criterion = (String) scope.get("criterion_id");
      if (allowed) applicable.add(criterion);
      ObjectNode result = store.mapper.createObjectNode().put("caseId", caseId);
      if (!allowed) result.put("verdict", "SKIPPED").put("reason", "不在核准范围");
      else if (!completed || !decisions.containsKey(caseId) || !refs.containsKey("jtl"))
        result.put("verdict", "INSUFFICIENT").put("reason", "没有完整的 JMeter 采样证据");
      else {
        result.setAll((ObjectNode) decisions.get(caseId));
        if (Set.of("PASS", "FAIL").contains(result.path("verdict").asText()))
          verified.add(criterion);
      }
      if (allowed && !refs.isEmpty()) {
        result.set("evidenceIds", store.mapper.valueToTree(refs.values()));
        var actual = result.withObject("/actual");
        actual.set("summary", data.path("summary"));
        actual.set("files", store.mapper.valueToTree(refs));
        actual.put("cleaned", data.path("cleaned").asBoolean());
        if (data.has("analysis")) actual.set("analysis", data.get("analysis"));
      }
      results.add(result);
    }
    return Map.of(
        "runId",
        id,
        "applicable",
        applicable.size(),
        "verified",
        verified.size(),
        "final",
        Set.of("COMPLETED", "FAILED", "ABORTED").contains(row.get("status")),
        "results",
        results);
  }
}
