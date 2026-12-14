/** The people-list columns a user may switch off on their screen. */
export const COLUMNS = [
  'claimed', 'due-total', 'statement-count', 'stated-total', 'statement-date', 'overdue-count',
  'overdue-total', 'excess', 'patrons', 'backing', 'hold', 'retired', 'terms', 'contact', 'aliases',
] as const;
export type Column = (typeof COLUMNS)[number];

/** The locales a user may choose. */
export const LOCALES = ['en', 'de'] as const;
export type Locale = (typeof LOCALES)[number];

// The signed-in user and the active sheet, shared across the app. `today` is the active sheet's
// own date: every date-dependent decision and default date on screen uses it, never the clock.
// `showRetired` belongs to the screen: off when it is first opened, left as it is by loading a sheet.
// `sortBy` belongs to the screen too: it orders only what the people list shows.
// `asOf` belongs to the screen too: while it is set (YYYY-MM-DD) the sheet is shown as it stood at
// the end of that date, with it as the sheet's today, and every change is refused.
// `preview` belongs to the signed-in user's screen too: while it is set (YYYY-MM-DD) every figure
// on screen is worked out as if the sheet's today were that date, over the sheet's current records;
// every change still uses the sheet's real today (`today`). Reset when someone signs in.
// `locale` is the signed-in user's saved locale: under 'de' every figure on screen is shown as
// 1.234,56; entries are still typed with a dot.
// `hiddenColumns` belongs to the signed-in user's screen: the people-list columns switched off
// (no cell at all); every total and figure elsewhere is unchanged. Reset when someone signs in.
// `shown` is the sheet whose people are on screen: the sheet's id shows once they are, so a screen
// that shows a sheet's id shows its rows as the store holds them.
export const session = $state<{
  user: string | null;
  /** The signed-in user's locale ('en' unless they chose another). */
  locale: Locale;
  sheet: string | null;
  today: string | null;
  showRetired: boolean;
  /** How the people list is ordered on this screen; display only, list order is unchanged. */
  sortBy: 'added' | 'name' | 'grade' | 'due-total';
  asOf: string | null;
  /** The date this screen previews the sheet as of; null when none. */
  preview: string | null;
  /** The sheet whose people (with their claims and comments) are on screen; null while they load. */
  shown: string | null;
  /** The active sheet's parent sheet id ('' when none). */
  parent: string;
  /** The people-list columns switched off on this screen. */
  hiddenColumns: Column[];
}>({
  user: null,
  locale: 'en',
  sheet: null,
  today: null,
  showRetired: false,
  sortBy: 'added',
  asOf: null,
  preview: null,
  shown: null,
  parent: '',
  hiddenColumns: [],
});

/** The day every figure on screen is worked out as of: the screen's preview date while one is set
 *  (and the sheet is not shown as of a date), else the sheet's today. */
export function figureDay(): string | null {
  return session.preview !== null && session.asOf === null ? session.preview : session.today;
}
