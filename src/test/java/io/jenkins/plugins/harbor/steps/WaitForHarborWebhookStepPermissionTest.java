package io.jenkins.plugins.harbor.steps;

import static org.junit.jupiter.api.Assertions.assertEquals;

import hudson.model.FreeStyleProject;
import hudson.model.Item;
import hudson.security.ACL;
import hudson.security.ACLContext;
import hudson.util.FormValidation;
import jenkins.model.Jenkins;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.MockAuthorizationStrategy;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;

@WithJenkins
class WaitForHarborWebhookStepPermissionTest {

    @Test
    void itemConfigurerCanValidateAllFields(JenkinsRule j) throws Exception {
        FreeStyleProject project = j.createFreeStyleProject("test-project");

        j.jenkins.setAuthorizationStrategy(new MockAuthorizationStrategy()
                .grant(Item.CONFIGURE)
                .onItems(project)
                .to("item-configurer"));

        WaitForHarborWebhookStep.DescriptorImpl descriptor =
                new WaitForHarborWebhookStep.DescriptorImpl();

        try (ACLContext ctx = ACL.as2(authentication("item-configurer"))) {
            assertEquals(FormValidation.Kind.ERROR, descriptor.doCheckTimeout(project, "invalid").kind);
            assertEquals(FormValidation.Kind.ERROR, descriptor.doCheckPollInterval(project, "invalid").kind);
            assertEquals(FormValidation.Kind.ERROR, descriptor.doCheckImageDigest(project, "invalid").kind);
        }
    }

    @Test
    void userWithoutItemConfigurePermissionDoesNotSeeValidationErrors(JenkinsRule j)
            throws Exception {
        FreeStyleProject project = j.createFreeStyleProject("restricted-project");

        j.jenkins.setAuthorizationStrategy(new MockAuthorizationStrategy());

        WaitForHarborWebhookStep.DescriptorImpl descriptor =
                new WaitForHarborWebhookStep.DescriptorImpl();

        try (ACLContext ctx = ACL.as2(authentication("unauthorized"))) {
            assertEquals(FormValidation.Kind.OK, descriptor.doCheckTimeout(project, "invalid").kind);
            assertEquals(FormValidation.Kind.OK, descriptor.doCheckPollInterval(project, "invalid").kind);
            assertEquals(FormValidation.Kind.OK, descriptor.doCheckImageDigest(project, "invalid").kind);
        }
    }

    @Test
    void administratorCanValidateWithoutItemContext(JenkinsRule j) {
        j.jenkins.setAuthorizationStrategy(new MockAuthorizationStrategy()
                .grant(Jenkins.ADMINISTER)
                .everywhere()
                .to("admin"));

        WaitForHarborWebhookStep.DescriptorImpl descriptor =
                new WaitForHarborWebhookStep.DescriptorImpl();

        try (ACLContext ctx = ACL.as2(authentication("admin"))) {
            assertEquals(FormValidation.Kind.ERROR, descriptor.doCheckTimeout(null, "invalid").kind);
            assertEquals(FormValidation.Kind.ERROR, descriptor.doCheckPollInterval(null, "invalid").kind);
            assertEquals(FormValidation.Kind.ERROR, descriptor.doCheckImageDigest(null, "invalid").kind);
        }
    }

    @Test
    void nonAdministratorCannotValidateWithoutItemContext(JenkinsRule j) {
        j.jenkins.setAuthorizationStrategy(new MockAuthorizationStrategy());

        WaitForHarborWebhookStep.DescriptorImpl descriptor =
                new WaitForHarborWebhookStep.DescriptorImpl();

        try (ACLContext ctx = ACL.as2(authentication("unauthorized"))) {
            assertEquals(FormValidation.Kind.OK, descriptor.doCheckTimeout(null, "invalid").kind);
            assertEquals(FormValidation.Kind.OK, descriptor.doCheckPollInterval(null, "invalid").kind);
            assertEquals(FormValidation.Kind.OK, descriptor.doCheckImageDigest(null, "invalid").kind);
        }
    }

    private static Authentication authentication(String username) {
        return new UsernamePasswordAuthenticationToken(username, "n/a");
    }
}
