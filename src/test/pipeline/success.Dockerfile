# Minimal image with no OS packages for the below-threshold E2E success path.
# `scratch` keeps the image free of distribution packages so the scan result is
# deterministic over time (no newly disclosed base-image CVEs can flip it).
FROM scratch

COPY success-build-info.txt /build-info.txt
