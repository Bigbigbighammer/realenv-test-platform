package dev.realenv;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(
    properties = {
      "spring.datasource.url=jdbc:h2:mem:simulation;MODE=MySQL;DATABASE_TO_LOWER=TRUE",
      "REALENV_USER_TOKEN=test-user",
      "REALENV_LOCAL_STAGES=true",
      "REALENV_REVIEWER_TOKEN=test-reviewer",
      "REALENV_MEMBER_ID=guest",
      "REALENV_MEMBER_TOKEN=test-guest"
    })
@AutoConfigureMockMvc
class SimulationFlowTest {
  @MockBean SimulationWorker worker;
  // Scheduled lease expiry also reads the clock before test setup and between tests.
  @SpyBean Clock clock;
  @Autowired MockMvc mvc;
  @Autowired Store store;
  @Autowired PlanWriter writer;
  @Autowired PlanService plans;
  @Autowired ApprovalService approvals;
  @Autowired RunService runs;
  @Autowired LabService lab;
  @Autowired ScriptService scripts;
  @Autowired ReportService reports;
  @Autowired KnowledgeService knowledge;
  private final Instant start = Instant.parse("2026-06-01T07:00:00Z");
  private String plan;
  private String project;
  private ObjectNode input;
  private static final String REVIEW = "/approvals/%s/review";
  private static final Map<String, String> YES = Map.of("decision", "APPROVE", "reason", "模拟范围一致");

  @BeforeEach
  void setup() throws Exception {
    time(0);
    project = store.id();
    String version = store.id(), source = store.id(), job = store.id();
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
    store.db.update(
        """
        insert into source_unit(id,version_id,kind,locator,digest,content)
        values(?,?,'PRD','{}','hash','AC-01 ready')
        """,
        source,
        version);
    store.db.update(
        """
        insert into job(id,version_id,config,status,updated_at)
        values(?,?,'{"strategy":"A"}','RUNNING',current_timestamp)
        """,
        job,
        version);
    var cases = store.mapper.createArrayNode();
    cases
        .addObject()
        .put("sourceId", source)
        .put("code", "AC-01")
        .put("title", "preview")
        .put("action", "upload")
        .put("expected", "ready")
        .putArray("routes")
        .add("POST /files")
        .add("GET /files/{id}/preview");
    writer.save(project, version, job, cases, "A");
    plan = plans.list(project).get(0).id();
    plans.publish(plan, 1);
    var env =
        send(
            "test-user",
            "/projects/" + project + "/environments",
            Map.of(
                "name",
                "demo",
                "kind",
                "SIM",
                "secretRef",
                "none",
                "policy",
                Map.of("adapter", "file-demo-v1")),
            201);
    input =
        (ObjectNode)
            store.read(
                """
{"mode":"VERIFY","scope":{"routes":["POST /files","GET /files/{id}/preview"],
"tenantId":"demo-tenant","accounts":["demo-user"],"samples":["demo-file"]},
"budget":{"maxRps":1,"concurrency":1,"maxRequests":2,"errorLimit":1,"maxBytes":4096}}
""");
    input
        .put("planId", plan)
        .put("envId", env.path("id").asText())
        .put("startsAt", start.toString())
        .put("expiresAt", start.plusSeconds(60).toString());
  }

  private void time(long seconds) {
    when(clock.instant()).thenReturn(start.plusSeconds(seconds));
  }

  private JsonNode send(String actor, String path, Object body, int expected) throws Exception {
    var response =
        mvc.perform(
                post("/api/v1" + path)
                    .header("Authorization", "Bearer " + actor)
                    .header("Idempotency-Key", "once")
                    .contentType("application/json")
                    .content(store.json(body)))
            .andReturn()
            .getResponse();
    assertThat(response.getStatus()).isEqualTo(expected);
    return store.mapper.readTree(response.getContentAsByteArray());
  }

  private String apply() throws Exception {
    var approval = send("test-user", "/approvals", input, 201);
    assertThat(approval.path("status").asText()).isEqualTo("PENDING");
    return approval.path("id").asText();
  }

  private RunService.Start approved() throws Exception {
    String id = apply();
    var approval = send("test-reviewer", REVIEW.formatted(id), YES, 200);
    assertThat(approval.path("status").asText()).isEqualTo("APPROVED");
    return new RunService.Start(plan, id);
  }

  private String launch() throws Exception {
    return send("test-user", "/runs", approved(), 202).path("runId").asText();
  }

