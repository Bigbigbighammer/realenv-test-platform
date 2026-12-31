package dev.realenv;

import static org.assertj.core.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(
    properties = {"spring.datasource.url=jdbc:h2:mem:case_tests;MODE=MySQL;DATABASE_TO_LOWER=TRUE"})
@Transactional
class PlanWriterTest {
  @Autowired Store store;
  @Autowired PlanWriter writer;
  @Autowired Plans plans;
  @Autowired PlanningJobs jobs;

  @BeforeEach
  void seed() {
    store.db.update(
        "insert into project(id,name,owner_id,status) values('p','demo','local','ACTIVE')");
    store.db.update(
        """
        insert into source_version(id,project_id,version,manifest,digest,parser_version,status)
        values('v','p',1,'[]','hash','md-1','READY')
        """);
    for (String kind : new String[] {"PRD", "API"}) {
      store.db.update(
          """
          insert into source_unit(id,version_id,kind,locator,digest,content)
          values(?,'v',?,'{}','hash','AC-07 expected')
          """,
          kind,
          kind);
    }
    store.db.update(
        """
        insert into job(id,version_id,config,status,updated_at)
        values('j','v','{"strategy":"B"}','RUNNING',current_timestamp)
        """);
  }

  private ObjectNode scenario(String suffix) {
    ObjectNode item =
        (ObjectNode)
            store.read(
                """
{"criterionCode":"AC-07","title":"Preview","sourceId":"PRD",
 "action":"check preview","expected":"expected","routes":["POST /files","GET /preview"],
 "steps":[{"stepNo":1,"action":"http.request","dependsOn":[]},
          {"stepNo":2,"action":"http.request","dependsOn":[1]}],
 "assertion":{"metric":"visibleDelayMs","operator":"lte","value":5000}}
""");
    return item.put("code", "AC-07-" + suffix);
  }

  @Test
  void oneCriterionCanHaveMultipleCasesAndSteps() {
    var cases = store.mapper.createArrayNode().add(scenario("01")).add(scenario("02"));
    writer.save("p", "v", "j", cases, "B");
    String id = store.db.queryForObject("select id from plan_version", String.class);
    JsonNode view = store.mapper.valueToTree(plans.detail(id));
    assertThat(view.path("matrix").size()).isEqualTo(1);
    assertThat(view.at("/matrix/0/caseIds").size()).isEqualTo(2);
    assertThat(view.at("/matrix/0/covered").asBoolean()).isTrue();
    assertThat(store.db.queryForObject("select count(*) from case_step", Integer.class))
        .isEqualTo(4);
    assertThat(
            store.db.queryForObject(
                "select count(*) from assertion where expected='5000' and required_steps='[1,2]'",
                Integer.class))
        .isEqualTo(2);
  }

  @Test
  void preservesLongReviewNotesWithoutInflatingIssueKind() {
    String reason = "需要确认返回值".repeat(20);
    var item = scenario("01").put("issue", reason);
    item.putArray("steps");
    writer.save("p", "v", "j", store.mapper.createArrayNode().add(item), "B");
    String id = store.db.queryForObject("select id from plan_version", String.class);
    JsonNode view = store.mapper.valueToTree(plans.detail(id));
    assertThat(view.at("/cases/0/issue").asText()).isEqualTo(reason);
    assertThat(view.at("/matrix/0/covered").asBoolean()).isFalse();
  }

  @ParameterizedTest
  @ValueSource(strings = {"A", "B", "C"})
  void acceptsExistingPrdAndApiVersionsForAllStrategies(String strategy) {
    var request = new PlanningJobService.Request("v", strategy, false);
    JsonNode ack = store.mapper.valueToTree(jobs.enqueue("p", "x", request));
    assertThat(ack.path("status").asText()).isEqualTo("QUEUED");
    assertThat(ack.path("jobId").asText()).isNotBlank();
  }

  @ParameterizedTest
  @ValueSource(strings = {"PRD", "API"})
  void rejectsMissingRequiredSourcesBeforeEnqueue(String missing) {
    store.db.update("delete from source_unit where version_id='v' and kind=?", missing);
    var request = new PlanningJobService.Request("v", "C", false);
    assertThatThrownBy(() -> jobs.enqueue("p", "x", request)).isInstanceOf(Fault.class);
  }

  @Test
  void rejectsForwardDependency() {
    var item = scenario("01");
    ((ObjectNode) item.at("/steps/0")).putArray("dependsOn").add(2);
    var cases = store.mapper.createArrayNode().add(item);
    assertThatThrownBy(() -> writer.save("p", "v", "j", cases, "B")).isInstanceOf(Fault.class);
  }
}
