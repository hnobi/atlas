import type { RunDetail } from '../api/client'
import { words } from '../format'
import { Fact } from '../ui'

type Strength = RunDetail['independence'][number]

const DECLARED: Record<string, string> = {
  DECLARED: 'Independence is declared by the sender and not confirmed.',
  SHARED_SOURCE: 'It shares its source with the prices or rates, so agreeing with it proves little.',
}

const LEVEL: Record<string, string> = {
  INDEPENDENT: 'Independent.',
  SHARED_SOURCE: 'Shares a source, so agreeing proves little.',
  SAME_PARTY: 'Same party, so only a check of consistency.',
  UNKNOWN: 'Independence is not confirmed.',
}

/** What the registered sources say, or else what the sender declared. */
function basis(declared?: string, strength?: Strength) {
  const said = DECLARED[declared ?? '']
  if (!strength || strength.level === 'MISSING') return said
  const then = `${strength.level === 'UNKNOWN' && said ? said : LEVEL[strength.level]} ${strength.reason}.`
  return strength.levelNow
    ? `${then} This has changed since the run was calculated: ${LEVEL[strength.levelNow]} ${strength.reasonNow}.`
    : then
}

/** Groups the files by what is missing, because often it is the same for most of them. */
function unstated(files: RunDetail['unstated']) {
  const names = (some: RunDetail['unstated']) => some.map((f) => `${words(f.role)} ${f.session}`).join(', ')
  const people = [...new Set(files.flatMap((f) => f.completeConfirmedBy ?? []))]
  const noTime = files.filter((f) => f.exportTime)
  const noCount = files.filter((f) => f.rowCount)
  return (
    <ul>
      {noTime.length > 0 && <li>When it was exported, so it may have been too early: {names(noTime)}.</li>}
      {noCount.length > 0 && <li>How many rows it has, so a missing one might not be noticed: {names(noCount)}.</li>}
      {people.map((who) => (
        <li key={who}>That it is complete. {who} confirmed it instead: {names(files.filter((f) => f.completeConfirmedBy === who))}.</li>
      ))}
    </ul>
  )
}

/** What was compared and what that rests on. A run of method 1 from before sources were registered has no second part. */
export function CheckFacts({ run }: { run: RunDetail }) {
  const differs = (kind: string) => run.exceptions.some((e) => e.kind === kind)
  const { evidence, independence } = run
  const strength = (check: string) => independence.find((s) => s.check === check)
  const valuation =
    run.externalValuation === 'BREAK'
      ? 'Differs'
      : run.externalValuation === 'VERIFIED' || evidence?.externalValuation === 'SHARED_SOURCE'
        ? 'Agrees'
        : 'Not checked, nothing to compare with'
  const text = (result: string, rests?: string) => (rests ? `${result}. ${rests}` : result)
  return (
    <>
      {(evidence || independence.length > 0) && (
        <>
          <Fact name="Units">{text(differs('UNITS') ? 'Differ' : 'Agree', basis(evidence?.units, strength('UNITS')))}</Fact>
          <Fact name="Cash">{text(differs('CASH') ? 'Differs' : 'Agrees', basis(evidence?.cash, strength('CASH')))}</Fact>
        </>
      )}
      <Fact name="External valuation">
        {text(valuation, basis(evidence?.externalValuation, strength('EXTERNAL_VALUATION')))}
      </Fact>
      {run.unstated.length > 0 && <Fact name="Not stated by the source">{unstated(run.unstated)}</Fact>}
    </>
  )
}
