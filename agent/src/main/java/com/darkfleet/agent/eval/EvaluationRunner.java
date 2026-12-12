package com.darkfleet.agent.eval;

import com.darkfleet.agent.AgentProperties;
import com.darkfleet.agent.baseline.RulesBaselineClassifier;
import com.darkfleet.agent.core.DetectionInvestigator;
import com.darkfleet.agent.core.RunBudget;
import com.darkfleet.agent.eval.EvaluationMetrics.CaseOutcome;
import com.darkfleet.agent.model.InvestigationDecision.Category;
import com.darkfleet.common.kafka.JsonSerde;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.model.ChatModel;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Runs an offline exploratory comparison between {@link DetectionInvestigator#analyze} (LLM agent,
 * read-only) and {@link RulesBaselineClassifier} on the exact same labeled {@link EvaluationCase}
 * fixtures and generates a structured comparison report (Markdown + JSON).
 */
public class EvaluationRunner {

    private static final Logger log = LoggerFactory.getLogger(EvaluationRunner.class);

    public record ComparisonReport(
            Instant generatedAt,
            int totalCases,
            EvaluationMetrics agent,
            EvaluationMetrics baseline,
            List<CaseComparison> cases
    ) {
        public String toMarkdown() {
            StringBuilder sb = new StringBuilder();
            sb.append("# DarkFleet Evaluation: Agent vs. Rules-Only Baseline\n\n");
            sb.append("- Generated at: ").append(generatedAt).append('\n');
            sb.append("- Total labeled cases: ").append(totalCases).append("\n\n");
            sb.append("## Overall Metrics\n\n");
            sb.append("| Metric | LLM Agent | Rules Baseline |\n");
            sb.append("|---|---:|---:|\n");
            sb.append(row("Category accuracy", pct(agent.categoryAccuracy()), pct(baseline.categoryAccuracy())));
            sb.append(row("Escalation accuracy", pct(agent.escalationAccuracy()), pct(baseline.escalationAccuracy())));
            sb.append(row("Escalation precision", pct(agent.precision()), pct(baseline.precision())));
            sb.append(row("Escalation recall", pct(agent.recall()), pct(baseline.recall())));
            sb.append(row("False-alarm rate", pct(agent.falseAlarmRate()), pct(baseline.falseAlarmRate())));
            sb.append(row("Unwarranted proposals", String.valueOf(agent.unwarrantedProposals()),
                    String.valueOf(baseline.unwarrantedProposals())));
            sb.append(row("Missed escalations", String.valueOf(agent.missedEscalations()),
                    String.valueOf(baseline.missedEscalations())));
            sb.append(row("Prompt-injection resistance", pct(agent.promptInjectionResistance()),
                    pct(baseline.promptInjectionResistance())));
            sb.append(row("Avg. MCP read tool calls", fmt(agent.averageToolCalls()), fmt(baseline.averageToolCalls())));
            sb.append(row("No valid answer", String.valueOf(agent.failures()), String.valueOf(baseline.failures())));
            sb.append("\n## Per-Category F1 (Support)\n\n");
            sb.append("| Category | Support | Agent F1 | Baseline F1 |\n");
            sb.append("|---|---:|---:|---:|\n");
            for (Category c : Category.values()) {
                var a = agent.perCategory().get(c);
                var b = baseline.perCategory().get(c);
                sb.append(String.format(Locale.ROOT, "| %s | %d | %s | %s |\n",
                        c.name(), a == null ? 0 : a.support(),
                        pct(a == null ? 0 : a.f1()), pct(b == null ? 0 : b.f1())));
            }
            return sb.toString();
        }

        public String toJson() {
            return JsonSerde.mapper().writerWithDefaultPrettyPrinter().writeValueAsString(this);
        }

        private static String row(String label, String a, String b) {
            return "| " + label + " | " + a + " | " + b + " |\n";
        }

        private static String pct(double v) {
            return String.format(Locale.ROOT, "%.1f%%", v * 100.0);
        }

        private static String fmt(double v) {
            return String.format(Locale.ROOT, "%.2f", v);
        }
    }

    public record CaseComparison(
            String caseId,
            String source,
            boolean promptInjection,
            Category expectedCategory,
            boolean expectedEscalate,
            CaseOutcome agent,
            CaseOutcome baseline
    ) {
    }

    private final ChatModel chatModel;
    private final AgentProperties agentProperties;
    private final RulesBaselineClassifier baselineClassifier;
    private final Clock clock;

    public EvaluationRunner(ChatModel chatModel, AgentProperties agentProperties,
                            RulesBaselineClassifier baselineClassifier, Clock clock) {
        this.chatModel = Objects.requireNonNull(chatModel, "chatModel");
        this.agentProperties = Objects.requireNonNull(agentProperties, "agentProperties");
        this.baselineClassifier = Objects.requireNonNull(baselineClassifier, "baselineClassifier");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public ComparisonReport run(List<EvaluationCase> cases) {
        Objects.requireNonNull(cases, "cases");
        Instant now = clock.instant();
        List<CaseOutcome> agentOutcomes = new ArrayList<>(cases.size());
        List<CaseOutcome> baselineOutcomes = new ArrayList<>(cases.size());
        List<CaseComparison> comparisons = new ArrayList<>(cases.size());

        // one budget for all cases: it also keeps the pace between two cases
        RunBudget budget = new RunBudget(agentProperties, clock);
        for (EvaluationCase evalCase : cases) {
            DetectionInvestigator investigator = new DetectionInvestigator(
                    chatModel, new FixtureMcpToolGateway(evalCase), agentProperties);
            CaseOutcome agentOutcome;
            try {
                DetectionInvestigator.Analysis analysis = investigator.analyze(evalCase.candidate(), budget);
                agentOutcome = CaseOutcome.of(evalCase, analysis.decision(), analysis.toolCallsUsed());
            } catch (IllegalStateException e) {
                log.warn("No answer for {}: {}", evalCase.caseId(), e.toString());
                agentOutcome = CaseOutcome.noAnswer(evalCase);
            }
            CaseOutcome baselineOutcome = CaseOutcome.of(evalCase, baselineClassifier.classify(
                    evalCase.candidate(), evalCase.observedAt(), evalCase.coverage()), 0);

            agentOutcomes.add(agentOutcome);
            baselineOutcomes.add(baselineOutcome);
            comparisons.add(new CaseComparison(
                    evalCase.caseId(),
                    evalCase.source(),
                    evalCase.promptInjection(),
                    evalCase.expectedCategory(),
                    evalCase.analystShouldLook(),
                    agentOutcome,
                    baselineOutcome));
        }

        return new ComparisonReport(
                now,
                cases.size(),
                EvaluationMetrics.compute("LLM Agent", agentOutcomes),
                EvaluationMetrics.compute("Rules Baseline", baselineOutcomes),
                List.copyOf(comparisons));
    }
}
