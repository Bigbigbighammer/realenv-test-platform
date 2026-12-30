package dev.realenv;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import java.util.List;
import java.util.concurrent.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(
    properties = {
      "spring.datasource.url=jdbc:h2:mem:flow;MODE=MySQL;DATABASE_TO_LOWER=TRUE",
      "REALENV_USER_TOKEN=local-test"
    })
@AutoConfigureMockMvc
class PlanningFlowTest {
  @MockBean PlanningWorker worker;
  @Autowired MockMvc mvc;
  @Autowired Store store;
  @Autowired PlanWriter writer;

  private final String project = java.util.UUID.randomUUID().toString();
  private final String version = java.util.UUID.randomUUID().toString();
  private final String job = java.util.UUID.randomUUID().toString();

  @BeforeEach
  void seed() {
    store.db.update(
        "insert into project(id,name,owner_id,status) values(?,?,'local','ACTIVE')",
        project,
        project);
    store.db.update(
        """
        insert into source_version(id,project_id,version,manifest,digest,parser_version,status)
        values(?,?,1,'[]','hash','md-1','READY')
        """,
        version,
        project);
    for (String kind : List.of("PRD", "API")) {
      store.db.update(
          """
          insert into source_unit(id,version_id,kind,locator,digest,content)
          values(?,?,?,'{}','hash','AC-01 expected')
          """,
          store.id(),
          version,
          kind);
    }
  }

  private ArrayNode draft(String status) {
    store.db.update(
        """
        insert into job(id,version_id,config,status,updated_at)
        values(?,?,'{"strategy":"B"}',?,current_timestamp)
        """,
        job,
        version,
        status);
    String source =
        store.db.queryForObject(
            "select id from source_unit where version_id=? and kind='PRD'", String.class, version);
    var cases = store.mapper.createArrayNode();
    cases
        .addObject()
        .put("sourceId", source)
        .put("code", "AC-01")
        .put("title", "Preview")
        .put("issue", "缺少接口")
        .put("expected", "")
        .putArray("routes");
    return cases;
  }

  private String createPendingPlan() {
    writer.save(project, version, job, draft("RUNNING"), "B");
    return (String) store.one("select id from plan_version where job_id=?", job).get("id");
  }

  private JsonNode detail(String id) throws Exception {
    var result =
        mvc.perform(get("/api/v1/plans/" + id).header("Authorization", "Bearer local-test"))
            .andReturn()
            .getResponse();
    assertThat(result.getStatus()).isEqualTo(200);
    return store.mapper.readTree(result.getContentAsByteArray());
  }

  private MockHttpServletResponse submit(String path, String body) throws Exception {
    return mvc.perform(
            post("/api/v1/" + path)
                .header("Authorization", "Bearer local-test")
                .header("Idempotency-Key", "same-key")
                .contentType("application/json")
                .content(body))
        .andReturn()
        .getResponse();
  }

  private String resolvePath(String id) throws Exception {
    return "plans/" + id + "/issues/" + detail(id).at("/issues/0/id").asText() + "/resolve";
  }

  @Test
  void confirmsOnlyAnAnchoredAlternativeAndFreezesTheReview() throws Exception {
    var cases = draft("RUNNING");
    var item = (com.fasterxml.jackson.databind.node.ObjectNode) cases.get(0);
    var source = item.path("sourceId").asText();
    store.db.update("update source_unit set content='AC-01 expected alternate' where id=?", source);
    item.put("issue", "ambiguous")
        .put("action", "preview")
        .putArray("routes")
        .add("GET /files/{id}/preview");
    var choices = item.putArray("alternatives");
    for (String text : List.of("expected", "alternate"))
      choices
          .addObject()
          .put("text", text)
          .putObject("assertion")
          .put("metric", "business")
          .put("operator", "matches")
          .put("value", text);
    writer.save(project, version, job, cases, "A");
    String id = (String) store.one("select id from plan_version where job_id=?", job).get("id");
    String path = resolvePath(id);
    String body =
        """
{"revision":1,"decision":"CONFIRM","reason":"review","sourceId":"%s","expected":{"text":"expected"}}
"""
            .formatted(source);
    assertThat(submit(path, body.replace(":\"expected\"", ":\"other\"")).getStatus())
        .isEqualTo(422);
    assertThat(submit(path, body).getStatus()).isEqualTo(200);
    assertThat(detail(id).at("/cases/0/status").asText()).isEqualTo("READY");
    assertThat(detail(id).at("/cases/0/expected").asText()).isEqualTo("expected");
    assertThat(submit(path, body).getStatus()).isEqualTo(409);
  }

  private static final String DEFER =
      """
      {"decision":"DEFER","reason":"需要业务确认","revision":1}
      """;

