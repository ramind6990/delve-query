-- Dev target: a network of veterinary clinics (re-runnable). Replaces everything in schema public:
--   PGPASSWORD=delveq-ds psql -h localhost -p 5441 -U delveq-ds -d delveq-ds -f backend/dev/vet-clinics.sql
-- Needs pg_stat_statements (shared_preload_libraries) and a role allowed to reset it.
--
-- 20 tables in five areas: clinic (clinics, staff, shifts), pets (owners, pets, breeds, vaccines, vaccinations),
-- care (appointments, visits, procedures, visit_procedures, lab_results), pharmacy (medications, prescriptions,
-- stock_moves), billing (invoices, invoice_lines, payments, insurance_claims). pets and staff are the hubs.
--
-- 22 declared foreign keys. References the agent has to infer (no FK, no comment):
--   with joins in the query workload   visits.attending_id → staff.id, visit_procedures.proc_code → procedures.code,
--                                      prescriptions.med_id → medications.id, invoices.visit_ref → visits.id
--   from names and values only         pets.breed_cd → breeds.code, vaccinations.vaccine_cd → vaccines.code,
--                                      insurance_claims.pet_uid → pets.uid (uuid),
--                                      invoice_lines (item_kind, item_ref) → procedures / medications / vaccines
-- Opaque codes nothing explains (no comment, no lookup table, no query touches them); the agent should ask:
--   appointments.chan    smallint 1 / 2 / 5          visits.triage       char(1) P / Q / Z
--   lab_results.rr_cd    A1 / A2 / B7                stock_moves.mv_typ  smallint 10 / 20 / 90
--   insurance_claims.rsn_cd  K1 / K4 / M2
-- Every other column explains itself through its name, a CHECK or a comment.

\set ON_ERROR_STOP on

-- ---------------------------------------------------------------- wipe (keeps extension pg_stat_statements)
DROP SCHEMA IF EXISTS crm CASCADE;
DO $$
DECLARE r record;
BEGIN
    FOR r IN SELECT c.oid::regclass AS rel, c.relkind FROM pg_class c
             WHERE c.relnamespace = 'public'::regnamespace AND c.relkind IN ('m', 'v')
               AND NOT EXISTS (SELECT 1 FROM pg_depend d WHERE d.classid = 'pg_class'::regclass AND d.objid = c.oid
                               AND d.deptype = 'e')
    LOOP
        EXECUTE format('DROP %s IF EXISTS %s CASCADE',
                       CASE r.relkind WHEN 'm' THEN 'MATERIALIZED VIEW' ELSE 'VIEW' END, r.rel);
    END LOOP;
    FOR r IN SELECT c.oid::regclass AS rel FROM pg_class c
             WHERE c.relnamespace = 'public'::regnamespace AND c.relkind IN ('r', 'p') AND NOT c.relispartition
    LOOP
        EXECUTE format('DROP TABLE IF EXISTS %s CASCADE', r.rel);
    END LOOP;
    FOR r IN SELECT t.oid::regtype AS typ FROM pg_type t
             WHERE t.typnamespace = 'public'::regnamespace AND t.typtype = 'e'
    LOOP
        EXECUTE format('DROP TYPE IF EXISTS %s CASCADE', r.typ);
    END LOOP;
END $$;

-- ================================================================ clinic

CREATE TABLE public.clinics (
    id        int GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    code      varchar(8) NOT NULL UNIQUE,
    name      text NOT NULL,
    city      text NOT NULL,
    opened_on date NOT NULL
);
COMMENT ON TABLE public.clinics IS 'Veterinary clinics of the network';
COMMENT ON COLUMN public.clinics.code IS 'Short clinic code: city prefix and branch number';

CREATE TABLE public.staff (
    id         int GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    clinic_id  int NOT NULL REFERENCES public.clinics (id),
    full_name  text NOT NULL,
    role       text NOT NULL CHECK (role IN ('vet', 'nurse', 'reception', 'pharmacist')),
    license_no varchar(12) UNIQUE,
    hired_on   date NOT NULL,
    is_active  boolean NOT NULL DEFAULT true
);
COMMENT ON TABLE public.staff IS 'Employees of the clinics';
COMMENT ON COLUMN public.staff.license_no IS 'Veterinary license number, set for vets only';

CREATE TABLE public.shifts (
    id         int GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    staff_id   int NOT NULL REFERENCES public.staff (id),
    starts_at  timestamptz NOT NULL,
    ends_at    timestamptz NOT NULL,
    is_on_call boolean NOT NULL DEFAULT false,
    CHECK (ends_at > starts_at)
);
COMMENT ON TABLE public.shifts IS 'Work shifts of staff members';
CREATE INDEX shifts_staff_idx ON public.shifts (staff_id, starts_at);

-- ================================================================ pets

