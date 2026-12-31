# Local development and E2E environment.
#
# GNU Make 3.81 (the macOS default) expands $ and {{...}} inconsistently, so
# shell logic that needs Go templates or many $ escapes lives in
# src/test/pipeline/local-e2e.sh. This file only schedules targets.
# Run `make help` for the full list.

SHELL := /bin/sh

HARBOR_VERSION ?= v2.15.5
HARBOR_HOST := harbor.example.com
HARBOR_HOME ?= $(HOME)/harbor
# Harbor's nginx publishes 443/80 on the host, so the browser/UI can use
# localhost; harbor.example.com stays as the registry hostname baked into the
# pushed image references and TLS certificate.
HARBOR_LOCAL_URL ?= https://localhost
HARBOR_URL := https://$(HARBOR_HOST):8443/api/v2.0
HARBOR_PROJECT ?= beijing
HARBOR_ADMIN_PASSWORD ?= Harbor12345
E2E_WEBHOOK_SECRET ?= e2e-webhook-secret

E2E_NETWORK ?= harbor-e2e
JENKINS_NAME := jenkins-e2e
JENKINS_IMAGE := harbor-e2e-jenkins
JENKINS_URL ?= http://localhost:8080
# Disposable: wiped on every jenkins-start. Must live under a host path shared
# with the Docker VM (this repo's target/), not $TMPDIR (/var/folders on macOS
# is not mounted into colima, so Docker would silently create it inside the VM).
JENKINS_HOME_DIR ?= $(CURDIR)/target/e2e-jenkins-home

FIXTURES := src/test/pipeline
LOCAL_E2E := src/test/pipeline/local-e2e.sh
# v2.16+ publishes architecture-specific offline installers
# (harbor-offline-installer-vX.Y.Z-amd64.tgz); the exact asset name is resolved
# from the GitHub release at download time (see harbor-install below).
HARBOR_TGZ := $(HARBOR_HOME)/harbor-offline-installer-$(HARBOR_VERSION).tgz
HARBOR_RELEASE_URL := https://github.com/goharbor/harbor/releases/download/$(HARBOR_VERSION)/harbor-offline-installer-$(HARBOR_VERSION).tgz

export HARBOR_VERSION HARBOR_HOME HARBOR_LOCAL_URL HARBOR_HOST HARBOR_URL HARBOR_PROJECT HARBOR_ADMIN_PASSWORD
export E2E_WEBHOOK_SECRET E2E_NETWORK JENKINS_NAME JENKINS_URL

.PHONY: help
help: ## List available targets
	@grep -E '^[a-zA-Z0-9_-]+:.*## ' $(MAKEFILE_LIST) | \
	  awk 'BEGIN {FS = ":.*## "}; {printf "  %-18s %s\n", $$1, $$2}'

# ---------- plugin ----------

# The Jenkins 2.580 baseline requires JDK 21+ (Maven Enforcer fails fast); surface the
# requirement at the make entry point instead of inside Maven's stack trace.
.PHONY: require-jdk21
require-jdk21:
	@java -version 2>&1 | grep -qE '"(2[1-9]|[3-9][0-9])' || { \
	  echo "JDK 21+ is required to build (Jenkins 2.580 baseline). Set JAVA_HOME, e.g.:"; \
	  echo "  export JAVA_HOME=$$(/usr/libexec/java_home -v 21)  # macOS"; \
	  exit 1; }

.PHONY: build
build: require-jdk21 ## Build the plugin HPI (skips tests)
	mvn -B -ntp package -DskipTests

.PHONY: test
test: require-jdk21 ## Run unit + JenkinsRule tests
	mvn -B -ntp test

.PHONY: verify
verify: require-jdk21 ## Full verification (tests, Spotless, SpotBugs)
	mvn -B -ntp clean verify

# ---------- local Harbor ----------

.PHONY: harbor-cert
harbor-cert: ## Generate the self-signed Harbor certificate if missing
	@mkdir -p "$(HARBOR_HOME)"
	@if [ ! -f "$(HARBOR_HOME)/harbor.crt" ] || [ ! -f "$(HARBOR_HOME)/harbor.key" ]; then \
	  echo "Generating self-signed certificate for $(HARBOR_HOST) ..."; \
	  cd "$(HARBOR_HOME)" && openssl req -x509 -newkey rsa:2048 -nodes -days 365 \
	    -keyout harbor.key -out harbor.crt -subj "/CN=$(HARBOR_HOST)" \
	    -addext "subjectAltName=DNS:$(HARBOR_HOST)"; \
	fi

