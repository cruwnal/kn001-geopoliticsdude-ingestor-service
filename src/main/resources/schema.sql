CREATE TABLE IF NOT EXISTS public.geo_events (
    id              BIGINT PRIMARY KEY,
    event_date      DATE        NOT NULL,
    event_code      VARCHAR(4)  NOT NULL,
    country_code    CHAR(2)     NOT NULL,
    region_code     VARCHAR(8)  NOT NULL
        CHECK (region_code IN ('EEUR', 'MENA', 'SSA', 'INDO-PAC', 'AMER', 'CSA')),
    severity        VARCHAR(8)  NOT NULL
        CHECK (severity IN ('CRITICAL', 'HIGH', 'ELEVATED', 'LOW')),
    actor1_name     VARCHAR(255),
    actor2_name     VARCHAR(255),
    goldstein_scale DOUBLE PRECISION,
    num_sources     INTEGER,
    avg_tone        DOUBLE PRECISION,
    latitude        DOUBLE PRECISION,
    longitude       DOUBLE PRECISION,
    location_name   VARCHAR(255),
    source_url      VARCHAR(2048)
);

ALTER TABLE public.geo_events
    ADD COLUMN IF NOT EXISTS source_url       VARCHAR(2048),
    ADD COLUMN IF NOT EXISTS event_hash       CHAR(64),
    ADD COLUMN IF NOT EXISTS precision_level  VARCHAR(16)
        CHECK (precision_level IN ('SITE', 'CITY', 'REGION', 'COUNTRY', 'UNKNOWN')),
    ADD COLUMN IF NOT EXISTS confidence_score DOUBLE PRECISION
        CHECK (confidence_score >= 0.0 AND confidence_score <= 1.0);

CREATE INDEX IF NOT EXISTS idx_geo_events_region_severity
    ON public.geo_events (region_code, severity, event_date DESC);

CREATE UNIQUE INDEX IF NOT EXISTS uq_geo_events_event_hash
    ON public.geo_events (event_hash)
    WHERE event_hash IS NOT NULL;

CREATE TABLE IF NOT EXISTS public.geo_events_quarantine (
    id            BIGSERIAL    PRIMARY KEY,
    source        VARCHAR(64)  NOT NULL,
    raw_title     TEXT,
    source_url    VARCHAR(2048),
    reject_reason VARCHAR(32)  NOT NULL
        CHECK (reject_reason IN (
            'SHORT_TITLE',
            'NOISE_KEYWORD',
            'INVALID_COORDS',
            'INVALID_TIMESTAMP',
            'LOW_CONFIDENCE'
        )),
    raw_payload   JSONB        NOT NULL,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_geo_events_quarantine_reason_created
    ON public.geo_events_quarantine (reject_reason, created_at DESC);

CREATE TABLE IF NOT EXISTS public.processed_exports (
    name         VARCHAR(255) PRIMARY KEY,
    processed_at TIMESTAMPTZ  NOT NULL DEFAULT now()
);
