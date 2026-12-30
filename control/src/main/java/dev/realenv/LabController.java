package dev.realenv;

import java.util.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/internal/v1")
class LabController {
  private final LabService lab;

  LabController(LabService lab) {
    this.lab = lab;
  }

  @GetMapping("/lab/queue")
  List<String> queue() {
    return lab.queue();
  }

  @PostMapping("/runs/{id}/lease")
  Map<String, Object> lease(@PathVariable String id, @RequestBody LabService.Lease lease) {
    return lab.lease(id, lease);
  }

  @PostMapping("/runs/{id}/events")
  Map<String, Boolean> events(@PathVariable String id, @RequestBody LabService.Event event) {
    return Map.of("accepted", lab.record(id, event));
  }

  @PostMapping("/lab/{id}/admit")
  Map<String, String> admit(@PathVariable String id, @RequestBody LabService.Permit request) {
    return Map.of("decision", lab.admit(id, request));
  }

  record Release(String workerId, int ordinal, boolean error) {}

  @PostMapping("/lab/{id}/release")
  void release(@PathVariable String id, @RequestBody Release body) {
    lab.release(id, body.workerId(), body.ordinal(), body.error());
  }
}
