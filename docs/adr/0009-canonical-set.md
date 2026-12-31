# 0009. Keep one canonical set between sources and calculation

Status: proposed

## Context

Real files differ by provider. The calculator accepts one fixed set of CSV files with a manifest, and all its checks depend on that.

## Decision

Adapters download raw files. Versioned mappings turn them into the same canonical files and manifest that can be supplied by hand today. The calculator reads nothing else. The raw file, the mapping version and the origin of every row are stored.

## Consequences

- A new source cannot bypass a check, and existing imports keep working.
- Every figure can be followed to the line of the original export.
- Both raw and canonical bytes are stored, so storage roughly doubles.

## Alternatives considered

- **Adapters that write straight to tables.** Fewer steps, but each adapter becomes a way around validation, and a run no longer has a file that can be recalculated elsewhere.
- **An integration product.** Useful for hundreds of sources. For three it adds a system to operate.

## Reconsider when

There are more than about twenty sources, or a source delivers continuously.
