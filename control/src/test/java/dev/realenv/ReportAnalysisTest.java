package dev.realenv;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

class ReportAnalysisTest {
  @ParameterizedTest
  @ValueSource(ints = {200, 503})
  void sendsOnlyMeasurementsAndKeepsVerdicts(int status) throws Exception {
    var received = new AtomicReference<String>();
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/internal/v1/report-analysis",
        x -> {
          received.set(new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
          var result = "{\"observations\":[\"sample\"]}".getBytes(StandardCharsets.UTF_8);
          x.getResponseHeaders().add("Content-Type", "application/json");
          x.sendResponseHeaders(status, result.length);
          x.getResponseBody().write(result);
          x.close();
        });
    server.start();
    try {
      var db = mock(JdbcTemplate.class);
      var store = new Store(db, new ObjectMapper());
      var raw =
          """
{"analysis":{"status":"PENDING"},"jtl":"private","summary":{"count":2,"secret":"private"},"results":[{"verdict":"FAIL"},{"verdict":"PASS"}]}
""";
      when(db.queryForList("select outcome from lab_run where run_id=?", "r"))
          .thenReturn(java.util.List.of(Map.of("outcome", raw)));
      var service =
          new ReportAnalysis(
              store, "http://127.0.0.1:" + server.getAddress().getPort(), "local-test");
      service.analyze(new ReportAnalysis.Completed("r"));
      assertThat(received.get()).doesNotContain("private", "secret", "jtl");
      assertThat(store.read(received.get()).path("failed").asInt()).isOne();
      var body = ArgumentCaptor.forClass(String.class);
      verify(db)
          .update(
              eq("update lab_run set outcome=? where run_id=? and outcome=?"),
              body.capture(),
              eq("r"),
              eq(raw));
      var saved = store.read(body.getValue());
      assertThat(saved.path("results")).isEqualTo(store.read(raw).path("results"));
      assertThat(saved.at("/analysis/status").asText())
          .isEqualTo(status == 200 ? "READY" : "UNAVAILABLE");
    } finally {
      server.stop(0);
    }
  }
}
