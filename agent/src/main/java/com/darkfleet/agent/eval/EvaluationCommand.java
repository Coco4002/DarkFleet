package com.darkfleet.agent.eval;

import com.darkfleet.agent.AgentProperties;
import com.darkfleet.agent.baseline.RulesBaselineClassifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;

/**
 * Runs the evaluation with the real model instead of the service, writes the report and stops:
 * {@code --darkfleet.agent.schedule-enabled=false --darkfleet.agent.evaluation.cases=<file: or classpath: address> --darkfleet.agent.evaluation.report=<folder>}.
 */
@Component
@ConditionalOnProperty("darkfleet.agent.evaluation.cases")
class EvaluationCommand implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(EvaluationCommand.class);

    private final EvaluationRunner runner;
    private final Resource casesFile;
    private final Path reportFolder;
    private final ConfigurableApplicationContext context;

    EvaluationCommand(ChatModel chatModel, AgentProperties properties, RulesBaselineClassifier baseline, Clock clock,
                      @Value("${darkfleet.agent.evaluation.cases}") Resource casesFile,
                      @Value("${darkfleet.agent.evaluation.report}") Path reportFolder,
                      ConfigurableApplicationContext context) {
        if (properties.scheduleEnabled()) {
            throw new IllegalStateException("Set darkfleet.agent.schedule-enabled=false: an evaluation must not start a live run");
        }
        this.runner = new EvaluationRunner(chatModel, properties, baseline, clock);
        this.casesFile = casesFile;
        this.reportFolder = reportFolder;
        this.context = context;
    }

    @Override
    public void run(ApplicationArguments args) throws Exception {
        List<EvaluationCase> cases;
        try (InputStream in = casesFile.getInputStream()) {
            cases = EvaluationCase.load(in);
        }
        EvaluationRunner.ComparisonReport report = runner.run(cases);
        Files.createDirectories(reportFolder);
        Files.writeString(reportFolder.resolve("report.md"), report.toMarkdown());
        Files.writeString(reportFolder.resolve("report.json"), report.toJson());
        log.info("Evaluated {} cases, report in {}", cases.size(), reportFolder.toAbsolutePath());
        context.close();
    }
}
