package com.darkfleet.intelligence.decisions;

import com.darkfleet.common.kafka.JsonSerde;
import com.darkfleet.intelligence.read.Mappers;
import com.darkfleet.intelligence.read.Views.DailyBriefView;
import com.darkfleet.intelligence.web.ApiException;
import com.darkfleet.intelligence.web.PageResult;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Daily operational briefs published by the agent (through the MCP server) and read by analysts.
 * Publishing is idempotent on {@code (publishedBy, requestId)}, so rerunning a day's job never
 * creates duplicate briefs.
 */
@Component
public class DailyBriefs {

    private static final int MAX_SUMMARY_LENGTH = 10_000;
    private static final int MAX_REQUEST_ID_LENGTH = 200;

    public record BriefRequest(
            LocalDate briefDate,
            String summary,
            JsonNode highlights,
            JsonNode stats,
            String requestId
    ) {
    }

    public record Published(DailyBriefView brief, boolean created) {
    }

    private final NamedParameterJdbcTemplate jdbc;

    public DailyBriefs(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public Published publish(BriefRequest request, String publishedBy) {
        if (request == null || request.briefDate() == null || request.summary() == null || request.summary().isBlank()
                || request.requestId() == null || request.requestId().isBlank()) {
            throw ApiException.badRequest("briefDate, summary and requestId are required");
        }
        String summary = request.summary().strip();
        String requestId = request.requestId().strip();
        if (summary.length() > MAX_SUMMARY_LENGTH || requestId.length() > MAX_REQUEST_ID_LENGTH) {
            throw ApiException.badRequest("summary is at most " + MAX_SUMMARY_LENGTH
                    + " characters, requestId at most " + MAX_REQUEST_ID_LENGTH);
        }
        JsonNode highlights = request.highlights();
        if (highlights != null && !highlights.isNull() && !highlights.isArray()) {
            throw ApiException.badRequest("highlights must be a JSON array");
        }
        JsonNode stats = request.stats();
        if (stats != null && !stats.isNull() && !stats.isObject()) {
            throw ApiException.badRequest("stats must be a JSON object");
        }
        String highlightsJson = highlights == null || highlights.isNull()
                ? "[]" : JsonSerde.mapper().writeValueAsString(highlights);
        String statsJson = stats == null || stats.isNull()
                ? "{}" : JsonSerde.mapper().writeValueAsString(stats);

        var params = new MapSqlParameterSource("id", UUID.randomUUID())
                .addValue("briefDate", request.briefDate())
                .addValue("summary", summary)
                .addValue("highlights", highlightsJson)
                .addValue("stats", statsJson)
                .addValue("by", publishedBy)
                .addValue("request", requestId);

        List<DailyBriefView> inserted = jdbc.query("""
                INSERT INTO daily_brief (id, brief_date, summary, highlights, stats, published_by, request_id)
                VALUES (:id, :briefDate, :summary, CAST(:highlights AS jsonb), CAST(:stats AS jsonb), :by, :request)
                ON CONFLICT ON CONSTRAINT daily_brief_request DO NOTHING RETURNING *""", params, Mappers.DAILY_BRIEF);
        if (!inserted.isEmpty()) {
            return new Published(inserted.getFirst(), true);
        }
        DailyBriefView existing = jdbc.query(
                "SELECT * FROM daily_brief WHERE published_by = :by AND request_id = :request",
                params, Mappers.DAILY_BRIEF).getFirst();
        return new Published(existing, false);
    }

    @Transactional(readOnly = true)
    public PageResult<DailyBriefView> list(int page, int size) {
        PageResult.check(page, size);
        String sql = "SELECT * FROM daily_brief ORDER BY brief_date DESC, created_at DESC, id"
                + PageResult.limit(page, size);
        return PageResult.of(jdbc.query(sql, new MapSqlParameterSource(), Mappers.DAILY_BRIEF), page, size);
    }

    @Transactional(readOnly = true)
    public DailyBriefView getByDate(LocalDate date) {
        var params = new MapSqlParameterSource("date", date);
        return jdbc.query("""
                        SELECT * FROM daily_brief
                        WHERE brief_date = :date
                        ORDER BY created_at DESC, id
                        LIMIT 1""", params, Mappers.DAILY_BRIEF)
                .stream().findFirst()
                .orElseThrow(() -> ApiException.notFound("No daily brief for " + date));
    }
}
