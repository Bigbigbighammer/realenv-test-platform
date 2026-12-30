package dev.realenv;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/plans")
class Plans {
  private final PlanService plans;

  private final ScriptService scripts;

  Plans(PlanService plans, ScriptService scripts) {
    this.scripts = scripts;
    this.plans = plans;
  }

  @GetMapping("/{id}/phases")
  Object phases(@PathVariable String id) {
    return scripts.phases(id);
  }

  @PostMapping("/{id}/script")
  JsonNode preview(@PathVariable String id, @RequestBody ScriptService.Preview request) {
    return scripts.preview(id, request);
  }

  @GetMapping("/{id}")
  PlanService.Detail detail(@PathVariable String id) {
    return plans.detail(id);
  }

  @PostMapping("/{id}/issues/{issueId}/resolve")
  PlanService.Detail resolve(
      @PathVariable String id, @PathVariable String issueId, @RequestBody JsonNode body) {
    if ("CONFIRM".equals(body.path("decision").asText()))
      return plans.confirm(
          id,
          issueId,
          revision(body),
          body.path("sourceId").asText(),
          body.path("expected").path("text").asText(),
          body.path("reason").asText());
    return plans.defer(
        id,
        issueId,
        revision(body),
        body.path("decision").textValue(),
        body.path("reason").textValue());
  }

  @PostMapping("/{id}/publish")
  PlanService.Detail publish(@PathVariable String id, @RequestBody JsonNode body) {
    return plans.publish(id, revision(body));
  }

  private int revision(JsonNode body) {
    JsonNode value = body.path("revision");
    if (!value.isIntegralNumber() || !value.canConvertToInt() || value.intValue() < 1)
      throw Fault.bad("计划版本号必须为正整数");
    return value.intValue();
  }
}
