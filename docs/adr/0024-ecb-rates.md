# 24. Download reference rates and keep every version

Status: accepted

## Context

Exchange rates were prepared by hand. The European Central Bank (ECB) publishes euro reference rates that may be used freely if it is named. Its data service was asked on 1 January 2027, and three answers show how it behaves:

- A day without rates is an answer with status 200 and no content. It is not an error.
- The option `includeHistory` gave the same bytes as the request without it. So the answer does not say that a rate was changed.
- There is no time of publication for a rate. The time of observation is in a text, 2:15 pm.

## Decision

**Nothing is asked until an administrator turns it on** for an organisation. Atlas then asks once for every day on which rates are published, at 16:15 in Frankfurt. While a rate is missing it asks every half hour.

**The address is part of the program.** No setting and no user can name another one, and no redirect is followed. The request holds the currencies and days, and nothing about the user.

**The answer is stored before it is read.** If anything that decides the meaning of a figure differs from the recorded answers, the whole answer is refused and kept.

**Atlas notices changes by comparing.** Each download goes back at least 30 days. A rate that differs becomes one more version, and the earlier one stays. A rate that disappears refuses the answer.

**Nothing is filled in.** A day is published, closed, missing, not due or not collected. The closing days follow the rule that has applied since 2002: weekends, 1 January, Good Friday, Easter Monday, 1 May, 25 and 26 December.

**A run is marked if its files hold a rate that was changed since.** The figures stay as they are. The file is compared with the earlier versions by day, currency and number, whoever wrote it.

**Calculations do not use these rates yet.** That needs a policy for closing days and comes with the calculation in several currencies.

## Alternatives

- Ask only for what changed (`updatedAfter`). Whether that option reports a changed rate was not tested.
- Read the answer with a mapping. A mapping needs a time of publication, which the answer does not have, and two people for a format that is the same for everybody.
- Take the last rate on a closing day. That is a decision about valuation, not about downloading.
- Write the usual time of publication into each rate. Nobody stated it for that rate.

## Consequences

- A change to a rate older than 30 days is found only when an administrator runs `collect-rates` again.
- `recorded_at` is the earliest moment for which Atlas can prove that a rate was known. For past years that is the day of the download.
- A new closing day in Frankfurt would be reported as a missing rate until Atlas is updated.
- A file with the same number as the changed rate is marked even if it came from elsewhere.
- Jobs are now of two kinds. The release before this one leaves downloads alone, but it cannot show the two new kinds of incidents. Turning the download off closes them.
