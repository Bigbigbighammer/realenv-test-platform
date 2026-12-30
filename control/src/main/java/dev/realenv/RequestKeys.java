package dev.realenv;

import com.fasterxml.jackson.databind.JsonNode;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import org.springframework.stereotype.Component;

/** Caller locks the project until the response and the resource have both been committed. */
@Component
class RequestKeys {
  record Key(String project, String operation, String value, String digest) {}

  private final Store store;
  private final Clock clock;

  RequestKeys(Store store, Clock clock) {
    this.store = store;
    this.clock = clock;
  }

  Key lock(String project, String operation, String key, String config) {
    if (key.isBlank() || key.length() > 64) throw Fault.bad("幂等键长度须为 1 到 64 字符");
    store.lockProject(project);
    return new Key(project, operation, key, store.digest(config));
  }

  JsonNode replay(Key key) {
    var existing =
        store.db.queryForList(
            """
            select digest,response from idempotency
            where project_id=? and actor_id='local' and operation_key=? and request_key=?
            """,
            key.project(),
            key.operation(),
            key.value());
    if (existing.isEmpty()) return null;
    var row = existing.get(0);
    if (!key.digest().equals(row.get("digest"))) throw Fault.conflict("幂等键已被不同请求使用");
    return store.read(row.get("response"));
  }

  void save(Key key, String id, Object ack) {
    store.db.update(
        """
insert into idempotency(id,project_id,actor_id,operation_key,request_key,digest,resource_id,response,expires_at)
values(?,?,'local',?,?,?,?,?,?)
""",
        store.id(),
        key.project(),
        key.operation(),
        key.value(),
        key.digest(),
        id,
        store.json(ack),
        Timestamp.from(clock.instant().plus(Duration.ofDays(7))));
  }
}
