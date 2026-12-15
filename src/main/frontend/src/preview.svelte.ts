// The preview date of this user's screen (YYYY-MM-DD), or null. While it is set, every figure on the screen
// is shown as if the sheet's today were that date, over the sheet's current records: every read asks the
// server for that date (which answers as if it were today, with nothing a change of today does), while every
// change still goes to the sheet at its real today. It belongs to this screen only and is kept when a sheet
// is loaded.
export const preview = $state<{ date: string | null }>({ date: null });