CREATE TABLE public.owners (
    id         int GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    email      text NOT NULL UNIQUE,
    full_name  text NOT NULL,
    phone      varchar(20),
    city       text NOT NULL,
    created_at timestamptz NOT NULL
);
COMMENT ON TABLE public.owners IS 'Pet owners, the clients of the clinics';

CREATE TABLE public.breeds (
    code    varchar(8) PRIMARY KEY,
    species text NOT NULL CHECK (species IN ('dog', 'cat', 'rabbit', 'bird')),
    name    text NOT NULL
);
COMMENT ON TABLE public.breeds IS 'Breeds by species';

CREATE TABLE public.pets (
    id          int GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    uid         uuid NOT NULL DEFAULT gen_random_uuid() UNIQUE,
    owner_id    int NOT NULL REFERENCES public.owners (id),
    name        text NOT NULL,
    species     text NOT NULL CHECK (species IN ('dog', 'cat', 'rabbit', 'bird')),
    breed_cd    varchar(8),
    birth_date  date,
    sex         char(1) NOT NULL CHECK (sex IN ('M', 'F')),
    is_neutered boolean NOT NULL DEFAULT false,
    microchip   varchar(15) UNIQUE
);
COMMENT ON TABLE public.pets IS 'Animals treated by the clinics';
COMMENT ON COLUMN public.pets.uid IS 'Public identifier shared with partners';
COMMENT ON COLUMN public.pets.microchip IS 'ISO 11784 microchip number (15 digits)';
CREATE INDEX pets_owner_idx ON public.pets (owner_id);

CREATE TABLE public.vaccines (
    code            varchar(8) PRIMARY KEY,
    name            text NOT NULL,
    species         text NOT NULL CHECK (species IN ('dog', 'cat', 'rabbit', 'bird')),
    interval_months smallint NOT NULL CHECK (interval_months > 0)
);
COMMENT ON TABLE public.vaccines IS 'Vaccines the clinics administer';
COMMENT ON COLUMN public.vaccines.interval_months IS 'Months until the booster is due';

CREATE TABLE public.vaccinations (
    id         int GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    pet_id     int NOT NULL REFERENCES public.pets (id),
    vaccine_cd varchar(8) NOT NULL,
    given_on   date NOT NULL,
    lot_no     varchar(12) NOT NULL,
    next_due   date
);
COMMENT ON TABLE public.vaccinations IS 'Vaccine doses given to pets';
COMMENT ON COLUMN public.vaccinations.lot_no IS 'Manufacturer lot number of the dose';

-- ================================================================ care

CREATE TABLE public.appointments (
    id           int GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    pet_id       int NOT NULL REFERENCES public.pets (id),
    vet_id       int NOT NULL REFERENCES public.staff (id),
    clinic_id    int NOT NULL REFERENCES public.clinics (id),
    scheduled_at timestamptz NOT NULL,
    reason       text NOT NULL,
    status       text NOT NULL CHECK (status IN ('booked', 'done', 'no_show', 'canceled')),
    chan         smallint NOT NULL
);
COMMENT ON TABLE public.appointments IS 'Booked appointments with a vet';
CREATE INDEX appointments_clinic_idx ON public.appointments (clinic_id, scheduled_at);

CREATE TABLE public.visits (
    id             int GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    appointment_id int UNIQUE REFERENCES public.appointments (id),
    pet_id         int NOT NULL REFERENCES public.pets (id),
    attending_id   int NOT NULL,
    started_at     timestamptz NOT NULL,
    ended_at       timestamptz NOT NULL,
    weight_kg      numeric(5, 2),
    triage         char(1) NOT NULL,
    notes          text
);
COMMENT ON TABLE public.visits IS 'Consultations: a pet seen at a clinic, with or without an appointment';
COMMENT ON COLUMN public.visits.appointment_id IS 'Null for walk-ins';
COMMENT ON COLUMN public.visits.weight_kg IS 'Body weight measured at the visit';

CREATE TABLE public.procedures (
    code       varchar(8) PRIMARY KEY,
    name       text NOT NULL,
    category   text NOT NULL CHECK (category IN ('exam', 'surgery', 'dental', 'imaging', 'lab')),
    base_price numeric(10, 2) NOT NULL CHECK (base_price > 0)
);
COMMENT ON TABLE public.procedures IS 'Catalog of procedures';
COMMENT ON COLUMN public.procedures.base_price IS 'List price in EUR, VAT included';

CREATE TABLE public.visit_procedures (
    visit_id  int NOT NULL REFERENCES public.visits (id) ON DELETE CASCADE,
    line_no   smallint NOT NULL,
    proc_code varchar(8) NOT NULL,
    qty       smallint NOT NULL CHECK (qty > 0),
    price     numeric(10, 2) NOT NULL,
    PRIMARY KEY (visit_id, line_no)
);
COMMENT ON TABLE public.visit_procedures IS 'Procedures performed during a visit';
COMMENT ON COLUMN public.visit_procedures.price IS 'Charged unit price in EUR';

