package lt.printerrental.care;

import static lt.printerrental.care.Care.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.time.*;
import java.util.*;
import lt.printerrental.auth.*;
import lt.printerrental.events.EventRecorder;
import lt.printerrental.rental.RentalConflictException;
import org.junit.jupiter.api.Test;

class CareTest {
  @Test void vilniusMidnightAndStaffCheck() {
    var repository = mock(CareRepository.class);
    var user = mock(CurrentUser.class);
    when(user.isStaff()).thenReturn(true);
    var service = new CareService(repository,user,new RentalAccessPolicy(user),mock(EventRecorder.class),
        Clock.fixed(Instant.parse("2026-07-14T21:15:00Z"),ZoneOffset.UTC),"emulator");
    assertThat(service.manualCheck()).isZero();
    verify(repository).due(LocalDate.of(2026,7,15));
  }

  @Test void terminalOrdersCannotBeReopened() {
    for (var status : List.of(OrderStatus.DELIVERED,OrderStatus.CANCELLED,OrderStatus.REJECTED)) {
      var order = new Order(UUID.randomUUID(),null,Material.BLACK,1,"",status,null,null,null);
      for (var target : OrderStatus.values())
        assertThatThrownBy(() -> order.check(target)).isInstanceOf(RentalConflictException.class);
    }
  }

  @Test void closedTasksStayClosed() {
    for (var status : List.of(TaskStatus.CANCELLED,TaskStatus.COMPLETED)) {
      var task = new Task(UUID.randomUUID(),UUID.randomUUID(),null,status,null,null,null,null);
      for (var target : TaskStatus.values())
        assertThatThrownBy(() -> task.check(target)).isInstanceOf(RentalConflictException.class);
    }
  }
}
