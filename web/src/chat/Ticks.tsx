import { TICK_LABEL, type Tick } from '../core/views'

const GLYPH: Record<Exclude<Tick, 'failed'>, string> = {
  pending: '🕓',
  sent: '✓',
  delivered: '✓✓',
  read: '✓✓',
}

/** UX journey 2 status marks; the glyph is hidden from screen readers, which get the word instead. */
export function Ticks({ tick }: { tick: Exclude<Tick, 'failed'> }) {
  return (
    <span className={tick === 'read' ? 'font-bold text-read' : undefined} data-tick={tick}>
      <span aria-hidden="true">{GLYPH[tick]}</span>
      <span className="sr-only">{TICK_LABEL[tick]}</span>
    </span>
  )
}
