package dev.realenv;

import static dev.realenv.SimulationPolicy.*;

import java.util.*;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class TargetService {
  record Target(
      String name,
      int revision,
      String protocol,
      String address,
      int port,
      String basePath,
      Map<String, String> headers,
      Map<String, String> variables,
      String auth,
      String credential) {
    Target next() {
      return new Target(
          name.strip(),
          revision + 1,
          protocol,
          address,
          port,
          basePath,
          headers,
          variables,
          auth,
          credential);
    }
  }

  private final Store store;

  TargetService(Store store) {
    this.store = store;
  }

  private static final Pattern VARIABLE = Pattern.compile("\\$\\{([A-Za-z_][A-Za-z0-9_]*)}");
  private static final Set<String> RESERVED =
      Set.of(
          "authorization",
          "cookie",
          "host",
          "content-length",
          "connection",
          "transfer-encoding",
          "proxy-authorization",
          "x-api-key",
          "upgrade",
          "expect",
          "trailer",
          "te");

  static Target read(Store store, Object policy) {
    var data = store.read(policy).get("target");
    return data == null ? null : store.mapper.convertValue(data, Target.class);
  }

  Target get(String project, String id) {
    var row =
        store.one(
            "select policy from environment where project_id=? and id=? and kind='SIM' and"
                + " secret_ref='none'",
            project,
            id);
    return read(store, row.get("policy"));
  }

  static void validate(Target t) {
    if (t.name() == null
        || t.name().isBlank()
        || t.name().length() > 160
        || t.revision() < 0
        || t.headers() == null
        || t.variables() == null
        || t.headers().size() > 24
        || t.variables().size() > 24
        || t.protocol() == null
        || t.address() == null
        || t.basePath() == null
        || t.auth() == null
        || t.credential() == null) throw Fault.bad("请填写环境名称和完整配置");
    if ("fixture".equals(t.protocol())) {
      if (!"127.0.0.1".equals(t.address()) || t.port() != 0 || !t.basePath().isEmpty())
        throw Fault.bad("内置样例使用动态回环端口");
    } else if (!Set.of("http", "https").contains(t.protocol())
        || !t.address().matches("[a-zA-Z0-9][a-zA-Z0-9.-]{0,252}")
        || t.port() < 1
        || t.port() > 65535) throw Fault.bad("请核对协议、主机名和端口");
    if (!Set.of("none", "bearer", "basic", "apiKey").contains(t.auth())
        || ("none".equals(t.auth())
            ? !t.credential().isEmpty()
            : !t.credential().matches("REALENV_AUTH_[A-Z0-9_]{1,64}")))
      throw Fault.bad("认证必须引用服务端 REALENV_AUTH_ 变量");
    for (var e : t.variables().entrySet())
      if (!e.getKey().matches("[A-Za-z_][A-Za-z0-9_]{0,63}")
          || !safe(e.getValue())
          || e.getValue().contains("${")) throw Fault.bad("环境变量名或值无效");
    if (!expand(t, t.basePath()).matches("(/[A-Za-z0-9_-]+)*"))
      throw Fault.bad("基础路径应为 /api/v1 形式或空");
    var names = new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
    for (var e : t.headers().entrySet()) {
      if (!e.getKey().matches("[a-zA-Z][a-zA-Z0-9-]{0,63}")
          || RESERVED.contains(e.getKey().toLowerCase(Locale.ROOT))
          || !names.add(e.getKey())) throw Fault.bad("请求头重复、无效或由系统管理");
      var value = expand(t, e.getValue());
      if (value.isBlank() || !value.equals(value.strip())) throw Fault.bad("请求头值不能为空或包含首尾空格");
    }
  }

  private static boolean safe(String text) {
    return text != null && text.matches("[ -~]{0,512}");
  }

  private static String expand(Target t, String text) {
    if (!safe(text)) throw Fault.bad("配置值须为最多 512 个可打印 ASCII 字符");
    var value =
        VARIABLE
            .matcher(text)
            .replaceAll(
                m -> {
                  var v = t.variables().get(m.group(1));
                  if (v == null) throw Fault.bad("请定义引用的环境变量");
                  return java.util.regex.Matcher.quoteReplacement(v);
                });
    if (value.contains("${") || !safe(value)) throw Fault.bad("请核对环境变量引用及长度");
    return value;
  }

  private String lock(String project, String id, int revision) {
    var row =
        store.one(
            "select policy from environment where project_id=? and id=? and kind='SIM' for update",
            project,
            id);
    var target = read(store, row.get("policy"));
    if ((target == null ? 0 : target.revision()) != revision) throw Fault.conflict("环境已变更，请刷新");
    if (!store
        .db
        .queryForList(
            "select r.id from test_run r join approval a on r.approval_id=a.id where a.env_id=? and"
                + " r.status='RUNNING'",
            id)
        .isEmpty()) throw Fault.conflict("执行中的环境不能修改或删除");
    return store.read(row.get("policy")).path("adapter").asText();
  }

  @Transactional
  Map<String, String> save(String project, String id, Target t) {
    validate(t);
    store.lockProject(project);
    String adapter = id == null ? LAB : lock(project, id, t.revision());
    if (id == null && t.revision() != 0) throw Fault.bad("新增环境版本无效");
    if (!LAB.equals(adapter) && !"fixture".equals(t.protocol())) throw Fault.bad("模拟环境不支持网络请求");
    if (!store
        .db
        .queryForList(
            "select id from environment where project_id=? and name=? and id<>?",
            project,
            t.name().strip(),
            id == null ? "" : id)
        .isEmpty()) throw Fault.conflict("环境名称已存在");
    var policy = store.json(Map.of("adapter", adapter, "target", t.next()));
    if (id == null) {
      id = store.id();
      store.db.update(
          "insert into environment(id,project_id,name,kind,policy,secret_ref)"
              + " values(?,?,?,'SIM',?,'none')",
          id,
          project,
          t.name().strip(),
          policy);
    } else
      store.db.update(
          "update environment set name=?,policy=? where id=?", t.name().strip(), policy, id);
    return Map.of("id", id);
  }

  @Transactional
  void remove(String project, String id, int revision) {
    store.lockProject(project);
    lock(project, id, revision);
    store.db.update(
        "delete from project_lab_default where project_id=? and environment_id=?", project, id);
    // Keep foreign keys and historical evidence intact.
    store.db.update("update environment set kind='RETIRED',name=? where id=?", "retired-" + id, id);
  }
}
