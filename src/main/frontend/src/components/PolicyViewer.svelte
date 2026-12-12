<script lang="ts">
  // The policy viewer: one line per policy version, oldest first — its number, its from-date (or
  // "start" when it has none), the setting it changed with the value it set, and how many of the
  // sheet's claims fall under it (the version in force on the claim's date).
  import { settings, policyVersionOn } from '../state/settings.svelte';
  import { claims } from '../state/claims.svelte';

  let shown = $state(false);

  const lines = $derived.by(() => {
    const perVersion = new Map<number, number>();
    for (const c of claims.list) {
      if (c.status === 'DELETED') continue;
      const v = policyVersionOn(c.date);
      perVersion.set(v, (perVersion.get(v) ?? 0) + 1);
    }
    return [...settings.versions]
      .sort((a, b) => a.number - b.number)
      .map((v) => `${v.number} ${v.from ?? 'start'} ${v.key}=${v.value} ${perVersion.get(v.number) ?? 0}`);
  });
</script>

<div data-testid="policy-viewer">
  <button type="button" data-testid="policy-show" onclick={() => (shown = true)}>Show policy versions</button>
  {#if shown}
    {#if lines.length === 0}
      <p>No policy versions yet.</p>
    {:else}
      <ol class="policy-lines">
        {#each lines as line (line)}
          <li data-testid="policy-line">{line}</li>
        {/each}
      </ol>
    {/if}
    <button type="button" data-testid="policy-hide" onclick={() => (shown = false)}>Hide</button>
  {/if}
</div>
