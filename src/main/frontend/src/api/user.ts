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
