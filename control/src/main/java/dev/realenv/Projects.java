package dev.realenv;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/projects")
class Projects {
  private final ProjectService projects;
  private final PlanService plans;
  private final PlanningJobService jobs;
  private final ApprovalService approvals;
  private final RunService runs;
  private final ObjectMapper mapper;

  Projects(
      ProjectService projects,
      PlanService plans,
      PlanningJobService jobs,
      ObjectMapper mapper,
      ApprovalService approvals,
      RunService runs) {
    this.projects = projects;
    this.plans = plans;
    this.jobs = jobs;
    this.mapper = mapper;
    this.approvals = approvals;
    this.runs = runs;
  }

  @GetMapping
  Object list() {
    return Map.of("items", projects.list());
  }

  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  Object create(@RequestBody JsonNode body) {
    return projects.create(body.path("name").textValue());
  }

  @PostMapping("/{project}/members")
  @ResponseStatus(HttpStatus.CREATED)
  ProjectService.Member assign(
      @PathVariable String project, @RequestBody ProjectService.Member member) {
    return projects.assign(project, member);
  }

  @GetMapping("/{project}/resources")
  Object resources(@PathVariable String project, @RequestParam String kind) {
    var items =
        switch (kind) {
          case "SOURCE" -> projects.sources(project);
          case "JOB" -> jobs.list(project);
          case "PLAN" -> plans.list(project);
          case "ENV" -> approvals.environments(project);
          case "APPROVAL" -> approvals.list(project);
          case "RUN" -> runs.list(project);
          default -> throw Fault.bad("不支持的资源类型");
        };
    return Map.of("items", items);
  }

  @GetMapping("/{project}/sources/{version}/documents")
  Object documents(@PathVariable String project, @PathVariable String version) {
    return Map.of("items", projects.documents(project, version));
  }

  @PostMapping("/{project}/sources")
  @ResponseStatus(HttpStatus.CREATED)
  Object upload(
      @PathVariable String project,
      @RequestParam String manifest,
      @RequestParam List<MultipartFile> files)
      throws IOException {
    JsonNode entries;
    try {
      entries = mapper.readTree(manifest);
    } catch (JsonProcessingException e) {
      throw Fault.bad("JSON 格式错误");
    }
    if (!entries.isArray() || entries.size() != files.size() || files.size() > 32)
      throw Fault.bad("文件与清单须一一对应，最多 32 个文件");

    var parts = new ArrayList<ProjectService.SourceFile>();
    for (int i = 0; i < files.size(); i++) {
      String kind = entries.get(i).path("kind").asText("");
      String path = entries.get(i).path("path").asText("");
      ByteBuffer bytes = ByteBuffer.wrap(files.get(i).getBytes());
      try {
        String text = UTF_8.newDecoder().decode(bytes).toString();
        parts.add(new ProjectService.SourceFile(path, kind, text.replaceFirst("^\uFEFF", "")));
      } catch (CharacterCodingException e) {
        throw Fault.bad(path + " 第 " + (bytes.position() + 1) + " 字节不是有效的 UTF-8 编码");
      }
    }
    return projects.upload(project, manifest, parts);
  }
}
