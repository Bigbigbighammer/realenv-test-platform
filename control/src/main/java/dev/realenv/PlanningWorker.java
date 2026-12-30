package dev.realenv;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Map;
import java.util.Set;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.client.*;

@Component
class PlanningWorker {
  private static final Set<String> ERRORS =
      Set.of(
          "MODEL_CONFIG",
          "MODEL_AUTH",
          "MODEL_BALANCE",
          "MODEL_LIMIT",
          "MODEL_TIMEOUT",
          "MODEL_UNAVAILABLE",
          "MODEL_OUTPUT",
          "CONTEXT_LIMIT",
          "SENSITIVE_INPUT",
          "INVALID_REFERENCE",
          "INVALID_DEPENDENCY",
          "INCOMPLETE_PLAN",
          "MISSING_SOURCES");
  private final Store store;
  private final PlanWriter writer;
  private final KnowledgeService knowledge;
  private final RestClient planner;

  PlanningWorker(
      Store store,
      PlanWriter writer,
      KnowledgeService knowledge,
      @Value("${planner.url}") String url,
      @Value("${service.token}") String token) {
    this.store = store;
    this.writer = writer;
    this.knowledge = knowledge;
    var factory = new SimpleClientHttpRequestFactory();
    factory.setConnectTimeout(3000);
    factory.setReadTimeout(270_000);
    this.planner =
        RestClient.builder()
            .baseUrl(url)
            .requestFactory(factory)
            .defaultHeader("Authorization", "Bearer " + token)
            .build();
  }

  @EventListener(ApplicationReadyEvent.class)
  public void recover() {
    // A crash may leave a billed request in flight. Never replay it silently.
    for (var row : store.db.queryForList("select id,config from job where status='RUNNING'")) {
      String id = (String) row.get("id");
      if ("A".equals(store.read(row.get("config")).path("strategy").asText())) {
        store.db.update("update job set status='QUEUED' where id=? and status='RUNNING'", id);
      } else {
        fail(id, "INTERRUPTED");
      }
    }
  }

  @Scheduled(fixedDelay = 600, initialDelay = 1500)
  public void poll() {
    var queue =
        store.db.queryForList(
            """
            select j.id,j.version_id,j.config,v.project_id from job j
            join source_version v on j.version_id=v.id
            where j.status='QUEUED' order by j.created_at limit 1
            """);
    if (queue.isEmpty()) return;
    var row = queue.get(0);
    String id = (String) row.get("id");
    if (store.db.update(
            "update job set status='RUNNING',updated_at=current_timestamp where id=? and"
                + " status='QUEUED'",
            id)
        == 0) return;
    try {
      run(
          id,
          (String) row.get("project_id"),
          (String) row.get("version_id"),
          store.read(row.get("config")));
    } catch (RestClientResponseException e) {
      fail(id, classify(e));
    } catch (ResourceAccessException e) {
      fail(id, "PLANNER_OFFLINE");
    } catch (Exception e) {
      LoggerFactory.getLogger(getClass())
          .warn("Job {} failed: {}", id, e.getClass().getSimpleName());
      fail(id, "PLANNING_FAILED");
    }
  }

  private void run(String id, String project, String version, JsonNode config) {
    String strategy = config.path("strategy").asText();
    // Filter before data crosses the service boundary, even for a four-file upload.
    var units =
        store.db.query(
            """
            select * from source_unit where version_id=? and (? <> 'B' or kind in ('PRD','API'))
            order by kind,id
            """,
            (r, index) ->
                Map.of(
                    "id",
                    r.getString("id"),
                    "kind",
                    r.getString("kind"),
                    "content",
                    r.getString("content"),
                    "path",
                    store.read(r.getString("locator")).path("path").asText()),
            version,
            strategy);
    var work =
        new java.util.HashMap<String, Object>(
            Map.of("jobId", id, "versionId", version, "units", units, "config", config));
    if (config.path("useKnowledge").asBoolean()) {
      var ids = new java.util.ArrayList<String>();
      config.path("entryIds").forEach(item -> ids.add(item.asText()));
      work.put("knowledge", knowledge.approved(project, ids));
    }
    JsonNode draft =
        planner.post().uri("/internal/v1/plan-drafts").body(work).retrieve().body(JsonNode.class);
    if (draft == null
        || !id.equals(draft.path("jobId").asText())
        || !version.equals(draft.path("versionId").asText())
        || !draft.path("cases").isArray()
        || draft.get("cases").isEmpty()) throw Fault.bad("规划返回无效");
    writer.save(project, version, id, draft.get("cases"), strategy);
  }

  private String classify(RestClientResponseException ex) {
    if (ex.getStatusCode().value() != 422) return "PLANNING_FAILED";
    try {
      String detail = store.read(ex.getResponseBodyAsString()).path("detail").asText();
      return ERRORS.contains(detail) ? detail : "CHECK_CRITERIA";
    } catch (Fault ignored) {
      return "PLANNING_FAILED";
    }
  }

  private void fail(String id, String error) {
    store.db.update(
        "update job set status='FAILED',error_code=?,updated_at=current_timestamp where id=? and"
            + " status='RUNNING'",
        error,
        id);
  }
}
