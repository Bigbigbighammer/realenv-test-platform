package dev.realenv;

import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
class PlanningJobs {
  private final Store s;

  PlanningJobs(Store store) {
    this.s = store;
  }

  record Request(String versionId, String strategy, Boolean useKnowledge) {}

  @PostMapping("/projects/{project}/plans")
  @ResponseStatus(HttpStatus.ACCEPTED)
  @Transactional
  Object enqueue(
      @PathVariable String project,
      @RequestHeader("Idempotency-Key") String key,
      @RequestBody Request request) {
    if (key.isBlank()
        || key.length() > 64
        || !Set.of("A", "B", "C").contains(Objects.toString(request.strategy, ""))
        || !Boolean.FALSE.equals(request.useKnowledge))
      throw Fault.bad("请选择 A/B/C 组，关闭经验检索并提供有效幂等键");
    s.lockProject(project);
    String config = s.json(request), digest = s.digest(config);
    var existing =
        s.db.queryForList(
            "select digest,response from idempotency where project_id=? and actor_id='local' and"
                + " operation_key='plan' and request_key=?",
            project,
            key);
    if (!existing.isEmpty()) {
      var row = existing.get(0);
      if (!digest.equals(row.get("digest"))) throw Fault.conflict("幂等键已被不同请求使用");
      return s.read(row.get("response"));
    }
    s.one(
        "select id from source_version where project_id=? and id=? and status='READY'",
        project,
        request.versionId);
    if (!"B".equals(request.strategy)
        && s.db.queryForObject(
                "select count(distinct kind) from source_unit where version_id=?",
                Integer.class,
                request.versionId)
            != 4) throw Fault.bad("A/C 组需要完整的四类资料");
    String id = s.id();
    var ack = Map.of("jobId", id, "status", "QUEUED");
    s.db.update(
        "insert into job(id,version_id,config,status,updated_at)"
            + " values(?,?,?,'QUEUED',current_timestamp)",
        id,
        request.versionId,
        config);
    s.db.update(
        "insert into"
            + " idempotency(id,project_id,actor_id,operation_key,request_key,digest,resource_id,response,expires_at)"
            + " values(?,?,'local','plan',?,?,?,?,?)",
        s.id(),
        project,
        key,
        digest,
        id,
        s.json(ack),
        Timestamp.from(Instant.now().plus(Duration.ofDays(7))));
    return ack;
  }

  @GetMapping("/jobs/{id}")
  Object status(@PathVariable String id) {
    var row =
        s.one(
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
