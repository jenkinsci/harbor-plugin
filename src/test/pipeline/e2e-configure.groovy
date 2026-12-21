// Configuration applied to the ephemeral Jenkins instance used by
// .github/workflows/e2e.yaml. Values must stay in sync with
// src/test/pipeline/Jenkinsfile.groovy (credential id, server name).
//
// Runs inside Jenkins via POST /scriptText:
// - username/password credential `harbor_credentials`
// - global Harbor server record `Harbor Example` (skipTlsVerify: self-signed cert)
// - pipeline job `e2e` running the sample fixture from this repository
import com.cloudbees.plugins.credentials.CredentialsScope
import com.cloudbees.plugins.credentials.SystemCredentialsProvider
import com.cloudbees.plugins.credentials.domains.Domain
import com.cloudbees.plugins.credentials.impl.UsernamePasswordCredentialsImpl
import hudson.plugins.git.BranchSpec
import hudson.plugins.git.GitSCM
import io.jenkins.plugins.harbor.configuration.HarborPluginGlobalConfiguration
import io.jenkins.plugins.harbor.configuration.HarborServer
import jenkins.model.Jenkins
import org.jenkinsci.plugins.workflow.cps.CpsScmFlowDefinition
import org.jenkinsci.plugins.workflow.job.WorkflowJob

def repository = System.getenv('E2E_GIT_REPOSITORY') ?: 'https://github.com/jenkinsci/harbor-plugin.git'
def branch = System.getenv('E2E_BRANCH') ?: 'master'

SystemCredentialsProvider.getInstance().domainCredentialsMap.put(Domain.global(), [
        new UsernamePasswordCredentialsImpl(
                CredentialsScope.GLOBAL, 'harbor_credentials', null, 'admin', 'Harbor12345'),
])
SystemCredentialsProvider.getInstance().save()

def config = HarborPluginGlobalConfiguration.get()
config.setServers([new HarborServer('Harbor Example', 'https://harbor.example.com', null, true, false)])
config.save()

def job = Jenkins.get().createProject(WorkflowJob, 'e2e')
def scm = new GitSCM(repository)
scm.branches = [new BranchSpec(branch)]
job.setDefinition(new CpsScmFlowDefinition(scm, 'src/test/pipeline/Jenkinsfile.groovy'))
job.save()
