# GeoIntel Ingestor – Architecture

`geointel-ingestor` is a background worker. On a fixed schedule it checks GDELT 2.0 for a new
event export, normalizes and validates the rows, deduplicates accepted events into PostgreSQL,
and routes rejected rows to a quarantine table.

- **Stack:** Java 25, Spring Boot 4.2, Spring Data JDBC (`JdbcTemplate`), PostgreSQL, Actuator
- **Root package:** `com.geopolitical_dude.be_service`
- **Style:** ports and adapters (hexagonal). Dependencies point inward, toward `domain`.

## 1. Package layout

```
com.geopolitical_dude.be_service
├── GeoIntelIngestorApplication      @SpringBootApplication, @EnableScheduling, @ConfigurationPropertiesScan
├── domain                           pure Java, no Spring/JDBC
│   ├── GeoEvent                     record: normalized candidate event
│   ├── ValidatedGeoEvent            record: validated event with UTC timestamp, precision, score, and event_hash
│   ├── QuarantinedGeoEvent          record: rejected event payload for quarantine
│   ├── ValidationResult             sealed interface: Accepted | Rejected
│   ├── PrecisionLevel               enum: SITE, CITY, REGION, COUNTRY, UNKNOWN
│   ├── RejectReason                 enum: SHORT_TITLE, NOISE_KEYWORD, INVALID_COORDS, INVALID_TIMESTAMP, LOW_CONFIDENCE
│   ├── Region                       enum: EEUR, MENA, SSA, INDO-PAC, AMER, CSA + FIPS lookup
│   ├── Severity                     enum: CRITICAL, HIGH, ELEVATED, LOW
│   └── SeverityPolicy               classification rules
├── validation                       stateless validation, scoring, and canonical hashing gate
│   ├── GeoEventValidator            @Service: deterministic title/coord/timestamp/confidence/hash gate
│   ├── ValidationProperties         @ConfigurationProperties("geointel.validation")
│   └── JsonPayloadSerializer        dependency-free RFC 8259 JSON serializer for JSONB quarantine payloads
├── ingestion                        use case + ports (owns the abstractions)
│   ├── IngestionScheduler           @Scheduled trigger
│   ├── IngestionService             orchestrates one run, @Transactional, logs concise summary line
│   ├── IngestionSummary             record: per-run fetched/accepted/inserted/duplicates/quarantined counters
│   ├── ExportFeed        (port)     latest() / read(export, sink)
│   ├── EventStore        (port)     saveAll(validatedEvents)
│   ├── QuarantineStore   (port)     saveAll(quarantinedEvents)
│   ├── ProcessedExports  (port)     contains(name) / add(name)
│   ├── ExportRef                    record: export name + location
│   └── ExportFeedException          failure signal from any feed
├── gdelt                            adapter: implements ExportFeed
│   ├── GdeltExportFeed              HttpClient calls, wires the pieces below
│   ├── LastUpdateParser             parses lastupdate.txt
│   ├── ZipRowReader                 ZipInputStream + BufferedReader, size-limited
│   ├── GdeltEventNormalizer         row -> GeoEvent, geoType/DATEADDED/title derivation, per-file id dedup
│   ├── GdeltFields                  null-safe, exception-free column parsing
│   ├── GdeltProperties              @ConfigurationProperties("geointel.gdelt")
│   └── GdeltConfiguration           HttpClient bean
└── persistence                      adapter: implements EventStore, QuarantineStore, ProcessedExports
    ├── JdbcEventStore               chunked batchUpdate (500), INSERT ... ON CONFLICT DO NOTHING
    ├── JdbcQuarantineStore          chunked batchUpdate (500) into public.geo_events_quarantine (JSONB)
    └── JdbcProcessedExports         processed_exports table access
```

## 2. Dependencies

```mermaid
flowchart LR
    subgraph core["Core"]
        domain["domain"]
        validation["validation<br/>(stateless gate)"]
        ingestion["ingestion<br/>(use case + ports)"]
    end
    gdelt["gdelt<br/>(adapter)"]
    persistence["persistence<br/>(adapter)"]

    validation --> domain
    ingestion --> validation
    ingestion --> domain
    gdelt --> ingestion
    gdelt --> domain
    persistence --> ingestion
    persistence --> domain
```