CREATE TABLE public.lab_results (
    id          int GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    visit_id    int NOT NULL REFERENCES public.visits (id),
    pet_id      int NOT NULL REFERENCES public.pets (id),
    test_name   text NOT NULL CHECK (test_name IN ('CBC', 'ALT', 'GLU', 'CREA', 'T4')),
    value       numeric(8, 2) NOT NULL,
    unit        text NOT NULL,
    rr_cd       varchar(2) NOT NULL,
    reported_at timestamptz NOT NULL
);
COMMENT ON TABLE public.lab_results IS 'Lab test results ordered during visits';

-- ================================================================ pharmacy

CREATE TABLE public.medications (
    id          int GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    name        text NOT NULL UNIQUE,
    form        text NOT NULL CHECK (form IN ('tablet', 'injection', 'liquid', 'ointment')),
    unit_price  numeric(8, 2) NOT NULL CHECK (unit_price > 0),
    requires_rx boolean NOT NULL DEFAULT true
);
COMMENT ON TABLE public.medications IS 'Medicines kept in stock';
COMMENT ON COLUMN public.medications.unit_price IS 'Sale price per unit in EUR';

CREATE TABLE public.prescriptions (
    id            int GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    visit_id      int NOT NULL REFERENCES public.visits (id),
    med_id        int NOT NULL,
    prescribed_by int NOT NULL REFERENCES public.staff (id),
    dose          text NOT NULL,
    days          smallint NOT NULL CHECK (days > 0),
    created_at    timestamptz NOT NULL
);
COMMENT ON TABLE public.prescriptions IS 'Medicines prescribed during visits';

CREATE TABLE public.stock_moves (
    id            int GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    medication_id int NOT NULL REFERENCES public.medications (id),
    recorded_by   int NOT NULL REFERENCES public.staff (id),
    qty           int NOT NULL,
    moved_at      timestamptz NOT NULL,
    mv_typ        smallint NOT NULL,
    batch_no      varchar(12)
);
COMMENT ON TABLE public.stock_moves IS 'Stock movements of medications';
COMMENT ON COLUMN public.stock_moves.qty IS 'Units: positive into stock, negative out of stock';

-- ================================================================ billing

CREATE TABLE public.invoices (
    id        int GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    owner_id  int NOT NULL REFERENCES public.owners (id),
    clinic_id int NOT NULL REFERENCES public.clinics (id),
    visit_ref int,
    issued_at timestamptz NOT NULL,
    total     numeric(12, 2) NOT NULL DEFAULT 0,
    status    text NOT NULL CHECK (status IN ('open', 'paid', 'void'))
);
COMMENT ON TABLE public.invoices IS 'Invoices sent to owners';
COMMENT ON COLUMN public.invoices.total IS 'Invoice total in EUR, sum of its lines';

CREATE TABLE public.invoice_lines (
    invoice_id int NOT NULL REFERENCES public.invoices (id) ON DELETE CASCADE,
    line_no    smallint NOT NULL,
    item_kind  text NOT NULL CHECK (item_kind IN ('procedure', 'medication', 'vaccine')),
    item_ref   text NOT NULL,
    qty        smallint NOT NULL CHECK (qty > 0),
    amount     numeric(10, 2) NOT NULL,
    PRIMARY KEY (invoice_id, line_no)
);
COMMENT ON TABLE public.invoice_lines IS 'Lines of an invoice';
COMMENT ON COLUMN public.invoice_lines.amount IS 'Line amount in EUR (qty times unit price)';

CREATE TABLE public.payments (
    id         int GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    invoice_id int NOT NULL REFERENCES public.invoices (id),
    paid_at    timestamptz NOT NULL,
    amount     numeric(12, 2) NOT NULL CHECK (amount > 0),
    method     text NOT NULL CHECK (method IN ('card', 'cash', 'transfer', 'insurance'))
);
COMMENT ON TABLE public.payments IS 'Payments received against invoices';

CREATE TABLE public.insurance_claims (
    id             int GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    owner_id       int NOT NULL REFERENCES public.owners (id),
    invoice_id     int NOT NULL REFERENCES public.invoices (id),
    pet_uid        uuid NOT NULL,
    insurer        text NOT NULL,
    submitted_at   timestamptz NOT NULL,
    amount_claimed numeric(12, 2) NOT NULL,
    amount_paid    numeric(12, 2),
    rsn_cd         char(2) NOT NULL
);
COMMENT ON TABLE public.insurance_claims IS 'Claims sent to pet insurers for an invoice';
COMMENT ON COLUMN public.insurance_claims.amount_paid IS 'What the insurer paid; null while the claim is open';

-- ================================================================ data (deterministic except pets.uid)

