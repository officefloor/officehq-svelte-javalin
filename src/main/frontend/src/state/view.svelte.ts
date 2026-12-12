// This screen's as-of date: while set, the sheet is shown as it stood at the end of that date and
// every change is refused. It belongs to this screen only; the server reads it from each request.
export const view = $state({ asOf: '' });
