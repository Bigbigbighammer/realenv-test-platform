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

  record LocalStage(int revision, List<List<String>> groups, int index) {
    List<String> selected(PlanService.Detail plan, String mode) {
      var eligible = stagedCases(plan).stream().filter(Scenario::included).toList();
      var ids = new HashSet<String>();
      for (var item : eligible) ids.add(item.caseId());
      if (revision != plan.revision()) throw Fault.conflict("计划已更新，请刷新阶段");
      if (groups == null
          || groups.isEmpty()
          || groups.size() > ids.size()
          || index < 0
          || index > groups.size()) throw Fault.bad("阶段编号或分组无效");
      for (var group : groups) {
        if (group == null || group.isEmpty()) throw Fault.bad("阶段不能为空");
        for (String id : group) if (!ids.remove(id)) throw Fault.bad("用例重复或不可执行");
      }
      if (!ids.isEmpty()) throw Fault.bad("请给每个可执行用例分配阶段");
      if (index < groups.size() && "VERIFY".equals(mode)) return groups.get(index);
      if (index == groups.size() && "LOAD".equals(mode))
        return eligible.stream().filter(Scenario::loadable).map(Scenario::caseId).toList();
      throw Fault.bad("测试类型与阶段不匹配");
    }

    Scope scope(PlanService.Detail plan, String mode) {
      var ids = selected(plan, mode);
      var routes =
          stagedCases(plan).stream()
              .filter(s -> ids.contains(s.caseId()))
              .flatMap(s -> s.routes().stream())
              .distinct()
              .toList();
      return new Scope(
          routes, IDENTITY.accounts(), IDENTITY.tenantId(), IDENTITY.samples(), this, null);
    }
  }

  @com.fasterxml.jackson.annotation.JsonInclude(
      com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
  record Scope(
      List<String> routes,
      List<String> accounts,
      String tenantId,
      List<String> samples,
      LocalStage localStage,
      TargetService.Target target) {
    Scope withTarget(TargetService.Target config) {
      return new Scope(routes, accounts, tenantId, samples, localStage, config);
    }

    Scope(List<String> routes, List<String> accounts, String tenantId, List<String> samples) {
      this(routes, accounts, tenantId, samples, null, null);
    }
  }

  record Budget(int maxRequests, int maxRps, int concurrency, int maxBytes, int errorLimit) {}

  static final String LAB = "jmeter-local-v1";
  static final List<String> SAMPLES =
      java.util.stream.Stream.concat(
              java.util.stream.Stream.of(
                  "demo-file", "slow", "interrupted", "bad-state", "denied-bypass"),
              java.util.stream.IntStream.rangeClosed(1, 12)
                  .mapToObj(i -> String.format(Locale.ROOT, "defect-%02d", i)))
          .toList();
  static final Budget LAB_LIMIT = new Budget(120, 30, 4, 65536, 10);

  record Stage(int durationSeconds, int concurrency, int targetRps) {}

  record Load(
      List<Stage> stages,
      Map<String, Integer> weights,
      String isolationRef,
      Map<String, Integer> stopRules) {
    int requests() {
      return stages.stream().mapToInt(stage -> stage.durationSeconds() * stage.targetRps()).sum();
    }
  }

  @com.fasterxml.jackson.annotation.JsonInclude(
      com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
  record Request(
      String planId,
      String envId,
      String mode,
      Scope scope,
      Budget budget,
      Instant startsAt,
      Instant expiresAt,
      Load load) {}

  record Scenario(String caseId, List<String> routes, boolean included, boolean readOnly) {
    Scenario(String caseId, List<String> routes, boolean included) {
      this(caseId, routes, included, false);
    }

    boolean loadable() {
      return included
          && routes.size() == 1
          && (readOnly || "READ".equals(ACTIONS.get(routes.get(0))));
    }
  }

  static void validate(Request request, boolean lab) {
    boolean load = lab && "LOAD".equals(request.mode());
    if ((!load && !"VERIFY".equals(request.mode()))
        || load != (request.load() != null)
        || request.startsAt() == null
        || request.expiresAt() == null
        || !request.expiresAt().isAfter(request.startsAt())) throw Fault.bad("核对执行模式、负载方案及有效期");
    Scope scope = request.scope();
    if (scope == null
        || !IDENTITY.accounts().equals(scope.accounts())
        || !IDENTITY.tenantId().equals(scope.tenantId())
        || (lab
            ? scope.samples() == null
                || scope.samples().size() != 1
                || scope.samples().get(0) == null
                || !SAMPLES.contains(scope.samples().get(0))
            : !IDENTITY.samples().equals(scope.samples()))
        || scope.routes() == null
        || scope.routes().isEmpty()
        || scope.routes().stream()
            .anyMatch(
                route ->
                    route == null
                        || (!ACTIONS.containsKey(route)
                            && !(lab && scope.localStage() != null && businessRoute(route))))
        || new HashSet<>(scope.routes()).size() != scope.routes().size())
      throw Fault.bad("申请范围超出模拟动作目录、账号、租户或样本");
    Budget budget = request.budget();
    Budget cap = lab ? LAB_LIMIT : LIMIT;
    if (budget == null
        || budget.maxRequests() < 1
        || budget.maxRequests() > cap.maxRequests()
        || budget.maxBytes() < 1
        || budget.maxBytes() > cap.maxBytes()
        || budget.maxRps() < 1
        || budget.maxRps() > cap.maxRps()
        || budget.concurrency() < 1
        || budget.concurrency() > cap.concurrency()
        || budget.errorLimit() < 1
        || budget.errorLimit() > cap.errorLimit()) throw Fault.bad("模拟预算无效，请核对请求上限和字节上限");
  }

  static void checkLoad(Request request, List<Scenario> scenarios) {
    Load load = request.load();
    if (load == null) return;
    Budget budget = request.budget();
    if (!"loopback".equals(load.isolationRef())
        || load.stages() == null
        || load.stages().isEmpty()
        || load.stages().size() > 4
        || load.weights() == null
        || load.stopRules() == null
        || !load.stopRules().equals(Map.of("errors", budget.errorLimit())))
      throw Fault.bad("缺少隔离标记、阶段、权重或停止条件");
    var ids = new HashSet<String>();
    for (Scenario item : scenarios)
      if (item.included()) {
        if (!item.loadable()) throw Fault.bad("压测仅接受完整的单步只读场景");
        ids.add(item.caseId());
      }
    if (!ids.equals(load.weights().keySet())
        || load.weights().values().stream().anyMatch(w -> w == null || w <= 0 || w > 100)
        || load.weights().values().stream().mapToInt(Integer::intValue).sum() != 100)
      throw Fault.bad("场景权重须为正整数且合计 100");
    for (Stage stage : load.stages()) {
      if (stage == null
          || stage.durationSeconds() < 1
          || stage.durationSeconds() > 60
          || stage.targetRps() < 1
          || stage.targetRps() > budget.maxRps()
          || stage.concurrency() < 1
          || stage.concurrency() > budget.concurrency()) throw Fault.bad("负载阶段超出预算");
    }
    if (load.requests() > budget.maxRequests()) throw Fault.bad("阶段请求总数超过预算");
  }

  static List<Scenario> select(PlanService.Detail plan, Scope scope) {
    var cases = scenarios(plan, scope.routes());
    var stage = scope.localStage();
    if (stage != null) {
      var ids = stage.selected(plan, stage.index() == stage.groups().size() ? "LOAD" : "VERIFY");
      cases =
          cases.stream()
              .map(
                  c ->
                      new Scenario(
                          c.caseId(),
                          c.routes(),
                          c.included() && ids.contains(c.caseId()),
                          c.readOnly()))
              .toList();
    }
    var covered = new HashSet<String>();
    for (var item : cases) if (item.included()) covered.addAll(item.routes());
    if (!covered.containsAll(scope.routes())) throw Fault.bad("请只选择有效用例，并包含该用例的全部动作");
    return cases;
  }

  static boolean businessRoute(String route) {
    return route.length() <= 160
        && route.matches(
            "(GET|POST|PUT|PATCH|DELETE)"
                + " (/(?:[a-zA-Z0-9_~-][a-zA-Z0-9_.~-]*|:[a-zA-Z_][a-zA-Z0-9_]*|[{][a-zA-Z_][a-zA-Z0-9_]*[}]))+/?");
  }

  static List<Scenario> stagedCases(PlanService.Detail plan) {
    var allowed = new HashSet<>(ACTIONS.keySet());
    if (!"A".equals(plan.strategy()))
      for (var item : plan.cases())
        for (var step : item.path("steps")) {
          String route = step.path("method").asText() + " " + step.path("path").asText();
          if (businessRoute(route)) allowed.add(route);
        }
    return scenarios(plan, allowed);
  }

  // A GET can change business state. Only an explicit contract can authorize repetition.
  private static boolean readOnly(ObjectNode item, List<String> routes) {
    if (routes.size() != 1 || !routes.get(0).startsWith("GET ")) return false;
    for (var ref : item.path("refs")) {
      if (!"API".equals(ref.path("kind").asText())) continue;
      for (var line : ref.path("lines"))
        if (line.asText().equals("只读：" + routes.get(0))) return true;
    }
    return false;
  }

  static List<Scenario> scenarios(PlanService.Detail plan, Collection<String> allowed) {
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
              && allowed.containsAll(routes);
      cases.add(
          new Scenario(
              item.path("id").asText(), List.copyOf(routes), include, readOnly(item, routes)));
    }
    return List.copyOf(cases);
  }

  private SimulationPolicy() {}
}
