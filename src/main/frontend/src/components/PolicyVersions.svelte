<script lang="ts">
  import { getJson } from '../api/http';

  // The sheet's policy versions, oldest first: each version's number, its from-date ('start' for
  // none: it counts always), the setting it saved and how many claims it is the policy version of.
  // Read fresh from the store each time Show is pressed; `loaded` changes on every sheet load.
  let { sheetId, loaded }: { sheetId: string; loaded: number } = $props();

  type PolicyVersion = { version: number; from: string; key: string; value: string; claims: number };

  let versions = $state<PolicyVersion[] | null>(null);
  let error = $state('');

  const base = $derived(`/api/sheets/${encodeURIComponent(sheetId)}`);

  $effect(() => {
    void base;
    void loaded;
    versions = null;
    error = '';
  });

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
  {#if error}<p data-testid="policy-error">{error}</p>{/if}
  {#if versions}
    <ul>
      {#each versions as v (v.version)}
        <li data-testid="policy-line">{v.version} {v.from || 'start'} {v.key}={v.value} {v.claims}</li>
      {/each}
    </ul>
  {/if}
</section>
