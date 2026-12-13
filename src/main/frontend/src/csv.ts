// Writing CSV files the user downloads.

/** A value as a CSV field: quoted (quotes doubled) when it holds a quote, a comma or a line break. */
export function csvValue(v: string): string {
  return /[",\r\n]/.test(v) ? `"${v.replaceAll('"', '""')}"` : v;
}

/** Saves the lines, each ended by a line feed, as a CSV file. */
export function downloadCsv(lines: string[], fileName: string): void {
  const blob = new Blob([lines.map((l) => l + '\n').join('')], { type: 'text/csv' });
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = fileName;
  a.click();
  setTimeout(() => URL.revokeObjectURL(url), 0);
}
