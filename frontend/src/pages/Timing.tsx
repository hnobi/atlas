import type { Run } from '../api/client'
import { exact } from '../format'
import { Fact } from '../ui'

/** Knowledge time and ingestion time. Each says who stated it, because only Atlas's own times are records. */
export function TimingFacts({ timing: t }: { timing: Run['timing'] }) {
  return (
    <>
      <Fact name="Knowledge cutoff, declared by the source">{exact(t.declaredCutoff)}</Fact>
      <Fact name="Files received by Atlas">{t.ingestedAt ? exact(t.ingestedAt) : 'Not available'}</Fact>
      <Fact name="Delay">{t.ingestionDelayText ?? 'Not available'}</Fact>
      <Fact name="Calculated by Atlas">{t.calculatedAt ? exact(t.calculatedAt) : 'Not calculated yet'}</Fact>
    </>
  )
}
