<script lang="ts">
  import { session } from '../state/session.svelte';
  import { AMOUNT, addClaim, cents, updateClaim, type Claim } from '../api/claims';
  import { dueCents, dueText } from '../api/rates';

  let { personId, claims, rate, onchange }: {
    personId: number;
    claims: Claim[];
    /** The rate percent for the person's grade; undefined when the grade has none. */
    rate: string | undefined;
    onchange: (claims: Claim[]) => void;
  } = $props();

  let editingId = $state<number | null>(null);
  let amount = $state('');
  let date = $state('');
  let note = $state('');
  let error = $state('');
  let saving = $state(false);

  function startEdit(c: Claim): void {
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
    const input = { amount: amount.trim(), date: date.trim(), note: note.trim() };
    if (!AMOUNT.test(input.amount)) {
      error = 'Type an amount of 0.00 or more, with up to two decimals.';
      return;
    }
    if (input.date && !/^\d{4}-\d{2}-\d{2}$/.test(input.date)) {
      error = 'Type a date (YYYY-MM-DD).';
      return;
    }
    saving = true;
    try {
      if (editingId === null) {
        const added = await addClaim(session.sheet, personId, input);
        onchange([added, ...claims]);
      } else {
        const saved = await updateClaim(session.sheet, editingId, input);
        onchange(claims.map((c) => (c.id === saved.id ? saved : c)));
      }
      reset();
    } catch {
      error = editingId === null ? 'Could not add this claim.' : 'Could not save this claim.';
    } finally {
      saving = false;
    }
  }
</script>

<form data-testid="claim-form" onsubmit={submit} oninput={() => (error = '')}>
  <label>
    Amount
    <input data-testid="claim-form-amount" inputmode="decimal" bind:value={amount} />
  </label>
  <label>
    Date
    <input type="date" data-testid="claim-form-date" bind:value={date} />
  </label>
  <label>
    Note
    <input data-testid="claim-form-note" bind:value={note} />
  </label>
  <button type="submit" data-testid="claim-form-submit" disabled={saving}>
    {editingId === null ? 'Add claim' : 'Save claim'}
  </button>
  {#if error}<p data-testid="claim-form-error" role="alert">{error}</p>{/if}
</form>

{#if claims.length > 0}
  <ul data-testid="claims-list">
    {#each claims as c (c.id)}
      <li data-testid="claim-row-{c.id}">
        <span data-testid="claim-amount">{c.amount}</span>
        <span data-testid="claim-date">{c.date}</span>
        <span data-testid="claim-note">{c.note}</span>
        <span>due <span data-testid="claim-due">{dueText(dueCents(cents(c.amount), rate))}</span></span>
        {#if editingId === c.id}
          <button type="button" data-testid="claim-cancel" onclick={reset}>Cancel</button>
        {:else}
          <button type="button" data-testid="claim-edit" onclick={() => startEdit(c)}>Edit</button>
        {/if}
      </li>
    {/each}
  </ul>
{/if}
