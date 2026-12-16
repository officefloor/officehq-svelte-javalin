// Every tag ever used on the active sheet's claims and people, sorted: each keeps a due-total from then on,
// even once no claim carries it.
import { getJson } from './api/http';
import type { Claim, Person } from './people.svelte';
import { counted } from './people.svelte';
import { claimDue } from './rates.svelte';

export const tags = $state<{ list: string[] }>({ list: [] });

export async function loadTags(sheet: string): Promise<void> {
  tags.list = await getJson<string[]>(`/api/sheets/${encodeURIComponent(sheet)}/tags`);
}

export function clearTags(): void {
  tags.list = [];
}

/** Adds the claim's tags to the sheet's tags, as the server recorded them when it stored the claim. */
export function noteTags(c: Claim): void {
  const fresh = (c.tags ?? []).filter((t) => !tags.list.includes(t));
  if (fresh.length > 0) tags.list = [...tags.list, ...fresh].sort();
}

/** Adds the person's tags to the sheet's tags, as the server recorded them when it stored the person. */
export function notePersonTags(p: Person): void {
  const fresh = (p.tags ?? []).filter((t) => !tags.list.includes(t));
  if (fresh.length > 0) tags.list = [...tags.list, ...fresh].sort();
}

/** Tags as typed (comma separated): each trimmed and lower-cased, blanks and repeats dropped, sorted. */
export function normalTags(raw: string): string[] {
  const out = raw.split(',').map((t) => t.trim().toLowerCase()).filter((t) => t !== '');
  return [...new Set(out)].sort();
}

/** A tag's due-total, in cents: the dues of the claims that count which carry it, or whose person
 *  does, each once (n/a adds nothing). */
export function tagDueCents(tag: string, list: Person[]): number {
  return list.reduce((sum, p) => sum + counted(p).filter((c) => (p.tags ?? []).includes(tag) || (c.tags ?? []).includes(tag))
    .reduce((s, c) => s + (claimDue(c, p) ?? 0), 0), 0);
}

/** Every month (yyyy-mm) any claim on the sheet is dated in, sorted. */
export function claimMonths(list: Person[]): string[] {
  return [...new Set(list.flatMap((p) => p.claims.map((c) => c.date.slice(0, 7))))].sort();
}

/** A month's due-total, in cents: the dues of the claims that count dated in it (n/a adds nothing). */
export function monthDueCents(month: string, list: Person[]): number {
  return list.reduce((sum, p) => sum + counted(p).filter((c) => c.date.slice(0, 7) === month)
    .reduce((s, c) => s + (claimDue(c, p) ?? 0), 0), 0);
}
