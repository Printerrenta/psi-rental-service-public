package lt.printerrental.care;

import static lt.printerrental.care.Care.*;

import java.time.*;
import java.util.*;
import lt.printerrental.auth.*;
import lt.printerrental.events.EventRecorder;
import lt.printerrental.rental.RentalConflictException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly=true)
public class CareService {
  private final CareRepository db;
  private final CurrentUser user;
  private final RentalAccessPolicy access;
  private final EventRecorder events;
  private final Clock clock;
  private final boolean manual;

  public CareService(CareRepository db, CurrentUser user, RentalAccessPolicy access,
                     EventRecorder events, Clock clock, @Value("${INTERNAL_AUTH_MODE:deny}") String mode) {
    this.db = db;
    this.user = user;
    this.access = access;
    this.events = events;
    this.clock = clock.withZone(ZoneId.of("Europe/Vilnius"));
    this.manual = "emulator".equals(mode) && System.getenv("K_SERVICE")==null;
  }

  private String customer() {
    if (!user.hasRole(UserRole.CUSTOMER) || user.isStaff())
      throw new AccessDeniedException("Užsakymus teikia klientai.");
    return user.subject();
  }

  public List<Device> devices() { return db.devices(customer(),null); }

  public List<Order> orders() {
    return db.orders(user.isStaff() ? null : customer(),null,false).stream()
        .map(CareRepository.OwnedOrder::order).toList();
  }

  private CareRepository.OwnedOrder find(UUID id, boolean lock) {
    return db.orders(user.isStaff() ? null : customer(),id,lock).stream().findFirst()
        .orElseThrow(() -> new CareNotFound("Užsakymas nerastas."));
  }

  public Order get(UUID id) { return find(id,false).order(); }

  @Transactional
  public Order create(NewOrder input) {
    String owner = customer();
    var device = db.devices(owner,input.contractId()).stream().findFirst()
        .orElseThrow(() -> new CareNotFound("Aktyvi sutartis nerasta."));
    if (device.locationId()==null)
      throw new RentalConflictException("Nenurodyta įrenginio vieta. Kreipkitės į darbuotoją.");
    var id = UUID.randomUUID();
    db.insert(id,owner,device,input);
    events.record("SupplyRequested",id,null,Map.of("printerId",device.printerId()));
    return get(id);
  }

  @Transactional
  public Order decide(UUID id, Decision change) {
    if (change.status()==OrderStatus.CANCELLED) customer();
    else access.requireStaff();
    var current = find(id,true);
    current.order().check(change.status());
    String reason = requiredText(change.reason(),change.status()==OrderStatus.REJECTED);
    db.decide(id,change.status(),reason);
    String type = switch (change.status()) {
      case APPROVED -> "SupplyApproved";
      case REJECTED -> "SupplyRejected";
      case DELIVERED -> "SupplyDelivered";
      case CANCELLED -> "SupplyCancelled";
      default -> throw new IllegalArgumentException("Neleistina būsena.");
    };
    events.record(type,id,change.status()==OrderStatus.CANCELLED ? null : current.owner(),
        Map.of("printerId",current.order().device().printerId()));
    return get(id);
  }

  private static String requiredText(String value, boolean required) {
    String text = value==null ? "" : value.strip();
    if (required == text.isEmpty())
      throw new IllegalArgumentException(required ? "Įrašykite paaiškinimą." : "Paaiškinimas nenumatytas.");
    return required ? text : null;
  }

  public Schedule schedule() {
    access.requireStaff();
    return new Schedule(LocalDate.now(clock),db.plans(),db.tasks(null),manual);
  }

  @Transactional
  public Plan save(Plan input) {
    access.requireStaff();
    var printer = Objects.requireNonNull(input.printerId());
    db.lockPrinter(printer);
    var old = db.lockPlan(printer);
    if (!Objects.equals(old.map(Plan::version).orElse(null),input.version()))
      throw new RentalConflictException("Planas pasikeitė. Atnaujinkite duomenis.");
    if (input.nextDue().getYear()<1 || input.nextDue().getYear()>9999)
      throw new IllegalArgumentException("Neteisinga data.");
    boolean changed = old.isEmpty() || !old.get().nextDue().equals(input.nextDue());
    if (changed && db.unavailable(printer,input.nextDue()))
      throw new RentalConflictException("Užbaikite pradėtą užduotį arba pasirinkite nenaudotą datą.");
    if (!changed && input.enabled() && !old.get().enabled()
        && db.cancelled(printer,input.nextDue()))
      throw new RentalConflictException("Po atšaukimo pasirinkite naują datą.");
    db.savePlan(printer,input.intervalDays(),input.nextDue(),input.enabled());
    var saved = db.lockPlan(printer).orElseThrow();
    // The daily scan may already have run. Only schedule this locked plan.
    if (saved.enabled() && !saved.nextDue().isAfter(LocalDate.now(clock))
        && !db.unavailable(printer,saved.nextDue())) {
      createTask(saved);
    }
    return saved;
  }

  @Transactional
  public int manualCheck() {
    access.requireStaff();
    if (!manual) throw new AccessDeniedException("Patikra leidžiama tik vietinėje aplinkoje.");
    return generateDue();
  }

  @Transactional
  public int generateDue() {
    int created = 0;
    for (var plan : db.due(LocalDate.now(clock))) {
      if (createTask(plan)) created++;
    }
    return created;
  }

  private boolean createTask(Plan plan) {
    var id = UUID.randomUUID();
    if (!db.schedule(id,plan)) return false;
    events.record("MaintenanceDue",id,null,Map.of(
        "printerId",plan.printerId(),"dueDate",plan.nextDue().toString()));
    return true;
  }

  @Transactional
  public Task change(UUID id, TaskChange change) {
    access.requireStaff();
    var task = db.tasks(id).stream().findFirst()
        .orElseThrow(() -> new CareNotFound("Užduotis nerasta."));
    task.check(change.status());
    var now = clock.instant();
    var work = requiredText(change.workDone(),change.status()==TaskStatus.COMPLETED);
    if (change.status()!=TaskStatus.IN_PROGRESS) {
      var plan = db.lockPlan(task.printerId()).orElseThrow();
      boolean complete = change.status()==TaskStatus.COMPLETED;
      LocalDate date = complete ? LocalDate.ofInstant(now,clock.getZone()).plusDays(plan.intervalDays())
                                : plan.nextDue();
      db.savePlan(plan.printerId(),plan.intervalDays(),date,complete && plan.enabled());
    }
    db.updateTask(id,change.status(),work,now);
    return db.tasks(id).getFirst();
  }
}
