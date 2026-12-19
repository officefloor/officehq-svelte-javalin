// The signed-in user and the active sheet, shared across the app.
//
//   import { session } from './state/session.svelte';
//   session.user    // '' until someone signs in
//   session.sheet   // '' until a sheet is loaded
//   session.shownSheet // the sheet whose people the screen shows: set once their load has answered, so
//                   // the active sheet's id shows only with its data on screen
//   session.today   // the active sheet's today (YYYY-MM-DD); use it, never the real clock
//   session.archived // whether the active sheet is archived: it then refuses every change
//   session.lastSettleBatch // the number of the active sheet's last settle batch; 0 when there has been none
//   session.asOf    // the screen's as-of date ('' for none): the sheet is shown as it stood at the end of
//                   // it, with it as the sheet's today, and every change is refused; belongs to this
//                   // signed-in user's screen, kept across sheet loads
//   session.preview // the screen's preview date ('' for none): every figure is shown as if the sheet's today
//                   // were it, over the sheet's current records; changes still use the sheet's real today
//                   // (session.today). Belongs to this signed-in user's screen, kept across sheet loads
//   viewDay()       // the date the screen's figures are worked out on: the preview date, else the sheet's today
//   session.showRetired // whether retired people are listed; belongs to the screen, kept across sheet loads
//   session.sortBy  // how the people list is ordered on screen: 'added' (list order), 'name', 'grade' or
//                   // 'due-total'; belongs to this user's screen only, kept across sheet loads

import { locale } from './locale.svelte';

export type SortKey = 'added' | 'name' | 'grade' | 'due-total';

export const session = $state<{ user: string; sheet: string; shownSheet: string; today: string; archived: boolean; lastSettleBatch: number;
  asOf: string; preview: string; showRetired: boolean; sortBy: SortKey }>({ user: '', sheet: '', shownSheet: '', today: '', archived: false, lastSettleBatch: 0, asOf: '', preview: '', showRetired: false, sortBy: 'added' });

export function signIn(name: string): void {
  session.user = name.trim();
  session.sheet = '';
  session.shownSheet = '';
  session.today = '';
  session.archived = false;
  session.lastSettleBatch = 0;
  session.asOf = '';
  session.preview = '';
  locale.value = 'en'; // until the user's own saved locale is read
}

/** The date the screen's figures are worked out on: the preview date while one is set, else the sheet's today. */
export function viewDay(): string {
  return session.asOf ? session.today : session.preview || session.today; // an as-of view shows its own date
}
