import { postJson } from './http';

export interface Sheet {
  id: string;
}

/** Load the sheet with this id; a never-used id starts an empty sheet. */
export function loadSheet(id: string): Promise<Sheet> {
  return postJson<Sheet>(`/api/sheets/${encodeURIComponent(id)}/load`, {});
}
