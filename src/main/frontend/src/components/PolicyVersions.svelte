<script lang="ts">
  import { getJson } from '../api/http';
  import { csvValue, downloadCsv } from '../csv';

  // The sheet's policy versions, oldest first: each version's number, its from-date ('start' for
  // none: it counts always), the setting it saved and how many claims it is the policy version of.
  // The export downloads them as "version,from,key,value,claims,due-total", the due-total being the
  // due of the version's claims that count, added up.
  // Read fresh from the store each time Show (or Export) is pressed; `loaded` changes on every sheet load.
  let { sheetId, loaded }: { sheetId: string; loaded: number } = $props();

  type PolicyVersion = { version: number; from: string; key: string; value: string; claims: number; dueTotal: string };

  let versions = $state<PolicyVersion[] | null>(null);
  let error = $state('');

  const base = $derived(`/api/sheets/${encodeURIComponent(sheetId)}`);

  $effect(() => {
    void base;
    void loaded;
    versions = null;
    error = '';
    exportError = '';
  });

  let exporting = $state(false);
  let exportError = $state('');

  async function exportPolicy(): Promise<void> {
    if (exporting) return;
    const id = sheetId;
    exportError = '';
    exporting = true;
    try {
      const list = await getJson<PolicyVersion[]>(`/api/sheets/${encodeURIComponent(id)}/policy-versions`);
      const lines = ['version,from,key,value,claims,due-total'];
      for (const v of list) {
        lines.push([String(v.version), v.from, v.key, v.value, String(v.claims), v.dueTotal].map(csvValue).join(','));
      }
      downloadCsv(lines, `policy-${id}.csv`);
    } catch {
      if (id === sheetId) exportError = 'The policy versions could not be exported.';
    } finally {
      exporting = false;
    }
  }

  async function show(): Promise<void> {
    const path = base;
    error = '';
    try {
      const list = await getJson<PolicyVersion[]>(`${path}/policy-versions`);
      if (path === base) versions = list;
    } catch {
      if (path === base) error = 'The policy versions could not be loaded.';
    }
  }
</script>

<section data-testid="policy-versions">
  <h3>Policy versions</h3>
  <button type="button" data-testid="policy-show" onclick={show}>Show policy versions</button>
  <button type="button" data-testid="export-policy" onclick={exportPolicy} disabled={exporting}>Export policy CSV</button>
  {#if exportError}<p data-testid="export-policy-error">{exportError}</p>{/if}
  {#if error}<p data-testid="policy-error">{error}</p>{/if}
  {#if versions}
    <ul>
      {#each versions as v (v.version)}
        <li data-testid="policy-line">{v.version} {v.from || 'start'} {v.key}={v.value} {v.claims}</li>
      {/each}
    </ul>
  {/if}
</section>
