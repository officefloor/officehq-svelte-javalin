// Building and downloading CSV files.

/** A CSV value, wrapped in double quotes (any quote inside doubled) when it holds a comma, a
 *  quote or a line break. */
export function csvValue(v: string): string {
  return /[",\r\n]/.test(v) ? `"${v.replaceAll('"', '""')}"` : v;
}

/** Download the lines (each ended by a line break) as a CSV file of the given name. */
export function downloadCsv(lines: string[], filename: string): void {
  const blob = new Blob([lines.map((l) => l + '\n').join('')], { type: 'text/csv' });
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = filename;
  a.click();
  setTimeout(() => URL.revokeObjectURL(url), 0);
}
