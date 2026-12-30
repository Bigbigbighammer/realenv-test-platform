package dev.realenv;

import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class KnowledgeService {
  record Candidate(
      String runId, String action, List<String> evidenceIds, Map<String, String> content) {}

  record Review(String decision, String reason, Map<String, String> scope) {}

  record Feedback(String runId, Boolean adopted, Boolean detected, String reason) {}

  record Entry(String id, int revision, String status) {}

  record Hint(String id, int revision, String action, String note) {}

  Object inspect(String id) {
    var row =
        store.one(
            "select project_id,run_id,content,action,status,evidence_ids,revision from knowledge"
                + " where id=?",
            id);
    projects.requireReviewer((String) row.get("project_id"));
    return Map.of(
        "projectId",
        row.get("project_id"),
        "runId",
        row.get("run_id"),
        "note",
        row.get("content"),
        "action",
        row.get("action"),
        "status",
        row.get("status"),
        "evidence",
        store.read(row.get("evidence_ids")),
        "revision",
        row.get("revision"));
  }

  private final Store store;
  private final ReportService reports;
  private final ProjectService projects;

  KnowledgeService(Store store, ReportService reports, ProjectService projects) {
    this.projects = projects;
    this.store = store;
    this.reports = reports;
  }

  @Transactional
  Entry submit(Candidate candidate) {
    String project = reports.project(candidate.runId());
    if (candidate.evidenceIds() == null
        || candidate.evidenceIds().isEmpty()
        || !reports.links(candidate.runId()).values().containsAll(candidate.evidenceIds()))
      throw Fault.bad("需要同一批次的采样证据");
    if (candidate.action() == null
        || candidate.action().isBlank()
        || candidate.action().length() > 160
        || candidate.content() == null
        || !candidate.content().keySet().equals(Set.of("note"))) throw Fault.bad("请提供操作和经验说明");
    String note = ApprovalService.reason(candidate.content().get("note"));
    String id = store.id();
    store.db.update(
        """
        insert into knowledge(id,project_id,run_id,action,evidence_ids,content,status,revision)
        values(?,?,?,?,?,?,'CANDIDATE',1)
        """,
        id,
        project,
        candidate.runId(),
        candidate.action().strip(),
        store.json(candidate.evidenceIds()),
        note);
    return new Entry(id, 1, "CANDIDATE");
  }

  @Transactional
  Entry review(String id, String actor, Review request) {
    if (!"reviewer".equals(actor)) throw new Fault(403, "FORBIDDEN", "请通过审核端处理");
    var row =
        store.one("select project_id,status,revision from knowledge where id=? for update", id);
    projects.requireReviewer((String) row.get("project_id"));
    if (!Map.of("projectId", row.get("project_id")).equals(request.scope()))
      throw Fault.bad("经验范围不匹配");
    String next =
        switch (Objects.toString(request.decision(), "")) {
          case "APPROVE" -> "ACTIVE";
          case "REJECT" -> "REJECTED";
          case "DISABLE" -> "DISABLED";
          default -> throw Fault.bad("审核动作无效");
        };
    String required = next.equals("DISABLED") ? "ACTIVE" : "CANDIDATE";
    if (!required.equals(row.get("status"))) throw Fault.conflict("经验已被处理");
    store.db.update(
        "update knowledge set status=?,revision=revision+1,scope=?,reason=? where id=?",
        next,
        store.json(request.scope()),
        ApprovalService.reason(request.reason()),
        id);
    return new Entry(id, ((Number) row.get("revision")).intValue() + 1, next);
  }

  List<Hint> search(String project, String q) {
    String term = q.strip().toLowerCase(Locale.ROOT);
    return store
        .db
        .query(
            """
            select id,revision,action,content from knowledge where project_id=? and status='ACTIVE'
            order by created_at desc,id
            """,
            (r, i) -> new Hint(r.getString(1), r.getInt(2), r.getString(3), r.getString(4)),
            project)
        .stream()
        .filter(h -> (h.action() + " " + h.note()).toLowerCase(Locale.ROOT).contains(term))
        .toList();
  }

  List<Hint> approved(String project, List<String> ids) {
    if (ids == null || ids.isEmpty() || ids.size() > 5 || new HashSet<>(ids).size() != ids.size())
      throw Fault.bad("请选择 1 至 5 条不同的已审核经验");
    var hints = search(project, "").stream().filter(h -> ids.contains(h.id())).toList();
    if (hints.size() != ids.size()) throw Fault.conflict("所选经验不可用，请刷新");
    return hints;
  }

  @Transactional
  Map<String, String> feedback(String id, Feedback request) {
    var row =
        store.one("select status,project_id,revision from knowledge where id=? for update", id);
    if (!"ACTIVE".equals(row.get("status"))
        || !reports.project(request.runId()).equals(row.get("project_id"))
        || request.adopted() == null) throw Fault.bad("仅限本项目有效版本");
    if (!store
        .db
        .queryForList(
            "select id from knowledge_feedback where knowledge_id=? and run_id=?",
            id,
            request.runId())
        .isEmpty()) throw Fault.conflict("该批次已记录反馈");
    String feedbackId = store.id();
    store.db.update(
        """
        insert into knowledge_feedback(id,knowledge_id,revision,run_id,adopted,detected,reason)
        values(?,?,?,?,?,?,?)
        """,
        feedbackId,
        id,
        row.get("revision"),
        request.runId(),
        request.adopted(),
        request.detected(),
        request.reason() == null ? null : ApprovalService.reason(request.reason()));
    return Map.of("id", feedbackId);
  }
}
