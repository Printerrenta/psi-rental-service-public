package lt.printerrental.care;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.*;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.*;

@SpringBootTest(
    properties = {
      "OUTBOX_INITIAL_DELAY_MS=3600000",
      "NEON_AUTH_BASE_URL=https://auth.test/auth",
      "NEON_AUTH_JWKS_URL=https://auth.test/jwks"
    })
@AutoConfigureMockMvc
@Testcontainers
class CareIT {
  @Container
  static final PostgreSQLContainer<?> PG =
      new lt.printerrental.testing.TestPostgresContainer("postgres:17-alpine");

  @DynamicPropertySource
  static void database(DynamicPropertyRegistry p) {
    p.add("DB_SCHEMA", () -> "public");
    p.add("spring.datasource.url", PG::getJdbcUrl);
    p.add("spring.datasource.username", PG::getUsername);
    p.add("spring.datasource.password", PG::getPassword);
    p.add("spring.flyway.url", PG::getJdbcUrl);
    p.add("spring.flyway.user", PG::getUsername);
    p.add("spring.flyway.password", PG::getPassword);
  }

  @MockitoBean org.springframework.security.oauth2.jwt.JwtDecoder decoder;
  @MockitoBean lt.printerrental.auth.SigningKeyProvider keys;
  @MockitoBean lt.printerrental.auth.UserIdentityResolver identities;
  @MockitoBean lt.printerrental.events.EventPublisher publisher;
  @MockitoBean lt.printerrental.messaging.OutboxDispatchJob outbox;
  @Autowired MockMvc mvc;
  @Autowired ObjectMapper mapper;
  @Autowired JdbcTemplate db;
  @Autowired CareService service;
  @Autowired PlatformTransactionManager transactions;
  private static final String BASE = "/api/supplies";

  @BeforeEach
  void clean() {
    db.execute(
        "TRUNCATE supply_orders, maintenance_tasks, maintenance_plans, contract_terms, contract_accounting, repair_requests, rental_contracts,"
            + " rental_requests, printers, outbox_events, rental_request_locations, printer_locations, customer_locations");
  }

  private UUID activeContract(String owner) {
    var printer = UUID.randomUUID();
    var request = UUID.randomUUID();
    var contract = UUID.randomUUID();
    db.update(
        "INSERT INTO printers(id,serial_number,manufacturer,model,color_capable) VALUES (?,?,"
            + " 'Test','Repair',false)",
        printer,
        printer.toString());
    db.update(
        """
        INSERT INTO rental_requests(id,customer_name,customer_email,start_date,end_date,status,
         created_at,updated_at,printer_id,owner_subject,estimated_monthly_pages,color_printing_required)
        VALUES (?, 'Test','repair@example.com',CURRENT_DATE,CURRENT_DATE+1,'APPROVED',now(),now(),?,?,100,false)
        """,
        request,
        printer,
        owner);
    db.update(
        """
        INSERT INTO rental_contracts(id,rental_request_id,printer_id,customer_name,customer_email,
         start_date,end_date,monthly_fee,included_mono_pages,included_color_pages,mono_page_price,
         color_page_price,currency,status,created_at,initial_mono_reading,initial_color_reading,
         initial_reading_date,activated_at)
        VALUES (?,?,?,'Test','repair@example.com',CURRENT_DATE,CURRENT_DATE+1,10,100,0,0.01,0,'EUR','ACTIVE',now(),0,0,CURRENT_DATE,now())
        """,
        contract,
        request,
        printer);
    var location = UUID.randomUUID();
    db.update("INSERT INTO customer_locations(id,owner_subject,name,address,city) VALUES (?,?,'Biuras','A g. 1','Vilnius')",location,owner);
    db.update("INSERT INTO printer_locations(printer_id,location_id) VALUES (?,?)",printer,location);
    return contract;
  }


  private org.springframework.test.web.servlet.ResultActions order(UUID contract,String owner) throws Exception {
    return mvc.perform(post(BASE).with(user(owner).roles("CUSTOMER")).contentType(MediaType.APPLICATION_JSON)
        .content(mapper.writeValueAsBytes(Map.of("contractId",contract,"quantity",2,
            "material","BLACK","comment","Priimamasis"))));
  }

  private String create() throws Exception {
    var contract=activeContract("alice");
    var response=order(contract,"alice").andExpect(status().isCreated())
        .andExpect(jsonPath("$.device.address").value("Biuras, A g. 1, Vilnius"))
        .andExpect(jsonPath("$.status").value("PENDING")).andReturn().getResponse();
    return mapper.readTree(response.getContentAsByteArray()).get("id").asText();
  }