- `domain` depends on nothing.
- `validation` depends only on `domain`.
- `ingestion` depends only on `domain` and `validation`. It declares the port interfaces it needs.
- `gdelt` and `persistence` are replaceable adapters. Neither knows about the other.
- Nothing depends on an adapter, so `IngestionService` is tested with in-memory fakes.

## 3. Runtime flow

```mermaid
sequenceDiagram
    participant S as IngestionScheduler
    participant I as IngestionService
    participant F as ExportFeed (GdeltExportFeed)
    participant V as GeoEventValidator
    participant P as ProcessedExports
    participant E as EventStore
    participant Q as QuarantineStore
    participant G as GDELT
    participant DB as PostgreSQL

    S->>I: ingestLatest() every geointel.poll-interval-ms
    I->>F: latest()
    F->>G: GET lastupdate.txt
    G-->>F: listing
    F-->>I: ExportRef (newest .export.CSV.zip)
    I->>P: contains(name)?
    P->>DB: SELECT EXISTS
    alt already processed
        I-->>S: log summary & return (skip)
    else new export
        I->>F: read(export, sink)
        F->>G: GET export zip (streamed)
        loop each tab-delimited row
            F->>F: normalize, filter, id-dedup
            F-->>I: GeoEvent (sink)
        end
        loop each candidate GeoEvent
            I->>V: validate(event)
            V-->>I: Accepted(ValidatedGeoEvent) | Rejected(QuarantinedGeoEvent)
        end
        I->>I: deduplicate accepted batch by event_hash
        I->>E: saveAll(uniqueAccepted)
        E->>DB: batch INSERT ... ON CONFLICT DO NOTHING
        I->>Q: saveAll(quarantined)
        Q->>DB: batch INSERT geo_events_quarantine
        I->>P: add(name)
        P->>DB: INSERT processed_exports
        I-->>S: log concise run summary
    end
```

Steps:

1. **Trigger.** `IngestionScheduler.poll()` runs with `@Scheduled(fixedDelayString = "${geointel.poll-interval-ms:900000}")`. The default is 15 minutes. It catches `RuntimeException` and logs it, so one failed run never stops the schedule.
2. **Discover.** `LastUpdateParser` picks the `.export.CSV.zip` line from `lastupdate.txt`.
   - The host must match the configured feed host.
   - The scheme is upgraded from `http` to `https`.
   - Userinfo and query strings are rejected.
3. **Skip.** If the export name is already in `processed_exports`, a concise summary is logged and the run ends.
4. **Stream.** The pipeline is `HttpClient` body, `ZipInputStream`, `BufferedReader`, then `line.split("\t", -1)`. A per-entry byte limit guards against zip bombs.
5. **Normalize.** `GdeltEventNormalizer` maps raw rows to candidate `GeoEvent` records, extracting `ActionGeo_Type`, `DATEADDED`, and deriving a headline title from the URL slug or structured actor/action/location fields.
6. **Validate, score, and hash.** `GeoEventValidator` evaluates every candidate before persistence and produces either `ValidationResult.Accepted` or `ValidationResult.Rejected`.
7. **Persist and quarantine.** Accepted events are deduplicated by `event_hash` (in-batch and in PostgreSQL via `ON CONFLICT DO NOTHING` against both `id` and `uq_geo_events_event_hash`). Rejected events are written to `public.geo_events_quarantine` with a structured `reject_reason` and `JSONB` `raw_payload`.
8. **Mark and summarize.** The export name is inserted into `processed_exports` and one concise INFO summary line is logged with fetched, accepted, inserted, duplicates, quarantined, reject-reason breakdown, and duration.

## 4. Normalization (`gdelt`) and validation gate (`validation`)

### GDELT normalization (`GdeltEventNormalizer`)

`GdeltEventNormalizer` turns one row into an `Optional<GeoEvent>`. It never throws on bad input. A row is dropped at the feed boundary when:

