// The active sheet's fiscal year start month, shared across the app.
//
//   import { fiscal } from './state/fiscal.svelte';
//   fiscal.startMonth   // 1 to 12 (1 unless set); set whenever the sheet's settings are read or saved

export const fiscal = $state({ startMonth: 1 });

/** The fiscal year a day (YYYY-MM-DD) falls in, named FY<yyyy> by the calendar year its first day
 *  falls in: a fiscal year starts on the first of the start month. */
export function fiscalYear(day: string, startMonth: number): string {
  const year = Number(day.slice(0, 4));
  const month = Number(day.slice(5, 7));
  return `FY${String(month >= startMonth ? year : year - 1).padStart(4, '0')}`;
}
