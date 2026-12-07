import { Pipe, PipeTransform } from '@angular/core';

import { formatAgo, formatClock, formatCount, formatDuration, humanize } from './format';

@Pipe({ name: 'count' })
export class CountPipe implements PipeTransform {
  transform(value: number | null | undefined): string {
    return formatCount(value);
  }
}

@Pipe({ name: 'duration' })
export class DurationPipe implements PipeTransform {
  /** Pass `now` (a ticking signal) to refresh a running duration. */
  transform(start: string | null | undefined, end?: string | null, now?: number): string {
    return formatDuration(start, end, now);
  }
}

@Pipe({ name: 'ago' })
export class AgoPipe implements PipeTransform {
  transform(time: string | null | undefined, now?: number): string {
    return formatAgo(time, now);
  }
}

@Pipe({ name: 'clock' })
export class ClockPipe implements PipeTransform {
  transform(time: string | null | undefined): string {
    return formatClock(time);
  }
}

@Pipe({ name: 'humanize' })
export class HumanizePipe implements PipeTransform {
  transform(key: string | null | undefined): string {
    return humanize(key);
  }
}
