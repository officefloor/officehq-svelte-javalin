import { getJson, postJson } from './http';

function base(sheetId: string): string {
  return `/api/sheets/${encodeURIComponent(sheetId)}`;
}

/**
 * Every claim's comment lines, by claim id, oldest first; each as "<user> on <date>: <text>"
 * (the user who wrote it and the sheet's today then). A claim without comments is absent.
 */
export function listComments(sheetId: string): Promise<Record<number, string[]>> {
  return getJson<Record<number, string[]>>(`${base(sheetId)}/comments`);
}

/**
 * Add a comment to a claim; answers the claim's comment lines, oldest first. The store refuses
 * (400) an empty comment, and (403/409) a viewer, an archived sheet and the as-of view.
 */
export function addComment(sheetId: string, claimId: number, text: string): Promise<string[]> {
  return postJson<string[]>(`${base(sheetId)}/claims/${claimId}/comments`, { text });
}
