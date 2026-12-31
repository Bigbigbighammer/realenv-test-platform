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
  private static final Set<String> REQUIRED = Set.of("PRD", "API");
  private static final Set<String> SUPPORTED = Set.of("PRD", "API", "MODEL", "CODE");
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

  record Member(String userId, String role) {}

  @Transactional
  Member assign(String project, Member member) {
    store.lockProject(project);
    String id = member.userId();
    if (id == null || !id.matches("[A-Za-z0-9_-]{1,40}") || member.role() == null)
      throw Fault.bad("无效成员");
    if (id.equals("local")) {
      if (!"OWNER".equals(member.role())) throw Fault.bad("不能更改本机项目所有者");
      return member;
    }
    boolean valid =
        id.equals("reviewer")
            ? Set.of("REVIEWER", "VIEWER").contains(member.role())
            : Set.of("TESTER", "VIEWER").contains(member.role());
    if (!valid) throw Fault.bad("独立审核账号与工作台成员的角色不可混用");
    int changed =
        store.db.update(
            "update project_member set role=? where project_id=? and user_id=?",
            member.role(),
            project,
            id);
    if (changed == 0)
      store.db.update(
          "insert into project_member(project_id,user_id,role) values(?,?,?)",
          project,
          id,
          member.role());
    return member;
  }

  String role(String project, String id) {
    var rows =
        store.db.queryForList(
            "select role from project_member where project_id=? and user_id=?",
            String.class,
            project,
            id);
    // Existing local projects already have a dedicated reviewer credential.
    return rows.isEmpty() ? ("reviewer".equals(id) ? "REVIEWER" : "") : rows.get(0);
  }

  void requireReviewer(String project) {
    if (!"REVIEWER".equals(role(project, "reviewer")))
      throw new Fault(403, "FORBIDDEN", "该项目已停用审核权限");
  }

  record SourceFile(String path, String kind, String content) {}

  private void validate(List<SourceFile> parts) {
    var seen = new HashSet<String>();
    var paths = new HashSet<String>();
    for (SourceFile file : parts) {
      String path = file.path();
      if (!SUPPORTED.contains(file.kind())
          || path.isBlank()
          || path.length() > 160
          || path.contains("..")
          || path.startsWith("/")
          || path.contains("\\")
          || path.contains(":")
          || !paths.add(path)) throw Fault.bad("资料路径重复、格式无效或类型未知");
      seen.add(file.kind());
      String text = file.content();
      if (text.contains("\0"))
        throw Fault.bad(
            path
                + " 第 "
                + (text.substring(0, text.indexOf(0)).chars().filter(c -> c == 10).count() + 1)
                + " 行含空字符");
      if (text.isBlank() || text.getBytes(UTF_8).length > 60000)
        throw Fault.bad(path + " 必须为非空文本，最多 60000 字节");
    }
    requireSources(seen);
  }

  private void requireSources(Set<String> seen) {
    if (!seen.containsAll(REQUIRED)) throw Fault.bad("请至少提供产品需求（PRD）和接口契约（API）");
  }

  List<Map<String, String>> documents(String project, String version) {
    return store.db.query(
        """
        select u.kind,u.locator,u.content from source_unit u
        join source_version v on v.id=u.version_id
        where v.project_id=? and v.id=? order by u.kind,u.locator
        """,
        (r, i) ->
            Map.of(
                "kind", r.getString("kind"),
                "path", store.read(r.getString("locator")).path("path").asText(),
                "content", r.getString("content")),
        project,
        version);
  }

  void requireReadyVersion(String project, String version) {
    store.one(
        "select id from source_version where project_id=? and id=? and status='READY'",
        project,
        version);
    requireSources(
        new HashSet<>(
            store.db.queryForList(
                "select distinct kind from source_unit where version_id=?",
                String.class,
                version)));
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
