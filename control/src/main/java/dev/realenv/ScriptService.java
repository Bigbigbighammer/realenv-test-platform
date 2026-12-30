package dev.realenv;

import static dev.realenv.SimulationPolicy.*;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.*;

@Service
class ScriptService {
  record Preview(String mode, List<String> routes, Load load, LocalStage stage) {
    Preview(String mode, List<String> routes, Load load) {
      this(mode, routes, load, null);
    }
  }

  record PhaseCase(String id, List<String> steps, boolean functional, boolean performance) {}

  private final PlanService plans;
  private final RestClient planner;

  ScriptService(
      PlanService plans,
      @Value("${planner.url}") String url,
      @Value("${service.token}") String token) {
    this.plans = plans;
    var factory = new SimpleClientHttpRequestFactory();
    factory.setConnectTimeout(3000);
    factory.setReadTimeout(8000);
    planner =
        RestClient.builder()
            .baseUrl(url)
            .requestFactory(factory)
            .defaultHeader("Authorization", "Bearer " + token)
            .build();
  }

  Map<String, Object> phases(String id) {
    var plan = plans.detail(id);
    var cases =
        scenarios(plan, ACTIONS.keySet()).stream()
            .map(s -> new PhaseCase(s.caseId(), s.routes(), s.included(), s.loadable()))
            .toList();
    return Map.of("cases", cases, "limits", LAB_LIMIT, "actions", ACTIONS);
  }

  JsonNode preview(String id, Preview body) {
    var plan = plans.detail(id);
    var scope =
        body.stage() != null
            ? body.stage().scope(plan, body.mode())
            : new Scope(
                body.routes(), IDENTITY.accounts(), IDENTITY.tenantId(), IDENTITY.samples());
    // No approval, lease or destination is created by a dry compilation.
    var auth =
        new Request(
            id,
            null,
            body.mode(),
            scope,
            LAB_LIMIT,
            Instant.EPOCH,
            Instant.EPOCH.plusSeconds(1),
            body.load());
    validate(auth, true);
    var selected = select(plan, scope);
    checkLoad(auth, selected);
    var actions = new ArrayList<RunService.Action>();
    for (var item : selected)
      if (item.included())
        for (var route : item.routes()) actions.add(new RunService.Action(item.caseId(), route));
    if (actions.size() > LAB_LIMIT.maxRequests()) throw Fault.bad("请缩小脚本范围");
    var steps = LabService.steps(plan, auth, actions);
    try {
      var result =
          planner
              .post()
              .uri("/internal/v1/jmeter-preview")
              .body(steps)
              .retrieve()
              .body(JsonNode.class);
      if (result == null || !result.path("mapping").isArray() || !result.path("jmx").isTextual())
        throw Fault.conflict("未取得脚本映射");
      return result;
    } catch (HttpClientErrorException.UnprocessableEntity ex) {
      throw Fault.bad("用例无法编译为本机脚本");
    } catch (RestClientException ex) {
      throw new Fault(503, "PLANNER_OFFLINE", "脚本编译服务不可用");
    }
  }
}
