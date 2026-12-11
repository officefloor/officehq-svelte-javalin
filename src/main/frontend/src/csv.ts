/** One CSV value: wrapped in double quotes, with any quote inside doubled, when it holds a comma, a quote or a line break. */
export function csvValue(value: string): string {
  return /[",\r\n]/.test(value) ? `"${value.replaceAll('"', '""')}"` : value;
}

/** CSV text from rows of values, each line ending with a line feed. */
export function toCsv(rows: string[][]): string {
  return rows.map((row) => row.map(csvValue).join(',') + '\n').join('');
}

/** Offer the text to the browser as a downloaded file. */
export function downloadCsv(fileName: string, text: string): void {
  const url = URL.createObjectURL(new Blob([text], { type: 'text/csv;charset=utf-8' }));
  const link = document.createElement('a');
  link.href = url;
  link.download = fileName;
  document.body.appendChild(link);
  link.click();
  link.remove();
  setTimeout(() => URL.revokeObjectURL(url), 0);
}
