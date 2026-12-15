// The as-of date of this user's screen (YYYY-MM-DD), or null. While it is set, the screen shows the
// sheet as it stood at the end of that day, with the date standing in for the sheet's today: every
// read asks the server for that date, and every change is refused. It belongs to this screen only and
// is kept when a sheet is loaded.
export const asOf = $state<{ date: string | null }>({ date: null });