.PHONY: harbor-trust-ca
harbor-trust-ca: harbor-cert ## Ensure the Colima Docker daemon trusts the Harbor certificate
	@HARBOR_CA_FILE="$(HARBOR_HOME)/harbor.crt" $(LOCAL_E2E) trust-ca
	@if docker inspect harbor-core >/dev/null 2>&1; then \
	  $(MAKE) --no-print-directory harbor-start; \
	fi

.PHONY: harbor-wait
harbor-wait: ## Wait for the local Harbor API to report healthy
	@printf 'Waiting for Harbor at %s ... ' "$(HARBOR_LOCAL_URL)"
	@i=0; while [ $$i -lt 60 ]; do \
	  if curl -skf "$(HARBOR_LOCAL_URL)/api/v2.0/health" 2>/dev/null | grep -q '"status":"healthy"'; then \
	    printf 'ready\n'; exit 0; \
	  fi; \
	  sleep 2; \
	  i=$$((i + 1)); \
	done; \
	printf 'timed out\n'; exit 1

.PHONY: harbor-install
harbor-install: ## Download, install, and start pinned Harbor (idempotent; preserves cert/data)
	@mkdir -p "$(HARBOR_HOME)"
	@if [ ! -f "$(HARBOR_TGZ)" ]; then \
	  url=$$(curl -fsSL "https://api.github.com/repos/goharbor/harbor/releases/tags/$(HARBOR_VERSION)" \
	    | jq -r '[.assets[].browser_download_url | select(test("/harbor-offline-installer-.*\\.tgz$$")) | select((test("arm64")) | not)][0] // empty'); \
	  [ -n "$$url" ] || url="$(HARBOR_RELEASE_URL)"; \
	  echo "Downloading $$url"; \
	  curl -fsSL -o "$(HARBOR_TGZ).part" "$$url" && \
	    mv "$(HARBOR_TGZ).part" "$(HARBOR_TGZ)"; \
	fi
	@if [ ! -f "$(HARBOR_HOME)/harbor.yml.tmpl" ] || \
	    ! grep -q "goharbor/harbor-core:$(HARBOR_VERSION)" "$(HARBOR_HOME)/docker-compose.yml" 2>/dev/null; then \
	  echo "Extracting Harbor $(HARBOR_VERSION) offline installer ..."; \
	  tar xzf "$(HARBOR_TGZ)" -C "$(HARBOR_HOME)"; \
	fi
	@test -f "$(HARBOR_HOME)/harbor.yml.tmpl" || { echo "extraction failed"; exit 1; }
	@$(MAKE) --no-print-directory harbor-trust-ca
	@if [ ! -f "$(HARBOR_HOME)/harbor.yml" ] || \
	    ! grep -q "goharbor/harbor-core:$(HARBOR_VERSION)" "$(HARBOR_HOME)/docker-compose.yml" 2>/dev/null; then \
	  sed -e "s|^hostname:.*|hostname: $(HARBOR_HOST)|" \
	    -e 's|^\([[:space:]]*\)certificate:.*|\1certificate: $(HARBOR_HOME)/harbor.crt|' \
	    -e 's|^\([[:space:]]*\)private_key:.*|\1private_key: $(HARBOR_HOME)/harbor.key|' \
	    -e 's|^\([[:space:]]*\)allow_private_network_access:.*|\1allow_private_network_access: true|' \
	    "$(HARBOR_HOME)/harbor.yml.tmpl" > "$(HARBOR_HOME)/harbor.yml"; \
	fi
	@if [ -f "$(HARBOR_HOME)/docker-compose.yml" ] && \
	    grep -q "goharbor/harbor-core:$(HARBOR_VERSION)" "$(HARBOR_HOME)/docker-compose.yml"; then \
	  echo "Harbor $(HARBOR_VERSION) already installed; ensuring it is running ..."; \
	  $(MAKE) --no-print-directory harbor-start; \
	else \
	  echo "Installing Harbor $(HARBOR_VERSION) ..."; \
	  cd "$(HARBOR_HOME)" && ./install.sh --with-trivy; \
	  $(MAKE) --no-print-directory harbor-wait; \
	fi
	@echo "Harbor ready: $(HARBOR_URL)"