| Condition | Handled by |
|---|---|
| fewer than 61 columns | normalizer |
| event id missing, not numeric, or not positive | `GdeltFields.positiveLong` |
| invalid `SQLDATE` (strict `yyyyMMdd`) | `GdeltFields.date` |
| CAMEO code not 3-4 digits, or root outside 01-20 | `GdeltFields.cameoCode` |
| no valid 2-letter FIPS country | `GdeltFields.firstFips` |
| country not mapped to any `Region` | `Region.fromFips` |
| event id already seen in this file | handler returned by `rowHandler(...)` |

### Pre-persistence validation gate (`GeoEventValidator`)

Every candidate `GeoEvent` passes through five deterministic checks before database persistence. Rejected events are routed to `public.geo_events_quarantine` instead of being silently dropped:

| Gate | Rule | Reject reason |
|---|---|---|
| Title & content | Normalize whitespace; reject null/blank or shorter than `geointel.validation.min-title-length` (default `18`) | `SHORT_TITLE` |
| Noise/roundup | Reject opinion pieces, daily/weekly briefings, podcasts, newsletters, roundups, and promos in title or URL path | `NOISE_KEYWORD` |
| Coordinates | Reject null, non-finite, out-of-range (`lat` outside `[-90, 90]`, `lon` outside `[-180, 180]`), or `(0.0, 0.0)` | `INVALID_COORDS` |
| Timestamp | Strictly parse and normalize to UTC; reject null, unparseable, or more than `geointel.validation.max-future-skew` (default `6h`) in the future | `INVALID_TIMESTAMP` |
| Precision & confidence | Tag `precision_level` (`SITE`, `CITY`, `REGION`, `COUNTRY`, `UNKNOWN`) and compute `confidence_score` (`0.00`–`1.00`) from coordinate precision, canonical `source_url`, title substance, and named entities; reject below `geointel.validation.min-confidence` (default `0.55`) | `LOW_CONFIDENCE` |
| Canonical dedup | Compute deterministic SHA-256 `event_hash` from UTC event date + 1-decimal-place lat/lon + normalized lowercase alphanumeric title | Deduplicated in-batch and via DB unique partial index |

### Region mapping (`domain.Region`)

Each region owns a list of FIPS 10-4 country codes. The static initializer builds the lookup with `Collectors.toUnmodifiableMap`, so a code listed under two regions fails at class load. Countries not listed, such as Western Europe, are out of scope and filtered out.

### Severity (`domain.SeverityPolicy`)

| Severity | Rule |
|---|---|
| `CRITICAL` | CAMEO root `20`, or root `19` with 5+ sources |
| `HIGH` | root `19` with fewer than 5 sources, or root `18` |
| `ELEVATED` | roots `13`-`17`, or Goldstein scale <= -5 |
| `LOW` | everything else |

## 5. Persistence

```mermaid
erDiagram
    geo_events {
        BIGINT id PK
        DATE event_date
        VARCHAR event_code
        CHAR country_code
        VARCHAR region_code "CHECK in 6 regions"
        VARCHAR severity "CHECK in 4 levels"
        VARCHAR actor1_name
        VARCHAR actor2_name
        DOUBLE goldstein_scale
        INTEGER num_sources
        DOUBLE avg_tone
        DOUBLE latitude
        DOUBLE longitude
        VARCHAR location_name
        VARCHAR source_url
        CHAR event_hash "UNIQUE WHERE NOT NULL"
        VARCHAR precision_level "CHECK in 5 levels"
        DOUBLE confidence_score "CHECK 0.0..1.0"
    }
    geo_events_quarantine {
        BIGSERIAL id PK
        VARCHAR source
        TEXT raw_title
        VARCHAR source_url
        VARCHAR reject_reason "CHECK in 5 reasons"
        JSONB raw_payload
        TIMESTAMPTZ created_at
    }
    processed_exports {
        VARCHAR name PK
        TIMESTAMPTZ processed_at
    }
```

