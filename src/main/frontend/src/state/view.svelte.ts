// This screen's as-of date: while set, the sheet is shown as it stood at the end of that date and
// every change is refused. It belongs to this screen only; the server reads it from each request.
// `shown` is the as-of date the figures on screen (and the exports taken from them) are for: it
// follows `asOf` once the sheet as of that date has been re-read.
export const view = $state({ asOf: '', shown: '' });
