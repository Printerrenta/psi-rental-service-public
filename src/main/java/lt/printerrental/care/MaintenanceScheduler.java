package lt.printerrental.care;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.*;

@RestController
@ConditionalOnProperty(name="INTERNAL_AUTH_MODE", havingValue="google")
public class MaintenanceScheduler {
  private final CareService care;
  public MaintenanceScheduler(CareService care) { this.care = care; }

  @PostMapping("/internal/maintenance/check")
  public int check() { return care.generateDue(); }
}

@Component
@ConditionalOnProperty(name="INTERNAL_AUTH_MODE", havingValue="emulator")
class LocalMaintenanceJob {
  private final CareService care;
  LocalMaintenanceJob(CareService care) { this.care = care; }

  @Scheduled(cron="0 0 7 * * *",zone="Europe/Vilnius")
  public void check() { care.generateDue(); }
}