INSERT INTO public.clinics (code, name, city, opened_on) VALUES
    ('BER-01', 'PawCare Berlin Mitte', 'Berlin', '2012-03-01'),
    ('HAM-01', 'PawCare Hamburg Altona', 'Hamburg', '2014-06-15'),
    ('MUC-01', 'PawCare München Schwabing', 'Munich', '2015-09-01'),
    ('KOL-01', 'PawCare Köln Ehrenfeld', 'Cologne', '2017-02-01'),
    ('FRA-01', 'PawCare Frankfurt Nord', 'Frankfurt', '2019-05-20'),
    ('BER-02', 'PawCare Berlin Pankow', 'Berlin', '2022-01-10');

-- staff id ≡ 1, 2 (mod 5) are vets, 3 nurses, 4 pharmacists, 0 reception; clinic = 1 + id % 6
INSERT INTO public.staff (clinic_id, full_name, role, license_no, hired_on, is_active)
SELECT 1 + i % 6,
       (ARRAY['Lena', 'Jonas', 'Mia', 'Paul', 'Sofia', 'Elias', 'Hannah', 'Noah', 'Lea', 'Amir'])[1 + i % 10] || ' ' ||
       (ARRAY['Wagner', 'Becker', 'Schulz', 'Hoffmann', 'Koch', 'Richter', 'Klein'])[1 + i % 7],
       CASE i % 5 WHEN 1 THEN 'vet' WHEN 2 THEN 'vet' WHEN 3 THEN 'nurse' WHEN 4 THEN 'pharmacist' ELSE 'reception' END,
       CASE WHEN i % 5 IN (1, 2) THEN 'VL-' || (10000 + i * 37) END,
       date '2012-03-01' + i * 61,
       i % 23 <> 0
FROM generate_series(1, 60) i;

INSERT INTO public.shifts (staff_id, starts_at, ends_at, is_on_call)
SELECT s, timestamptz '2025-01-01 08:00' + (d * 2 + s % 2) * interval '1 day',
       timestamptz '2025-01-01 16:30' + (d * 2 + s % 2) * interval '1 day', d % 7 = 0
FROM generate_series(1, 60) s CROSS JOIN generate_series(0, 24) d;

INSERT INTO public.owners (email, full_name, phone, city, created_at)
SELECT 'owner' || i || '@example.com',
       (ARRAY['Anna', 'Ben', 'Clara', 'David', 'Eva', 'Felix', 'Greta', 'Hugo', 'Ida', 'Karim'])[1 + i % 10] || ' ' ||
       (ARRAY['Müller', 'Schmidt', 'Fischer', 'Weber', 'Meyer', 'Yilmaz', 'Neumann'])[1 + i % 7],
       CASE WHEN i % 6 = 0 THEN NULL ELSE '+49 151 ' || lpad((i * 7919 % 10000000)::text, 7, '0') END,
       (ARRAY['Berlin', 'Hamburg', 'Munich', 'Cologne', 'Frankfurt', 'Berlin'])[1 + i % 6],
       timestamptz '2018-01-01' + i * interval '2 days 7 hours'
FROM generate_series(1, 800) i;

INSERT INTO public.breeds (code, species, name) VALUES
    ('DOG-LAB', 'dog', 'Labrador Retriever'), ('DOG-GSD', 'dog', 'German Shepherd'),
    ('DOG-GRT', 'dog', 'Golden Retriever'), ('DOG-BEA', 'dog', 'Beagle'), ('DOG-BUL', 'dog', 'French Bulldog'),
    ('DOG-DAC', 'dog', 'Dachshund'), ('DOG-POO', 'dog', 'Poodle'), ('DOG-BOX', 'dog', 'Boxer'),
    ('DOG-YRK', 'dog', 'Yorkshire Terrier'), ('DOG-HUS', 'dog', 'Siberian Husky'), ('DOG-BCL', 'dog', 'Border Collie'),
    ('DOG-CHI', 'dog', 'Chihuahua'), ('DOG-ROT', 'dog', 'Rottweiler'), ('DOG-SHI', 'dog', 'Shih Tzu'),
    ('CAT-EUR', 'cat', 'European Shorthair'), ('CAT-BSH', 'cat', 'British Shorthair'), ('CAT-MCO', 'cat', 'Maine Coon'),
    ('CAT-PER', 'cat', 'Persian'), ('CAT-SIA', 'cat', 'Siamese'), ('CAT-RAG', 'cat', 'Ragdoll'),
    ('CAT-BEN', 'cat', 'Bengal'), ('CAT-SPH', 'cat', 'Sphynx'), ('CAT-NFO', 'cat', 'Norwegian Forest'),
    ('CAT-ABY', 'cat', 'Abyssinian'),
    ('RAB-LOP', 'rabbit', 'Holland Lop'), ('RAB-DWF', 'rabbit', 'Netherland Dwarf'), ('RAB-REX', 'rabbit', 'Rex'),
    ('BRD-BUD', 'bird', 'Budgerigar'), ('BRD-COC', 'bird', 'Cockatiel'), ('BRD-CAN', 'bird', 'Canary');