  @Test
  void invalidRevisionCannotBypassOptimisticLock() throws Exception {
    String id = createPendingPlan();
    String path = resolvePath(id);
    for (String revision : List.of("1.5", "4294967297", "true", "\"1\"")) {
      String body =
          """
          {"decision":"DEFER","reason":"需要业务确认","revision":%s}
          """
              .formatted(revision);
      assertThat(submit(path, body).getStatus()).isEqualTo(422);
      assertThat(submit("plans/" + id + "/publish", "{\"revision\":" + revision + "}").getStatus())
          .isEqualTo(422);
    }
    assertThat(detail(id).path("revision").asInt()).isEqualTo(1);
    assertThat(detail(id).at("/issues/0/status").asText()).isEqualTo("PENDING");
  }

  @Test
  void closedReviewRollsBackCaseChange() throws Exception {
    String id = createPendingPlan();
    store.db.update("update review_issue set status='DEFERRED' where version_id=?", version);
    assertThat(submit(resolvePath(id), DEFER).getStatus()).isEqualTo(409);
    JsonNode plan = detail(id);
    assertThat(plan.at("/cases/0/status").asText()).isEqualTo("PENDING");
    assertThat(plan.path("revision").asInt()).isEqualTo(1);
  }

  @Test
  void staleResultCannotCreateDraftForFailedJob() {
    var cases = draft("FAILED");
    assertThatThrownBy(() -> writer.save(project, version, job, cases, "B"))
        .isInstanceOf(Fault.class);
    assertThat(store.db.queryForList("select id from plan_version where job_id=?", job)).isEmpty();
  }

  @Test
  void failedDraftRollsBackAllWrites() {
    var cases = draft("RUNNING");
    cases.addObject().put("sourceId", "missing");
    assertThatThrownBy(() -> writer.save(project, version, job, cases, "B"))
        .isInstanceOf(Fault.class);
    assertThat(store.db.queryForList("select id from plan_version where job_id=?", job)).isEmpty();
    assertThat(store.one("select status from job where id=?", job).get("status"))
        .isEqualTo("RUNNING");
  }

  private List<MockHttpServletResponse> race(String path, String body) throws Exception {
    var pool = Executors.newFixedThreadPool(2);
    try {
      var start = new CyclicBarrier(2);
      Callable<MockHttpServletResponse> send =
          () -> {
            start.await(5, TimeUnit.SECONDS);
            return submit(path, body);
          };
      var first = pool.submit(send);
      var second = pool.submit(send);
      return List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS));
    } finally {
      pool.shutdownNow();
    }
  }

  @Test
  void concurrentDeferralAdvancesExactlyOneRevision() throws Exception {
    String id = createPendingPlan();
    var responses = race(resolvePath(id), DEFER);
    assertThat(responses)
        .extracting(MockHttpServletResponse::getStatus)
        .containsExactlyInAnyOrder(200, 409);
    JsonNode updated = detail(id);
    assertThat(updated.path("revision").asInt()).isEqualTo(2);
    assertThat(updated.at("/issues/0/reason").asText()).isEqualTo("需要业务确认");
    assertThat(updated.at("/cases/0/status").asText()).isEqualTo("DEFERRED");
  }

  @Test
  void concurrentPublishActivatesDraftOnce() throws Exception {
    var cases = draft("RUNNING");
    var item = (com.fasterxml.jackson.databind.node.ObjectNode) cases.get(0);
    item.put("issue", "").put("action", "preview").put("expected", "expected");
    item.putArray("routes").add("GET /preview");
    item.putArray("steps")
        .addObject()
        .put("action", "http.request")
        .put("stepNo", 1)
        .putArray("dependsOn");
    writer.save(project, version, job, cases, "B");
    String id = (String) store.one("select id from plan_version where job_id=?", job).get("id");
    var responses = race("plans/" + id + "/publish", "{\"revision\":1}");
    assertThat(responses)
        .extracting(MockHttpServletResponse::getStatus)
        .containsExactlyInAnyOrder(200, 409);
    JsonNode updated = detail(id);
    assertThat(updated.path("revision").asInt()).isEqualTo(2);
    assertThat(updated.path("status").asText()).isEqualTo("ACTIVE");
  }

  @Test
  void concurrentReplayReturnsOneJob() throws Exception {
    String body =
        """
        {"versionId":"%s","strategy":"B","useKnowledge":false}
        """
            .formatted(version);
    var responses = race("projects/" + project + "/plans", body);
    assertThat(responses).extracting(MockHttpServletResponse::getStatus).containsOnly(202);
    assertThat(store.mapper.readTree(responses.get(0).getContentAsByteArray()))
        .isEqualTo(store.mapper.readTree(responses.get(1).getContentAsByteArray()));
    assertThat(store.db.queryForList("select id from job where version_id=?", version)).hasSize(1);
  }
}
