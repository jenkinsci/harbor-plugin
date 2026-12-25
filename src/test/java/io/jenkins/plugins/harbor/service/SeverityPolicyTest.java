package io.jenkins.plugins.harbor.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.jenkins.plugins.harbor.client.models.Severity;
import io.jenkins.plugins.harbor.domain.ReportDecision;
import io.jenkins.plugins.harbor.domain.ThresholdSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class SeverityPolicyTest {

    @ParameterizedTest
    @CsvSource({
        "None,None,false",
        "None,Critical,false",
        "Unknown,Unknown,true",
        "Unknown,Critical,true",
        "Negligible,Low,false",
        "Negligible,Negligible,true",
        "Low,Low,true",
        "Low,Medium,false",
        "Medium,Medium,true",
        "High,High,true",
        "Critical,Critical,true",
        "Critical,High,true",
        "High,Low,true"
    })
    void tableDrivenRiskEvaluation(Severity result, Severity threshold, boolean expectedRisk) {
        assertEquals(expectedRisk, SeverityPolicy.isRisk(result, threshold));
    }

    @Test
    void nullResultFailsSafeAndNullThresholdDefaultsToHigh() {
        assertTrue(SeverityPolicy.isRisk(null, Severity.High));
        assertTrue(SeverityPolicy.isRisk(Severity.Critical, null));
        assertFalse(SeverityPolicy.isRisk(Severity.Medium, null));
    }

    @Test
    void thresholdNoneTreatsEveryFindingAsRisk() {
        assertTrue(SeverityPolicy.isRisk(Severity.Negligible, Severity.None));
        assertFalse(SeverityPolicy.isRisk(Severity.None, Severity.None));
    }

    @Test
    void thresholdUnknownFailsSafeForFindings() {
        assertTrue(SeverityPolicy.isRisk(Severity.Low, Severity.Unknown));
        assertFalse(SeverityPolicy.isRisk(Severity.None, Severity.Unknown));
    }

    @Test
    void unknownSeverityRanksAboveEveryKnownSeverity() {
        assertEquals(Integer.MAX_VALUE, SeverityPolicy.severityRank(Severity.Unknown));
        assertEquals(Integer.MAX_VALUE, SeverityPolicy.severityRank(null));
        for (Severity severity : Severity.values()) {
            if (severity != Severity.Unknown) {
                assertTrue(SeverityPolicy.severityRank(severity) < SeverityPolicy.severityRank(Severity.Unknown));
            }
        }
    }

    @Test
    void precedenceIsStepThenServerThenGlobal() {
        SeverityPolicy.ResolvedThreshold step =
                SeverityPolicy.resolve(Severity.Critical, Severity.Low, Severity.Medium);
        assertEquals(Severity.Critical, step.getThreshold());
        assertEquals(ThresholdSource.PIPELINE_STEP, step.getSource());

        SeverityPolicy.ResolvedThreshold server = SeverityPolicy.resolve(null, Severity.Low, Severity.Medium);
        assertEquals(Severity.Low, server.getThreshold());
        assertEquals(ThresholdSource.SERVER_DEFAULT, server.getSource());

        SeverityPolicy.ResolvedThreshold global = SeverityPolicy.resolve(null, null, Severity.Medium);
        assertEquals(Severity.Medium, global.getThreshold());
        assertEquals(ThresholdSource.GLOBAL_DEFAULT, global.getSource());

        SeverityPolicy.ResolvedThreshold fallback = SeverityPolicy.resolve(null, null, null);
        assertEquals(Severity.High, fallback.getThreshold());
        assertEquals(ThresholdSource.GLOBAL_DEFAULT, fallback.getSource());
    }

    @Test
    void decisionRespectsAbortPipeline() {
        assertEquals(ReportDecision.PASSED, SeverityPolicy.decide(Severity.Low, Severity.High, true));
        assertEquals(ReportDecision.FAILED, SeverityPolicy.decide(Severity.High, Severity.High, true));
        assertEquals(ReportDecision.PASSED_WITH_FINDINGS, SeverityPolicy.decide(Severity.High, Severity.High, false));
        assertEquals(
                ReportDecision.PASSED_WITH_FINDINGS, SeverityPolicy.decide(Severity.Unknown, Severity.High, false));
    }
}