  @Test
  void editedEnvironmentIsPinnedAndRetiredWithoutLosingHistory() throws Exception {
    var prefix = "/projects/" + project + "/";
    var target =
        (ObjectNode)
            store.read(
                """
{"name":"local","revision":0,"protocol":"http","address":"127.0.0.1","port":19091,"basePath":"/api","headers":{"X-Test":"${TEAM}"},"variables":{"TEAM":"demo"},"auth":"bearer","credential":"REALENV_AUTH_TEST"}
""");
    send("test-user", prefix + "targets", target.deepCopy().put("port", 65536), 422);
    send("test-user", prefix + "targets", target.deepCopy().put("credential", "invalid"), 422);
    var id = send("test-user", prefix + "targets", target, 200).path("id").asText();
    var path = prefix + "environments/" + id;
    target.put("revision", 1).put("port", 19092);
    send("test-user", path + "/edit", target, 200);
    send("test-user", path + "/edit", target, 409);
    var detail = plans.detail(plan);
    var stage =
        new SimulationPolicy.LocalStage(
            detail.revision(), List.of(List.of(detail.cases().get(0).path("id").asText())), 0);
    var ack =
        send(
            "test-user",
            "/local-stages",
            new RunService.StageStart(plan, "VERIFY", stage, null, id, 2),
            202);
    var run = ack.path("runId").asText();
    var snapshot = approvals.get(ack.path("approvalId").asText()).snapshot();
    assertThat(snapshot.scope().target().port()).isEqualTo(19092);
    send("test-user", path + "/delete?revision=2", Map.of(), 409);
    runs.stop(run, new RunService.Stop("done"));
    send("test-user", path + "/delete?revision=2", Map.of(), 204);
    assertThat(approvals.environments(project)).hasSize(1);
    assertThat(approvals.list(project).get(0).snapshot()).isEqualTo(snapshot);
  }

  @Test
  void onlyProjectLoopbackCanBeDefault() {
    assertThatThrownBy(() -> approvals.chooseLab(project, input.path("envId").asText()))
        .isInstanceOf(Fault.class);
    var labId =
        approvals
            .register(
                project,
                new ApprovalService.Environment(
                    "test", "SIM", Map.of("adapter", "jmeter-local-v1"), "none"))
            .get("id");
    approvals.chooseLab(project, labId);
    approvals.chooseLab(project, labId);
    assertThat(
            store
                .mapper
                .valueToTree(approvals.environments(project))
                .findValues("defaultLab")
                .stream()
                .filter(JsonNode::asBoolean)
                .count())
        .isEqualTo(1);
  }

  @Test
  void localStageIsAtomicRestrictedAndIdempotent() throws Exception {
    var detail = plans.detail(plan);
    var id = detail.cases().get(0).path("id").asText();
    var stage = new SimulationPolicy.LocalStage(detail.revision(), List.of(List.of(id)), 0);
    var body = new RunService.StageStart(plan, "VERIFY", stage, null);
    send("test-user", "/local-stages", new RunService.StageStart(plan, "LOAD", stage, null), 422);
    send(
        "test-user",
        "/local-stages",
        new RunService.StageStart(
            plan,
            "VERIFY",
            new SimulationPolicy.LocalStage(detail.revision(), List.of(List.of(id, id)), 0),
            null),
        422);
    input.withObject("/scope").set("localStage", store.mapper.valueToTree(stage));
    send("test-user", "/approvals", input, 422);
    var pool = Executors.newFixedThreadPool(2);
    JsonNode response;
    try {
      Callable<JsonNode> submit = () -> send("test-user", "/local-stages", body, 202);
      var first = pool.submit(submit);
      var second = pool.submit(submit);
      response = first.get(10, TimeUnit.SECONDS);
      assertThat(second.get(10, TimeUnit.SECONDS)).isEqualTo(response);
    } finally {
      pool.shutdownNow();
    }
    assertThat(approvals.list(project)).hasSize(1);
    assertThat(approvals.list(project).get(0).snapshot().scope().localStage()).isEqualTo(stage);
    assertThat(runs.get(response.path("runId").asText()).status()).isEqualTo("RUNNING");
    assertThatThrownBy(() -> runs.startStage("other", body)).isInstanceOf(Fault.class);
  }

