package lt.printerrental.rental;

import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PrinterRepository extends JpaRepository<Printer, UUID> {
  @org.springframework.data.jpa.repository.Modifying
  @Query(value = "DELETE FROM {h-schema}printer_locations p USING {h-schema}customer_locations l WHERE p.location_id=l.id AND p.printer_id=:printer AND l.owner_subject<>:owner", nativeQuery = true)
  void clearOtherCustomerLocation(@Param("printer") UUID printer, @Param("owner") String owner);
  /** Contracts, rental requests and repairs keep the printer as history, so it must stay in the catalog. */
  @Query(
      value =
          "SELECT EXISTS (SELECT 1 FROM {h-schema}rental_contracts WHERE printer_id=:printer)"
              + " OR EXISTS (SELECT 1 FROM {h-schema}rental_requests WHERE printer_id=:printer)"
              + " OR EXISTS (SELECT 1 FROM {h-schema}repair_requests WHERE printer_id=:printer)",
      nativeQuery = true)
  boolean hasHistory(@Param("printer") UUID printer);

  @org.springframework.data.jpa.repository.Modifying
  @Query(value = "DELETE FROM {h-schema}printer_locations WHERE printer_id=:printer", nativeQuery = true)
  void clearLocation(@Param("printer") UUID printer);

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select p from Printer p where p.id = :id")
  Optional<Printer> lockById(@Param("id") UUID id);
}
