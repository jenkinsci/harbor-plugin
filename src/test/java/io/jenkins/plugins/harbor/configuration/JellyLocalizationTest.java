package io.jenkins.plugins.harbor.configuration;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Collections;
import java.util.Locale;
import java.util.Properties;
import org.htmlunit.html.HtmlPage;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;
import org.jvnet.localizer.LocaleProvider;
import org.kohsuke.stapler.WebApp;
import org.kohsuke.stapler.jelly.JellyFacet;
import org.kohsuke.stapler.jelly.ResourceBundle;
import org.kohsuke.stapler.jelly.ResourceBundleFactory;

@WithJenkins
public class JellyLocalizationTest {

    @Test
    public void globalConfigurationRendersDefaultEnglishBundles(JenkinsRule j) throws Exception {
        HarborPluginGlobalConfiguration config = HarborPluginGlobalConfiguration.get();
        config.setServers(Collections.singletonList(
                new HarborServer("local", "https://harbor.example.com/api/v2.0", null, false, false)));
        config.save();

        HtmlPage page = j.createWebClient().goTo("manage/configure");
        String text = page.asNormalizedText();
        String html = page.getWebResponse().getContentAsString();

        assertTrue(text.contains("Default waiting behavior"), text);
        assertTrue(text.contains("Default timeout"), text);
        assertTrue(text.contains("Default poll interval"), text);
        assertTrue(text.contains("Default acceptable severity"), text);
        assertTrue(text.contains("Require webhook secret"), text);
        assertTrue(text.contains("Webhook authentication is recommended for Internet-facing or shared Jenkins"), text);
        assertTrue(text.contains("Add Harbor"), text);

        assertTrue(text.contains("Name"), text);
        assertTrue(text.contains("Base URL"), text);
        assertTrue(text.contains("Webhook Secret"), text);
        assertTrue(
                text.contains(
                        "Optional but recommended: select a Secret text credential here, then configure the Harbor"
                                + " webhook target's Auth Header as Bearer <secret>. See the Webhook setup section"
                                + " of the plugin README for the full path."),
                text);
        assertTrue(html.contains("<code>Bearer &lt;secret&gt;</code>"), html);
        assertTrue(html.contains("<em>Webhook setup</em>"), html);
        assertTrue(html.contains("placeholder=\"use global default\""), html);

        assertFalse(text.contains("webhookGuidanceRecommended"));
        assertFalse(text.contains("webhookSecretGuidance"));
        assertFalse(text.contains("defaultWaitingBehavior"));
        assertFalse(text.contains("globalDefaultPlaceholder"));
        assertFalse(text.contains("AddHarborButton"));

        config.setRequireWebhookSecret(true);
        config.save();
        HtmlPage enforcedPage = j.createWebClient().goTo("manage/configure");
        String enforcedText = enforcedPage.asNormalizedText();
        assertTrue(
                enforcedText.contains(
                        "Webhook authentication is enforced: deliveries without a matching Webhook Secret are rejected with HTTP 401."),
                enforcedText);
        assertFalse(enforcedText.contains("webhookGuidanceEnforced"));
    }

    @Test
    public void localeBundleOverridesSelectedKeysAndMissingKeysFallBackToEnglish(JenkinsRule j) throws Exception {
        HarborPluginGlobalConfiguration config = HarborPluginGlobalConfiguration.get();
        config.setServers(Collections.singletonList(
                new HarborServer("local", "https://harbor.example.com/api/v2.0", null, false, false)));
        config.save();

        installFrenchFixture(j);
        LocaleProvider previousProvider = LocaleProvider.getProvider();
        LocaleProvider.setProvider(new LocaleProvider() {
            @Override
            public Locale get() {
                return Locale.FRENCH;
            }
        });
        try {
            JenkinsRule.WebClient webClient = j.createWebClient();
            webClient.addRequestHeader("Accept-Language", "fr");
            HtmlPage page = webClient.goTo("manage/configure");
            String text = page.asNormalizedText();

            assertTrue(text.contains("Comportement d'attente par défaut"), text);
            assertTrue(text.contains("Délai d'attente par défaut"), text);
            // defaultPollInterval is intentionally omitted from config_fr.properties.
            assertTrue(text.contains("Default poll interval"), text);

            assertFalse(text.contains("defaultWaitingBehavior"));
            assertFalse(text.contains("defaultTimeout"));
            assertFalse(text.contains("defaultPollInterval"));
        } finally {
            LocaleProvider.setProvider(previousProvider);
        }
    }

    /**
     * Stapler only looks for locale bundles beside the Jelly view, so the partial French fixture in
     * src/test/resources has to be layered on explicitly to stay out of the released plugin.
     */
    private static void installFrenchFixture(JenkinsRule j) {
        WebApp.get(j.jenkins.getServletContext()).getFacet(JellyFacet.class).resourceBundleFactory =
                new ResourceBundleFactory() {
                    @Override
                    public ResourceBundle create(String baseName) {
                        return new ResourceBundle(baseName) {
                            @Override
                            protected Properties wrapUp(String locale, Properties props) {
                                if ("fr".equals(locale)
                                        && baseName.endsWith("/HarborPluginGlobalConfiguration/config")) {
                                    try (InputStream in = HarborPluginGlobalConfiguration.class.getResourceAsStream(
                                            "HarborPluginGlobalConfiguration/config_fr.properties")) {
                                        props.load(in);
                                    } catch (IOException e) {
                                        throw new UncheckedIOException(e);
                                    }
                                }
                                return props;
                            }
                        };
                    }
                };
    }
}
