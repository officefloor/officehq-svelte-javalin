import { postJson } from './http';

export interface Sheet {
  id: string;
}

/** Load a sheet by id; an id never used before starts an empty sheet. */
export function loadSheet(id: string): Promise<Sheet> {
  return postJson<Sheet>(`/api/sheets/${encodeURIComponent(id)}/load`, {});
}
