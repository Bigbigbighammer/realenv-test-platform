package dev.realenv;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(
    properties = {
      "spring.datasource.url=jdbc:h2:mem:tests;MODE=MySQL;DATABASE_TO_LOWER=TRUE",
      "REALENV_USER_TOKEN=local-test"
    })
@AutoConfigureMockMvc
class ProjectsTest {
  @Autowired MockMvc mvc;

  @Test
  void rejectsAnonymousAndDuplicateNames() throws Exception {
    mvc.perform(get("/api/v1/projects")).andExpect(status().isUnauthorized());
    for (int expected : new int[] {201, 409}) {
      mvc.perform(
              post("/api/v1/projects")
                  .contentType("application/json")
                  .header("Authorization", "Bearer local-test")
                  .content("{\"name\":\"Demo\"}"))
          .andExpect(status().is(expected));
    }
  }

  @Test
  void rejectsMissingKindsBeforePersisting() throws Exception {
    var file = new MockMultipartFile("files", "prd.md", "text/plain", "AC-01".getBytes());
    mvc.perform(
            multipart("/api/v1/projects/unknown/sources")
                .file(file)
                .header("Authorization", "Bearer local-test")
                .param("manifest", "[{\"path\":\"prd.md\",\"kind\":\"PRD\"}]"))
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.code").value("INVALID_RULE"));
  }
}
