CREATE TABLE supply_orders (
    id UUID PRIMARY KEY,
    contract_id UUID NOT NULL REFERENCES rental_contracts(id),
    printer_id UUID NOT NULL REFERENCES printers(id),
    owner_subject VARCHAR(255) NOT NULL,
    customer_name VARCHAR(120) NOT NULL,
    location_id UUID REFERENCES customer_locations(id),
    delivery_address TEXT NOT NULL,
    material VARCHAR(20) NOT NULL CHECK (material IN ('BLACK','CYAN','MAGENTA','YELLOW','DRUM','WASTE','OTHER')),
    quantity INTEGER NOT NULL CHECK (quantity BETWEEN 1 AND 1000),
    comment VARCHAR(2000) NOT NULL DEFAULT '',
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING'
        CHECK (status IN ('PENDING','APPROVED','DELIVERED','REJECTED','CANCELLED')),
    reason VARCHAR(1000),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CHECK (CASE WHEN status='REJECTED' THEN reason IS NOT NULL AND btrim(reason)<>'' ELSE reason IS NULL END)
);
CREATE INDEX supply_owner_idx ON supply_orders(owner_subject, created_at DESC);
CREATE INDEX supply_queue_idx ON supply_orders(status, created_at DESC);
CREATE INDEX supply_printer_idx ON supply_orders(printer_id);
CREATE INDEX supply_contract_idx ON supply_orders(contract_id);
CREATE INDEX supply_location_idx ON supply_orders(location_id);

CREATE TABLE maintenance_plans (
    printer_id UUID PRIMARY KEY REFERENCES printers(id),
    interval_days INTEGER NOT NULL CHECK (interval_days BETWEEN 1 AND 3650),
    next_due DATE NOT NULL,
    enabled BOOLEAN NOT NULL,
    version BIGINT NOT NULL DEFAULT 0
);
CREATE INDEX maintenance_due_idx ON maintenance_plans(next_due,printer_id) WHERE enabled;

CREATE TABLE maintenance_tasks (
    id UUID PRIMARY KEY,
    printer_id UUID NOT NULL REFERENCES maintenance_plans(printer_id),
    due_date DATE NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING'
        CHECK (status IN ('PENDING','IN_PROGRESS','COMPLETED','CANCELLED')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    started_at TIMESTAMPTZ,
    completed_at TIMESTAMPTZ,
    work_done VARCHAR(2000),
    UNIQUE (printer_id, due_date),
    CHECK (CASE WHEN status='COMPLETED' THEN work_done IS NOT NULL AND btrim(work_done)<>''
            AND completed_at IS NOT NULL ELSE work_done IS NULL AND completed_at IS NULL END)
);
CREATE UNIQUE INDEX maintenance_one_open_idx ON maintenance_tasks(printer_id)
    WHERE status IN ('PENDING','IN_PROGRESS');
CREATE INDEX maintenance_status_idx ON maintenance_tasks(status,due_date);
