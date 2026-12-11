package com.darkfleet.agent.baseline;

import com.darkfleet.agent.model.DetectionCandidate;
import com.darkfleet.agent.model.InvestigationDecision;
import com.darkfleet.agent.model.InvestigationDecision.Category;
import com.darkfleet.agent.model.InvestigationDecision.Outcome;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Deterministic, LLM-free rules-only baseline classifier. Evaluates fixed if-then heuristics over
 * structured detection evidence (and optional coverage/profile snapshots) using the exact same
 * categories and outcomes as {@code DetectionInvestigator}. Serves two roles:
 * <ol>
 *   <li>Handles overflow detections beyond the daily Gemini budget.</li>
 *   <li>Provides the fixed baseline that the LLM agent is compared against in evaluation.</li>
 * </ol>
 */
@Component
public class RulesBaselineClassifier {

    private final BaselineProperties properties;

    public RulesBaselineClassifier(BaselineProperties properties) {
        this.properties = Objects.requireNonNull(properties, "properties");
    }

    /** Fast classification using only the detection candidate and its embedded evidence JSON. */
    public InvestigationDecision classify(DetectionCandidate candidate, Instant now) {
        return classify(candidate, now, null, null);
    }

    /** Classification using the detection plus optional coverage and vessel profile JSON from MCP. */
    public InvestigationDecision classify(DetectionCandidate candidate, Instant now,
                                          JsonNode coverage, JsonNode vesselProfile) {
        Objects.requireNonNull(candidate, "candidate");
        Objects.requireNonNull(now, "now");

        Context ctx = Context.extract(candidate, now, coverage, vesselProfile);
        return switch (candidate.type()) {
            case IDENTITY_INCONSISTENCY -> classifyIdentity(candidate, ctx);
            case POTENTIAL_ENCOUNTER -> classifyEncounter(candidate, ctx);
            case UNEXPLAINED_GAP -> classifyGap(candidate, ctx);
            case LOITERING -> classifyLoitering(candidate, ctx);
        };
    }

    private InvestigationDecision classifyIdentity(DetectionCandidate candidate, Context ctx) {
        if (ctx.telemetryFault) {
            return assessment(Category.EQUIPMENT_FAULT,
                    "Baseline rule: identity inconsistency coincides with malformed or intermittent telemetry; no analyst action proposed.",
                    ctx.toEvidenceMap("identity_telemetry_fault"));
        }
        if (ctx.highRisk && !ctx.watchlisted && candidate.imoNumber() != null) {
            return watchlistAdd(candidate,
                    "Overlapping AIS identity reports on listed/sanctioned vessel",
                    "Baseline rule: overlapping MMSI/IMO identity reports on a listed vessel warrant watchlist tracking for analyst review.",
                    properties.highRiskConfidence(),
                    ctx.toEvidenceMap("identity_high_risk_watchlist"));
        }
        return proposeCase(
                "Identity inconsistency for MMSI " + candidate.mmsi(),
                "Baseline rule: overlapping MMSI/IMO identity claims observed in AIS data; queued for analyst review.",
                ctx.highRisk ? properties.highRiskConfidence() : properties.standardConfidence(),
                ctx.toEvidenceMap("identity_conflict"));
    }

    private InvestigationDecision classifyEncounter(DetectionCandidate candidate, Context ctx) {
        if (ctx.inPortOrAnchorage(properties.portStoppedVessels())) {
            return assessment(Category.NORMAL_OPERATIONS,
                    "Baseline rule: proximity occurred in a cell with " + ctx.maxStoppedVessels
                            + " stopped vessel(s), consistent with port or anchorage operations.",
                    ctx.toEvidenceMap("encounter_in_port"));
        }
        if (ctx.draughtChanged(properties.significantDraughtChangeMeters()) || ctx.highRisk || candidate.isTanker()) {
            String title = candidate.otherMmsi() != null
                    ? "Potential encounter between MMSI " + candidate.mmsi() + " and " + candidate.otherMmsi()
                    : "Potential encounter involving MMSI " + candidate.mmsi();
            return proposeCase(
                    title,
                    "Baseline rule: open-water potential encounter involving a tanker, listed vessel, or observed draught change; queued for analyst review.",
                    properties.highRiskConfidence(),
                    ctx.toEvidenceMap("encounter_escalated"));
        }
        if (ctx.durationMinutes <= 0 && (!ctx.hasCoverageData || ctx.windowPositions == 0)) {
            return assessment(Category.INSUFFICIENT_EVIDENCE,
                    "Baseline rule: encounter record lacks duration and coverage context for further assessment.",
                    ctx.toEvidenceMap("encounter_insufficient"));
        }
        return proposeCase(
                "Potential encounter involving MMSI " + candidate.mmsi(),
                "Baseline rule: prolonged open-water proximity between vessels away from anchorages; queued for analyst review.",
                properties.standardConfidence(),
                ctx.toEvidenceMap("encounter_open_water"));
    }

