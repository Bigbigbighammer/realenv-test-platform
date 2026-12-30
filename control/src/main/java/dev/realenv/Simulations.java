package dev.realenv;

import com.fasterxml.jackson.databind.*;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
class Simulations {
  private final ApprovalService approvals;
  private final RunService runs;
  private final TargetService targets;
  private final ScriptService scripts;
  private final ObjectMapper inputs;

  Simulations(
      ApprovalService approvals,
      RunService runs,
      ObjectMapper mapper,
      TargetService targets,
      ScriptService scripts) {
    this.targets = targets;
    this.scripts = scripts;
    this.approvals = approvals;
    this.runs = runs;
    inputs =
        mapper
            .copy()
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT);
  }

  private <T> T parse(JsonNode body, Class<T> type) {
    if (!body.isObject()) throw Fault.bad("请提交完整请求");
    try {
      return inputs.convertValue(body, type);
    } catch (IllegalArgumentException e) {
      throw Fault.bad("请检查字段、时间格式和预算");
    }
  }

  @PostMapping("/projects/{id}/environments")
  @ResponseStatus(HttpStatus.CREATED)
  Map<String, String> register(@PathVariable String id, @RequestBody JsonNode body) {
    return approvals.register(id, parse(body, ApprovalService.Environment.class));
  }

  @PostMapping("/projects/{project}/environments/{id}/default")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void chooseLab(@PathVariable String project, @PathVariable String id) {
    approvals.chooseLab(project, id);
  }

  @PostMapping("/projects/{project}/targets")
  Object add(@PathVariable String project, @RequestBody JsonNode body) {
    return targets.save(project, null, parse(body, TargetService.Target.class));
  }

  @PostMapping("/projects/{project}/environments/{id}/edit")
  Object edit(@PathVariable String project, @PathVariable String id, @RequestBody JsonNode body) {
    return targets.save(project, id, parse(body, TargetService.Target.class));
  }

  @PostMapping("/projects/{project}/environments/{id}/delete")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void remove(@PathVariable String project, @PathVariable String id, @RequestParam int revision) {
    targets.remove(project, id, revision);
  }

  @PostMapping("/projects/{project}/environments/{id}/test")
  JsonNode test(@PathVariable String project, @PathVariable String id) {
    return scripts.probe(project, id);
  }

  @PostMapping("/approvals")
  @ResponseStatus(HttpStatus.CREATED)
  ApprovalService.Approval apply(@RequestBody JsonNode body) {
    if (!body.path("startsAt").isTextual()
        || !body.path("expiresAt").isTextual()
        || !body.path("budget").isObject()) throw Fault.bad("须提供审批时窗与预算");
    for (var value : body.path("budget"))
      if (!value.isIntegralNumber() || !value.canConvertToInt()) throw Fault.bad("预算必须为整数");
    return approvals.apply(parse(body, SimulationPolicy.Request.class));
  }

  @PostMapping("/approvals/{id}/review")
  ApprovalService.Approval review(
      @PathVariable String id, @RequestAttribute String actor, @RequestBody JsonNode body) {
    return approvals.review(id, actor, parse(body, ApprovalService.Decision.class));
  }

  @GetMapping("/approvals/{id}")
  ApprovalService.Approval approval(@PathVariable String id, @RequestAttribute String actor) {
    return "reviewer".equals(actor) ? approvals.forReview(id) : approvals.get(id);
  }

  @PostMapping("/local-stages")
  @ResponseStatus(HttpStatus.ACCEPTED)
  Object stage(@RequestHeader("Idempotency-Key") String key, @RequestBody JsonNode body) {
    return runs.startStage(key, parse(body, RunService.StageStart.class));
  }

  @PostMapping("/runs")
  @ResponseStatus(HttpStatus.ACCEPTED)
  Object start(@RequestHeader("Idempotency-Key") String key, @RequestBody JsonNode body) {
    return runs.start(key, parse(body, RunService.Start.class));
  }

  @GetMapping("/runs/{id}")
  RunService.Run status(@PathVariable String id) {
    return runs.get(id);
  }

  @PostMapping("/runs/{id}/stop")
  @ResponseStatus(HttpStatus.ACCEPTED)
  RunService.Run stop(@PathVariable String id, @RequestBody JsonNode body) {
    return runs.stop(id, parse(body, RunService.Stop.class));
  }
}
