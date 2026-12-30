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
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

@SpringBootApplication
@EnableScheduling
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
      ObjectMapper json) {
    if (!token.isBlank() && token.equals(reviewer))
      throw new IllegalStateException("Reviewer credential must be distinct");
    return new OncePerRequestFilter() {
      protected void doFilterInternal(
          HttpServletRequest req, HttpServletResponse res, FilterChain chain)
          throws IOException, ServletException {
        String auth = req.getHeader("Authorization");
        boolean review = !reviewer.isBlank() && ("Bearer " + reviewer).equals(auth);
        String path = req.getRequestURI();
        if (review
            && !(("POST".equals(req.getMethod())
                    && path.matches("/api/v1/approvals/[a-f0-9-]+/review"))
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
