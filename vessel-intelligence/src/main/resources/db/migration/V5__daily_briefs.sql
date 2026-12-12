-- Daily briefs written by the agent.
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