INSERT INTO public.pets (owner_id, name, species, breed_cd, birth_date, sex, is_neutered, microchip)
SELECT 1 + (s.i * 7) % 800,
       (ARRAY['Bella', 'Luna', 'Max', 'Charlie', 'Milo', 'Coco', 'Rocky', 'Nala', 'Leo', 'Kira', 'Oskar', 'Mimi'])
           [1 + s.i % 12],
       s.species,
       CASE WHEN s.i % 13 = 0 THEN NULL ELSE b.codes[1 + s.i % array_length(b.codes, 1)] END,
       CASE WHEN s.i % 19 = 0 THEN NULL ELSE date '2010-01-01' + (s.i * 47) % 5400 END,
       CASE WHEN s.i % 2 = 0 THEN 'F' ELSE 'M' END,
       s.i % 3 <> 0,
       CASE WHEN s.species IN ('dog', 'cat') AND s.i % 7 <> 0 THEN '276' || lpad(s.i::text, 12, '0') END
FROM (SELECT i, CASE WHEN i % 10 < 6 THEN 'dog' WHEN i % 10 < 9 THEN 'cat' WHEN i % 20 = 9 THEN 'rabbit'
                     ELSE 'bird' END AS species
      FROM generate_series(1, 1100) i) s
JOIN (SELECT species, array_agg(code ORDER BY code) AS codes FROM public.breeds GROUP BY species) b USING (species)
ORDER BY s.i;

INSERT INTO public.vaccines (code, name, species, interval_months) VALUES
    ('V-RAB', 'Rabies (dog)', 'dog', 36), ('V-DHPP', 'Distemper, hepatitis, parvo, parainfluenza', 'dog', 12),
    ('V-LEP', 'Leptospirosis', 'dog', 12), ('V-KC', 'Kennel cough', 'dog', 12),
    ('V-RABC', 'Rabies (cat)', 'cat', 36), ('V-FVRCP', 'Feline rhinotracheitis, calici, panleukopenia', 'cat', 12),
    ('V-FELV', 'Feline leukemia', 'cat', 12),
    ('V-RHD', 'Rabbit hemorrhagic disease', 'rabbit', 12), ('V-MYX', 'Myxomatosis', 'rabbit', 12),
    ('V-PMV', 'Paramyxovirus', 'bird', 12);

INSERT INTO public.vaccinations (pet_id, vaccine_cd, given_on, lot_no, next_due)
SELECT p.id, v.codes[1 + (p.id + n) % array_length(v.codes, 1)],
       date '2023-01-15' + (p.id * 13 + n * 170) % 1050,
       'L' || lpad(((p.id * 31 + n * 7) % 99999)::text, 5, '0'),
       date '2023-01-15' + (p.id * 13 + n * 170) % 1050 + 365
FROM public.pets p
CROSS JOIN LATERAL generate_series(1, 1 + p.id % 4) n
JOIN (SELECT species, array_agg(code ORDER BY code) AS codes FROM public.vaccines GROUP BY species) v
    ON v.species = p.species
ORDER BY p.id, n;

-- vets: 5 * (k % 12) + 1 + (k % 2) → ids 1, 7, 11, 17, …; a vet works at clinic 1 + id % 6
INSERT INTO public.appointments (pet_id, vet_id, clinic_id, scheduled_at, reason, status, chan)
SELECT 1 + (i * 13) % 1100, v.vet, 1 + v.vet % 6,
       timestamptz '2025-01-06 08:00' + i * interval '2 hours 11 minutes',
       (ARRAY['check-up', 'vaccination', 'limping', 'skin problem', 'vomiting', 'dental', 'follow-up', 'surgery'])
           [1 + i % 8],
       CASE WHEN timestamptz '2025-01-06 08:00' + i * interval '2 hours 11 minutes' > timestamptz '2025-12-15'
                THEN 'booked'
            WHEN i % 25 = 0 THEN 'canceled' WHEN i % 13 = 0 THEN 'no_show' ELSE 'done' END,
       CASE WHEN i % 10 < 6 THEN 1 WHEN i % 10 < 9 THEN 2 ELSE 5 END
FROM generate_series(1, 4000) i
CROSS JOIN LATERAL (SELECT 5 * (i % 12) + 1 + (i % 2) AS vet) v;

-- one visit per done appointment (attending = booked vet, 1 in 10 another vet), then walk-ins
INSERT INTO public.visits (appointment_id, pet_id, attending_id, started_at, ended_at, weight_kg, triage, notes)
SELECT a.id, a.pet_id,
       CASE WHEN a.id % 10 = 0 THEN 5 * ((a.id / 10) % 12) + 1 + ((a.id / 10) % 2) ELSE a.vet_id END,
       a.scheduled_at + interval '10 minutes', a.scheduled_at + (25 + a.id % 30) * interval '1 minute',
       round((CASE p.species WHEN 'dog' THEN 4 + (p.id * 7) % 38 WHEN 'cat' THEN 2.5 + (p.id % 6)
                             WHEN 'rabbit' THEN 1.2 + (p.id % 3) * 0.5 ELSE 0.05 + (p.id % 4) * 0.03 END)::numeric, 2),
       CASE WHEN a.id % 10 < 7 THEN 'P' WHEN a.id % 10 < 9 THEN 'Q' ELSE 'Z' END,
       CASE WHEN a.id % 4 = 0 THEN 'Owner reports ' || a.reason END
