// The active sheet's pools: each has a unique name and members, people of the sheet with a share
// percent. A pool is balanced when its members' shares total exactly 100.00, a retired member's
// share counting as 0.00.
import { getJson, postJson } from './api/http';
import { people, retired } from './people.svelte';

export type PoolMember = { personId: number; name: string; share: string };
export type Pool = { id: number; name: string; members: PoolMember[] };

export const pools = $state<{ list: Pool[] }>({ list: [] });

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/pools`;
}

export async function loadPools(sheet: string): Promise<void> {
  pools.list = await getJson<Pool[]>(base(sheet));
}

export function clearPools(): void {
  pools.list = [];
}

/** Add a pool (trimmed); a blank name, or one already used, is refused. */
export async function addPool(sheet: string, name: string): Promise<void> {
  const value = name.trim();
  if (!value) throw new Error("Enter the pool's name.");
  if (pools.list.some((p) => p.name === value)) throw new Error(`There is already a pool named ${value}.`);
  pools.list = await postJson<Pool[]>(base(sheet), { name: value });
}

/** Add a person to a pool with a share percent (more than 0.00, at most 100.00, two decimals). */
export async function addPoolMember(sheet: string, pool: Pool, personId: number | null, share: string): Promise<void> {
  if (personId === null) throw new Error('Choose the person to add.');
  const value = share.trim();
  if (!/^\d{1,3}(\.\d{1,2})?$/.test(value)) throw new Error('Enter the share as a percent with up to two decimals.');
  const cents = toCents(value);
  if (cents <= 0 || cents > 10000) throw new Error('The share must be more than 0.00 and at most 100.00.');
  if (pool.members.some((m) => m.personId === personId)) throw new Error('That person is already in the pool.');
  pools.list = await postJson<Pool[]>(`${base(sheet)}/${pool.id}/members`, { personId, share: value });
}

function toCents(value: string): number {
  const [whole, frac = ''] = value.split('.');
  return Number(whole) * 100 + Number(frac.padEnd(2, '0'));
}

/** The pool's total share, in cents: a retired member's share counts as 0.00. */
export function totalCents(pool: Pool): number {
  return pool.members.reduce((sum, m) => {
    const person = people.list.find((p) => p.id === m.personId);
    return person && retired(person) ? sum : sum + toCents(m.share);
  }, 0);
}

export function formatCents(cents: number): string {
  return `${Math.floor(cents / 100)}.${String(cents % 100).padStart(2, '0')}`;
}
