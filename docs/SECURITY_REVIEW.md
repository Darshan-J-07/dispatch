# Dependency and security verification

The Windows verification used npm audit and OSV Scanner against the resolved Maven CycloneDX SBOM. The first scan found fixable advisories in Jackson, Netty, Commons Lang, Apache HttpComponents, Log4j API, Tomcat and the PostgreSQL JDBC driver. The project pins their tested fixes in the Spring Boot 3.5 dependency management properties. A clean Java 21 build and 34 backend checks passed at the initial baseline. [Current audit and scan results](../PRE_RELEASE_AUDIT.md)

The unfiltered OSV scan continued to flag two advisories on Spring Web MVC 6.2.19. The available open-source fixes are in Framework 7.0.9. Spring lists the 6.2.20 fixes as enterprise support only. The scanner findings map to CVE-2026-47890 / GHSA-j9f9-w8pj-32f8 and CVE-2026-47884 / GHSA-pc63-qcmh-9cmg. Dispatch streams constant invalidations through SseEmitter. Its application routes return explicit REST responses, with view rendering limited to the configured Swagger UI resources. The vendor advisories require SSE view fragments containing user-controlled data or an XSLT view with implicit catch-all resolution. Those feature conditions are outside Dispatch’s code paths. The advisory scan continues to report the package-level findings. [Spring SSE advisory](https://spring.io/security/cve-2026-47890/) · [Spring XSLT advisory](https://spring.io/security/cve-2026-47884/)

The final npm audit reported zero known npm advisories. The compatibility and advisory checks apply to the Maven and npm package graphs. Container image CVE scanning requires a Docker-capable environment.

## Application controls

- BCrypt password hashes, session rotation, an inactivity limit and an absolute session age.
- CSRF validation on mutations, session-bound tokens after login, a host-only pre-login cookie, exact-origin CORS, and loopback-only exposed services in the local setup.
- Per-account write limits, remote-address login limits, request size limits, fixed SQL parameters and stable error responses.
- Ownership checks, role enforcement and audit records for authenticated actions.
- Handler registry, bounded worker slots, validated workloads, and HTTP aliases configured by an operator.
- Authenticated live invalidations with four streams per session, 64 total connections, and session checks before sending. The only event payload is a constant.
- Job, worker, workflow and attempt IDs in operational logs. Payloads and passwords are omitted from application log fields.

The Compose setup uses one API session owner. For a hosted deployment, add a TLS reverse proxy, secrets management, network egress controls and shared or affinity-routed API sessions. Apply per-client login limits at a trusted gateway because the current reverse proxy can group users behind one source address.
