package dev.realenv;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

import java.io.IOException;
import java.util.Map;
import java.util.UUID;

@SpringBootApplication
@EnableScheduling
@RestControllerAdvice
public class Application {
    public static void main(String[] args) {
        SpringApplication.run(Application.class, args);
    }

    @Bean
    OncePerRequestFilter auth(@Value("${REALENV_USER_TOKEN:}") String token, ObjectMapper json) {
        return new OncePerRequestFilter() {
            protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res,
                    FilterChain chain) throws IOException, ServletException {
                if (!token.isBlank() && ("Bearer " + token).equals(req.getHeader("Authorization"))) {
                    chain.doFilter(req, res);
                } else {
                    res.setStatus(401);
                    res.setContentType("application/json");
                    json.writeValue(res.getOutputStream(), error("UNAUTHENTICATED", "需要本地工作台凭证"));
                }
            }
        };
    }

    static Map<String,String> error(String code, String message) {
        return Map.of("code", code, "message", message, "requestId", UUID.randomUUID().toString());
    }

    @ExceptionHandler(Fault.class)
    Map<String,String> handle(Fault f, HttpServletResponse res) {
        res.setStatus(f.status);
        return error(f.code, f.getMessage());
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MaxUploadSizeExceededException.class,
        org.springframework.web.bind.ServletRequestBindingException.class})
    Map<String,String> invalid(HttpServletResponse res) {
        res.setStatus(400);
        return error("BAD_INPUT", "请检查必填参数及上传文件大小");
    }
}

class Fault extends RuntimeException {
    final int status;
    final String code;
    Fault(int status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }
    static Fault bad(String message) { return new Fault(422, "INVALID_RULE", message); }
    static Fault conflict(String message) { return new Fault(409, "CONFLICT", message); }
}