    private InvestigationDecision classifyGap(DetectionCandidate candidate, Context ctx) {
        if (ctx.telemetryFault || (ctx.impliedSpeedKnots != null && ctx.impliedSpeedKnots > properties.erraticSpeedMaxKnots())) {
            return assessment(Category.EQUIPMENT_FAULT,
                    "Baseline rule: gap telemetry shows implausible implied speed or intermittent transponder dropouts.",
                    ctx.toEvidenceMap("gap_equipment_fault"));
        }
        if (ctx.inPortOrAnchorage(properties.portStoppedVessels()) || ctx.mooredOrAnchored) {
            return assessment(Category.NORMAL_OPERATIONS,
                    "Baseline rule: vessel was moored, anchored, or in a port/anchorage cell during the AIS gap.",
                    ctx.toEvidenceMap("gap_port_or_moored"));
        }
        if (ctx.thinCoverage(properties.thinCoveragePositions()) && !ctx.highRisk) {
            return assessment(Category.RECEIVER_GAP,
                    "Baseline rule: local 24h AIS coverage is thin (" + ctx.windowPositions
                            + " position reports), consistent with a receiver coverage gap.",
                    ctx.toEvidenceMap("gap_thin_coverage"));
        }
        if (ctx.consistentTransitSpeed(properties.consistentSpeedToleranceRatio()) && !ctx.highRisk) {
            return assessment(Category.RECEIVER_GAP,
                    "Baseline rule: vessel reappeared along a consistent transit speed without risk flags, consistent with a reception gap.",
                    ctx.toEvidenceMap("gap_consistent_speed"));
        }
        if (ctx.highRisk && (ctx.durationMinutes >= properties.escalateGapMinutes() || ctx.wellCovered(properties.thinCoveragePositions()))) {
            if (!ctx.watchlisted && ctx.durationMinutes < properties.escalateGapMinutes() * 2) {
                return watchlistAdd(candidate,
                        "Unexplained AIS gap on listed/sanctioned vessel in covered waters",
                        "Baseline rule: listed or sanctioned vessel had an unexplained AIS gap in covered waters; proposed for watchlist review.",
                        properties.highRiskConfidence(),
                        ctx.toEvidenceMap("gap_high_risk_watchlist"));
            }
            return proposeCase(
                    "Unexplained AIS gap for MMSI " + candidate.mmsi(),
                    "Baseline rule: unexplained AIS gap on a high-risk vessel in covered waters; queued for analyst review.",
                    properties.highRiskConfidence(),
                    ctx.toEvidenceMap("gap_high_risk_case"));
        }
        if (ctx.durationMinutes >= properties.escalateGapMinutes()
                && ctx.wellCovered(properties.thinCoveragePositions())
                && (candidate.isTanker() || candidate.isCargo())) {
            return proposeCase(
                    "Unexplained AIS gap for MMSI " + candidate.mmsi(),
                    "Baseline rule: prolonged unexplained AIS gap (" + ctx.durationMinutes
                            + " min) in well-covered waters; queued for analyst review.",
                    properties.standardConfidence(),
                    ctx.toEvidenceMap("gap_prolonged_covered"));
        }
        if (!ctx.hasCoverageData && ctx.impliedSpeedKnots == null && ctx.durationMinutes < properties.escalateGapMinutes()) {
            return assessment(Category.INSUFFICIENT_EVIDENCE,
                    "Baseline rule: insufficient coverage and reappearance data to distinguish a reception gap from other causes.",
                    ctx.toEvidenceMap("gap_insufficient"));
        }
        return assessment(Category.RECEIVER_GAP,
                "Baseline rule: short unexplained gap without elevated risk indicators; recorded as likely reception gap.",
                ctx.toEvidenceMap("gap_default_receiver"));
    }

