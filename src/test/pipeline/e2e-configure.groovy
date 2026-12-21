// Configuration applied to the ephemeral Jenkins instance used by
// .github/workflows/e2e.yaml. Values must stay in sync with
// src/test/pipeline/Jenkinsfile.groovy / Jenkinsfile.success.groovy
// (credential id, server name, webhook secret).
//
// Runs inside Jenkins via POST /scriptText:
// - username/password credential `harbor_credentials`
// - secret text credential `harbor_webhook_secret` used to verify webhooks
// - global Harbor server record `Harbor Example` (skipTlsVerify: self-signed cert,
//   webhookSecretId: harbor_webhook_secret)
// - pipeline jobs `e2e` (threshold failure path) and `e2e-success` (below-threshold
//   success path) running the sample fixtures copied into the container
import com.cloudbees.plugins.credentials.CredentialsScope
import com.cloudbees.plugins.credentials.SystemCredentialsProvider
import com.cloudbees.plugins.credentials.domains.Domain
import com.cloudbees.plugins.credentials.impl.UsernamePasswordCredentialsImpl
import hudson.ExtensionList
import hudson.util.Secret
import io.jenkins.plugins.harbor.client.models.Severity
import io.jenkins.plugins.harbor.configuration.HarborPluginGlobalConfiguration
import io.jenkins.plugins.harbor.configuration.HarborServer
import jenkins.model.Jenkins
import org.jenkinsci.plugins.plaincredentials.impl.StringCredentialsImpl
import org.jenkinsci.plugins.scriptsecurity.scripts.Language
import org.jenkinsci.plugins.scriptsecurity.scripts.ScriptApproval
import org.jenkinsci.plugins.workflow.cps.CpsFlowDefinition
import org.jenkinsci.plugins.workflow.job.WorkflowJob

def fixturePath = System.getenv('E2E_FIXTURE_PATH') ?: '/var/jenkins_home/e2e-fixture/Jenkinsfile.groovy'
def successFixturePath = System.getenv('E2E_SUCCESS_FIXTURE_PATH') ?: '/var/jenkins_home/e2e-fixture/Jenkinsfile.success.groovy'
def webhookSecret = System.getenv('E2E_WEBHOOK_SECRET') ?: 'e2e-webhook-secret'

SystemCredentialsProvider.getInstance().domainCredentialsMap.put(Domain.global(), [
        new UsernamePasswordCredentialsImpl(
                CredentialsScope.GLOBAL, 'harbor_credentials', null, 'admin', 'Harbor12345'),
        new StringCredentialsImpl(
                CredentialsScope.GLOBAL, 'harbor_webhook_secret', null, Secret.fromString(webhookSecret)),
])
SystemCredentialsProvider.getInstance().save()

def server = new HarborServer(
        'Harbor Example', 'https://harbor.example.com/api/v2.0', 'harbor_webhook_secret', true, false)
server.setSeverity(Severity.High)
def config = HarborPluginGlobalConfiguration.get()
config.setSeverity(Severity.High)
config.setServers([server])
config.save()

def approval = ScriptApproval.get()
Language groovy = null
for (Language l : ExtensionList.lookup(Language.class)) {
    if (l.getName() == 'groovy') { groovy = l; break }
}

def configureJob = { String name, String fixtureFile ->
    def fixture = new File(fixtureFile).text
    def job = Jenkins.get().getItem(name)
    if (job == null) {
        job = Jenkins.get().createProject(WorkflowJob, name)
    }
    job.setDefinition(new CpsFlowDefinition(fixture, false))
    job.save()
    // The fixture is trusted test code. Pre-approve it so the pipeline runs in the
    // ephemeral e2e Jenkins without manual Groovy sandbox signature approval.
    approval.preapprove(fixture, groovy)
    println "fixture approved for ${name}: " + approval.isScriptApproved(fixture, groovy)
}

configureJob('e2e', fixturePath)
configureJob('e2e-success', successFixturePath)
approval.preapproveAll()
approval.save()
// Mark the first-run setup wizard complete so the local browser lands on the
// dashboard instead of the Unlock Jenkins page.
Jenkins.get().getSetupWizard().completeSetup()
println 'E2E_CONFIGURE_OK'