- DDL is in [`schema.sql`](src/main/resources/schema.sql) and mirrored as a standalone backwards-compatible migration in [`V2__add_validation_quarantine_dedup.sql`](src/main/resources/db/migration/V2__add_validation_quarantine_dedup.sql). Both use `IF NOT EXISTS` and additive `ALTER TABLE ... ADD COLUMN IF NOT EXISTS` so existing rows are never dropped or altered.
- **Deduplicated inserts:** `INSERT INTO public.geo_events (...) VALUES (...) ON CONFLICT DO NOTHING` safely ignores conflicts on both `geo_events_pkey (id)` and the unique partial index `uq_geo_events_event_hash (event_hash) WHERE event_hash IS NOT NULL`.
- **Quarantine writes:** `JdbcQuarantineStore` batch-inserts rejected items into `public.geo_events_quarantine` with `CAST(? AS jsonb)`.
- **Transaction:** `IngestionService.ingestLatest()` is `@Transactional`. Validated event inserts, quarantine writes, and the `processed_exports` insert commit together. If any step fails, nothing is committed and the next poll retries the same export.

## 6. Configuration

| Property | Default | Purpose |
|---|---|---|
| `geointel.poll-interval-ms` | `900000` | delay between runs (read by `@Scheduled`) |
| `geointel.gdelt.last-update-url` | `https://data.gdeltproject.org/gdeltv2/lastupdate.txt` | feed listing |
| `geointel.gdelt.connect-timeout` | `10s` | HTTP connect timeout |
| `geointel.gdelt.request-timeout` | `120s` | HTTP request timeout |
| `geointel.gdelt.max-uncompressed-bytes` | `536870912` | per-entry zip size limit |
| `geointel.validation.min-confidence` | `0.55` | minimum confidence score (`0.00`–`1.00`) to accept an event |
| `geointel.validation.min-title-length` | `18` | minimum normalized title length |
| `geointel.validation.max-future-skew` | `6h` | maximum allowed timestamp skew ahead of current UTC time |
| `GEOINTEL_DB_URL` | `jdbc:postgresql://localhost:5432/urgepdude-service` | JDBC URL |
| `GEOINTEL_DB_USER`, `GEOINTEL_DB_PASSWORD` | none (required) | credentials, environment only |

## 7. Operational and security notes

- **Binding:** `server.address=127.0.0.1`. Actuator exposes only `health`.
- **Secrets:** database credentials come only from environment variables.
- **TLS and timeouts:** all GDELT calls use HTTPS with certificate validation on, and every request has a timeout.
- **Redirects:** `HttpClient.Redirect.NORMAL` never follows an https to http redirect.
- **SQL:** every statement is parameterized.
- **Errors:** failures are logged server-side and are not exposed to clients.

## 8. Testing

All automated tests run fast with no database or network:

| Test | Covers |
|---|---|
| `SeverityPolicyTests`, `RegionTests` | domain rules and mappings |
| `GdeltFieldsTests` | safe parsing |
| `GdeltEventNormalizerTests` | row mapping, URL/structured title derivation, `geoType`/`DATEADDED`, per-file dedup |
| `LastUpdateParserTests` | listing parsing, host check, https upgrade |
| `ZipRowReaderTests` | streaming, empty fields, size limit |
| `GdeltPropertiesTests`, `ValidationPropertiesTests` | defaults and configuration overrides |
| `GeoEventValidatorTests` | title/noise/coord/timestamp gates, precision/confidence scoring, deterministic SHA-256 hashing, JSONB sanitization |
| `JdbcEventStoreTests` | SQL structure and conflict-skipped batch insert counting |
| `IngestionServiceTests` | orchestration with in-memory fakes (validation, quarantine, in-batch & DB duplicates, skip, failure atomicity) |

## 9. Known trade-offs

- `IngestionService` collects candidate events of one file in memory before validating and batch-persisting in chunks of 500.
- The transaction is open while the file downloads, so it holds one database connection for the length of a run. If downloads become slow, move the `read` call outside the transaction and keep only the persistence steps inside.
- Only the newest export in `lastupdate.txt` is ingested. If the worker is down for more than one 15-minute window, the files published in between are not backfilled.
