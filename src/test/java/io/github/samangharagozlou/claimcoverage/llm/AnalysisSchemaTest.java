package io.github.samangharagozlou.claimcoverage.llm;

import org.junit.jupiter.api.Test;

import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class AnalysisSchemaTest {

    @Test
    void everyObjectIsClosedAndFullyRequired() {
        var problems = new ArrayList<String>();
        walk(AnalysisSchema.schema(), "$", problems);
        assertEquals(List.of(), problems);
    }

    @Test
    void challengeSchemaIsClosedAndArgumentComesFirst() {
        var problems = new ArrayList<String>();
        walk(AnalysisSchema.challengeSchema(), "$", problems);
        assertEquals(List.of(), problems);
        var item = (Map<?, ?>) ((Map<?, ?>) ((Map<?, ?>) ((Map<?, ?>) AnalysisSchema.challengeSchema()
                .get("properties")).get("challenges")).get("items")).get("properties");
        var fields = List.copyOf(item.keySet());
        assertTrue(fields.indexOf("argument") < fields.indexOf("strength"));
    }

    @Test
    void topLevelFieldsMatchTheRecord() {
        var properties = (Map<?, ?>) AnalysisSchema.schema().get("properties");
        var expected = new ArrayList<String>();
        for (RecordComponent component : ClaimAnalysis.class.getRecordComponents()) {
            expected.add(component.getName().replaceAll("([A-Z])", "_$1").toLowerCase());
        }
        assertEquals(expected, List.copyOf(properties.keySet().stream().map(String::valueOf).toList()));
    }

    @Test
    void modelCannotReportItsOwnConfidenceOrDecision() {
        var properties = (Map<?, ?>) AnalysisSchema.schema().get("properties");
        assertFalse(properties.containsKey("confidence"));
        assertFalse(properties.containsKey("decision"));
    }

    @Test
    void reasonComesBeforeStatus() {
        var exclusions = (Map<?, ?>) ((Map<?, ?>) AnalysisSchema.schema().get("properties")).get("exclusions");
        var fields = List.copyOf(((Map<?, ?>) ((Map<?, ?>) exclusions.get("items")).get("properties")).keySet());
        assertTrue(fields.indexOf("reason") < fields.indexOf("status"));
    }

    private static void walk(Object node, String path, List<String> problems) {
        if (!(node instanceof Map<?, ?> map)) return;
        if ("object".equals(map.get("type"))) {
            var properties = (Map<?, ?>) map.get("properties");
            if (!Boolean.FALSE.equals(map.get("additionalProperties"))) problems.add(path + " allows extra fields");
            if (!List.copyOf(properties.keySet()).equals(map.get("required"))) problems.add(path + " has optional fields");
            properties.forEach((name, child) -> walk(child, path + "." + name, problems));
        }
        if ("array".equals(map.get("type"))) walk(map.get("items"), path + "[]", problems);
    }
}