  @Test
  void phaseCatalogueExcludesWritesFromPerformanceAndDoesNotApprovePreview() {
    var cases = store.mapper.valueToTree(scripts.phases(plan)).path("cases");
    assertThat(cases.get(0).path("functional").asBoolean()).isTrue();
    assertThat(cases.get(0).path("performance").asBoolean()).isFalse();
    assertThatThrownBy(
            () ->
                scripts.preview(
                    plan, new ScriptService.Preview("VERIFY", List.of("POST /files"), null)))
        .isInstanceOf(Fault.class);
    assertThat(approvals.list(project)).isEmpty();
  }

  @Test
  void loadRequiresCompleteReadOnlyScenariosAndBoundedWeights() throws Exception {
    input.put("mode", "LOAD");
    input.set(
        "load",
        store.read(
            """
            {"stages":[{"durationSeconds":2,"targetRps":1,"concurrency":1}],
            "weights":{"sample":100},"isolationRef":"loopback","stopRules":{"errors":1}}
            """));
    var request = store.mapper.treeToValue(input, SimulationPolicy.Request.class);
    var read =
        List.of(new SimulationPolicy.Scenario("sample", List.of("GET /files/{id}/download"), true));
    SimulationPolicy.validate(request, true);
    SimulationPolicy.checkLoad(request, read);
    assertThatThrownBy(() -> SimulationPolicy.validate(request, false)).isInstanceOf(Fault.class);
    assertThatThrownBy(
            () ->
                SimulationPolicy.checkLoad(
                    request,
                    List.of(new SimulationPolicy.Scenario("sample", List.of("POST /files"), true))))
        .isInstanceOf(Fault.class);
    input.withObject("/load/weights").put("sample", 99);
    assertThatThrownBy(
            () ->
                SimulationPolicy.checkLoad(
                    store.mapper.treeToValue(input, SimulationPolicy.Request.class), read))
        .isInstanceOf(Fault.class);
    input.withObject("/load/weights").put("sample", 100);
    input.withObject("/budget").put("maxRequests", 1);
    assertThatThrownBy(
            () ->
                SimulationPolicy.checkLoad(
                    store.mapper.treeToValue(input, SimulationPolicy.Request.class), read))
        .isInstanceOf(Fault.class);
  }

  @Test
  void labRejectsStaleOwnersAndDuplicatesAndPreservesStop() throws Exception {
    var env =
        approvals.register(
            project,
            new ApprovalService.Environment(
                "lab", "SIM", Map.of("adapter", "jmeter-local-v1"), "none"));
    input.put("envId", env.get("id"));
    String id = launch();
    var lease = lab.lease(id, new LabService.Lease("worker", 1));
    assertThat(lease.get("stop")).isEqualTo(false);
    assertThatThrownBy(() -> lab.lease(id, new LabService.Lease("other", 1)))
        .isInstanceOf(Fault.class);
    String caseId = plans.detail(plan).cases().get(0).path("id").asText();
    var upload = new LabService.Permit("worker", 0, caseId, "POST /files", 10);
    assertThat(
            lab.admit(id, new LabService.Permit("worker", 0, caseId, "GET /files/{id}/preview", 1)))
        .isEqualTo("STOP");
    assertThat(lab.admit(id, upload)).isEqualTo("ALLOW");
    assertThat(lab.admit(id, upload)).isEqualTo("STOP");
    assertThat(runs.get(id).inflight()).isOne();
    assertThat(reports.progress(id))
        .containsEntry("projectId", project)
        .containsEntry("closed", false)
        .containsEntry("cleaned", false);

    runs.stop(id, new RunService.Stop("stop"));
    lab.release(id, "worker", 0, false);
    lab.release(id, "worker", 0, false);
    assertThat(runs.get(id).inflight()).isZero();
    assertThat(
            lab.admit(id, new LabService.Permit("worker", 1, caseId, "GET /files/{id}/preview", 1)))
        .isEqualTo("STOP");
    assertThat(runs.get(id).usedCount()).isOne();
    assertThat(reports.report(id).get("verified")).isEqualTo(0);
    assertThat(reports.progress(id)).containsEntry("closed", true);
  }

