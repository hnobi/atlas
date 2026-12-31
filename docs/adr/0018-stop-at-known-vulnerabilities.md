# 0018. Stop a build at a serious known vulnerability, and let exceptions end

Status: accepted

## Context

The image that would be deployed was never built or scanned by the checks. Its first scan reported 43 serious findings, all in system packages of the base image, although that was the newest one. Most had a fix in Alpine already. Vulnerabilities become known without any change to Atlas.

## Decision

- Each check builds the image, starts it with a database and sign-in, and scans it and the packages of the browser app.
- The image takes the latest Alpine packages when it is built, and drops the ones only its base needed.
- A high or critical finding stops the build. If there is no fix, `checks/accepted-findings.json` can accept it for at most 90 days, for one package and with a reason. An exception ends early when a fix appears.
- The scanner is fixed by digest and runs in a container without Docker access or secrets. It has to recognise certain packages, because a scan that sees nothing also finds nothing.
- The API description is compared with the one before the change. Removing an optional field counts as breaking.

## Consequences

- A check can fail although nothing in Atlas changed. That is its purpose.
- Two builds of one commit can hold different system packages. What is deployed is therefore named by digest and never rebuilt.
- Severity is the scanner's opinion. A serious finding rated medium passes.

## Alternatives considered

- **Trivy.** Does the same. Its releases and GitHub actions were replaced by malicious ones in March 2026. Any scanner can be attacked in this way, which is why this one gets no secrets.
- **The scanner's own list of exceptions.** Its documentation describes no end date.
- **An image without a system.** Smaller, but backup, restore and support use its shell.

## Reconsider when

An organisation sets its own time limits for vulnerabilities.
