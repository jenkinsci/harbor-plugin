// Configuration applied to the ephemeral Jenkins instance used by
// .github/workflows/e2e.yaml. Values must stay in sync with
// src/test/pipeline/Jenkinsfile.groovy (credential id, server name).
//
// Runs inside Jenkins via POST /scriptText:
// - username/password credential `harbor_credentials`
// - global Harbor server record `Harbor Example` (skipTlsVerify: self-signed cert)
// - pipeline job `e2e` running the sample fixture copied into the container
//   (the workflow mounts src/test/pipeline/ into the Jenkins container so the
//   fixture and its Dockerfile under test are always the local ones, not
//   whatever happens to be on the remote branch)
import com.cloudbees.plugins.credentials.CredentialsScope
import com.cloudbees.plugins.credentials.SystemCredentialsProvider
import com.cloudbees.plugins.credentials.domains.Domain
import com.cloudbees.plugins.credentials.impl.UsernamePasswordCredentialsImpl
import hudson.ExtensionList
import io.jenkins.plugins.harbor.configuration.HarborPluginGlobalConfiguration
import io.jenkins.plugins.harbor.configuration.HarborServer
import jenkins.model.Jenkins
import org.jenkinsci.plugins.scriptsecurity.scripts.Language
import org.jenkinsci.plugins.scriptsecurity.scripts.ScriptApproval
import org.jenkinsci.plugins.workflow.cps.CpsFlowDefinition
import org.jenkinsci.plugins.workflow.job.WorkflowJob

def fixturePath = System.getenv('E2E_FIXTURE_PATH') ?: '/var/jenkins_home/e2e-fixture/Jenkinsfile.groovy'

SystemCredentialsProvider.getInstance().domainCredentialsMap.put(Domain.global(), [
        new UsernamePasswordCredentialsImpl(
                CredentialsScope.GLOBAL, 'harbor_credentials', null, 'admin', 'Harbor12345'),
])
SystemCredentialsProvider.getInstance().save()

def config = HarborPluginGlobalConfiguration.get()
config.setServers([new HarborServer('Harbor Example', 'https://harbor.example.com/api/v2.0', null, true, false)])
config.save()

def fixture = new File(fixturePath).text
def job = Jenkins.get().getItem('e2e')
if (job == null) {
    job = Jenkins.get().createProject(WorkflowJob, 'e2e')
}
job.setDefinition(new CpsFlowDefinition(fixture, false))
job.save()

// The fixture is trusted test code. Pre-approve it so the pipeline runs in the
// ephemeral e2e Jenkins without manual Groovy sandbox signature approval.
def approval = ScriptApproval.get()
Language groovy = null
for (Language l : ExtensionList.lookup(Language.class)) {
    if (l.getName() == 'groovy') { groovy = l; break }
}
approval.preapprove(fixture, groovy)
approval.preapproveAll()
approval.save()
println "fixture approved: " + approval.isScriptApproved(fixture, groovy)
