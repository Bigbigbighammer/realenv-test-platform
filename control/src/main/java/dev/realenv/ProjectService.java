package dev.realenv;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class ProjectService {
  private static final Set<String> BASIC = Set.of("PRD", "API");
  private static final Set<String> FULL = Set.of("PRD", "API", "MODEL", "CODE");
  private final Store store;

  ProjectService(Store store) {
    this.store = store;
  }

  List<Map<String, Object>> list() {
    return store.db.queryForList("select id,name from project order by created_at desc,id");
  }

  List<Map<String, Object>> sources(String project) {
    return store.db.queryForList(
        "select id,version,status from source_version where project_id=? order by created_at"
            + " desc,id",
        project);
  }

  @Transactional
  Map<String, String> create(String rawName) {
    String name = rawName == null ? "" : rawName.strip();
    if (name.isEmpty() || name.length() > 160) throw Fault.bad("项目名应为 1 到 160 字");
    String id = store.id();
    try {
      store.db.update(
          "insert into project(id,name,owner_id,status) values(?,?,'local','ACTIVE')", id, name);
    } catch (DuplicateKeyException e) {
      throw Fault.conflict("项目名称重复，请选择已有项目");
    }
    return Map.of("id", id, "name", name);
  }

  record SourceFile(String path, String kind, String content) {}

  private void validate(List<SourceFile> parts) {
    var seen = new HashSet<String>();
    var paths = new HashSet<String>();
    for (SourceFile file : parts) {
      String path = file.path();
      if (!FULL.contains(file.kind())
          || path.isBlank()
          || path.length() > 160
          || path.contains("..")
          || path.startsWith("/")
          || path.contains("\\")
          || path.contains(":")
          || !paths.add(path)) throw Fault.bad("资料路径重复、格式无效或类型未知");
      seen.add(file.kind());
      String text = file.content();
      if (text.isBlank() || text.contains("\0") || text.getBytes(UTF_8).length > 60000)
        throw Fault.bad(path + " 必须为非空文本，最多 60000 字节");
    }
    if (!seen.equals(FULL) && !seen.equals(BASIC)) throw Fault.bad("请提供 PRD + API 或完整四类资料");
  }

  void requireReadyVersion(String project, String version, boolean fullContext) {
    store.one(
        "select id from source_version where project_id=? and id=? and status='READY'",
        project,
        version);
    if (fullContext
        && !store
            .db
            .queryForList(
                "select distinct kind from source_unit where version_id=?", String.class, version)
            .containsAll(FULL)) throw Fault.bad("A/C 组需要完整的四类资料");
  }

  @Transactional
  Map<String, String> upload(String project, String manifest, List<SourceFile> parts) {
    validate(parts);
    store.lockProject(project);
    String version = store.id();
    int next =
        store.db.queryForObject(
            "select coalesce(max(version),0)+1 from source_version where project_id=?",
            Integer.class,
            project);
    store.db.update(
        "insert into source_version(id,project_id,version,manifest,digest,parser_version,status)"
            + " values(?,?,?,?,?,'md-1','READY')",
        version,
        project,
        next,
        manifest,
        store.digest(store.json(parts)));
    for (SourceFile file : parts) {
      store.db.update(
          "insert into source_unit(id,version_id,kind,locator,digest,content) values(?,?,?,?,?,?)",
          store.id(),
          version,
          file.kind,
          store.json(Map.of("path", file.path)),
          store.digest(file.content),
          file.content);
    }
    return Map.of("versionId", version, "status", "READY");
  }
}
