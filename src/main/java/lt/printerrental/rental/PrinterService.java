package lt.printerrental.rental;

import java.util.UUID;
import lt.printerrental.auth.RentalAccessPolicy;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
public class PrinterService {
  private final PrinterRepository printers;
  private final RentalAccessPolicy access;

  public PrinterService(PrinterRepository printers, RentalAccessPolicy access) {
    this.printers = printers;
    this.access = access;
  }

  @Transactional
  public Printer create(CreatePrinter input) {
    access.requireStaff();
    try {
      return printers.saveAndFlush(new Printer(input));
    } catch (DataIntegrityViolationException error) {
      throw new RentalConflictException(
          "Printer serial number already exists or violates catalog constraints");
    }
  }

  @Transactional
  public Printer update(UUID id, UpdatePrinter input) {
    access.requireStaff();
    var printer = printers.lockById(id).orElseThrow(() -> new PrinterNotFoundException(id));
    printer.update(input);
    try {
      return printers.saveAndFlush(printer);
    } catch (DataIntegrityViolationException error) {
      throw new RentalConflictException(
          "Printer serial number already exists or violates catalog constraints");
    }
  }

  /**
   * Removes a catalog entry that was never rented, requested or repaired. Its location slot, if
   * any, goes with it; printers with history must stay so contracts and invoices keep their device.
   */
  @Transactional
  public void delete(UUID id) {
    access.requireStaff();
    var printer = printers.lockById(id).orElseThrow(() -> new PrinterNotFoundException(id));
    if (printers.hasHistory(id)) {
      throw new RentalConflictException(
          "Printer has contracts, rental requests or repairs and cannot be deleted");
    }
    printers.clearLocation(id);
    try {
      printers.delete(printer);
      printers.flush();
    } catch (DataIntegrityViolationException error) {
      // Foreign keys are the last line of defence if a new reference type is added later.
      throw new RentalConflictException("Printer is still referenced and cannot be deleted");
    }
  }

  public Printer get(UUID id) {
    access.requireStaff();
    return printers.findById(id).orElseThrow(() -> new PrinterNotFoundException(id));
  }

  public Page<Printer> list(int page, int size) {
    access.requireStaff();
    return printers.findAll(PageRequest.of(page, size, Sort.by("serialNumber", "id")));
  }
}
