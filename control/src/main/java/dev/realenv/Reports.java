package dev.realenv;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/internal/review")
class Inspections {
  private final ApprovalService approvals;
  private final KnowledgeService knowledge;

  Inspections(ApprovalService approvals, KnowledgeService knowledge) {
    this.approvals = approvals;
    this.knowledge = knowledge;
  }

  @GetMapping("/knowledge/{id}")
  Object knowledge(@PathVariable String id) {
    return knowledge.inspect(id);
  }

  @GetMapping("/approvals/{id}")
  Object approval(@PathVariable String id) {
    return approvals.inspect(id);
  }
}

@RestController
@RequestMapping("/api/v1")
class Reports {
  private final ReportService reports;
  private final KnowledgeService knowledge;

  Reports(ReportService reports, KnowledgeService knowledge) {
    this.reports = reports;
    this.knowledge = knowledge;
  }

  @GetMapping("/runs/{id}/progress")
  Map<String, Object> progress(@PathVariable String id) {
    return reports.progress(id);
  }

  @GetMapping("/runs/{id}/report")
  Map<String, Object> report(@PathVariable String id) {
    return reports.report(id);
  }

  @GetMapping("/evidence/{id}")
  ResponseEntity<byte[]> download(@PathVariable String id) {
    var data = reports.evidence(id);
    String extension = "summary".equals(data.kind()) ? "json" : data.kind();
    return ResponseEntity.ok()
        .contentType(MediaType.APPLICATION_OCTET_STREAM)
        .header("Content-Disposition", "attachment; filename=lab-" + id + "." + extension)
        .body(data.body().getBytes(StandardCharsets.UTF_8));
  }

  @PostMapping("/knowledge")
  @ResponseStatus(HttpStatus.CREATED)
  KnowledgeService.Entry submit(@RequestBody KnowledgeService.Candidate request) {
    return knowledge.submit(request);
  }

  @PostMapping("/knowledge/{id}/review")
  KnowledgeService.Entry review(
      @PathVariable String id,
      @RequestAttribute String actor,
      @RequestBody KnowledgeService.Review request) {
    return knowledge.review(id, actor, request);
  }

  @GetMapping("/projects/{id}/knowledge")
  Object search(@PathVariable String id, @RequestParam(defaultValue = "") String q) {
    return Map.of("items", knowledge.search(id, q));
  }

  @PostMapping("/knowledge/{id}/feedback")
  @ResponseStatus(HttpStatus.CREATED)
  Object feedback(@PathVariable String id, @RequestBody KnowledgeService.Feedback request) {
    return knowledge.feedback(id, request);
  }
}
