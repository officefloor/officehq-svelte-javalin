<script lang="ts">
  import { listPolicyVersions, type PolicyVersion } from '../api/sheets';

  // The sheet's policy versions, one line per version, oldest first, as
  // <version> <from or start> <key>=<value> <count of claims whose policy version it is>.
  let { sheetId }: { sheetId: string } = $props();

  let versions = $state<PolicyVersion[]>([]);
  let loading = $state(false);
  let error = $state('');

  async function show(): Promise<void> {
    if (loading) return;
    error = '';
    versions = [];
    loading = true;
    try {
      versions = await listPolicyVersions(sheetId);
    } catch {
      error = 'Could not read the policy versions.';
    } finally {
      loading = false;
    }
  }
</script>

<section data-testid="policy-section">
  <h3>Policy versions</h3>
  <button type="button" data-testid="policy-show" disabled={loading} onclick={show}>Show policy versions</button>
  {#if error}
    <p role="alert" data-testid="policy-error">{error}</p>
  {/if}
  <ul data-testid="policy-list">
    {#each versions as v (v.version)}
      <li data-testid="policy-line">{v.version} {v.from || 'start'} {v.key}={v.value} {v.claims}</li>
    {/each}
  </ul>
</section>
