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
    docker network disconnect "${E2E_NETWORK}" nginx >/dev/null 2>&1 || true
    docker network connect --alias "${HARBOR_HOST}" "${E2E_NETWORK}" nginx
    net=$(harbor_core_network || true)
    if [ -n "${net}" ]; then
        docker network disconnect "${net}" "${JENKINS_NAME}" >/dev/null 2>&1 || true
        docker network connect --alias jenkins-e2e "${net}" "${JENKINS_NAME}"
    fi
    ;;
trust-ca)
    cert_file=${HARBOR_CA_FILE:-${HARBOR_HOME:-$HOME/harbor}/harbor.crt}
    if [ ! -r "${cert_file}" ]; then
        echo "Harbor CA certificate not found: ${cert_file}" >&2
        exit 1
    fi
    context=$(docker context show 2>/dev/null || true)
    if [ "${context}" != "colima" ]; then
        echo "Automatic Harbor CA trust is only implemented for the colima Docker context (current: ${context:-unknown})" >&2
        exit 1
    fi
    certs_dir="/etc/docker/certs.d/${HARBOR_HOST}"
    target="${certs_dir}/ca.crt"
    system_target="/usr/local/share/ca-certificates/harbor.crt"
    desired=$(cat "${cert_file}")
    changed=false
    current=$(colima ssh -- sudo cat "${target}" 2>/dev/null || true)
    if [ "${current}" != "${desired}" ]; then
        colima ssh -- sudo sh -c "mkdir -p '${certs_dir}' && cat > '${target}'" < "${cert_file}"
        changed=true
    fi
    current=$(colima ssh -- sudo cat "${system_target}" 2>/dev/null || true)
    if [ "${current}" != "${desired}" ]; then
        colima ssh -- sudo sh -c "mkdir -p /usr/local/share/ca-certificates && cat > '${system_target}'" \
            < "${cert_file}"
        colima ssh -- sudo update-ca-certificates >/dev/null
        changed=true
    fi
    if [ "${changed}" = false ]; then
        echo "Harbor CA certificate already trusted by Colima Docker daemon."
        exit 0
    fi
    echo "Updated Colima Docker CA trust for ${HARBOR_HOST}; restarting Docker daemon ..."
    colima ssh -- sudo systemctl restart docker
    i=0
    while [ "${i}" -lt 60 ]; do
        if docker info >/dev/null 2>&1; then
            echo "Colima Docker daemon is ready."
            exit 0
        fi
        sleep 2
        i=$((i + 1))
    done
    echo "Colima Docker daemon did not become ready after restart" >&2
    exit 1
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
    printf '%s\n' "${out}" | grep -q E2E_CONFIGURE_OK || {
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
    # Harbor addresses webhook policies by numeric id; list the project's
    # policies and match by name instead of GET .../policies/{name}.
    existing=$(hcurl -sfk -u "admin:${pass}" \
        "${HARBOR_URL}/projects/${HARBOR_PROJECT}/webhook/policies?page_size=100") || existing=""
    if ! printf '%s' "${existing}" | grep -q '"name":"jenkins-e2e"'; then
        hcurl -sfk -u "admin:${pass}" \
            -X POST "${HARBOR_URL}/projects/${HARBOR_PROJECT}/webhook/policies" \
            -H 'Content-Type: application/json' \
            -d "{\"name\": \"jenkins-e2e\", \"enabled\": true, \"event_types\": [\"SCANNING_COMPLETED\", \"SCANNING_FAILED\", \"SCANNING_STOPPED\"], \"targets\": [{\"name\": \"jenkins-e2e\", \"type\": \"http\", \"address\": \"http://jenkins-e2e:8080/harbor-webhook/?e2e=1\", \"payload_format\": \"Default\", \"auth_header\": \"Bearer ${E2E_WEBHOOK_SECRET}\"}]}"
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
    echo "usage: $0 {network|wire|trust-ca|configure|setup|status|trigger}" >&2
    exit 2
    ;;
esac