FROM public.appointments a JOIN public.pets p ON p.id = a.pet_id
WHERE a.status = 'done'
ORDER BY a.id;

INSERT INTO public.visits (appointment_id, pet_id, attending_id, started_at, ended_at, weight_kg, triage, notes)
SELECT NULL, 1 + (i * 29) % 1100, 5 * (i % 12) + 1 + (i % 2),
       timestamptz '2025-01-10 09:00' + i * interval '1 day 2 hours',
       timestamptz '2025-01-10 09:40' + i * interval '1 day 2 hours',
       NULL, CASE WHEN i % 3 = 0 THEN 'Z' ELSE 'Q' END, 'Walk-in'
FROM generate_series(1, 300) i;

INSERT INTO public.procedures (code, name, category, base_price) VALUES
    ('PR-001', 'General examination', 'exam', 45.00), ('PR-002', 'Follow-up examination', 'exam', 30.00),
    ('PR-003', 'Emergency examination', 'exam', 95.00), ('PR-004', 'Vaccination visit', 'exam', 25.00),
    ('PR-005', 'Nail clipping', 'exam', 15.00), ('PR-006', 'Castration (cat)', 'surgery', 180.00),
    ('PR-007', 'Castration (dog)', 'surgery', 320.00), ('PR-008', 'Spay (cat)', 'surgery', 240.00),
    ('PR-009', 'Spay (dog)', 'surgery', 450.00), ('PR-010', 'Wound suture', 'surgery', 120.00),
    ('PR-011', 'Tumor removal', 'surgery', 520.00), ('PR-012', 'Dental cleaning', 'dental', 160.00),
    ('PR-013', 'Tooth extraction', 'dental', 85.00), ('PR-014', 'Dental X-ray', 'dental', 70.00),
    ('PR-015', 'X-ray, one view', 'imaging', 65.00), ('PR-016', 'X-ray, two views', 'imaging', 110.00),
    ('PR-017', 'Abdominal ultrasound', 'imaging', 140.00), ('PR-018', 'Cardiac ultrasound', 'imaging', 190.00),
    ('PR-019', 'Blood sample', 'lab', 20.00), ('PR-020', 'Blood count', 'lab', 35.00),
    ('PR-021', 'Organ profile', 'lab', 75.00), ('PR-022', 'Thyroid test', 'lab', 55.00),
    ('PR-023', 'Urinalysis', 'lab', 40.00), ('PR-024', 'Skin scraping', 'lab', 30.00),
    ('PR-025', 'Fecal test', 'lab', 25.00);

INSERT INTO public.visit_procedures (visit_id, line_no, proc_code, qty, price)
SELECT v.id, l, pr.code, CASE WHEN pr.category = 'lab' AND v.id % 5 = 0 THEN 2 ELSE 1 END, pr.base_price
FROM public.visits v
CROSS JOIN LATERAL generate_series(1, 1 + v.id % 3) l
JOIN public.procedures pr ON pr.code = 'PR-' || lpad((1 + (v.id * 7 + l * 5) % 25)::text, 3, '0')
ORDER BY v.id, l;

INSERT INTO public.lab_results (visit_id, pet_id, test_name, value, unit, rr_cd, reported_at)
SELECT v.id, v.pet_id, t.name,
       round((t.low + ((v.id * 17 + n * 5) % 100) / 100.0 * (t.high - t.low) * 1.4)::numeric, 2),
       t.unit,
       CASE WHEN (v.id + n) % 10 < 6 THEN 'A1' WHEN (v.id + n) % 10 < 9 THEN 'A2' ELSE 'B7' END,
       v.ended_at + interval '1 day'
FROM public.visits v
CROSS JOIN LATERAL generate_series(1, 1 + v.id % 2) n
JOIN (VALUES (0, 'CBC', 'x10^9/L', 6, 17), (1, 'ALT', 'U/L', 10, 100), (2, 'GLU', 'mmol/L', 3.3, 6.5),
             (3, 'CREA', 'µmol/L', 44, 159), (4, 'T4', 'nmol/L', 13, 51)) t (k, name, unit, low, high)
    ON t.k = (v.id + n) % 5
WHERE v.id % 3 = 0
ORDER BY v.id, n;

INSERT INTO public.medications (name, form, unit_price, requires_rx)
SELECT (ARRAY['Amoxicillin', 'Meloxicam', 'Carprofen', 'Metronidazole', 'Prednisolone', 'Gabapentin', 'Cefalexin',
              'Furosemide', 'Enrofloxacin', 'Maropitant', 'Tramadol', 'Fenbendazole'])[1 + i % 12] || ' ' ||
       (ARRAY['25 mg', '50 mg', '100 mg', '250 mg', '500 mg'])[1 + (i / 12) % 5],
       (ARRAY['tablet', 'injection', 'liquid', 'ointment'])[1 + i % 4],
       round((1.20 + (i * 3.17) % 24)::numeric, 2),
       i % 12 <> 11
