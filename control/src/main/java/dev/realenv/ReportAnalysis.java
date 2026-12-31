package dev.realenv;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@Service
class ReportAnalysis {
  record Completed(String id) {}

  private final Store store;
  private final RestClient planner;

  ReportAnalysis(
      Store store, @Value("${planner.url}") String url, @Value("${service.token}") String token) {
    this.store = store;
    var factory = new SimpleClientHttpRequestFactory();
    factory.setConnectTimeout(3000);
    factory.setReadTimeout(50000);
    planner =
        RestClient.builder()
            .baseUrl(url)
            .requestFactory(factory)
            .defaultHeader("Authorization", "Bearer " + token)
            .build();
  }

  // Use a numeric allowlist. Raw samples, environment details and response bodies stay local.
  static ObjectNode metrics(JsonNode data) {
    var facts = ((ObjectNode) data.path("summary")).deepCopy();
    facts.retain(
        List.of("count", "errors", "p95Ms", "meanMs", "errorRate", "throughput", "durationMs"));
    facts
        .fields()
        .forEachRemaining(
            field -> {
              if (!field.getValue().isNumber())
                throw new IllegalArgumentException("Invalid metric");
            });
    int passed = 0, failed = 0, insufficient = 0;
    for (var row : data.path("results")) {
      switch (row.path("verdict").asText()) {
        case "PASS" -> passed++;
        case "FAIL" -> failed++;
        default -> insufficient++;
      }
    }
    return facts.put("passed", passed).put("failed", failed).put("insufficient", insufficient);
  }

  // Only the first accepted completion publishes the event. External calls run after commit.
  @Async
  @TransactionalEventListener
  public void analyze(Completed event) {
    String original =
        (String) store.one("select outcome from lab_run where run_id=?", event.id()).get("outcome");
    var data = (ObjectNode) store.read(original);
    if (!"PENDING".equals(data.at("/analysis/status").asText())) return;
    try {
      var result =
          planner
              .post()
              .uri("/internal/v1/report-analysis")
              .body(metrics(data))
              .retrieve()
              .body(ObjectNode.class);
      if (result == null || !result.path("observations").isArray())
        throw new IllegalArgumentException("Missing advice");
      data.set("analysis", result.put("status", "READY"));
    } catch (RestClientException | IllegalArgumentException ex) {
      data.putObject("analysis").put("status", "UNAVAILABLE");
    }
    store.db.update(
        "update lab_run set outcome=? where run_id=? and outcome=?",
        store.json(data),
        event.id(),
        original);
  }
}
