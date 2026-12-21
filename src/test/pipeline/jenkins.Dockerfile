# Jenkins image for the E2E workflow (.github/workflows/e2e.yaml).
# Runs the plugin under test plus the pipeline plugins the sample
# src/test/pipeline/Jenkinsfile.groovy needs (docker.build / docker.withRegistry,
# pipeline-from-SCM). Built by the workflow; not published anywhere.
FROM jenkins/jenkins:lts-jdk17

USER root
# docker CLI so pipeline `docker` steps can talk to the host daemon via the mounted socket
COPY --from=docker:cli /usr/local/bin/docker /usr/local/bin/docker
USER jenkins
# docker-workflow: pipeline `docker` steps and declarative pipeline;
# git, handy-uri-templates-2-api, okhttp-api: runtime plugin dependencies of the harbor plugin under test
RUN jenkins-plugin-cli --plugins docker-workflow git handy-uri-templates-2-api okhttp-api
COPY harbor.hpi /usr/share/jenkins/ref/plugins/harbor.hpi
