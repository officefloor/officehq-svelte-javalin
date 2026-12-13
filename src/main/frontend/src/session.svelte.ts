// The signed-in user and the active sheet, shared across the app. `today` is the active sheet's
// own date: every date-dependent decision and default date on screen uses it, never the clock.
export const session = $state<{ user: string | null; sheet: string | null; today: string | null }>({
  user: null,
  sheet: null,
  today: null,
});
