<script lang="ts">
  // The policy viewer: one line per policy version, oldest first — its number, its from-date (or
  // "start" when it has none), the setting it changed with the value it set, and how many of the
  // sheet's claims fall under it (the version in force on the claim's date).
  import { settings, policyVersionOn } from '../state/settings.svelte';
  import { claims, counts, money } from '../state/claims.svelte';
  import { people } from '../state/people.svelte';
  import { claimDueCents } from '../state/rates.svelte';
  import { downloadCsv } from '../csv';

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

  /** Downloads the policy versions as a CSV file, oldest first: each with how many of the sheet's
   *  claims fall under it (as the lines count them) and the dues of those that count, added up. */
  function exportPolicy(): void {
    const count = new Map<number, number>();
    const due = new Map<number, bigint>();
    for (const c of claims.list) {
      if (c.status === 'DELETED') continue;
      const v = policyVersionOn(c.date);
      count.set(v, (count.get(v) ?? 0) + 1);
      if (!counts(c)) continue;
      const person = people.list.find((p) => p.id === c.personId);
      const figure = person === undefined ? null : claimDueCents(c, person);
      if (figure !== null) due.set(v, (due.get(v) ?? 0n) + figure);
    }
    const lines = [['version', 'from', 'key', 'value', 'claims', 'due-total']];
    for (const v of [...settings.versions].sort((a, b) => a.number - b.number)) {
      lines.push([
        String(v.number),
        v.from ?? '',
        v.key,
        v.value,
        String(count.get(v.number) ?? 0),
        money(Number(due.get(v.number) ?? 0n)),
      ]);
    }
    downloadCsv(lines, 'policy.csv');
  }
</script>

<div data-testid="policy-viewer">
  <button type="button" data-testid="policy-show" onclick={() => (shown = true)}>Show policy versions</button>
  <button type="button" data-testid="export-policy" onclick={exportPolicy}>Export policy CSV</button>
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
