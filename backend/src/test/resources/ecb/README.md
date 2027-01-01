Source: European Central Bank. The answer to the byte that its data service gave on 1 January 2027 to
`https://data-api.ecb.europa.eu/service/data/EXR/D.USD+GBP.EUR.SP00.A?startPeriod=2024-12-20&endPeriod=2025-01-07&format=csvdata`.

The same request with `includeHistory=true` gave the same bytes. A request for 1 January 2025 alone, when the payment
system TARGET was closed, gave status 200 and no byte at all.
