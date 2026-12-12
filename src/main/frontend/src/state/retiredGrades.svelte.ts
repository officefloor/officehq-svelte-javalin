// The active sheet's retired grades. People on a retired grade keep it, but the server refuses it
// for a new person or in an edit. Loaded with the sheet's people (people.svelte.ts).
import { getJson, postJson } from '../api/http';
import type { Grade } from './people.svelte';

export const retiredGrades = $state({ sheet: '', list: [] as Grade[] });

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/grades/retired`;
}

export function fetchRetiredGrades(sheet: string): Promise<Grade[]> {
  return getJson<Grade[]>(base(sheet));
}

/** Retire a grade; rejects when refused (already retired). */
export async function retireGrade(grade: Grade): Promise<void> {
  const sheet = retiredGrades.sheet;
  await postJson<{ grade: Grade }>(base(sheet), { grade });
  if (retiredGrades.sheet === sheet && !retiredGrades.list.includes(grade)) retiredGrades.list.push(grade);
}
