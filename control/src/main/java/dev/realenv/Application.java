package dev.realenv;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

@SpringBootApplication
@EnableScheduling
@EnableAsync
@RestControllerAdvice
public class Application {
  @Bean
  java.time.Clock clock() {
    return java.time.Clock.systemUTC();
  }

  public static void main(String[] args) {
    SpringApplication.run(Application.class, args);
  }

  @Bean
  OncePerRequestFilter auth(
      @Value("${REALENV_USER_TOKEN:}") String token,
      @Value("${REALENV_REVIEWER_TOKEN:}") String reviewer,
      @Value("${REALENV_EXECUTOR_TOKEN:}") String executor,
      @Value("${REALENV_MEMBER_ID:}") String member,
      @Value("${REALENV_MEMBER_TOKEN:}") String memberToken,
      ProjectService projects,
      ObjectMapper json) {
    var credentials =
        java.util.stream.Stream.of(token, reviewer, executor, memberToken)
            .filter(v -> !v.isBlank())
            .toList();
    if (new java.util.HashSet<>(credentials).size() != credentials.size())
      throw new IllegalStateException("Local credentials must be distinct");
    if (!memberToken.isBlank()
        && (!member.matches("[A-Za-z0-9_-]{1,40}")
            || member.equals("local")
            || member.equals("reviewer")))
      throw new IllegalStateException("Invalid member identity");
    return new OncePerRequestFilter() {
      protected void doFilterInternal(
          HttpServletRequest req, HttpServletResponse res, FilterChain chain)
          throws IOException, ServletException {
        String auth = req.getHeader("Authorization");
        boolean review = !reviewer.isBlank() && ("Bearer " + reviewer).equals(auth);
        String path = req.getRequestURI();
        if (!memberToken.isBlank() && ("Bearer " + memberToken).equals(auth)) {
          var route =
              java.util.regex.Pattern.compile(
                      "/api/v1/projects/([a-f0-9-]{36})/(resources|knowledge|sources)")
                  .matcher(path);
          if (route.matches()) {
            String role = projects.role(route.group(1), member);
            boolean read = "GET".equals(req.getMethod()) && !"sources".equals(route.group(2));
            boolean upload = "POST".equals(req.getMethod()) && "sources".equals(route.group(2));
            if ((read && java.util.Set.of("VIEWER", "TESTER").contains(role))
                || (upload && "TESTER".equals(role))) {
              req.setAttribute("actor", member);
              chain.doFilter(req, res);
              return;
            }
          }
          res.sendError(403);
          return;
        }
        if (path.startsWith("/internal/review/")) {
          if (review
              && "GET".equals(req.getMethod())
              && path.matches("/internal/review/(knowledge|approvals)/[a-f0-9-]+"))
            chain.doFilter(req, res);
          else res.sendError(403);
          return;
        }
        if (path.startsWith("/internal/")) {
          if (!executor.isBlank() && ("Bearer " + executor).equals(auth)) chain.doFilter(req, res);
          else res.sendError(401);
          return;
        }
        if (review
            && !(("POST".equals(req.getMethod())
                    && path.matches("/api/v1/(approvals|knowledge)/[a-f0-9-]+/review"))
                || ("GET".equals(req.getMethod())
                    && path.matches("/api/v1/approvals/[a-f0-9-]+")))) {
          res.setStatus(403);
          res.setContentType("application/json");
          json.writeValue(res.getOutputStream(), error("FORBIDDEN", "审核凭据仅能查看和处理审批单"));
        } else if (review || (!token.isBlank() && ("Bearer " + token).equals(auth))) {
          req.setAttribute("actor", review ? "reviewer" : "local");
          chain.doFilter(req, res);
        } else {
          res.setStatus(401);
          res.setContentType("application/json");
          json.writeValue(res.getOutputStream(), error("UNAUTHENTICATED", "需要本地工作台凭证"));
        }
      }
    };
  }

  static Map<String, String> error(String code, String message) {
    return Map.of("code", code, "message", message, "requestId", UUID.randomUUID().toString());
  }

  @ExceptionHandler(Fault.class)
  Map<String, String> handle(Fault f, HttpServletResponse res) {
    res.setStatus(f.status);
    return Map.of("code", f.code, "message", f.getMessage(), "requestId", f.requestId);
  }

  @ExceptionHandler({
    HttpMessageNotReadableException.class,
    MaxUploadSizeExceededException.class,
    org.springframework.web.bind.ServletRequestBindingException.class
  })
  Map<String, String> invalid(HttpServletResponse res) {
    res.setStatus(400);
    return error("BAD_INPUT", "请检查必填参数及上传文件大小");
  }
}

class Fault extends RuntimeException {
  final int status;
  final String code;

  final String requestId;

  Fault(int status, String code, String message) {
    this(status, code, message, UUID.randomUUID().toString());
  }

  Fault(int status, String code, String message, String requestId) {
    super(message);
    this.requestId = requestId;
    this.status = status;
    this.code = code;
  }

  static Fault bad(String message) {
    return new Fault(422, "INVALID_RULE", message);
  }

  static Fault conflict(String message) {
    return new Fault(409, "CONFLICT", message);
  }
}
