-- M0 initial schema for TokenPulse (Section 5 of technical spec)

CREATE TABLE IF NOT EXISTS usage_event (
    event_id        VARCHAR PRIMARY KEY,
    ts              TIMESTAMP NOT NULL,
    module          VARCHAR NOT NULL,
    project         VARCHAR,
    cwd             VARCHAR,
    git_branch      VARCHAR,
    session_id      VARCHAR NOT NULL,
    model           VARCHAR NOT NULL,
    request_model   VARCHAR,
    is_subagent     BOOLEAN NOT NULL DEFAULT false,
    input_uncached  BIGINT NOT NULL,
    cache_read      BIGINT NOT NULL,
    cache_write     BIGINT NOT NULL,
    cache_write_1h  BIGINT,
    output          BIGINT NOT NULL,
    thinking        BIGINT,
    latency_ms      INTEGER,
    first_token_ms  INTEGER,
    status_code     INTEGER,
    cost_usd        DECIMAL(18, 8),
    cost_source     VARCHAR NOT NULL,
    price_rule      VARCHAR,
    file_id         INTEGER,
    byte_offset     BIGINT,
    line_no         BIGINT,
    line_len        INTEGER,
    ingested_at     TIMESTAMP NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_usage_event_session_id ON usage_event (session_id);

CREATE TABLE IF NOT EXISTS agg_hourly (
    hour              TIMESTAMP,
    module            VARCHAR,
    model             VARCHAR,
    project           VARCHAR,
    requests          BIGINT,
    input_uncached    BIGINT,
    cache_read        BIGINT,
    cache_write       BIGINT,
    output            BIGINT,
    thinking          BIGINT,
    cost_usd          DECIMAL(18, 8),
    unpriced_requests BIGINT,
    PRIMARY KEY (hour, module, model, project)
);

CREATE TABLE IF NOT EXISTS session_summary (
    module       VARCHAR,
    session_id   VARCHAR,
    project      VARCHAR,
    first_ts     TIMESTAMP,
    last_ts      TIMESTAMP,
    requests     BIGINT,
    total_tokens BIGINT,
    cost_usd     DECIMAL(18, 8),
    models       VARCHAR[],
    PRIMARY KEY (module, session_id)
);

CREATE TABLE IF NOT EXISTS source_file (
    file_id       INTEGER PRIMARY KEY,
    module        VARCHAR NOT NULL,
    path          VARCHAR UNIQUE NOT NULL,
    kind          VARCHAR NOT NULL,
    file_key      VARCHAR,
    size          BIGINT,
    mtime         TIMESTAMP,
    byte_offset   BIGINT NOT NULL DEFAULT 0,
    line_no       BIGINT NOT NULL DEFAULT 0,
    parser_state  JSON,
    status        VARCHAR,
    events        BIGINT,
    skipped       BIGINT,
    parse_errors  BIGINT,
    last_ingested TIMESTAMP
);

CREATE TABLE IF NOT EXISTS parse_error (
    file_id     INTEGER,
    line_no     BIGINT,
    byte_offset BIGINT,
    code        VARCHAR,
    message     VARCHAR,
    seen_at     TIMESTAMP
);

CREATE TABLE IF NOT EXISTS anomaly (
    anomaly_id   VARCHAR PRIMARY KEY,
    rule         VARCHAR,
    severity     VARCHAR,
    window_start TIMESTAMP,
    window_end   TIMESTAMP,
    module       VARCHAR,
    model        VARCHAR,
    metric       VARCHAR,
    observed     DOUBLE,
    expected     DOUBLE,
    score        DOUBLE,
    detected_at  TIMESTAMP,
    dismissed    BOOLEAN DEFAULT false
);

CREATE TABLE IF NOT EXISTS schema_version (
    version    INTEGER PRIMARY KEY,
    applied_at TIMESTAMP NOT NULL
);