# The Harbor compose project may live on the host ($(HARBOR_HOME)) or inside the
# Docker VM (e.g. colima, where install.sh ran as root under /root/harbor).
# When the host directory has no readable compose file but a "harbor" compose
# project exists (running containers, or files inside the VM), drive it from
# wherever the compose file actually lives instead of failing with "no
# configuration file provided". HARBOR_COMPOSE_FILE may be overridden to point
# at a compose file in another location.
HARBOR_COMPOSE_FILE ?= $(HARBOR_HOME)/docker-compose.yml
ifeq ($(shell test -r $(HARBOR_COMPOSE_FILE) && echo yes),yes)
HARBOR_COMPOSE := docker compose -f $(HARBOR_COMPOSE_FILE) --project-directory $(dir $(HARBOR_COMPOSE_FILE))
else
# Prefer the path recorded on a running container; otherwise probe well-known
# locations inside the VM (colima root user keeps the installer under /root/harbor).
HARBOR_VM_COMPOSE_FILE := $(shell docker inspect harbor-core --format '{{index .Config.Labels "com.docker.compose.project.config_files"}}' 2>/dev/null)
ifeq ($(HARBOR_VM_COMPOSE_FILE),)
HARBOR_VM_COMPOSE_FILE := $(shell colima ssh -- sudo test -r /root/harbor/docker-compose.yml 2>/dev/null && echo /root/harbor/docker-compose.yml)
endif
ifneq ($(HARBOR_VM_COMPOSE_FILE),)
HARBOR_COMPOSE := colima ssh -- sudo docker compose -f $(HARBOR_VM_COMPOSE_FILE) --project-directory $(dir $(HARBOR_VM_COMPOSE_FILE))
else
HARBOR_COMPOSE := docker compose -f $(HARBOR_COMPOSE_FILE) --project-directory $(dir $(HARBOR_COMPOSE_FILE))
endif
endif

.PHONY: harbor-start
harbor-start: ## Start the local Harbor stack and wait until it is healthy
	$(HARBOR_COMPOSE) up -d
	@$(MAKE) --no-print-directory harbor-wait

.PHONY: harbor-stop
harbor-stop: ## Stop the local Harbor stack (keeps volumes)
	$(HARBOR_COMPOSE) stop

.PHONY: harbor-destroy
harbor-destroy: ## Stop Harbor and remove its volumes (projects and credentials)
	$(HARBOR_COMPOSE) down -v --remove-orphans

.PHONY: harbor-logs
harbor-logs: ## Tail Harbor core and jobservice logs
	@docker logs -f --tail 100 harbor-core

# ---------- e2e Jenkins ----------

.PHONY: jenkins-build
jenkins-build: build ## Rebuild the e2e Jenkins image from the freshly built HPI
	@mkdir -p target/e2e && cp target/harbor.hpi target/e2e/
	docker build -t $(JENKINS_IMAGE) -f $(FIXTURES)/jenkins.Dockerfile target/e2e

.PHONY: jenkins-start
jenkins-start: ## Create and start the e2e Jenkins container (fresh, empty JENKINS_HOME)
	@docker image inspect $(JENKINS_IMAGE) >/dev/null 2>&1 || { \
	  echo "Missing Docker image $(JENKINS_IMAGE); run 'make e2e-up' (or 'make jenkins-build') first"; exit 1; \
	}
	@docker rm -f $(JENKINS_NAME) >/dev/null 2>&1 || true
	@rm -rf "$(JENKINS_HOME_DIR)"
	@mkdir -p "$(JENKINS_HOME_DIR)"
	docker run -d --name $(JENKINS_NAME) -u root -p 8080:8080 \
	  --network $(E2E_NETWORK) \
	  --network-alias jenkins-e2e \
	  --add-host "$(HARBOR_HOST):host-gateway" \
	  -e E2E_FIXTURE_PATH=/var/jenkins_home/e2e-fixture/Jenkinsfile.groovy \
	  -e E2E_SUCCESS_FIXTURE_PATH=/var/jenkins_home/e2e-fixture/Jenkinsfile.success.groovy \
	  -e E2E_WEBHOOK_SECRET=$(E2E_WEBHOOK_SECRET) \
	  -v /var/run/docker.sock:/var/run/docker.sock \
	  -v "$(JENKINS_HOME_DIR)":/var/jenkins_home \
	  -v "$(CURDIR)/$(FIXTURES)":/var/jenkins_home/e2e-fixture:ro \
	  $(JENKINS_IMAGE)
	@echo "Waiting for Jenkins at $(JENKINS_URL) ..."
	@for i in 1 2 3 4 5 6 7 8 9 10 11 12; do \
	  curl -sf $(JENKINS_URL)/login >/dev/null 2>&1 && break; \
	  sleep 5; \
	done
	@curl -sf $(JENKINS_URL)/login >/dev/null || { \
	  echo "Jenkins did not start"; docker logs $(JENKINS_NAME); exit 1; }
	@echo "JENKINS_HOME: $(JENKINS_HOME_DIR)"

.PHONY: jenkins-stop
jenkins-stop: ## Remove the e2e Jenkins container (JENKINS_HOME is kept)
	@docker rm -f $(JENKINS_NAME) >/dev/null 2>&1 || true

