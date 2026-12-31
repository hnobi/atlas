# 0013. Use a headless table library and draw charts as SVG

Status: proposed

## Context

Users need pinned and hidden columns, and charts of value, return and exposure. The present tables and bars are plain HTML. They are accessible and work under a content policy without inline styles or scripts.

## Decision

TanStack Table (MIT) manages column state while Atlas renders the table. Sorting, paging and totals stay on the server. Charts are Atlas's own SVG components with `d3-scale` and `d3-shape`. Each has a table with the same values.

## Consequences

- Appearance, accessibility and security policy stay under control.
- Every chart type is work of its own, so there are few.
- Labels use the server's decimal text. Only positions are approximate.

## Alternatives considered

- **AG Grid Community.** Strong, but row grouping and aggregation need the commercial edition, and its own markup and styles would have to be fitted to ours.
- **A chart library.** Faster for many types. Most draw to a canvas or set inline styles, and each needs an accessible substitute anyway.

## Reconsider when

Users edit cells in bulk, or more than about eight chart types are needed.
