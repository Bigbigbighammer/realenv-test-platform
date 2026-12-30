package dev.realenv;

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

  private final RequestKeys keys;
  private final KnowledgeService knowledge;

  PlanningJobService(
      Store store, ProjectService projects, RequestKeys keys, KnowledgeService knowledge) {
    this.knowledge = knowledge;
    this.keys = keys;
    this.store = store;
    this.projects = projects;
  }

  @com.fasterxml.jackson.annotation.JsonInclude(
      com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
  record Request(String versionId, String strategy, Boolean useKnowledge, List<String> entryIds) {
    Request(String versionId, String strategy, Boolean useKnowledge) {
      this(versionId, strategy, useKnowledge, null);
    }
  }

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
    if (!Set.of("A", "B", "C").contains(Objects.toString(request.strategy, ""))
        || request.useKnowledge() == null
        || (request.useKnowledge() && !"C".equals(request.strategy()))
        || (!request.useKnowledge() && request.entryIds() != null))
      throw Fault.bad("请选择 A/B/C 组，只有 C 组支持显式选择经验");
    String config = store.json(request);
    var submission = keys.lock(project, "plan", key, config);
    var replay = keys.replay(submission);
    if (replay != null) return replay;
    if (request.useKnowledge()) knowledge.approved(project, request.entryIds());
    projects.requireReadyVersion(project, request.versionId(), !"B".equals(request.strategy()));
    String id = store.id();
    var ack = Map.of("jobId", id, "status", "QUEUED");
    store.db.update(
        "insert into job(id,version_id,config,status,updated_at)"
            + " values(?,?,?,'QUEUED',current_timestamp)",
        id,
        request.versionId,
        config);
    keys.save(submission, id, ack);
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
