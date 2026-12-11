import { getJson, postJson } from './http';

/** The signed-in user's locale: en unless one is saved. */
export function loadLocale(): Promise<{ locale: string }> {
  return getJson<{ locale: string }>('/api/user/locale');
}

/** Save the signed-in user's locale. */
export function saveLocale(locale: string): Promise<{ locale: string }> {
  return postJson<{ locale: string }>('/api/user/locale', { locale });
}

/** The people-list columns the signed-in user has switched off: none unless saved. */
export function loadColumns(): Promise<{ hidden: string[] }> {
  return getJson<{ hidden: string[] }>('/api/user/columns');
}

/** Save the people-list columns the signed-in user switches off. */
export function saveColumns(hidden: string[]): Promise<{ hidden: string[] }> {
  return postJson<{ hidden: string[] }>('/api/user/columns', { hidden });
}
