import type { RunDetail } from '../api/client'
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
    </>
  )
}
