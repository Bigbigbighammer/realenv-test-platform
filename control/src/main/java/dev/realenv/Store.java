package dev.realenv;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
class Store {
  final JdbcTemplate db;
  final ObjectMapper mapper;

  Store(JdbcTemplate db, ObjectMapper mapper) {
    this.db = db;
    this.mapper = mapper;
  }

  String id() {
    return UUID.randomUUID().toString();
  }

  String digest(String value) {
    try {
      return HexFormat.of()
          .formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(UTF_8)));
    } catch (NoSuchAlgorithmException ex) {
      throw new IllegalStateException(ex);
    }
  }

  String json(Object value) {
    try {
      return mapper.writeValueAsString(value);
    } catch (JsonProcessingException ex) {
      throw new IllegalArgumentException(ex);
    }
  }

  JsonNode read(Object text) {
    try {
      return mapper.readTree(text.toString());
    } catch (JsonProcessingException ex) {
      throw Fault.bad("JSON 格式错误");
    }
  }

  Map<String, Object> one(String sql, Object... args) {
    var rows = db.queryForList(sql, args);
    if (rows.isEmpty()) throw new Fault(404, "NOT_FOUND", "资源不存在");
    return rows.get(0);
  }

  void lockProject(String project) {
    one("select id from project where id=? for update", project);
  }
}
