package dev.realenv;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/projects")
class Projects {
  private final Store s;

  Projects(Store s) {
    this.s = s;
  }

  @GetMapping
  Object list() {
    return Map.of(
        "items", s.db.queryForList("select id,name from project order by created_at desc,id"));
  }

  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  @Transactional
  Object create(@RequestBody JsonNode body) {
    String name = body.path("name").asText("").strip();
    if (name.isEmpty() || name.length() > 160) throw Fault.bad("项目名应为 1 到 160 字");
    String id = s.id();
    try {
      s.db.update(
          "insert into project(id,name,owner_id,status) values(?,?,'local','ACTIVE')", id, name);
    } catch (org.springframework.dao.DuplicateKeyException e) {
      throw Fault.conflict("项目名称重复，请选择已有项目");
    }
    return Map.of("id", id, "name", name);
  }

  @GetMapping("/{project}/resources")
  Object resources(@PathVariable String project, @RequestParam String kind) {
    if ("PLAN".equals(kind)) {
      var plans =
          s.db.query(
              """
              select p.id,p.version,p.revision,p.status,j.config
              from plan_version p join job j on p.job_id=j.id
              where p.project_id=? order by p.version desc
              """,
              (r, index) ->
                  Map.of(
                      "id",
                      r.getString("id"),
                      "version",
                      r.getInt("version"),
                      "revision",
                      r.getInt("revision"),
                      "status",
                      r.getString("status"),
                      "strategy",
                      s.read(r.getString("config")).path("strategy").asText("A")),
              project);
      return Map.of("items", plans);
    }
    String query =
        switch (kind) {
          case "SOURCE" -> "select id,version,status from source_version where project_id=?";
          case "JOB" ->
              "select id,status from job where version_id in (select id from source_version where"
                  + " project_id=?)";
          default -> throw Fault.bad("首版支持 SOURCE、JOB 和 PLAN");
        };
    return Map.of("items", s.db.queryForList(query + " order by created_at desc,id", project));
  }

  private record FilePart(String path, String kind, String content) {}

  @PostMapping("/{project}/sources")
  @ResponseStatus(HttpStatus.CREATED)
  @Transactional
  Object upload(
      @PathVariable String project,
      @RequestParam String manifest,
      @RequestParam List<MultipartFile> files)
      throws IOException {
    JsonNode entries = s.read(manifest);
    if (!entries.isArray() || entries.size() != files.size() || files.size() > 32)
      throw Fault.bad("文件与清单须一一对应，最多 32 个文件");
    Set<String> kinds = Set.of("PRD", "API", "MODEL", "CODE");
    var seen = new HashSet<String>();
    var paths = new HashSet<String>();
    var parts = new ArrayList<FilePart>();
    for (int i = 0; i < files.size(); i++) {
      String kind = entries.get(i).path("kind").asText("");
      String path = entries.get(i).path("path").asText("");
      if (!kinds.contains(kind)
          || path.isBlank()
          || path.length() > 160
          || path.contains("..")
          || path.startsWith("/")
          || path.contains("\\")
          || path.contains(":")
          || !paths.add(path)) throw Fault.bad("资料路径重复、格式无效或类型未知");
      seen.add(kind);
      String text;
      try {
        text = UTF_8.newDecoder().decode(ByteBuffer.wrap(files.get(i).getBytes())).toString();
      } catch (CharacterCodingException e) {
        throw Fault.bad(path + " 需要 UTF-8 编码");
      }
      text = text.replaceFirst("^\uFEFF", "");
      if (text.isBlank() || text.contains("\0") || text.getBytes(UTF_8).length > 60000)
        throw Fault.bad(path + " 必须为非空文本，最多 60000 字节");
      parts.add(new FilePart(path, kind, text));
    }
    if (!seen.equals(kinds) && !seen.equals(Set.of("PRD", "API")))
      throw Fault.bad("请提供 PRD + API 或完整四类资料");
    s.lockProject(project);
    String version = s.id();
    int next =
        s.db.queryForObject(
            "select coalesce(max(version),0)+1 from source_version where project_id=?",
            Integer.class,
            project);
    s.db.update(
        "insert into source_version(id,project_id,version,manifest,digest,parser_version,status)"
            + " values(?,?,?,?,?,'md-1','READY')",
        version,
        project,
        next,
        manifest,
        s.digest(s.json(parts)));
    for (FilePart file : parts) {
      s.db.update(
          "insert into source_unit(id,version_id,kind,locator,digest,content) values(?,?,?,?,?,?)",
          s.id(),
          version,
          file.kind,
          s.json(Map.of("path", file.path)),
          s.digest(file.content),
          file.content);
    }
    return Map.of("versionId", version, "status", "READY");
  }
}
