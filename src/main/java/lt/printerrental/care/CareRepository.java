package lt.printerrental.care;

import static lt.printerrental.care.Care.*;

import java.sql.*;
import java.time.*;
import java.util.*;
import lt.printerrental.rental.PrinterNotFoundException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class CareRepository {
  private final JdbcTemplate db;
  private final String prefix;

  public CareRepository(JdbcTemplate db, @Value("${DB_SCHEMA:rental}") String schema) {
    if (!schema.matches("[a-z][a-z0-9_]*")) throw new IllegalArgumentException("Invalid schema");
    this.db = db;
    prefix = schema + ".";
  }

  private String sql(String query) { return query.replace("@", prefix); }

  private Device device(ResultSet r) throws SQLException {
    return new Device(r.getObject("contract_id", UUID.class), r.getObject("printer_id", UUID.class),
        r.getString("model"), r.getString("serial_number"), r.getString("customer_name"),
        r.getObject("location_id", UUID.class), r.getString("delivery_address"));
  }

  List<Device> devices(String owner, UUID lockContract) {
    String query = """
        SELECT c.id contract_id, c.printer_id, c.customer_name, p.serial_number,
               concat_ws(' ',p.manufacturer,p.model) model, l.id location_id,
               CASE WHEN l.id IS NULL THEN NULL ELSE concat_ws(', ',l.name,l.address,l.city) END delivery_address
          FROM @rental_contracts c JOIN @rental_requests r ON r.id=c.rental_request_id
          JOIN @printers p ON p.id=c.printer_id
          LEFT JOIN @printer_locations pl ON pl.printer_id=p.id
          LEFT JOIN @rental_request_locations rl ON rl.request_id=r.id
          LEFT JOIN @customer_locations l ON l.id=coalesce(pl.location_id,rl.location_id)
                                         AND l.owner_subject=r.owner_subject
         WHERE c.status='ACTIVE' AND r.owner_subject=?
        """;
    return db.query(sql(query + (lockContract == null ? " ORDER BY p.serial_number" :
        " AND c.id=? FOR SHARE OF c")), (r,i) -> device(r),
        lockContract == null ? new Object[]{owner} : new Object[]{owner,lockContract});
  }

  void insert(UUID id, String owner, Device d, NewOrder input) {
    db.update(sql("""
        INSERT INTO @supply_orders(id,contract_id,printer_id,owner_subject,customer_name,
          location_id,delivery_address,material,quantity,comment) VALUES (?,?,?,?,?,?,?,?,?,?)
        """), id,d.contractId(),d.printerId(),owner,d.customer(),d.locationId(),d.address(),
        input.material().name(),input.quantity(),input.comment()==null ? "" : input.comment().strip());
  }

  record OwnedOrder(Order order, String owner) {}

  List<OwnedOrder> orders(String owner, UUID id, boolean lock) {
    var args = new ArrayList<Object>();
    String query = """
        SELECT o.*, concat_ws(' ',p.manufacturer,p.model) model, p.serial_number
        FROM @supply_orders o JOIN @printers p ON p.id=o.printer_id WHERE true
        """;
    if (owner != null) { query += " AND o.owner_subject=?"; args.add(owner); }
    if (id != null) { query += " AND o.id=?"; args.add(id); }
    return db.query(sql(query + (lock ? " FOR UPDATE OF o" : " ORDER BY o.created_at DESC,o.id")),
        (r,i) -> new OwnedOrder(new Order(r.getObject("id",UUID.class),device(r),
          Material.valueOf(r.getString("material")),r.getInt("quantity"),r.getString("comment"),
          OrderStatus.valueOf(r.getString("status")),r.getString("reason"),
          instant(r,"created_at"),instant(r,"updated_at")),r.getString("owner_subject")),args.toArray());
  }

  void decide(UUID id, OrderStatus next, String reason) {
    db.update(sql("UPDATE @supply_orders SET status=?,reason=?,updated_at=now() WHERE id=?"),
        next.name(),reason,id);
  }

  private static Instant instant(ResultSet r, String field) throws SQLException {
    var t = r.getTimestamp(field);
    return t == null ? null : t.toInstant();
  }

  List<Plan> plans() {
    return db.query(sql("SELECT * FROM @maintenance_plans ORDER BY next_due,printer_id"),
        (r,i) -> plan(r));
  }

  private Plan plan(ResultSet r) throws SQLException {
    return new Plan(r.getObject("printer_id",UUID.class),r.getInt("interval_days"),
        r.getObject("next_due",LocalDate.class),r.getBoolean("enabled"),r.getLong("version"));
  }

  void lockPrinter(UUID printer) {
    if (db.queryForList(sql("SELECT id FROM @printers WHERE id=? FOR UPDATE"),UUID.class,printer).isEmpty())
      throw new PrinterNotFoundException(printer);
  }

  Optional<Plan> lockPlan(UUID printer) {
    return db.query(sql("SELECT * FROM @maintenance_plans WHERE printer_id=? FOR UPDATE"),
        (r,i) -> plan(r),printer).stream().findFirst();
  }

  boolean cancelled(UUID printer, LocalDate date) {
    return Boolean.TRUE.equals(db.queryForObject(sql("""
        SELECT EXISTS(SELECT 1 FROM @maintenance_tasks WHERE printer_id=?
          AND due_date=? AND status='CANCELLED')
        """),Boolean.class,printer,date));
  }

  boolean unavailable(UUID printer, LocalDate date) {
    return Boolean.TRUE.equals(db.queryForObject(sql("""
        SELECT EXISTS(SELECT 1 FROM @maintenance_tasks WHERE printer_id=?
          AND (due_date=? OR status IN ('PENDING','IN_PROGRESS')))
        """),Boolean.class,printer,date));
  }

  void savePlan(UUID printer, int days, LocalDate date, boolean enabled) {
    db.update(sql("""
        INSERT INTO @maintenance_plans(printer_id,interval_days,next_due,enabled) VALUES (?,?,?,?)
        ON CONFLICT(printer_id) DO UPDATE SET interval_days=excluded.interval_days,
          next_due=excluded.next_due,enabled=excluded.enabled,version=maintenance_plans.version+1
        """),printer,days,date,enabled);
  }

  List<Plan> due(LocalDate today) {
    return db.query(sql("""
        SELECT p.* FROM @maintenance_plans p WHERE p.enabled AND p.next_due<=?
        AND NOT EXISTS(SELECT 1 FROM @maintenance_tasks t WHERE t.printer_id=p.printer_id
            AND (t.due_date=p.next_due OR t.status IN ('PENDING','IN_PROGRESS')))
        ORDER BY p.next_due,p.printer_id FOR UPDATE OF p SKIP LOCKED
        """),(r,i) -> plan(r),today);
  }

  boolean schedule(UUID id, Plan plan) {
    return db.update(sql("""
        INSERT INTO @maintenance_tasks(id,printer_id,due_date) VALUES (?,?,?)
        ON CONFLICT DO NOTHING
        """),id,plan.printerId(),plan.nextDue()) == 1;
  }

  List<Task> tasks(UUID id) {
    return db.query(sql("SELECT * FROM @maintenance_tasks " +
        (id==null ? "ORDER BY due_date DESC,id" : "WHERE id=? FOR UPDATE")),
        (r,i) -> new Task(r.getObject("id",UUID.class),r.getObject("printer_id",UUID.class),
          r.getObject("due_date",LocalDate.class),TaskStatus.valueOf(r.getString("status")),
          instant(r,"created_at"),instant(r,"started_at"),instant(r,"completed_at"),r.getString("work_done")),
        id==null ? new Object[0] : new Object[]{id});
  }

  void updateTask(UUID id, TaskStatus status, String work, Instant time) {
    db.update(sql("""
        UPDATE @maintenance_tasks SET status=?,work_done=?,
          started_at=CASE WHEN ?='IN_PROGRESS' THEN ? ELSE started_at END,
          completed_at=CASE WHEN ?='COMPLETED' THEN CAST(? AS timestamptz) ELSE NULL END WHERE id=?
        """),status.name(),work,status.name(),Timestamp.from(time),status.name(),Timestamp.from(time),id);
  }
}
