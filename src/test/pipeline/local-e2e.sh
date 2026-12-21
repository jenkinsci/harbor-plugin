#!/bin/sh
# Local e2e helpers invoked from the Makefile. Pure POSIX sh so the Go template
# syntax in `docker inspect -f` is not mangled by Make variable expansion.
set -eu

HARBOR_HOST=${HARBOR_HOST:-harbor.example.com}
# Harbor's nginx container listens on 8443 internally; the 443->8443 mapping
# only exists on the host. All Harbor API calls in this script run inside a
# container on ${E2E_NETWORK}, so they must use the container-internal port.
HARBOR_PORT=${HARBOR_PORT:-8443}
HARBOR_URL=${HARBOR_URL:-https://${HARBOR_HOST}:${HARBOR_PORT}/api/v2.0}
HARBOR_PROJECT=${HARBOR_PROJECT:-beijing}
HARBOR_ADMIN_PASSWORD=${HARBOR_ADMIN_PASSWORD:-Harbor12345}
E2E_WEBHOOK_SECRET=${E2E_WEBHOOK_SECRET:-e2e-webhook-secret}
E2E_NETWORK=${E2E_NETWORK:-harbor-e2e}
JENKINS_NAME=${JENKINS_NAME:-jenkins-e2e}
JENKINS_URL=${JENKINS_URL:-http://localhost:8080}

hcurl() {
    docker run --rm --network "${E2E_NETWORK}" curlimages/curl:latest "$@"
}

jenkins_pass() {
    docker exec "${JENKINS_NAME}" cat /var/jenkins_home/secrets/initialAdminPassword
}

jenkins_crumb() {
    pass=$(jenkins_pass)
    curl -s -u "admin:${pass}" -c /tmp/e2e-cookies \
        "${JENKINS_URL}/crumbIssuer/api/json" | jq -r .crumb
}

harbor_core_network() {
    # The first Docker network harbor-core is attached to (its compose project
    # network); Jenkins must join it so Harbor's webhook client can resolve the
    # Jenkins container alias.
    docker inspect -f \
        '{{range $k, $v := .NetworkSettings.Networks}}{{$k}} {{end}}' \
        harbor-core 2>/dev/null | awk '{print $1}'
}

case "${1:-}" in
network)
    docker network create "${E2E_NETWORK}" >/dev/null 2>&1 || true
    ;;
wire)
    docker network connect --alias "${HARBOR_HOST}" "${E2E_NETWORK}" nginx 2>/dev/null || true
    net=$(harbor_core_network || true)
    if [ -n "${net}" ]; then
        docker network connect --alias jenkins-e2e "${net}" "${JENKINS_NAME}" 2>/dev/null || true
    fi
    ;;
configure)
    pass=$(jenkins_pass)
    crumb=$(jenkins_crumb)
    # the sample pipelines build from dir("src/test/pipeline") inside the job
    # workspace; copy the mounted fixture there (no SCM checkout is configured)
    docker exec "${JENKINS_NAME}" sh -c \
        'for job in e2e e2e-success; do mkdir -p /var/jenkins_home/workspace/${job}/src/test/pipeline && cp -a /var/jenkins_home/e2e-fixture/. /var/jenkins_home/workspace/${job}/src/test/pipeline/; done'
    out=$(curl -fsS -u "admin:${pass}" -b /tmp/e2e-cookies \
        -H "Jenkins-Crumb: ${crumb}" \
        --data-urlencode "script@src/test/pipeline/e2e-configure.groovy" \
        "${JENKINS_URL}/scriptText")
    echo "${out}"
    grep -q E2E_CONFIGURE_OK <<<"${out}" || {
        echo "configuration failed" >&2
        exit 1
    }
    ;;
setup)
    pass="${HARBOR_ADMIN_PASSWORD}"
    # idempotent: tolerate resources left over from a previous local run
    code=$(hcurl -sk -o /dev/null -w '%{http_code}' -u "admin:${pass}" \
        "${HARBOR_URL}/projects/${HARBOR_PROJECT}")
    if [ "${code}" = "404" ]; then
        hcurl -sfk -u "admin:${pass}" -X POST "${HARBOR_URL}/projects" \
            -H 'Content-Type: application/json' \
            -d "{\"project_name\": \"${HARBOR_PROJECT}\", \"metadata\": {\"public\": \"true\", \"auto_scan\": \"true\"}}"
    fi
    code=$(hcurl -sk -o /dev/null -w '%{http_code}' -u "admin:${pass}" \
        "${HARBOR_URL}/projects/${HARBOR_PROJECT}/webhook/policies/jenkins-e2e")
    if [ "${code}" = "404" ]; then
        hcurl -sfk -u "admin:${pass}" \
            -X POST "${HARBOR_URL}/projects/${HARBOR_PROJECT}/webhook/policies" \
            -H 'Content-Type: application/json' \
            -d "{\"name\": \"jenkins-e2e\", \"enabled\": true, \"event_types\": [\"SCANNING_COMPLETED\"], \"targets\": [{\"name\": \"jenkins-e2e\", \"type\": \"http\", \"address\": \"http://jenkins-e2e:8080/harbor-webhook/?e2e=1\", \"payload_format\": \"Default\", \"auth_header\": \"Bearer ${E2E_WEBHOOK_SECRET}\"}]}"
    fi
    echo "Harbor project + webhook ready"
    ;;
status)
    pass=$(jenkins_pass)
    for job in e2e e2e-success; do
        result=$(curl -s -u "admin:${pass}" \
            "${JENKINS_URL}/job/${job}/lastBuild/api/json?tree=building,result" |
            jq -r 'if .building then "RUNNING" else (.result // "UNKNOWN") end' \
            2>/dev/null) || result="NO_BUILDS"
        echo "${job}: ${result:-NO_BUILDS}"
    done
    ;;
trigger)
    pass=$(jenkins_pass)
    crumb=$(jenkins_crumb)
    for job in e2e e2e-success; do
        curl -sf -u "admin:${pass}" -b /tmp/e2e-cookies \
            -H "Jenkins-Crumb: ${crumb}" \
            -X POST "${JENKINS_URL}/job/${job}/build" >/dev/null
        echo "${job}: triggered"
    done
    ;;
*)
    echo "usage: $0 {network|wire|configure|setup|status}" >&2
    exit 2
    ;;
esac