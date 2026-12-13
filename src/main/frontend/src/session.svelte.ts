// The signed-in user and the active sheet, shared across the app. `today` is the active sheet's
// own date: every date-dependent decision and default date on screen uses it, never the clock.
// `showRetired` belongs to the screen: off when it is first opened, left as it is by loading a sheet.
export const session = $state<{ user: string | null; sheet: string | null; today: string | null; showRetired: boolean }>({
  user: null,
  sheet: null,
  today: null,
  showRetired: false,
});
