# ADR 009 — Use server-side sessions and CSRF tokens

## Decision

Authenticate with BCrypt, rotate the session on login, require CSRF on writes, and enforce coarse roles plus ownership. Bootstrap fixture users from environment settings.

## Consequences

The bundled API runs a single session-owning instance. Horizontal API deployment would need shared sessions or routing affinity.
