// A CSV value: wrapped in double quotes, with any quote inside doubled, when it holds a comma,
// a quote or a line break.
export function csvValue(value: string): string {
  return /[",\r\n]/.test(value) ? `"${value.replaceAll('"', '""')}"` : value;
}

// Saves the lines, each ended by a line feed, as a CSV file of the given name.
export function downloadCsv(lines: string[], name: string): void {
  const blob = new Blob([lines.map((l) => l + '\n').join('')], { type: 'text/csv;charset=utf-8' });
  const url = URL.createObjectURL(blob);
  const link = document.createElement('a');
  link.href = url;
  link.download = name;
  document.body.append(link);
  link.click();
  link.remove();
  setTimeout(() => URL.revokeObjectURL(url), 0);
}
