// The active sheet's policy versions and caps, shared across the app; set whenever the sheet's
// settings are read or saved.
//
//   import { policy, versionOn, capCentsOn } from './state/policy.svelte';
//   policy.versions   // each policy version's from-date, in the order made (null: counts always)
//   policy.caps       // every cap recorded, by from-date (a blank value: no cap)
//   versionOn(date)   // the policy version in force on a date
//   capCentsOn(date)  // the cap in force on a date in cents, or null for none

import type { DatedValue } from '../api/rates';
import { cents } from '../api/claims';

export const policy = $state({ versions: [] as (string | null)[], caps: [] as DatedValue[] });

/** The number of versions whose from-date is on or before the date (one with none counts always). */
export function versionOn(date: string): number {
  return policy.versions.filter((from) => from === null || from <= date).length;
}

/** The cap in force on a date, in cents: the one of the latest from-date on or before it; null for none. */
export function capCentsOn(date: string): number | null {
  let at: DatedValue | null = null;
  for (const d of policy.caps) {
    if (d.from <= date && (at === null || d.from > at.from)) at = d;
  }
  return at === null || at.value === '' ? null : cents(at.value);
}