FROM generate_series(0, 59) i;

INSERT INTO public.prescriptions (visit_id, med_id, prescribed_by, dose, days, created_at)
SELECT v.id, 1 + (v.id * 11 + n * 3) % 60, v.attending_id,
       (ARRAY['1 tablet twice daily', '1 tablet daily', '0.5 ml daily', 'apply twice daily', '2 tablets daily'])
           [1 + (v.id + n) % 5],
       (ARRAY[5, 7, 10, 14, 28])[1 + (v.id * n) % 5],
       v.ended_at
FROM public.visits v
CROSS JOIN LATERAL generate_series(1, 1 + v.id % 2) n
WHERE v.id % 2 = 0
ORDER BY v.id, n;

-- pharmacists: id ≡ 4 (mod 5)
INSERT INTO public.stock_moves (medication_id, recorded_by, qty, moved_at, mv_typ, batch_no)
SELECT 1 + i % 60, 5 * (i % 12) + 4,
       CASE WHEN i % 10 < 3 THEN 50 + (i % 5) * 25 WHEN i % 10 < 9 THEN -(1 + i % 5) ELSE -(1 + i % 3) END,
       timestamptz '2025-01-02 07:30' + i * interval '2 hours 53 minutes',
       CASE WHEN i % 10 < 3 THEN 10 WHEN i % 10 < 9 THEN 20 ELSE 90 END,
       CASE WHEN i % 10 < 3 THEN 'B' || lpad((i * 13 % 100000)::text, 6, '0') END
FROM generate_series(1, 3000) i;

-- one invoice per visit; clinic from the appointment, else the vet's clinic
INSERT INTO public.invoices (owner_id, clinic_id, visit_ref, issued_at, status)
SELECT p.owner_id, coalesce(a.clinic_id, 1 + v.attending_id % 6), v.id, v.ended_at,
       CASE WHEN v.id % 97 = 0 THEN 'void'
            WHEN v.ended_at > timestamptz '2025-11-15' AND v.id % 4 = 0 THEN 'open' ELSE 'paid' END
FROM public.visits v
JOIN public.pets p ON p.id = v.pet_id
LEFT JOIN public.appointments a ON a.id = v.appointment_id
ORDER BY v.id;

-- polymorphic lines: procedure → procedures.code, medication → medications.id, vaccine → vaccines.code
INSERT INTO public.invoice_lines (invoice_id, line_no, item_kind, item_ref, qty, amount)
SELECT invoice_id, row_number() OVER (PARTITION BY invoice_id ORDER BY ord), item_kind, item_ref, qty, amount
FROM (
    SELECT i.id AS invoice_id, vp.line_no AS ord, 'procedure' AS item_kind, vp.proc_code AS item_ref, vp.qty,
           vp.qty * vp.price AS amount
    FROM public.invoices i JOIN public.visit_procedures vp ON vp.visit_id = i.visit_ref
    UNION ALL
    SELECT i.id, 10 + rx.id % 10, 'medication', rx.med_id::text, rx.days, rx.days * m.unit_price
    FROM public.invoices i JOIN public.prescriptions rx ON rx.visit_id = i.visit_ref
    JOIN public.medications m ON m.id = rx.med_id
    UNION ALL
    SELECT i.id, 20, 'vaccine', (ARRAY['V-RAB', 'V-DHPP', 'V-RABC', 'V-FVRCP', 'V-RHD'])[1 + i.id % 5], 1, 38.50
    FROM public.invoices i WHERE i.visit_ref % 9 = 0
) l;

UPDATE public.invoices i SET total = s.total
FROM (SELECT invoice_id, sum(amount) AS total FROM public.invoice_lines GROUP BY invoice_id) s
WHERE s.invoice_id = i.id;

INSERT INTO public.payments (invoice_id, paid_at, amount, method)
SELECT i.id, i.issued_at + (i.id % 3) * interval '1 day',
       CASE WHEN i.id % 11 = 0 THEN round(i.total / 2, 2) ELSE i.total END,
       (ARRAY['card', 'card', 'cash', 'transfer', 'insurance'])[1 + i.id % 5]
FROM public.invoices i WHERE i.status = 'paid' AND i.total > 0
UNION ALL
SELECT i.id, i.issued_at + interval '14 days', i.total - round(i.total / 2, 2), 'transfer'
FROM public.invoices i WHERE i.status = 'paid' AND i.total > 0 AND i.id % 11 = 0;

INSERT INTO public.insurance_claims (owner_id, invoice_id, pet_uid, insurer, submitted_at, amount_claimed,
                                     amount_paid, rsn_cd)
