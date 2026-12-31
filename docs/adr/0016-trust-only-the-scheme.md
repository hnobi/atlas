# 0016. Trust the proxy for the scheme only

Status: accepted

## Context

Hosting platforms end HTTPS in front of Atlas and say so in the header `X-Forwarded-Proto`. Without it Atlas would build the sign-in return address with `http://`, and the provider would refuse it. The same family of headers can also name a host and a port. A platform does not always remove what a visitor wrote there, and the return address of sign-in is built from host and port.

## Decision

`ATLAS_ENVIRONMENT` names where Atlas runs. In `local`, all forwarded headers are ignored, because nobody stands in front of it. Elsewhere Atlas takes the scheme from `X-Forwarded-Proto`, only from a private network address, and ignores the forwarded host and port. The host comes from the `Host` header, by which the platform chose the service.

## Consequences

- One image works at any address, also at the separate address of a release that is tested before it takes over.
- The public port must be 443.
- A proxy that replaces the `Host` header does not work.
- A hosted Atlas must only be reachable through its proxy.

## Alternatives considered

- **A setting with the public address.** Independent of all headers, but every address needs its own configuration, and a release could not be tested at another one.
- **The framework's default.** Accepts the forwarded host and port too.

## Reconsider when

A firm puts its own proxy in front that changes the `Host` header.
