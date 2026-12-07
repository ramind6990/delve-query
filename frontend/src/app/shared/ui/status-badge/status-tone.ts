import { IconName } from '../icon/icon';

export type Tone = 'accent' | 'success' | 'warning' | 'danger' | 'neutral';

/** One look per status key, shared by steps, tables, and runs. */
const LOOK: Record<string, { tone: Tone; icon: IconName; label?: string }> = {
  running: { tone: 'accent', icon: 'loader' },
  done: { tone: 'success', icon: 'check' },
  failed: { tone: 'danger', icon: 'alert' },
  escalated: { tone: 'warning', icon: 'question' },
  waiting: { tone: 'warning', icon: 'question' },
  ready: { tone: 'accent', icon: 'clock' },
  exhausted: { tone: 'warning', icon: 'minus' },
  not_run: { tone: 'neutral', icon: 'circle', label: 'not run' },
  todo: { tone: 'neutral', icon: 'circle', label: 'to do' },
  locked: { tone: 'neutral', icon: 'lock' },
};

export function statusLook(status: string | null | undefined): { tone: Tone; icon: IconName; label: string } {
  const key = status ?? 'not_run';
  const look = LOOK[key] ?? { tone: 'neutral' as Tone, icon: 'circle' as IconName };
  return { ...look, label: look.label ?? key.replace(/_/g, ' ') };
}
