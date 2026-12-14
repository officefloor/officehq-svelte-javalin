// Building and downloading CSV files in the browser.

/** A CSV field: wrapped in double quotes (inner quotes doubled) when it holds a comma, a quote
 *  or a line break. */
export const csvField = (v: string): string => (/[",\r\n]/.test(v) ? `"${v.replaceAll('"', '""')}"` : v);

/** Downloads the lines as a CSV file, each line ending in a newline. */
export function downloadCsv(lines: string[][], filename: string): void {
  const csv = lines.map((l) => l.map(csvField).join(',') + '\n').join('');
  const url = URL.createObjectURL(new Blob([csv], { type: 'text/csv' }));
  const a = document.createElement('a');
  a.href = url;
  a.download = filename;
  a.click();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}
