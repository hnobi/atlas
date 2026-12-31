import type { RunDetail } from '../api/client'
import { Fact } from '../ui'

const LEVEL: Record<string, string> = {
  DECLARED: 'Independence is declared by the sender and not confirmed.',
  SHARED_SOURCE: 'It shares its source with the prices or rates, so agreeing with it proves little.',
}

/** What was compared and what that rests on. A run of method 1 does not state the second. */
export function CheckFacts({ run }: { run: RunDetail }) {
  const differs = (kind: string) => run.exceptions.some((e) => e.kind === kind)
  const { evidence } = run
  const valuation =
    run.externalValuation === 'BREAK'
      ? 'Differs'
      : run.externalValuation === 'VERIFIED' || evidence?.externalValuation === 'SHARED_SOURCE'
        ? 'Agrees'
        : 'Not checked, nothing to compare with'
  const text = (result: string, level?: string) => (LEVEL[level ?? ''] ? `${result}. ${LEVEL[level ?? '']}` : result)
  return (
    <>
      {evidence && (
        <>
          <Fact name="Units">{text(differs('UNITS') ? 'Differ' : 'Agree', evidence.units)}</Fact>
          <Fact name="Cash">{text(differs('CASH') ? 'Differs' : 'Agrees', evidence.cash)}</Fact>
        </>
      )}
      <Fact name="External valuation">{text(valuation, evidence?.externalValuation)}</Fact>
    </>
  )
}
