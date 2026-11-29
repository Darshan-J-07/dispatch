# Dispatch release readiness

Verified application source revision `61cda2907cc9301270c2a8e5d27f407cafb9216a`, dated 29 November 2026. The [pre-release audit](../PRE_RELEASE_AUDIT.md) and [project report](../PROJECT_REPORT.md) preserve the earlier test and benchmark evidence.

## Spring upgrade and dependency scans

Spring Boot 4.1.3 resolves Spring Framework and Spring MVC 7.0.11. Spring identifies Framework 7.0.9 as the first open-source fix for CVE-2026-47890 and CVE-2026-47884. The corresponding 6.2.20 fixes require enterprise support. Dispatch uses Springdoc 3.2.1, the Boot 4 MVC and Flyway starters, and Jackson 3 with Jackson 2-compatible defaults. Testcontainers uses the 2.x modules. The API, scheduler and worker roles retain their existing architecture. [Spring SSE advisory](https://spring.io/security/cve-2026-47890/) · [Spring XSLT advisory](https://spring.io/security/cve-2026-47884/) · [Boot migration guide](https://github.com/spring-projects/spring-boot/wiki/Spring-Boot-4.0-Migration-Guide) · [Springdoc compatibility](https://springdoc.org/#what-is-the-compatibility-matrix-of-springdoc-openapi-with-spring-boot)

| Check | Result |
| --- | --- |
| Unfiltered OSV Scanner on the resolved Maven CycloneDX SBOM | Zero known issues across 144 packages |
| Unfiltered npm audit | Zero known vulnerabilities |
| Container image advisories | Pending a Docker-capable environment for built images |
| GitHub Actions | Backend, frontend and Docker Compose jobs passed on the first public revision |

The existing CI scan gates and thresholds remain in effect. The package scan results reflect advisory data available at verification time.

## Regression and evidence

- Java 21 and Maven passed 26 unit tests and 20 integration tests against native PostgreSQL 17.12 and Redis 8.2.10. The suite verified post-login session rotation, CSRF protection, authenticated OpenAPI routes, and idempotent replay of previously serialized data.
- Frontend lint, type-check, four Vitest tests and the Vite production build passed. All eight Playwright checks passed in Chromium against the compiled console, the upgraded API and two live workers.
- A job written by the Boot 3.5 build replayed through the upgraded API with its original job ID and millisecond-precision UTC timestamp. This used the original PostgreSQL row and a reordered equivalent request.
- Repository-relative Markdown links resolved, seven Mermaid diagrams parsed and eleven indexed screenshots were reviewed. The native console, authenticated OpenAPI JSON and Swagger UI returned HTTP 200. Compose parsed both the default and monitoring configurations. The Docker daemon was unavailable for image builds, the Testcontainers path and the Compose browser run.
- The nine historical benchmark files contain 16,600 successful jobs in total. The eight-worker run contains 10,000 unique successful job records at 65.62 jobs per second on one development host using a synthetic 20 ms workload. The throughput is from the original baseline. [Raw benchmark results](../benchmarks/README.md) · [Resume entry](RESUME.md)

## Publication status

The verified source was published at [Darshan-J-07/dispatch](https://github.com/Darshan-J-07/dispatch) on `main` at `633bb933b7758b6a5b7792c89887e5e37bbd3df5`. The original 15 commits retained their authorship and attribution. The hosted backend, frontend and Docker Compose jobs passed on that revision. [First public workflow run](https://github.com/Darshan-J-07/dispatch/actions/runs/46294916701)
