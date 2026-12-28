Read CLAUDE.md, docs/01-product.md, docs/02-data.md and the ticket list in docs/05-delivery.md. Inspect existing work and run the reference tests. Implement stage A only, in A1, A2 and A3 order. Give a short plan and proceed without waiting for routine decisions.

Use Java 21, Maven Wrapper, JUnit 5 and one pinned JSON library. Start with failing tests. Create a plain immutable domain model, ordered event replay, pricing and FX translation, independent checks and a CLI. For the prevalidated JSON use array order. Do not invent dates, mappings or credentials. Keep the full ingestion requirements for B. Never use Python from Java.

Test section 8 edge cases that apply to this format, including simultaneous risk and data exceptions. Match example/report.json semantically, plus exit 0 for ready, 1 for blocked, 2 for invalid. Refuse invalid or missing prices. Use separate hand-computed tests in addition to comparing against the reference. For the simple example, explain why the local loss is USD 36.40 despite an increase in value.

Run tests, update README and PROGRESS with evidence and remaining gaps. Explain how I can reproduce each outcome. Stop after A3. Do not start Spring or React yet.
