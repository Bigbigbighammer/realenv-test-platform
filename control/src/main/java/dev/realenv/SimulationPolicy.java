package dev.realenv;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Instant;
import java.util.*;

/** A closed set of simulated operations. No host, credentials, request bodies or transports. */
final class SimulationPolicy {
  static final String ADAPTER = "file-demo-v1";
  static final Map<String, String> ACTIONS =
      Map.of(
          "GET /files/{id}/download", "READ",
          "GET /files/{id}/preview", "READ",
          "POST /files", "WRITE");
  static final Scope IDENTITY =
      new Scope(List.of(), List.of("demo-user"), "demo-tenant", List.of("demo-file"));
  static final Budget LIMIT = new Budget(32, 1, 1, 4096, 1);

  record Scope(List<String> routes, List<String> accounts, String tenantId, List<String> samples) {}

  record Budget(int maxRequests, int maxRps, int concurrency, int maxBytes, int errorLimit) {}

  record Request(
      String planId,
      String envId,
      String mode,
      Scope scope,
      Budget budget,
      Instant startsAt,
      Instant expiresAt) {}

  record Scenario(String caseId, List<String> routes, boolean included) {}

  static void validate(Request request) {
    if (!"VERIFY".equals(request.mode())
        || request.startsAt() == null
        || request.expiresAt() == null
        || !request.expiresAt().isAfter(request.startsAt()))
      throw Fault.bad("模拟环境仅支持 VERIFY 和有效的时间范围");
    Scope scope = request.scope();
    if (scope == null
        || !IDENTITY.accounts().equals(scope.accounts())
        || !IDENTITY.tenantId().equals(scope.tenantId())
        || !IDENTITY.samples().equals(scope.samples())
        || scope.routes() == null
        || scope.routes().isEmpty()
        || scope.routes().stream().anyMatch(route -> route == null || !ACTIONS.containsKey(route))
        || new HashSet<>(scope.routes()).size() != scope.routes().size())
      throw Fault.bad("申请范围超出模拟动作目录、账号、租户或样本");
    Budget budget = request.budget();
    if (budget == null
        || budget.maxRequests() < 1
        || budget.maxRequests() > LIMIT.maxRequests()
        || budget.maxBytes() < 1
        || budget.maxBytes() > LIMIT.maxBytes()
        || budget.maxRps() != LIMIT.maxRps()
        || budget.concurrency() != LIMIT.concurrency()
        || budget.errorLimit() != LIMIT.errorLimit()) throw Fault.bad("模拟预算无效，请核对请求上限和字节上限");
  }

  static List<Scenario> select(PlanService.Detail plan, Scope scope) {
    var covered = new HashSet<String>();
    var cases = new ArrayList<Scenario>();
    for (ObjectNode item : plan.cases()) {
      var routes = new ArrayList<String>();
      if ("A".equals(plan.strategy())) {
        item.path("routes").forEach(route -> routes.add(route.asText()));
      } else {
        item.path("steps")
            .forEach(
                step ->
                    routes.add(step.path("method").asText() + " " + step.path("path").asText()));
      }
      // A partial sequence could turn a dependent read into a test against the wrong sample.
      boolean include =
          "READY".equals(item.path("status").asText())
              && !routes.isEmpty()
              && scope.routes().containsAll(routes);
      if (include) covered.addAll(routes);
      cases.add(new Scenario(item.path("id").asText(), List.copyOf(routes), include));
    }
    if (!covered.containsAll(scope.routes())) throw Fault.bad("请只选择有效用例，并包含该用例的全部动作");
    return List.copyOf(cases);
  }

  private SimulationPolicy() {}
}
