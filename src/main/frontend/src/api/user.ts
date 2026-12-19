import { getJson, postJson } from './http';
import type { Locale } from '../state/locale.svelte';

/** The signed-in user's saved locale (en until chosen). */
export function getLocale(): Promise<{ locale: Locale }> {
  return getJson<{ locale: Locale }>('/api/user/locale');
}

/** Save the signed-in user's locale; answers it as saved. */
export function saveLocale(value: Locale): Promise<{ locale: Locale }> {
  return postJson<{ locale: Locale }>('/api/user/locale', { locale: value });
}

/** The people-list columns the signed-in user has switched off (none until chosen). */
export function getColumns(): Promise<{ hidden: string[] }> {
  return getJson<{ hidden: string[] }>('/api/user/columns');
}

/** Save the people-list columns the signed-in user has switched off; answers them as saved. */
export function saveColumns(hidden: string[]): Promise<{ hidden: string[] }> {
  return postJson<{ hidden: string[] }>('/api/user/columns', { hidden });
}