.PHONY: jenkins-logs
jenkins-logs: ## Tail e2e Jenkins logs
	@docker logs -f --tail 200 $(JENKINS_NAME)

.PHONY: jenkins-reset
jenkins-reset: ## Wipe the e2e JENKINS_HOME and recreate the container
	@$(MAKE) jenkins-stop
	@rm -rf "$(JENKINS_HOME_DIR)"
	@$(MAKE) jenkins-start

# ---------- wiring and sample pipelines ----------

.PHONY: network
network: ## Create the user-defined bridge network used for DNS aliases
	@$(LOCAL_E2E) network

.PHONY: wire
wire: ## Attach Harbor nginx to the e2e network and Jenkins to the Harbor network
	@$(MAKE) network
	@$(LOCAL_E2E) wire

.PHONY: e2e-configure
e2e-configure: ## Configure credentials, Harbor server, and pipeline jobs
	@$(LOCAL_E2E) configure

.PHONY: e2e-up
e2e-up: ## One-command idempotent local E2E bootstrap (image, Harbor/CA, Jenkins, wiring)
	@$(MAKE) --no-print-directory jenkins-build
	@$(MAKE) --no-print-directory e2e-setup

.PHONY: e2e-setup
e2e-setup: ## Full local setup: Harbor, network, Jenkins, wiring, Harbor project/webhook, jobs
	@$(MAKE) --no-print-directory harbor-install
	@$(MAKE) --no-print-directory network
	@$(MAKE) --no-print-directory jenkins-start
	@$(MAKE) --no-print-directory wire
	@echo "Configuring Harbor project, webhook, and Jenkins jobs ..."
	@$(LOCAL_E2E) setup >/dev/null
	@$(LOCAL_E2E) configure >/dev/null
	@JENKINS_PASS=$$(docker exec $(JENKINS_NAME) cat /var/jenkins_home/secrets/initialAdminPassword); \
	  printf '\n'; \
	  printf 'Harbor\n'; \
	  printf '  URL      : %s\n' "$(HARBOR_LOCAL_URL)"; \
	  printf '  Username : admin\n'; \
	  printf '  Password : %s\n' "$(HARBOR_ADMIN_PASSWORD)"; \
	  printf '  Project  : %s (auto_scan on, webhook -> Jenkins)\n' "$(HARBOR_PROJECT)"; \
	  printf '\nJenkins\n'; \
	  printf '  URL      : %s\n' "$(JENKINS_URL)"; \
	  printf '  Username : admin\n'; \
	  printf '  Password : %s\n' "$$JENKINS_PASS"; \
	  printf '  Home     : %s\n' "$(JENKINS_HOME_DIR)"

.PHONY: e2e-run
e2e-run: ## Trigger the failure-path and success-path sample pipelines
	@$(LOCAL_E2E) trigger

.PHONY: e2e-status
e2e-status: ## Show the last build result of both sample jobs
	@$(LOCAL_E2E) status

.PHONY: e2e-down
e2e-down: ## Stop the local E2E environment (Harbor and Jenkins runtime; keeps data/images)
	@-$(MAKE) jenkins-stop
	@-docker network disconnect $(E2E_NETWORK) nginx >/dev/null 2>&1 || true
	@-docker network rm $(E2E_NETWORK) >/dev/null 2>&1 || true
	@-$(MAKE) harbor-stop

.PHONY: e2e-reset
e2e-reset: ## Stop and remove Harbor and the e2e Jenkins state (keeps the installer)
	@-$(MAKE) harbor-destroy
	@-$(MAKE) jenkins-stop
	@-rm -rf "$(JENKINS_HOME_DIR)"
	@echo "Run 'make e2e-up' to rebuild the environment."

.PHONY: clean-env
clean-env: ## Remove e2e containers, images, and the e2e network (keeps all data)
	@-$(MAKE) jenkins-stop
	@-docker network disconnect $(E2E_NETWORK) nginx >/dev/null 2>&1 || true
	@-docker network rm $(E2E_NETWORK) >/dev/null 2>&1 || true
	@-docker rmi $(JENKINS_IMAGE) >/dev/null 2>&1 || true

.PHONY: clean
clean: ## Remove Maven build output (target/)
	mvn -B -ntp clean

.PHONY: distclean
distclean: clean-env clean harbor-destroy ## Full reset: containers, images, network, Harbor volumes, and build output
	@-rm -rf "$(JENKINS_HOME_DIR)"
	@echo "Kept the downloaded Harbor installer under $(HARBOR_HOME); run 'make e2e-up' afterwards to rebuild the environment."