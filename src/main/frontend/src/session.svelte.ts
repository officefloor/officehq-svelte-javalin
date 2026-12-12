// The session: who is signed in and which sheet is active. Shared reactive state.
//
//   import { session } from './session.svelte';
//   session.user      // '' until someone signs in
//   session.sheetId   // '' until a sheet is loaded
//   session.today     // the loaded sheet's today (YYYY-MM-DD); use it, never the real clock
//   session.dated     // the loaded sheet's dated settings (floor, late-pct, terms, terms-A/B/C,
//                     // clerk-limit, cap): every value recorded, by key; read one in force on a
//                     // date with settingOn (api/settings.ts)
//   session.policyDate // the loaded sheet's policy date (YYYY-MM-DD), '' for the sheet's today: a
//                     // claim dated before it rounds half up, on or after it half to even
//   session.asOf      // the as-of date (YYYY-MM-DD) this user's screen shows the sheet at, '' for
//                     // none: while set, every read is of the sheet as it stood then (and today
//                     // is that date), and every change is refused
//   session.preview   // the preview date (YYYY-MM-DD) this user's screen shows figures on, '' for
//                     // none: while set, every read is of the sheet's current records with that
//                     // date as its today (session.today is that date); changes still use the
//                     // sheet's real today, session.sheetToday
//   session.sheetToday // the loaded sheet's real today (YYYY-MM-DD): the date changes use
//   session.parent    // the loaded sheet's parent sheet id, '' for none: a grade with no rate of
//                     // the sheet's own in force on a date takes the parent's (and so on up)
//   session.fiscalStartMonth // the loaded sheet's fiscal year start month (1 to 12, 1 unless set):
//                     // a fiscal year FY<yyyy> starts on that month's first day in year yyyy
//   session.reviewSla // the loaded sheet's review SLA in days, '' for none (see isReviewLate)
//   session.pendingSla // the loaded sheet's pending SLA in days, '' for none (see isPendingLate)
//   session.scoreMid, session.scoreHigh // the loaded sheet's score thresholds, '' while unset (see People's band)
//   session.proofKinds // the loaded sheet's proof kinds, comma separated, '' for none (see missingProofKinds)
//   session.lastBatch // the number of the loaded sheet's last bulk settle batch, 0 for none
//   session.grades    // the loaded sheet's grades, in order: A, B and C, then each grade added to it
//   session.policyVersions // the from-date (YYYY-MM-DD; null for none) of each of the loaded sheet's
//                     // policy versions, in the order made: their count is the current version
//                     // (see policyVersionOn, api/settings.ts)
//   session.locale    // the signed-in user's locale (en, de): how figures are shown (see locale.svelte.ts)

import type { DatedValues } from './api/settings';

export const session = $state({ user: '', sheetId: '', today: '', policyDate: '', dated: {} as DatedValues, asOf: '', preview: '', sheetToday: '', lastBatch: 0, parent: '', fiscalStartMonth: 1, reviewSla: '', pendingSla: '', scoreMid: '', scoreHigh: '', proofKinds: '', locale: 'en', grades: ['A', 'B', 'C'] as string[], policyVersions: [] as (string | null)[] });
