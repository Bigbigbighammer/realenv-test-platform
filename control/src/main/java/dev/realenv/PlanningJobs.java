package dev.realenv;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
class PlanningJobs {
  private final PlanningJobService jobs;

  PlanningJobs(PlanningJobService jobs) {
    this.jobs = jobs;
  }

  @PostMapping("/projects/{project}/plans")
  @ResponseStatus(HttpStatus.ACCEPTED)
  Object enqueue(
      @PathVariable String project,
      @RequestHeader("Idempotency-Key") String key,
      @RequestBody PlanningJobService.Request request) {
    return jobs.enqueue(project, key, request);
  }

  @GetMapping("/jobs/{id}")
  Object status(@PathVariable String id) {
    return jobs.status(id);
  }
}
