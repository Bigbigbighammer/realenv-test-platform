package dev.realenv;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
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
  @Autowired ProjectService projects;
  @Autowired ObjectMapper mapper;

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

  @ParameterizedTest
  @ValueSource(strings = {"", "MODEL", "CODE", "MODEL,CODE"})
  void acceptsOptionalSourcesIndependently(String extras) throws Exception {
    var project = projects.create("optional-" + extras).get("id");
    var kinds = new ArrayList<>(List.of("PRD", "API"));
    if (!extras.isEmpty()) kinds.addAll(List.of(extras.split(",")));
    var parts =
        kinds.stream()
            .map(kind -> new ProjectService.SourceFile(kind + ".md", kind, "## AC-01"))
            .toList();
    var manifest = kinds.stream().map(kind -> Map.of("path", kind + ".md", "kind", kind)).toList();
    var version = projects.upload(project, mapper.writeValueAsString(manifest), parts);
    projects.requireReadyVersion(project, version.get("versionId"));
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