  @Test
  void knowledgeRequiresReviewAndEvidenceFromTheSameRun() throws Exception {
    var env =
        approvals.register(
            project,
            new ApprovalService.Environment(
                "lab", "SIM", Map.of("adapter", "jmeter-local-v1"), "none"));
    input.put("envId", env.get("id"));
    String id = launch();
    lab.lease(id, new LabService.Lease("worker", 1));
    var data = store.read("{\"jtl\":\"local sample\",\"cleaned\":true}");
    var event = new LabService.Event(id, "worker", 1, 1, "FAILED", data);
    assertThat(lab.record(id, event)).isTrue();
    assertThat(lab.record(id, event)).isFalse();
    var note = Map.of("note", "verify preview");
    assertThatThrownBy(
            () ->
                knowledge.submit(
                    new KnowledgeService.Candidate(id, "preview", List.of("missing"), note)))
        .isInstanceOf(Fault.class);
    var entry =
        knowledge.submit(
            new KnowledgeService.Candidate(
                id, "preview", List.of(reports.links(id).get("jtl")), note));
    assertThat(knowledge.search(project, "")).isEmpty();
    var scope = Map.of("projectId", project);
    var approve = new KnowledgeService.Review("APPROVE", "checked", scope);
    assertThatThrownBy(() -> knowledge.review(entry.id(), "local", approve))
        .isInstanceOf(Fault.class);
    knowledge.review(entry.id(), "reviewer", approve);
    assertThat(knowledge.search(project, "preview")).hasSize(1);
    assertThat(knowledge.search("another", "")).isEmpty();
    knowledge.feedback(entry.id(), new KnowledgeService.Feedback(id, true, true, "retest"));
    knowledge.review(
        entry.id(), "reviewer", new KnowledgeService.Review("DISABLE", "obsolete", scope));
    assertThat(knowledge.search(project, "")).isEmpty();
  }

  @Test
  void scopedMembersCannotReadOtherProjectsOrGrantRoles() throws Exception {
    var path = "/api/v1/projects/" + project + "/resources?kind=PLAN";
    var grant = "/projects/" + project + "/members";
    var viewer = Map.of("userId", "guest", "role", "VIEWER");
    assertThat(
            mvc.perform(get(path).header("Authorization", "Bearer test-guest"))
                .andReturn()
                .getResponse()
                .getStatus())
        .isEqualTo(403);
    send("test-user", grant, viewer, 201);
    assertThat(
            mvc.perform(get(path).header("Authorization", "Bearer test-guest"))
                .andReturn()
                .getResponse()
                .getStatus())
        .isEqualTo(200);
    assertThat(
            mvc.perform(
                    get(path.replace(project, store.id()))
                        .header("Authorization", "Bearer test-guest"))
                .andReturn()
                .getResponse()
                .getStatus())
        .isEqualTo(403);
    assertThat(
            mvc.perform(post("/api/v1" + grant).header("Authorization", "Bearer test-guest"))
                .andReturn()
                .getResponse()
                .getStatus())
        .isEqualTo(403);
    send("test-user", grant, Map.of("userId", "reviewer", "role", "VIEWER"), 201);
    send("test-reviewer", REVIEW.formatted(apply()), YES, 403);
  }

  @Test
  void separateReviewerAndOneDecisionOnly() throws Exception {
    String id = apply();
    var denied = send("test-user", REVIEW.formatted(id), YES, 403);
    assertThat(
            store.db.queryForList(
                "select actor_id from audit_event where request_id=? and action='REVIEW_DENIED'",
                String.class,
                denied.path("requestId").asText()))
        .containsExactly("local");
    assertThat(approvals.get(id).status()).isEqualTo("PENDING");
    send("test-user", "/runs", new RunService.Start(plan, id), 409);
    send("test-reviewer", "/approvals", input, 403);
    send(
        "test-reviewer", REVIEW.formatted(id), Map.of("decision", "REJECT", "reason", "超出预期"), 200);
    send("test-reviewer", REVIEW.formatted(id), YES, 409);
    send("test-user", "/runs", new RunService.Start(plan, id), 409);
    assertThat(approvals.get(id).status()).isEqualTo("REJECTED");
  }

  @Test
  void scopeMustBeExplicitAndComplete() throws Exception {
    send("test-user", "/approvals", input.deepCopy().put("mode", "LOAD"), 422);
    var wrong = input.deepCopy();
    wrong.withObject("/scope").put("tenantId", "other");
    send("test-user", "/approvals", wrong, 422);
    for (String route : List.of("GET /files/{id}/preview", "GET /messages", "POST /files")) {
      wrong = input.deepCopy();
      wrong.withObject("/scope").putArray("routes").add(route);
      send("test-user", "/approvals", wrong, 422);
    }
    input.withObject("/budget").put("maxRequests", 1.5);
    send("test-user", "/approvals", input, 422);
    assertThat(approvals.list(project)).isEmpty();
  }

