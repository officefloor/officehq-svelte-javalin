<script lang="ts" module>
  export type Claim = { id: number; personId: number; amount: string; date: string; note: string };
</script>

<script lang="ts">
  import { HttpError, postJson, putJson } from '../api/http';
  import { cents, dueCents, formatCents, validAmount } from '../money';

  let {
    sheet,
    personId,
    claims,
    rate,
    onsaved,
  }: {
    sheet: string;
    personId: number;
    claims: Claim[];
    /** The rate for the person's grade, or null when the grade has none (due shows n/a). */
    rate: string | null;
    onsaved: (claim: Claim) => void;
  } = $props();

  function due(claim: Claim): string {
    return rate === null ? 'n/a' : formatCents(dueCents(cents(claim.amount), rate));
  }

  let editingId = $state<number | null>(null);
  let amount = $state('');
  let date = $state('');
  let note = $state('');
  let error = $state('');
  let saving = $state(false);

  const sheetBase = $derived(`/api/sheets/${encodeURIComponent(sheet)}`);

  function resetForm(): void {
    editingId = null;
    amount = '';
    date = '';
    note = '';
  }

  function openEditor(claim: Claim): void {
    editingId = claim.id;
    amount = claim.amount;
    date = claim.date;
    note = claim.note;
    error = '';
  }

  function cancel(): void {
    resetForm();
    error = '';
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    error = '';
    if (!validAmount(amount)) {
      error = 'An amount is a number of 0.00 or more with up to two decimals.';
      return;
    }
    saving = true;
    try {
      const body = { amount: amount.trim(), date: date.trim(), note };
      const saved =
        editingId === null
          ? await postJson<Claim>(`${sheetBase}/people/${personId}/claims`, body)
          : await putJson<Claim>(`${sheetBase}/claims/${editingId}`, body);
      onsaved(saved);
      resetForm();
    } catch (err) {
      error =
        err instanceof HttpError && err.status === 400
          ? 'Check the amount and the date (YYYY-MM-DD).'
          : 'The claim could not be saved.';
    } finally {
      saving = false;
    }
  }
</script>

<form data-testid="claim-form" onsubmit={submit}>
  <label>Amount <input data-testid="claim-form-amount" bind:value={amount} oninput={() => (error = '')} /></label>
  <label>
    Date
    <input data-testid="claim-form-date" placeholder="YYYY-MM-DD" bind:value={date} oninput={() => (error = '')} />
  </label>
  <label>Note <input data-testid="claim-form-note" bind:value={note} oninput={() => (error = '')} /></label>
  <button type="submit" data-testid="claim-form-submit" disabled={saving}>
    {editingId === null ? 'Add claim' : 'Save claim'}
  </button>
  {#if error}<p data-testid="claim-form-error" role="alert">{error}</p>{/if}
</form>

<ul data-testid="claims-list">
  {#each claims as claim (claim.id)}
    <li data-testid="claim-row-{claim.id}">
      <span data-testid="claim-amount">{claim.amount}</span>
      <span data-testid="claim-date">{claim.date}</span>
      <span data-testid="claim-note">{claim.note}</span>
      <span>Due <span data-testid="claim-due">{due(claim)}</span></span>
      <button type="button" data-testid="claim-edit" onclick={() => openEditor(claim)}>Edit</button>
      {#if editingId === claim.id}
        <button type="button" data-testid="claim-cancel" onclick={cancel}>Cancel</button>
      {/if}
    </li>
  {/each}
</ul>