    private InvestigationDecision classifyLoitering(DetectionCandidate candidate, Context ctx) {
        if (ctx.inPortOrAnchorage(properties.portStoppedVessels()) || ctx.mooredOrAnchored) {
            return assessment(Category.NORMAL_OPERATIONS,
                    "Baseline rule: slow movement occurred in a port or anchorage area, consistent with normal operations.",
                    ctx.toEvidenceMap("loitering_in_port"));
        }
        if (ctx.highRisk || (candidate.isTanker() && ctx.durationMinutes >= properties.escalateLoiteringMinutes())) {
            return proposeCase(
                    "Prolonged open-water loitering for MMSI " + candidate.mmsi(),
                    "Baseline rule: prolonged slow movement away from anchorages (" + ctx.durationMinutes
                            + " min) on a tanker or listed vessel; queued for analyst review.",
                    ctx.highRisk ? properties.highRiskConfidence() : properties.standardConfidence(),
                    ctx.toEvidenceMap("loitering_escalated"));
        }
        return assessment(Category.NORMAL_OPERATIONS,
                "Baseline rule: low-speed movement without elevated risk indicators or prolonged tanker loitering; recorded as normal operations.",
                ctx.toEvidenceMap("loitering_normal"));
    }

    private static InvestigationDecision proposeCase(String title, String rationale, double confidence,
                                                     Map<String, Object> evidence) {
        return new InvestigationDecision(Outcome.PROPOSE_CASE, Category.DELIBERATE_SHUTDOWN, title,
                null, null, rationale, confidence, evidence);
    }

    private static InvestigationDecision watchlistAdd(DetectionCandidate candidate, String reason, String rationale,
                                                      double confidence, Map<String, Object> evidence) {
        return new InvestigationDecision(Outcome.PROPOSE_WATCHLIST_CHANGE, Category.DELIBERATE_SHUTDOWN, null,
                "ADD", reason + " (MMSI " + candidate.mmsi() + ")", rationale, confidence, evidence);
    }

    private static InvestigationDecision assessment(Category category, String rationale, Map<String, Object> evidence) {
        return new InvestigationDecision(Outcome.RECORD_ASSESSMENT, category, null,
                null, null, rationale, null, evidence);
    }

