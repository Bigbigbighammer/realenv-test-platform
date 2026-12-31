package dev.realenv;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.Test;

class BusinessStageTest {
  @Test
  void onlyContractDeclaredReadCanRepeat() {
    var item = new ObjectMapper().createObjectNode();
    item.put("id", "id").put("status", "READY");
    var step = item.putArray("steps").addObject().put("method", "GET").put("path", "/orders/:id");
    var plan =
        new PlanService.Detail("p", 1, "DRAFT", "C", "v", List.of(item), List.of(), List.of());
    var stage = new SimulationPolicy.LocalStage(1, List.of(List.of("id")), 0);
    var scope = stage.scope(plan, "VERIFY");
    assertEquals(List.of("GET /orders/:id"), scope.routes());
    assertFalse(SimulationPolicy.select(plan, scope).get(0).loadable());
    item.putArray("refs")
        .addObject()
        .put("kind", "API")
        .putArray("lines")
        .add("只读：GET /orders/:id");
    assertTrue(SimulationPolicy.select(plan, scope).get(0).loadable());
    step.put("path", "/orders/../admin");
    assertThrows(Fault.class, () -> stage.scope(plan, "VERIFY"));
    step.put("path", "//other-host/orders");
    assertThrows(Fault.class, () -> stage.scope(plan, "VERIFY"));
  }
}