  @Test
  void rejectsWrongTimeWindow() throws Exception {
    input.put("startsAt", start.plusSeconds(3).toString());
    var request = approved();
    send("test-user", "/runs", request, 409);
    time(60);
    send("test-user", "/runs", request, 409);
    assertThat(approvals.get(request.approvalId()).status()).isEqualTo("EXPIRED");
  }

  @Test
  void concurrentStartReplaysInitialAckWithoutDoublingBudget() throws Exception {
    var request = approved();
    var pool = Executors.newFixedThreadPool(2);
    var barrier = new CyclicBarrier(2);
    try {
      Callable<JsonNode> task =
          () -> {
            barrier.await(5, TimeUnit.SECONDS);
            return send("test-user", "/runs", request, 202);
          };
      var first = pool.submit(task);
      var second = pool.submit(task);
      var ack = first.get(10, TimeUnit.SECONDS);
      assertThat(ack).isEqualTo(second.get(10, TimeUnit.SECONDS));
      assertThat(runs.list(project)).hasSize(1);
      String id = ack.path("runId").asText();
      assertThatThrownBy(() -> runs.start("new", request)).isInstanceOf(Fault.class);
      send("test-user", "/runs", new RunService.Start(plan, "different"), 409);
      time(1);
      runs.tick(id);
      runs.tick(id);
      assertThat(runs.get(id).usedCount()).isOne();
      time(2);
      runs.tick(id);
      assertThat(runs.get(id).status()).isEqualTo("COMPLETED");
      assertThat(runs.get(id).usedCount()).isEqualTo(2);
      assertThat(send("test-user", "/runs", request, 202)).isEqualTo(ack);
    } finally {
      pool.shutdownNow();
    }
  }

  @Test
  void repeatedStopPreventsFurtherDispatch() throws Exception {
    String id = launch();
    time(1);
    runs.tick(id);
    var stopped = send("test-user", "/runs/" + id + "/stop", Map.of("reason", "人工中止"), 202);
    assertThat(stopped.path("status").asText()).isEqualTo("ABORTED");
    time(2);
    runs.tick(id);
    assertThat(send("test-user", "/runs/" + id + "/stop", Map.of("reason", "再次中止"), 202))
        .isEqualTo(stopped);
    assertThat(runs.get(id).usedCount()).isOne();
  }

  @Test
  void expiryDuringSimulationStopsSecondStep() throws Exception {
    input.put("expiresAt", start.plusSeconds(2).toString());
    String id = launch();
    time(1);
    runs.tick(id);
    time(2);
    runs.tick(id);
    assertThat(runs.get(id).status()).isEqualTo("FAILED");
    assertThat(runs.get(id).usedCount()).isOne();
  }

  @Test
  void archivingPlanRevokesSimulation() throws Exception {
    String id = launch();
    store.db.update("update plan_version set status='ARCHIVED',active_key=null where id=?", plan);
    time(1);
    runs.tick(id);
    assertThat(runs.get(id).status()).isEqualTo("FAILED");
    assertThat(runs.get(id).usedCount()).isZero();
  }

  @Test
  void cannotUseAnotherProjectsEnvironment() throws Exception {
    String other = store.id();
    store.db.update(
        "insert into project(id,name,owner_id,status) values(?,?,'local','ACTIVE')", other, other);
    var env =
        approvals.register(
            other,
            new ApprovalService.Environment(
                "demo", "SIM", Map.of("adapter", "file-demo-v1"), "none"));
    input.put("envId", env.get("id"));
    send("test-user", "/approvals", input, 404);
    assertThat(approvals.list(project)).isEmpty();
  }

  @Test
  void expiredLeaseClosesGate() throws Exception {
    String id = launch();
    time(15);
    runs.tick(id);
    assertThat(runs.get(id).status()).isEqualTo("FAILED");
    assertThat(runs.get(id).usedCount()).isZero();
  }

  @Test
  void stopsBeforeRequestLimit() throws Exception {
    input.withObject("/budget").put("maxRequests", 1);
    String id = launch();
    time(1);
    runs.tick(id);
    time(2);
    runs.tick(id);
    assertThat(runs.get(id).status()).isEqualTo("FAILED");
    assertThat(runs.get(id).usedCount()).isOne();
  }

  @Test
  void byteLimitBlocksFirstAction() throws Exception {
    input.withObject("/budget").put("maxBytes", 1);
    String id = launch();
    time(1);
    runs.tick(id);
    assertThat(runs.get(id).status()).isEqualTo("FAILED");
    assertThat(runs.get(id).usedCount()).isZero();
  }
}
