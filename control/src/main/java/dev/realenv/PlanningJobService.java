package dev.realenv;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class PlanningJobService {
  private final Store store;
  private final ProjectService projects;

  PlanningJobService(Store store, ProjectService projects) {
    this.store = store;
    this.projects = projects;
  }

  record Request(String versionId, String strategy, Boolean useKnowledge) {}

  List<Map<String, Object>> list(String project) {
    return store.db.queryForList(
        """
select id,status from job where version_id in (select id from source_version where project_id=?)
order by created_at desc,id
""",
        project);
  }

  @Transactional
  Object enqueue(String project, String key, Request request) {
    if (key.isBlank()
        || key.length() > 64
        || !Set.of("A", "B", "C").contains(Objects.toString(request.strategy, ""))
        || !Boolean.FALSE.equals(request.useKnowledge))
      throw Fault.bad("请选择 A/B/C 组，关闭经验检索并提供有效幂等键");
    store.lockProject(project);
    String config = store.json(request), digest = store.digest(config);
    var existing =
        store.db.queryForList(
            "select digest,response from idempotency where project_id=? and actor_id='local' and"
                + " operation_key='plan' and request_key=?",
            project,
            key);
    if (!existing.isEmpty()) {
      var row = existing.get(0);
      if (!digest.equals(row.get("digest"))) throw Fault.conflict("幂等键已被不同请求使用");
      return store.read(row.get("response"));
    }

    projects.requireReadyVersion(project, request.versionId(), !"B".equals(request.strategy()));
    String id = store.id();
    var ack = Map.of("jobId", id, "status", "QUEUED");
    store.db.update(
        "insert into job(id,version_id,config,status,updated_at)"
            + " values(?,?,?,'QUEUED',current_timestamp)",
        id,
        request.versionId,
        config);
    store.db.update(
        "insert into"
            + " idempotency(id,project_id,actor_id,operation_key,request_key,digest,resource_id,response,expires_at)"
            + " values(?,?,'local','plan',?,?,?,?,?)",
        store.id(),
        project,
        key,
        digest,
        id,
        store.json(ack),
        Timestamp.from(Instant.now().plus(Duration.ofDays(7))));
    return ack;
  }

  Map<String, Object> status(String id) {
    var row =
        store.one(
            "select j.status,j.error_code,p.id from job j left join plan_version p on p.job_id=j.id"
                + " where j.id=?",
            id);
    var result = new HashMap<String, Object>();
    result.put("jobId", id);
    result.put("status", row.get("status"));
    if (row.get("error_code") != null) result.put("errorCode", row.get("error_code"));
    if (row.get("id") != null) result.put("planId", row.get("id"));
    return result;
  }
}
