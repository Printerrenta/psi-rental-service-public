package lt.printerrental.care;

import static lt.printerrental.care.Care.*;

import jakarta.validation.Valid;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
public class CareController {
  private final CareService care;
  public CareController(CareService care) { this.care = care; }

  @GetMapping("/supplies/devices")
  public List<Device> devices() { return care.devices(); }

  @GetMapping("/supplies")
  public List<Order> list() { return care.orders(); }

  @GetMapping("/supplies/{id}")
  public Order get(@PathVariable UUID id) { return care.get(id); }

  @PostMapping("/supplies")
  @ResponseStatus(HttpStatus.CREATED)
  public Order create(@Valid @RequestBody NewOrder order) { return care.create(order); }

  @PatchMapping("/supplies/{id}")
  public Order decide(@PathVariable UUID id, @Valid @RequestBody Decision decision) {
    return care.decide(id,decision);
  }

  @GetMapping("/maintenance")
  public Schedule schedule() { return care.schedule(); }

  @PostMapping("/maintenance/plans")
  public Plan save(@Valid @RequestBody Plan plan) { return care.save(plan); }

  @PatchMapping("/maintenance/tasks/{id}")
  public Task change(@PathVariable UUID id, @Valid @RequestBody TaskChange change) {
    return care.change(id,change);
  }

  @PostMapping("/maintenance/check")
  public int check() { return care.manualCheck(); }
}
