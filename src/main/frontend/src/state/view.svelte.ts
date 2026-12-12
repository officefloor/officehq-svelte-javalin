// This screen's as-of date: while set, the sheet is shown as it stood at the end of that date and
// every change is refused. It belongs to this screen only; the server reads it from each request.
// `shown` is the as-of date the figures on screen (and the exports taken from them) are for: it
// follows `asOf` once the sheet as of that date has been re-read.
//
// `preview` is this screen's preview date: while set, every figure is worked out as if the sheet's
// today were that date, over the sheet's current records; changes still use the sheet's real today.
// It too belongs to this screen only and goes with each request. `previewShown` follows `preview`
// once the sheet has been re-read for it.
export const view = $state({ asOf: '', shown: '', preview: '', previewShown: '' });
