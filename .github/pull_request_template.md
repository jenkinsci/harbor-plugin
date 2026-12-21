## Summary

<!-- What user-visible behavior changed and why? Link the issue: Closes #... -->

## Verification

- [ ] `mvn clean verify`
- [ ] `mvn spotless:check`
- [ ] Added/updated tests at the lowest appropriate layer (unit / MockWebServer / JenkinsRule / contract fixture)
- [ ] Manual Harbor or Pipeline validation performed, if applicable: <!-- describe -->

## Documentation and UI

- [ ] Updated `README.md` for new/changed Pipeline arguments, server settings, requirements, or examples
- [ ] Updated Jelly `help-*.html` for changed or new fields
- [ ] Screenshots attached for Jenkins UI changes (if applicable)
- [ ] Updated `docs/` and/or `src/test/pipeline/` if behavior or fixtures changed

## Security checklist

- [ ] No credentials, webhook secrets, raw Harbor API bodies, or full webhook payloads added to logs, fixtures, or docs
- [ ] Webhook authentication/validation changes have tests (forged/malformed/oversized cases as relevant)
- [ ] TLS behavior remains opt-in for `skipTlsVerify`; default verification is not weakened
- [ ] Backward compatibility of Pipeline arguments, serialized configuration, and build actions preserved
