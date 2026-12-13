// The signed-in user and the active sheet, shared across the app. `today` is the active sheet's
// own date: every date-dependent decision and default date on screen uses it, never the clock.
// `showRetired` belongs to the screen: off when it is first opened, left as it is by loading a sheet.
// `asOf` belongs to the screen too: while it is set (YYYY-MM-DD) the sheet is shown as it stood at
// the end of that date, with it as the sheet's today, and every change is refused.
export const session = $state<{
  user: string | null;
  sheet: string | null;
  today: string | null;
  showRetired: boolean;
  asOf: string | null;
}>({
  user: null,
  sheet: null,
  today: null,
  showRetired: false,
  asOf: null,
});
