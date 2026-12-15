// Building and saving CSV files on the client.

/** One CSV value: wrapped in double quotes, with inner quotes doubled, when it holds a comma, a
 *  quote or a line break. */
export function csvValue(v: string): string {
  return /[",\r\n]/.test(v) ? `"${v.replaceAll('"', '""')}"` : v;
}

/** Save `lines` as a CSV file named `name`, each line ended by a line feed. */
export function downloadCsv(name: string, lines: string[]): void {
  const blob = new Blob([lines.map((l) => l + '\n').join('')], { type: 'text/csv' });
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = name;
  document.body.appendChild(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 0);
}
