package lt.printerrental.care;

import jakarta.validation.constraints.*;
import java.time.*;
import java.util.*;
import lt.printerrental.rental.RentalConflictException;

public final class Care {
  private Care() {}

  public enum Material { BLACK, CYAN, MAGENTA, YELLOW, DRUM, WASTE, OTHER }
  public enum OrderStatus { PENDING, APPROVED, DELIVERED, REJECTED, CANCELLED }
  public enum TaskStatus { PENDING, IN_PROGRESS, COMPLETED, CANCELLED }

  public record Device(UUID contractId, UUID printerId, String model, String serialNumber,
                       String customer, UUID locationId, String address) {}
  public record NewOrder(@NotNull UUID contractId, @NotNull Material material,
                         @Min(1) @Max(1000) int quantity, @Size(max=2000) String comment) {}
  public record Decision(@NotNull OrderStatus status, @Size(max=1000) String reason) {}
  public record Order(UUID id, Device device, Material material, int quantity, String comment,
                      OrderStatus status, String reason, Instant createdAt, Instant updatedAt) {
    void check(OrderStatus target) {
      if (!(status == OrderStatus.PENDING && EnumSet.of(OrderStatus.APPROVED,
              OrderStatus.REJECTED, OrderStatus.CANCELLED).contains(target))
          && !(status == OrderStatus.APPROVED && target == OrderStatus.DELIVERED))
        throw new RentalConflictException("Užsakymo būsenos keisti nebegalima.");
    }
  }

  public record Plan(@NotNull UUID printerId,
                      @Min(1) @Max(3650) int intervalDays,
                     @NotNull LocalDate nextDue, @NotNull Boolean enabled, @PositiveOrZero Long version) {}
  public record TaskChange(@NotNull TaskStatus status, @Size(max=2000) String workDone) {}
  public record Task(UUID id, UUID printerId, LocalDate dueDate, TaskStatus status,
                     Instant createdAt, Instant startedAt, Instant completedAt, String workDone) {
    void check(TaskStatus target) {
      if (!(status == TaskStatus.PENDING && target == TaskStatus.IN_PROGRESS)
          && !(status == TaskStatus.IN_PROGRESS && target == TaskStatus.COMPLETED)
          && !((status == TaskStatus.PENDING || status == TaskStatus.IN_PROGRESS)
              && target == TaskStatus.CANCELLED))
        throw new RentalConflictException("Aptarnavimo užduoties būsena jau pasikeitė.");
    }
  }

  public record Schedule(LocalDate today, List<Plan> plans, List<Task> tasks, boolean manualCheck) {}
}
