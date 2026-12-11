## Summary

<!-- What does this change and why? Link the issue. -->

## Testing

<!-- How was it verified? New or updated tests? -->

## Checklist

- [ ] `./gradlew ciCheck` passes locally (and `cargo test --locked` if `native/` changed)
- [ ] Tests added or updated; security fixes include a test reproducing the rejected scenario
- [ ] No secrets, keystores, `local.properties` or signing material included
- [ ] No new dependency, permission or network destination (or it is justified here and in an ADR)
- [ ] No logging, telemetry or secrets in UI state
- [ ] Documentation and `CHANGELOG.md` updated where relevant
- [ ] This is not an undisclosed security fix (those go through [SECURITY.md](../SECURITY.md))
