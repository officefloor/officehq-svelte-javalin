import { getJson, postJson } from './http';

/** The signed-in user's locale: en unless one is saved. */
export function loadLocale(): Promise<{ locale: string }> {
  return getJson<{ locale: string }>('/api/user/locale');
}

/** Save the signed-in user's locale. */
export function saveLocale(locale: string): Promise<{ locale: string }> {
  return postJson<{ locale: string }>('/api/user/locale', { locale });
}