    private record Context(
            long durationMinutes,
            boolean highRisk,
            boolean watchlisted,
            boolean mooredOrAnchored,
            boolean telemetryFault,
            boolean hasCoverageData,
            int windowPositions,
            int maxStoppedVessels,
            Double lastSpeedKnots,
            Double impliedSpeedKnots,
            Double maxDraughtChangeMeters
    ) {
        static Context extract(DetectionCandidate candidate, Instant now, JsonNode coverage, JsonNode profile) {
            JsonNode ev = candidate.evidence();
            long duration = candidate.durationMinutes(now);

            boolean sanctioned = candidate.sanctioned();
            boolean listed = candidate.listed();
            boolean watchlisted = candidate.watchlisted();
            if (profile != null && profile.isObject()) {
                if (profile.path("listings").isArray() && !profile.path("listings").isEmpty()) {
                    listed = true;
                    for (JsonNode listing : profile.path("listings")) {
                        for (JsonNode topic : listing.path("topics")) {
                            if ("sanction".equalsIgnoreCase(topic.asString(""))) {
                                sanctioned = true;
                            }
                        }
                    }
                }
                if (profile.path("watchlist").isArray()) {
                    for (JsonNode w : profile.path("watchlist")) {
                        if (w.path("active").asBoolean(false)) {
                            watchlisted = true;
                        }
                    }
                }
            }
            boolean highRisk = sanctioned || listed || watchlisted;

            boolean mooredOrAnchored = false;
            if (ev != null && ev.isObject()) {
                JsonNode nav = ev.path("navStatus");
                if (nav.isInt() && (nav.asInt() == 1 || nav.asInt() == 5)) {
                    mooredOrAnchored = true;
                }
                if (ev.path("inPort").asBoolean(false) || ev.path("nearAnchorage").asBoolean(false)) {
                    mooredOrAnchored = true;
                }
            }

            boolean telemetryFault = false;
            if (ev != null && ev.isObject()) {
                if (ev.path("telemetryFault").asBoolean(false)
                        || ev.path("intermittentDropouts").asBoolean(false)
                        || ev.path("invalidImoChecksum").asBoolean(false)) {
                    telemetryFault = true;
                }
            }

            boolean hasCoverage = false;
            int totalWindowPositions = 0;
            int maxStopped = 0;
            if (coverage != null && coverage.isObject() && coverage.path("cells").isArray()) {
                JsonNode cells = coverage.path("cells");
                hasCoverage = true;
                for (JsonNode cell : cells) {
                    maxStopped = Math.max(maxStopped, cell.path("windowMaxStoppedVessels").asInt(0));
                    maxStopped = Math.max(maxStopped, cell.path("stoppedVessels").asInt(0));
                    JsonNode bySource = cell.path("windowPositionsBySource");
                    if (bySource.isObject()) {
                        for (var entry : bySource.properties()) {
                            totalWindowPositions += entry.getValue().asInt(0);
                        }
                    } else {
                        JsonNode hourBySource = cell.path("positionsBySource");
                        if (hourBySource.isObject()) {
                            for (var entry : hourBySource.properties()) {
                                totalWindowPositions += entry.getValue().asInt(0);
                            }
                        }
                    }
                }
            } else if (ev != null && ev.isObject()) {
                if (ev.path("coveragePositions").isNumber()) {
                    hasCoverage = true;
                    totalWindowPositions = ev.path("coveragePositions").asInt(0);
                }
                if (ev.path("stoppedVessels").isNumber()) {
                    hasCoverage = true;
                    maxStopped = ev.path("stoppedVessels").asInt(0);
                }
            }

            Double lastSpeed = firstNumber(ev, "lastSogKnots", "sogKnots", "previousSpeedKnots");
            Double impliedSpeed = firstNumber(ev, "impliedSpeedKnots", "reappearanceImpliedSpeedKnots");
            Double draughtChange = firstNumber(ev, "draughtChangeMeters", "maxDraughtChangeMeters");

            return new Context(duration, highRisk, watchlisted, mooredOrAnchored, telemetryFault,
                    hasCoverage, totalWindowPositions, maxStopped, lastSpeed, impliedSpeed, draughtChange);
        }

        boolean inPortOrAnchorage(int threshold) {
            return hasCoverageData && maxStoppedVessels >= threshold;
        }

        boolean thinCoverage(int threshold) {
            return hasCoverageData && windowPositions < threshold;
        }

        boolean wellCovered(int threshold) {
            return hasCoverageData && windowPositions >= threshold;
        }

        boolean consistentTransitSpeed(double toleranceRatio) {
            if (lastSpeedKnots == null || impliedSpeedKnots == null || lastSpeedKnots < 1.0) {
                return false;
            }
            double diff = Math.abs(impliedSpeedKnots - lastSpeedKnots) / lastSpeedKnots;
            return diff <= toleranceRatio;
        }

        boolean draughtChanged(double threshold) {
            return maxDraughtChangeMeters != null && Math.abs(maxDraughtChangeMeters) >= threshold;
        }

        Map<String, Object> toEvidenceMap(String ruleId) {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("classifier", "rules-baseline");
            map.put("rule", ruleId);
            map.put("durationMinutes", durationMinutes);
            map.put("highRisk", highRisk);
            if (hasCoverageData) {
                map.put("windowPositions", windowPositions);
                map.put("maxStoppedVessels", maxStoppedVessels);
            }
            if (impliedSpeedKnots != null) {
                map.put("impliedSpeedKnots", impliedSpeedKnots);
            }
            if (maxDraughtChangeMeters != null) {
                map.put("draughtChangeMeters", maxDraughtChangeMeters);
            }
            return map;
        }

        private static Double firstNumber(JsonNode node, String... keys) {
            if (node == null || !node.isObject()) {
                return null;
            }
            for (String key : keys) {
                JsonNode v = node.path(key);
                if (v.isNumber()) {
                    return v.asDouble();
                }
            }
            return null;
        }
    }
}
