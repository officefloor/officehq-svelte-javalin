<script lang="ts">
  import { addClaim, updateClaim, claimsOf, validAmount, cents, type Claim } from '../claims.svelte';
  import { dueCents, dueText } from '../rates.svelte';
  import type { Grade } from '../people.svelte';

  let { sheet, personId, grade }: { sheet: string; personId: number; grade: Grade } = $props();

  const list = $derived(claimsOf(personId));

  let editingId = $state<number | null>(null);
  let amount = $state('');
  let date = $state('');
  let note = $state('');
  let error = $state('');
  let saving = $state(false);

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
    if (!validAmount(amount)) {
      error = 'An amount is a number 0.00 or more, with up to two decimals.';
      return;
    }
    if (date.trim() !== '' && !/^\d{4}-\d{2}-\d{2}$/.test(date.trim())) {
      error = 'A date is yyyy-mm-dd, or blank for the sheet\'s today.';
      return;
    }
    saving = true;
    const input = { amount: amount.trim(), date: date.trim(), note };
    try {
      if (editingId === null) await addClaim(sheet, personId, input);
      else await updateClaim(sheet, editingId, input);
      reset();
    } catch {
      error = editingId === null ? 'Could not add that claim.' : 'Could not save that claim.';
    } finally {
      saving = false;
    }
  }
</script>

<div data-testid="claims">
  {#if list.length > 0}
    <table data-testid="claims-list">
      <thead>
        <tr><th>Amount</th><th>Date</th><th>Note</th><th>Due</th><th></th></tr>
      </thead>
      <tbody>
        {#each list as c (c.id)}
          <tr data-testid="claim-row-{c.id}">
            <td data-testid="claim-amount">{c.amount}</td>
            <td data-testid="claim-date">{c.date}</td>
            <td data-testid="claim-note">{c.note}</td>
            <td data-testid="claim-due">{dueText(dueCents(cents(c.amount), grade))}</td>
            <td>
              {#if editingId === c.id}
                <button type="button" data-testid="claim-cancel" onclick={reset}>Cancel</button>
              {:else}
                <button type="button" data-testid="claim-edit" onclick={() => openEditor(c)}>Edit</button>
              {/if}
            </td>
          </tr>
        {/each}
      </tbody>
    </table>
  {/if}

  <form data-testid="claim-form" onsubmit={submit}>
    <label>
      Amount
      <input data-testid="claim-form-amount" inputmode="decimal" bind:value={amount} oninput={() => (error = '')} />
    </label>
    <label>
      Date
      <input data-testid="claim-form-date" placeholder="yyyy-mm-dd" bind:value={date} oninput={() => (error = '')} />
    </label>
    <label>
      Note
      <input data-testid="claim-form-note" bind:value={note} oninput={() => (error = '')} />
    </label>
    <button type="submit" data-testid="claim-form-submit" disabled={saving}>
      {editingId === null ? 'Add claim' : 'Save claim'}
    </button>
    {#if error}<p data-testid="claim-form-error" role="alert">{error}</p>{/if}
  </form>
</div>
