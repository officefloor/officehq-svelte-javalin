<script lang="ts">
  import { addClaim, updateClaim, money, type Claim, type Person } from '../people.svelte';
  import { claimDue } from '../rates.svelte';

  let { sheet, person }: { sheet: string; person: Person } = $props();

  let editingId = $state<number | null>(null);
  let amount = $state('');
  let date = $state('');
  let note = $state('');
  let error = $state('');
  let saving = $state(false);

  function reset(): void {
    editingId = null;
    amount = '';
    date = '';
    note = '';
    error = '';
  }

  function openEditor(c: Claim): void {
    editingId = c.id;
    amount = c.amount;
    date = c.date;
    note = c.note;
    error = '';
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    error = '';
    saving = true;
    try {
      if (editingId === null) await addClaim(sheet, person.id, amount, date, note);
      else await updateClaim(sheet, editingId, amount, date, note);
      reset();
    } catch (e) {
      error = (e as Error).message;
    } finally {
      saving = false;
    }
  }
</script>

<form data-testid="claim-form" onsubmit={submit}>
  <label>Amount <input data-testid="claim-form-amount" inputmode="decimal" bind:value={amount} oninput={() => (error = '')} /></label>
  <label>Date <input data-testid="claim-form-date" placeholder="YYYY-MM-DD" bind:value={date} oninput={() => (error = '')} /></label>
  <label>Note <input data-testid="claim-form-note" bind:value={note} oninput={() => (error = '')} /></label>
  <button type="submit" data-testid="claim-form-submit" disabled={saving}>
    {editingId === null ? 'Add claim' : 'Save claim'}
  </button>
  {#if error}<p role="alert" data-testid="claim-form-error">{error}</p>{/if}
</form>

<ul data-testid="claim-list">
  {#each person.claims as c (c.id)}
    {@const due = claimDue(c.amount, person.grade)}
    <li data-testid="claim-row-{c.id}">
      <span data-testid="claim-amount">{c.amount}</span>
      <span data-testid="claim-date">{c.date}</span>
      <span data-testid="claim-note">{c.note}</span>
      <span>due <span data-testid="claim-due">{due === null ? 'n/a' : money(due)}</span></span>
      <button type="button" data-testid="claim-edit" onclick={() => openEditor(c)}>Edit</button>
      {#if editingId === c.id}
        <button type="button" data-testid="claim-cancel" onclick={reset}>Cancel</button>
      {/if}
    </li>
  {/each}
</ul>