  private org.springframework.test.web.servlet.ResultActions decide(String id,boolean staff,String status,
                                                                   String reason) throws Exception {
    return mvc.perform(patch(BASE+"/"+id).with(staff ? user("emp").roles("EMPLOYEE") :
        user("alice").roles("CUSTOMER")).contentType(MediaType.APPLICATION_JSON)
        .content(mapper.writeValueAsBytes(Map.of("status",status,"reason",reason))));
  }

  @Test void orderLifecycleAndRecipients() throws Exception {
    var id=create();
    decide(id,false,"APPROVED","").andExpect(status().isForbidden());
    decide(id,true,"DELIVERED","").andExpect(status().isConflict());
    decide(id,true,"APPROVED","").andExpect(jsonPath("$.status").value("APPROVED"));
    decide(id,false,"CANCELLED","").andExpect(status().isConflict());
    decide(id,true,"DELIVERED","").andExpect(jsonPath("$.status").value("DELIVERED"));
    decide(id,true,"DELIVERED","").andExpect(status().isConflict());
    assertThat(db.queryForList("SELECT event_type FROM outbox_events WHERE payload->>'ownerSubject'='alice'",String.class))
        .containsExactlyInAnyOrder("SupplyApproved","SupplyDelivered");
    assertThat(db.queryForList("SELECT event_type FROM outbox_events WHERE payload->>'ownerSubject' IS NULL",String.class))
        .containsExactly("SupplyRequested");
  }

  @Test void ownerAndActiveContractAreRequired() throws Exception {
    var id=create();
    var foreign=activeContract("bob");
    order(foreign,"alice").andExpect(status().isNotFound());
    mvc.perform(get(BASE+"/devices").with(user("alice").roles("CUSTOMER")))
        .andExpect(jsonPath("$.length()").value(1));
    mvc.perform(get(BASE+"/"+id).with(user("bob").roles("CUSTOMER"))).andExpect(status().isNotFound());
    mvc.perform(get(BASE).with(user("bob").roles("CUSTOMER"))).andExpect(jsonPath("$.length()").value(0));
    mvc.perform(get(BASE).with(user("admin").roles("ADMIN"))).andExpect(jsonPath("$.length()").value(1));
    db.update("DELETE FROM printer_locations");
    order(foreign,"bob").andExpect(status().isConflict());
    mvc.perform(post(BASE).with(user("alice").roles("CUSTOMER")).contentType(MediaType.APPLICATION_JSON)
        .content(mapper.writeValueAsBytes(Map.of("contractId",foreign,"quantity",0,"material","DRUM"))))
        .andExpect(status().isBadRequest());
  }

  @Test void rejectAndCancel() throws Exception {
    var first=create();
    decide(first,true,"REJECTED"," ").andExpect(status().isBadRequest());
    decide(first,true,"REJECTED","Nėra sandėlyje").andExpect(jsonPath("$.reason").value("Nėra sandėlyje"));
    decide(first,false,"CANCELLED","").andExpect(status().isConflict());
    var second=create();
    decide(second,false,"CANCELLED","").andExpect(jsonPath("$.status").value("CANCELLED"));
    decide(second,true,"APPROVED","").andExpect(status().isConflict());
    assertThat(db.queryForObject("SELECT payload->>'ownerSubject' FROM outbox_events WHERE event_type='SupplyRejected'",String.class))
        .isEqualTo("alice");
  }

  private final java.time.LocalDate today=java.time.LocalDate.now(java.time.ZoneId.of("Europe/Vilnius"));

