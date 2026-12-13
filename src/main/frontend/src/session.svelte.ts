// The signed-in user and the active sheet, shared across the app. `today` is the active sheet's
// own date: every date-dependent decision and default date on screen uses it, never the clock.
// `showRetired` belongs to the screen: off when it is first opened, left as it is by loading a sheet.
// `sortBy` belongs to the screen too: it orders only what the people list shows.
// `asOf` belongs to the screen too: while it is set (YYYY-MM-DD) the sheet is shown as it stood at
// the end of that date, with it as the sheet's today, and every change is refused.
// `shown` is the sheet whose people are on screen: the sheet's id shows once they are, so a screen
// that shows a sheet's id shows its rows as the store holds them.
export const session = $state<{
  user: string | null;
  sheet: string | null;
  today: string | null;
  showRetired: boolean;
  /** How the people list is ordered on this screen; display only, list order is unchanged. */
  sortBy: 'added' | 'name' | 'grade' | 'due-total';
  asOf: string | null;
  /** The sheet whose people (with their claims and comments) are on screen; null while they load. */
  shown: string | null;
  /** The active sheet's parent sheet id ('' when none). */
  parent: string;
}>({
  user: null,
  sheet: null,
  today: null,
  showRetired: false,
  sortBy: 'added',
  asOf: null,
  shown: null,
  parent: '',
});