SELECT i.owner_id, i.id, p.uid, (ARRAY['PetSure', 'Animalia', 'VetCover'])[1 + i.id % 3],
       i.issued_at + interval '3 days', i.total,
       CASE WHEN i.id % 5 = 0 THEN NULL ELSE round(i.total * 0.8, 2) END,
       CASE WHEN i.id % 20 < 10 THEN 'K1' WHEN i.id % 20 < 17 THEN 'K4' ELSE 'M2' END
FROM public.invoices i
JOIN public.visits v ON v.id = i.visit_ref
JOIN public.pets p ON p.id = v.pet_id
WHERE i.id % 9 = 4 AND i.total > 100
ORDER BY i.id;

-- flush this session's insert counters first, else they land on top of ANALYZE's n_live_tup (doubled)
SELECT pg_stat_force_next_flush();

ANALYZE public.clinics, public.staff, public.shifts, public.owners, public.breeds, public.pets, public.vaccines,
        public.vaccinations, public.appointments, public.visits, public.procedures, public.visit_procedures,
        public.lab_results, public.medications, public.prescriptions, public.stock_moves, public.invoices,
        public.invoice_lines, public.payments, public.insurance_claims;

-- ================================================================ query workload (Stage 3)
-- Joins along the FKs, plus four joins on columns without FK (attending_id, proc_code, med_id, visit_ref).
-- Nothing touches chan, triage, rr_cd, mv_typ, rsn_cd, breed_cd, vaccine_cd, pet_uid or item_ref.
SELECT pg_stat_statements_reset();

SELECT format('SELECT a.id, a.scheduled_at, p.name, o.full_name FROM appointments a '
              'JOIN pets p ON p.id = a.pet_id JOIN owners o ON o.id = p.owner_id '
              'WHERE p.species = %L AND a.status = %L', (ARRAY['dog', 'cat'])[1 + i % 2], 'booked')
FROM generate_series(1, 15) i \gexec

SELECT format('SELECT count(*) FROM visits v JOIN appointments a ON a.id = v.appointment_id '
              'WHERE a.clinic_id = %s AND v.started_at >= %L', 1 + i % 6, date '2025-01-01' + i * 30)
FROM generate_series(1, 12) i \gexec

SELECT format('SELECT pm.method, sum(pm.amount) FROM invoices i JOIN payments pm ON pm.invoice_id = i.id '
              'WHERE i.issued_at >= %L GROUP BY pm.method', date '2025-01-01' + i * 30)
FROM generate_series(1, 10) i \gexec

SELECT format('SELECT l.value, l.unit, v.started_at FROM lab_results l JOIN visits v ON v.id = l.visit_id '
              'WHERE l.test_name = %L AND l.pet_id = %s', (ARRAY['CBC', 'ALT', 'T4'])[1 + i % 3], 3 * i)
FROM generate_series(1, 8) i \gexec

SELECT format('SELECT m.name, sum(s.qty) FROM stock_moves s JOIN medications m ON m.id = s.medication_id '
              'WHERE m.form = %L GROUP BY m.name', (ARRAY['tablet', 'liquid'])[1 + i % 2])
FROM generate_series(1, 6) i \gexec

SELECT format('SELECT s.full_name, sh.starts_at FROM shifts sh JOIN staff s ON s.id = sh.staff_id '
              'WHERE s.clinic_id = %s AND sh.starts_at >= %L ORDER BY sh.starts_at', 1 + i % 6,
              date '2025-01-01' + i * 7)
FROM generate_series(1, 6) i \gexec

SELECT format('SELECT s.full_name, count(*) FROM visits v JOIN staff s ON s.id = v.attending_id '
              'WHERE s.clinic_id = %s AND v.started_at >= %L GROUP BY s.full_name', 1 + i % 6,
              date '2025-01-01' + i * 20)
FROM generate_series(1, 14) i \gexec

SELECT format('SELECT pr.name, sum(vp.qty * vp.price) FROM visit_procedures vp '
              'JOIN procedures pr ON pr.code = vp.proc_code WHERE pr.category = %L GROUP BY pr.name',
              (ARRAY['surgery', 'dental', 'imaging', 'lab', 'exam'])[1 + i % 5])
FROM generate_series(1, 10) i \gexec

SELECT format('SELECT m.name, count(*) FROM prescriptions rx JOIN medications m ON m.id = rx.med_id '
              'WHERE rx.created_at >= %L GROUP BY m.name ORDER BY 2 DESC', date '2025-01-01' + i * 30)
FROM generate_series(1, 10) i \gexec

SELECT format('SELECT i.id, i.total, v.started_at FROM invoices i JOIN visits v ON v.id = i.visit_ref '
              'WHERE v.pet_id = %s', 7 * i)
FROM generate_series(1, 8) i \gexec

SELECT format('SELECT id, name, species FROM pets WHERE owner_id = %s', i * 3) FROM generate_series(1, 20) i \gexec