  private UUID plan(int offset,boolean enabled) throws Exception {
    var p=UUID.randomUUID();
    db.update("INSERT INTO printers VALUES (?,?,'Printer','Model',true)",p,p.toString());
    mvc.perform(post("/api/maintenance/plans").with(user("staff").roles("EMPLOYEE"))
        .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsBytes(Map.of("printerId",p,
            "intervalDays",30,"enabled",enabled,"nextDue",today.plusDays(offset)))))
        .andExpect(status().isOk());
    return p;
  }

  @Test void dueOverdueFutureAndDisabled() throws Exception {
    var due=plan(0,true);
    var late=plan(-4,true);
    plan(1,true);
    plan(-1,false);
    mvc.perform(get("/api/maintenance").with(user("staff").roles("EMPLOYEE")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.tasks.length()").value(2));
    assertThat(service.generateDue()).isZero();
    assertThat(db.queryForList("SELECT printer_id FROM maintenance_tasks",UUID.class))
        .containsExactlyInAnyOrder(due,late);
    assertThat(db.queryForObject("SELECT count(*) FROM outbox_events WHERE event_type='MaintenanceDue' AND payload->>'ownerSubject' IS NULL",Integer.class)).isEqualTo(2);
  }

  @Test void existingDuePlanCanBeRecoveredWithoutDuplicatingEvents() throws Exception {
    var printer=plan(1,true);
    db.update("UPDATE maintenance_plans SET next_due=? WHERE printer_id=?",today,printer);
    for (int i=0;i<2;i++) {
      var version=db.queryForObject("SELECT version FROM maintenance_plans WHERE printer_id=?", Long.class,printer);
      mvc.perform(post("/api/maintenance/plans").with(user("staff").roles("EMPLOYEE"))
          .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsBytes(Map.of("printerId",printer,
              "intervalDays",30,"enabled",true,"nextDue",today,"version",version))))
          .andExpect(status().isOk());
    }
    assertThat(db.queryForObject("SELECT count(*) FROM maintenance_tasks",Integer.class)).isOne();
    assertThat(db.queryForObject("SELECT count(*) FROM outbox_events WHERE event_type='MaintenanceDue'",Integer.class)).isOne();
  }

  @Test void simultaneousChecksAndUniqueConstraint() throws Exception {
    var printer=plan(1,true);
    db.update("UPDATE maintenance_plans SET next_due=? WHERE printer_id=?",today,printer);
    var barrier=new CyclicBarrier(2);
    try(var pool=Executors.newFixedThreadPool(2)) {
      Callable<Integer> check=() -> { barrier.await(10,TimeUnit.SECONDS); return service.generateDue(); };
      var a=pool.submit(check);
      var b=pool.submit(check);
      assertThat(a.get(20,TimeUnit.SECONDS)+b.get(20,TimeUnit.SECONDS)).isOne();
    }
    assertThat(db.queryForObject("SELECT count(*) FROM maintenance_tasks",Integer.class)).isOne();
    assertThat(db.queryForObject("SELECT count(*) FROM outbox_events",Integer.class)).isOne();
    assertThatThrownBy(() -> db.update("INSERT INTO maintenance_tasks(id,printer_id,due_date,status) VALUES (?,?,?,'CANCELLED')",
        UUID.randomUUID(),printer,today)).isInstanceOf(DataIntegrityViolationException.class);
  }

  private void changeTask(String status,String work,int code) throws Exception {
    UUID id=db.queryForObject("SELECT id FROM maintenance_tasks",UUID.class);
    mvc.perform(patch("/api/maintenance/tasks/"+id).with(user("staff").roles("ADMIN"))
        .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsBytes(Map.of("status",status,"workDone",work))))
        .andExpect(status().is(code));
  }

  @Test void completionUsesVilniusDateAndPreservesHistory() throws Exception {
    plan(-12,true);
    service.generateDue();
    changeTask("COMPLETED","Darbas",409);
    changeTask("IN_PROGRESS","",200);
    changeTask("COMPLETED"," ",400);
    changeTask("COMPLETED","Pakeistas būgnas",200);
    assertThat(db.queryForObject("SELECT next_due FROM maintenance_plans",java.time.LocalDate.class))
        .isEqualTo(today.plusDays(30));
    assertThat(service.generateDue()).isZero();
    mvc.perform(get("/api/maintenance").with(user("admin").roles("ADMIN")))
        .andExpect(jsonPath("$.tasks[0].workDone").value("Pakeistas būgnas"));
  }

  @Test void cancelledTaskStopsPlan() throws Exception {
    plan(0,true);
    service.generateDue();
    changeTask("CANCELLED","",200);
    assertThat(service.generateDue()).isZero();
    assertThat(db.queryForObject("SELECT enabled FROM maintenance_plans",Boolean.class)).isFalse();
  }

  @Test void customerAndAnonymousCannotSchedule() throws Exception {
    mvc.perform(get("/api/maintenance").with(user("alice").roles("CUSTOMER"))).andExpect(status().isForbidden());
    mvc.perform(post("/api/maintenance/plans").with(user("alice").roles("CUSTOMER"))).andExpect(status().isForbidden());
    mvc.perform(post("/api/maintenance/check").with(user("alice").roles("CUSTOMER"))).andExpect(status().isForbidden());
    mvc.perform(post("/api/maintenance/check").with(user("staff").roles("EMPLOYEE"))).andExpect(status().isForbidden());
    mvc.perform(post("/internal/maintenance/check")).andExpect(status().isForbidden());
  }
}
