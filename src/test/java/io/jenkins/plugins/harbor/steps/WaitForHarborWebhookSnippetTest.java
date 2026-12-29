package io.jenkins.plugins.harbor.steps;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URL;
import java.util.List;
import org.htmlunit.HttpMethod;
import org.htmlunit.WebRequest;
import org.htmlunit.util.NameValuePair;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class WaitForHarborWebhookSnippetTest {
    @Test
    void generatesSnippetWithDefaultAndExplicitSeverity(JenkinsRule j) throws Exception {
        String defaults = "{\"stapler-class\":\"io.jenkins.plugins.harbor.steps.WaitForHarborWebhookStep\","
                + "\"$class\":\"io.jenkins.plugins.harbor.steps.WaitForHarborWebhookStep\","
                + "\"server\":\"local\",\"credentialsId\":\"cred\",\"fullImageName\":\"img\","
                + "\"severityChoice\":\"\",\"abortPipelineChoice\":\"\"}";
        String snippet = generate(j, defaults);
        assertEquals(
                "waitForHarborWebHook credentialsId: 'cred', fullImageName: 'img', server: 'local'", snippet.trim());

        String explicit = "{\"stapler-class\":\"io.jenkins.plugins.harbor.steps.WaitForHarborWebhookStep\","
                + "\"$class\":\"io.jenkins.plugins.harbor.steps.WaitForHarborWebhookStep\","
                + "\"server\":\"local\",\"credentialsId\":\"cred\",\"fullImageName\":\"img\","
                + "\"severityChoice\":\"High\",\"abortPipelineChoice\":\"false\"}";
        String explicitSnippet = generate(j, explicit);
        assertTrue(explicitSnippet.startsWith("waitForHarborWebHook "), explicitSnippet);
        assertTrue(explicitSnippet.contains("severity: 'High'"), explicitSnippet);
        assertTrue(explicitSnippet.contains("abortPipeline: false"), explicitSnippet);
        assertFalse(explicitSnippet.contains("invalid"), explicitSnippet);
    }

    private static String generate(JenkinsRule j, String json) throws Exception {
        JenkinsRule.WebClient wc = j.createWebClient();
        WebRequest req = new WebRequest(new URL(j.getURL(), "pipeline-syntax/generateSnippet"), HttpMethod.POST);
        req.setRequestParameters(List.of(new NameValuePair("json", json)));
        return wc.getPage(wc.addCrumb(req)).getWebResponse().getContentAsString();
    }
}
