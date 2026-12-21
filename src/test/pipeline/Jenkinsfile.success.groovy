pipeline {
    agent any
    environment {
        harborRegistryUrl = 'harbor.example.com'
        harborCredentialId = 'harbor_credentials'
        repositoryName = 'beijing/scratch-test-success'
    }
    stages {
        stage('DOCKER_BUILD') {
            steps {
                dir("src/test/pipeline") {
                    script {
                        docker.build("${harborRegistryUrl}/${repositoryName}:${BUILD_NUMBER}", "-f success.Dockerfile .")
                    }
                }
            }
        }
        stage('DOCKER_PUSH') {
            steps {
                script {
                    docker.withRegistry("https://${harborRegistryUrl}", harborCredentialId) {
                        docker.image("${harborRegistryUrl}/${repositoryName}:${BUILD_NUMBER}").push()
                    }
                    waitForHarborWebHook server: 'Harbor Example', credentialsId: 'harbor_credentials', fullImageName: "${harborRegistryUrl}/${repositoryName}:${BUILD_NUMBER}", severity: 'High', abortPipeline: true
                    sh "docker rmi ${harborRegistryUrl}/${repositoryName}:${BUILD_NUMBER}"
                }
            }
        }
    }
}
