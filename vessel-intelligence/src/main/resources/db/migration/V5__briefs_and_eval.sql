-- Daily agent briefs and offline evaluation runs (step 10).
-- Kept schema-agnostic so Flyway applies cleanly to both live (public) and replay schemas.

CREATE TABLE daily_brief (
    id            uuid PRIMARY KEY,
    brief_date    date        NOT NULL,
    summary       text        NOT NULL,
    highlights    jsonb       NOT NULL DEFAULT '[]'::jsonb,
    stats         jsonb       NOT NULL DEFAULT '{}'::jsonb,
    published_by  text        NOT NULL,
    request_id    text        NOT NULL,
    created_at    timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT daily_brief_request UNIQUE (published_by, request_id)
);
CREATE INDEX daily_brief_date ON daily_brief (brief_date DESC, created_at DESC);

CREATE TABLE eval_run (
    id          uuid PRIMARY KEY,
    run_name    text        NOT NULL,
    model       text,
    dataset     text        NOT NULL,
    metrics     jsonb       NOT NULL,
    details     jsonb       NOT NULL DEFAULT '[]'::jsonb,
    created_by  text        NOT NULL,
    created_at  timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX eval_run_created ON eval_run (created_at DESC);
