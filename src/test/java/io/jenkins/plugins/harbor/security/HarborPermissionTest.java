package io.jenkins.plugins.harbor.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import hudson.security.ACL;
import hudson.security.ACLContext;
import hudson.security.AccessDeniedException3;
import hudson.security.PermissionGroup;
import hudson.util.ListBoxModel;
import io.jenkins.plugins.harbor.configuration.HarborPluginGlobalConfiguration;
import io.jenkins.plugins.harbor.configuration.HarborServer;
import jenkins.model.Jenkins;
import net.sf.json.JSONObject;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.MockAuthorizationStrategy;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;

@WithJenkins
public class HarborPermissionTest {

    @Test
    public void configurePermissionIsRegisteredAndImpliedByAdminister(JenkinsRule j) {
        assertTrue(PermissionGroup.getAll().contains(HarborPermissions.GROUP));
        assertEquals("ExtendHarborConfiguration", HarborPermissions.CONFIGURE.name);
        assertEquals(Jenkins.ADMINISTER, HarborPermissions.CONFIGURE.impliedBy);
    }

    @Test
    public void formFillEndpointsRequireTheConfigurePermission(JenkinsRule j) {
        j.jenkins.setAuthorizationStrategy(new MockAuthorizationStrategy()
                .grant(HarborPermissions.CONFIGURE)
                .everywhere()
                .to("harbor-admin"));

        // A user without the grant is denied.
        try (ACLContext ctx = ACL.as2(authentication("someone-else"))) {
            assertTrue(HarborPluginGlobalConfiguration.get()
                    .doFillSeverityItems(null)
                    .isEmpty());
            assertTrue(j.jenkins
                    .getDescriptorByType(HarborServer.DescriptorImpl.class)
                    .doFillAbortPipelineChoiceItems()
                    .isEmpty());
        }

        // The granted user sees the severity choices.
        try (ACLContext ctx = ACL.as2(authentication("harbor-admin"))) {
            ListBoxModel items = HarborPluginGlobalConfiguration.get().doFillSeverityItems(null);
            assertEquals(5, items.size());
            assertEquals(
                    3,
                    j.jenkins
                            .getDescriptorByType(HarborServer.DescriptorImpl.class)
                            .doFillAbortPipelineChoiceItems()
                            .size());
        }
    }

    @Test
    public void administratorsAlwaysPassTheCheck(JenkinsRule j) {
        j.jenkins.setAuthorizationStrategy(new MockAuthorizationStrategy()
                .grant(Jenkins.ADMINISTER)
                .everywhere()
                .to("admin"));
        try (ACLContext ctx = ACL.as2(authentication("admin"))) {
            assertTrue(HarborPermissions.canConfigure());
            assertEquals(
                    5,
                    HarborPluginGlobalConfiguration.get()
                            .doFillSeverityItems(null)
                            .size());
        }
    }

    @Test
    public void configureRejectsContextsWithoutThePermission(JenkinsRule j) {
        j.jenkins.setAuthorizationStrategy(new MockAuthorizationStrategy());
        try (ACLContext ctx = ACL.as2(authentication("nobody"))) {
            assertThrows(
                    AccessDeniedException3.class,
                    () -> HarborPluginGlobalConfiguration.get()
                            .configure((org.kohsuke.stapler.StaplerRequest) null, new JSONObject()));
        }
    }

    private static Authentication authentication(String username) {
        return new UsernamePasswordAuthenticationToken(username, "n/a");
    }
}
