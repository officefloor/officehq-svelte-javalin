/** A CSV value: wrapped in double quotes (any inside doubled) when it holds a comma, quote or line break. */
export function csvValue(value: string): string {
  return /[",\r\n]/.test(value) ? `"${value.replace(/"/g, '""')}"` : value;
}

/** Download CSV lines, each ended with a line feed, as a file of the given name. */
export function downloadCsv(lines: string[], filename: string): void {
  const blob = new Blob([lines.map((l) => l + '\n').join('')], { type: 'text/csv' });
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = filename;
  document.body.appendChild(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}
