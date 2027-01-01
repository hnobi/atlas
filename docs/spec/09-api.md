# REST API

The API is described by the running code, checked by `ApiIT` against [`frontend/api/openapi.json`](../../frontend/api/openapi.json), and the browser client is generated from that file. This stays.

Today the file has 34 operations and 58 schemas, and no summary, description, example, tag or security scheme written by a person. Controllers have Javadoc that never reaches it.

## Conventions

| Topic | Rule | State |
|---|---|---|
| Version | `/v1`. A breaking change needs `/v2` or a new field beside the old one | Built |
| Decimals | Strings, in plain notation, unrounded unless the name says otherwise | Built |
| Currency | New money fields are `{"amount":"…","currency":"GBP"}`. Fields named `…Gbp` and `…Usd` stay for method 1 | New |
| Times | RFC 3339 in UTC. Sessions are dates | Built |
| Lists | `items` and `nextCursor`, `limit` up to 100 | Built |
| Sorting and filters | Named parameters from a closed list. Unknown values are 400 | Built |
| Retries | `Idempotency-Key` on every POST. Same key with other content is 409 | Built |
| Stale changes | `If-Match` with the ETag. Missing 428, stale 412 | Built |
| Errors | `code`, `message`, `traceId`, `problems` | Built |
| Hidden resources | 404, not 403 | Built |

| Status | Meaning |
|---|---|
| 400 | Malformed request |
| 401, 403 | Not signed in. Role missing on a visible book, or CSRF token missing |
| 409 | State does not allow it |
| 413, 429 | Too large. Too many requests (new) |
| 422 | Understood, but breaks a financial rule |

## New resources

| Resource | Operations | Role |
|---|---|---|
| `/v1/books` | Create, configure | Administrator |
| `/v1/books/{id}/grants` | List, grant, revoke | Administrator |
| `/v1/books/{id}/references` | Policies, calendars, FX policies: list, propose, confirm | Administrator |
| `/v1/sources`, `/v1/sources/{id}/versions` | Register, declare, pause | Administrator |
| `/v1/books/{id}/mappings` | List, read, save a draft. **Built** | Operations. To save, on every book of the organisation |
| `…/mappings/tests` | Read an export with a mapping that may not be finished. Stores nothing. **Built** | Operations |
| `…/mappings/{name}/{version}/activations` | Use a version, if it reads a sample. **Built** | Another person with the same role on every book |
| `/v1/books/{id}/workspaces`, `…/{session}` | What is being collected, what is missing, check, confirm. **Built** | Operations |
| `/v1/books/{id}/workspaces/{session}/files` | Upload one file, state its details, take it out. **Built** | Operations |
| `…/files/{file}/reading` | How an export in another layout was read, row by row. `POST` reads it again. **Built** | Operations |
| `/v1/books/{id}/runs/{run}/source-row` | One row of an input file, and the row of the export it was made from. **Built** | Readers |
| `/v1/books/{id}/instruments`, `…/{instrument}` | List with the names that wait, versions, propose. **Built** | Operations. To propose, on every book of the organisation |
| `…/instruments/{instrument}/{version}/confirmations` | Confirm with evidence. **Built** | Another person with the same role on every book |
| `/v1/books/{id}/rates` | The rates the organisation collects, day by day, with closed and missing days. **Built** | Readers |
| `/v1/market/prices` | Read observations | Any role that reads the book |
| `/v1/books/{id}/overview` | Everything the overview page needs | Readers |
| `/v1/books/{id}/performance` | Series and linked return for a period | Readers. Portfolio managers get published sessions only |
| `/v1/books/{id}/exposures` | By dimension and session | As above |
| `/v1/books/{id}/analytics` | Volatility, VaR and others, each with its status | As above |
| `/v1/books/{id}/incidents` | Open and past | Readers |

A figure that is not available is an object, not a missing field:

```json
{"measure":"VAR_99_1D","status":"UNAVAILABLE","reason":"INSUFFICIENT_HISTORY","required":250,"available":112}
```

## Documentation

- Every operation has a tag (Books, Imports, Runs, Investigation, Review, Reports, Market data, Administration), a summary, the roles it needs and its error codes.
- Each POST has a request and response example that a test sends to the real server.
- Sign-in, CSRF, idempotency and decimal handling are explained in the description of the document.
- Swagger UI runs locally and in the test environment, for signed-in people. It is absent from the operational image, not only hidden.
- CI compares the file with that of the last release. Removing or renaming anything, or making an input required, fails unless the change is marked as intended.
- The generated client must compile against the new file. The browser never recalculates a financial figure.
