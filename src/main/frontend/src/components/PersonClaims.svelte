<script lang="ts">
  import { claimsOf, addClaim, updateClaim, cents, money, AMOUNT, type Claim } from '../claims.svelte';
  import type { Grade } from '../people.svelte';
  import { dueCents, NA } from '../rates.svelte';

  let { personId, grade }: { personId: number; grade: Grade } = $props();

  function dueOf(c: Claim): string {
    const d = dueCents(cents(c.amount), grade);
    return d === null ? NA : money(d);
  }

  const list = $derived(claimsOf(personId));

  let editingId = $state<number | null>(null);
  let amount = $state('');
  let date = $state('');
  let note = $state('');
  let error = $state('');

  function openEditor(c: Claim): void {
    editingId = c.id;
    amount = c.amount;
    date = c.date;
    note = c.note;
    error = '';
  }

  function reset(): void {
    editingId = null;
    amount = '';
    date = '';
    note = '';
    error = '';
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    error = '';
    if (!AMOUNT.test(amount.trim())) {
      error = 'Type an amount of 0.00 or more, with up to two decimals.';
      return;
    }
    const f = { amount: amount.trim(), date: date.trim(), note };
    try {
      if (editingId === null) await addClaim(personId, f);
      else await updateClaim(editingId, f);
      reset();
    } catch {
      error = editingId === null ? 'The claim could not be added.' : 'The claim could not be saved.';
    }
  }
</script>

<form data-testid="claim-form" onsubmit={submit}>
  <label>Amount <input data-testid="claim-form-amount" inputmode="decimal" bind:value={amount} oninput={() => (error = '')} /></label>
  <label>Date <input type="date" data-testid="claim-form-date" bind:value={date} oninput={() => (error = '')} /></label>
  <label>Note <input data-testid="claim-form-note" bind:value={note} oninput={() => (error = '')} /></label>
  <button type="submit" data-testid="claim-form-submit">{editingId === null ? 'Add claim' : 'Save claim'}</button>
  {#if error}<p data-testid="claim-form-error" role="alert">{error}</p>{/if}
</form>

<ul data-testid="claims-list">
  {#each list as c (c.id)}
    <li data-testid="claim-row-{c.id}">
      <span data-testid="claim-amount">{c.amount}</span>
      <span data-testid="claim-due">{dueOf(c)}</span>
      <span data-testid="claim-date">{c.date}</span>
      <span data-testid="claim-note" style="white-space: pre">{c.note}</span>
      {#if editingId === c.id}
        <button type="button" data-testid="claim-cancel" onclick={reset}>Cancel</button>
      {:else}
        <button type="button" data-testid="claim-edit" onclick={() => openEditor(c)}>Edit</button>
      {/if}
    </li>
  {/each}
</ul>
