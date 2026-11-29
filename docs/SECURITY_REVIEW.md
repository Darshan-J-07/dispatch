# Dependency and security verification

The Spring Boot 4.1.3 release resolves Spring Web MVC 7.0.11. Spring published fixes for CVE-2026-47890 / GHSA-j9f9-w8pj-32f8 and CVE-2026-47884 / GHSA-pc63-qcmh-9cmg in open-source Framework 7.0.9. Spring also lists enterprise fixes in 6.2.20. The previous Boot 3.5 audit reported both findings on Spring MVC 6.2.19. [Spring SSE advisory](https://spring.io/security/cve-2026-47890/) · [Spring XSLT advisory](https://spring.io/security/cve-2026-47884/) · [Pre-release audit](../PRE_RELEASE_AUDIT.md)

The unfiltered OSV scan of the upgraded Maven CycloneDX SBOM returned zero known issues across 144 packages. The unfiltered npm audit returned zero known vulnerabilities. These checks cover the Maven and npm package graphs. Container image advisories and the Docker execution path still need verification. [Release readiness record](RELEASE_READINESS.md)

## Application controls

- BCrypt password hashes, session rotation, an inactivity limit and an absolute session age.
- CSRF validation on mutations, session-bound tokens after login, a host-only pre-login cookie, exact-origin CORS, and loopback-only exposed services in the local setup.
- Per-account write limits, remote-address login limits, request size limits, fixed SQL parameters and stable error responses.
- Ownership checks, role enforcement and audit records for authenticated actions.
- Handler registry, bounded worker slots, validated workloads, and HTTP aliases configured by an operator.
- Authenticated live invalidations with four streams per session, 64 total connections, and session checks before sending. The only event payload is a constant.
- Job, worker, workflow and attempt IDs in operational logs. Payloads and passwords are omitted from application log fields.

The Compose setup uses one API session owner. For a hosted deployment, add a TLS reverse proxy, secrets management, network egress controls and shared or affinity-routed API sessions. Apply per-client login limits at a trusted gateway because the current reverse proxy can group users behind one source address.
