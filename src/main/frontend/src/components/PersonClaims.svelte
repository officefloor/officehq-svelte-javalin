<script lang="ts">
  import {
    claimsOf,
    addClaim,
    updateClaim,
    changeStatus,
    isSelected,
    setSelected,
    money,
    SIGNED_AMOUNT,
    NUMBER,
    type Claim,
    type ClaimAction,
  } from '../claims.svelte';
  import type { GradeFrom } from '../people.svelte';
  import { session } from '../session.svelte';
  import { HttpError } from '../api/http';
  import { claimDueCents, dueBy, isOverdue, NA } from '../rates.svelte';
  import { periodOf, closedPeriodOf } from '../periods.svelte';

  let { personId, grades }: { personId: number; grades: GradeFrom[] } = $props();

  /** A claim's due: the one fixed when it was settled, else the one its last statement bound, else live at the rate of the person's grade in force on the claim's date. */
  function dueOf(c: Claim): string {
    const d = claimDueCents(c, grades);
    return d === null ? NA : money(d);
  }

  const list = $derived(claimsOf(personId));

  let editingId = $state<number | null>(null);
  let amount = $state('');
  let date = $state('');
  let note = $state('');
  let corrects = $state('');
  let error = $state('');
  let submitting = false; // a submit is waiting for its answer: a second one is dropped

  function openEditor(c: Claim): void {
    actionError = null;
    if (c.status !== 'DRAFT') {
      actionError = { id: c.id, message: `A ${c.status} claim cannot be edited; void it and add a new one.` };
      return;
    }
    const closed = closedPeriodOf(c.date);
    if (closed) {
      actionError = { id: c.id, message: `The claim is in the closed period ${closed.name}.` };
      return;
    }
    editingId = c.id;
    amount = c.amount;
    date = c.date;
    note = c.note;
    corrects = c.corrects === null ? '' : String(c.corrects);
    error = '';
  }

  function reset(): void {
    editingId = null;
    amount = '';
    date = '';
    note = '';
    corrects = '';
    error = '';
  }

  // The claim whose last status change was refused, and why.
  let actionError = $state<{ id: number; message: string } | null>(null);

  const ALLOWED: Record<ClaimAction, Claim['status'][]> = {
    open: ['DRAFT'],
    settle: ['OPEN'],
    void: ['DRAFT', 'OPEN'],
  };

  async function act(c: Claim, action: ClaimAction): Promise<void> {
    actionError = null;
    if (!ALLOWED[action].includes(c.status)) {
      actionError = { id: c.id, message: `A ${c.status} claim cannot be ${action === 'open' ? 'opened' : action === 'settle' ? 'settled' : 'voided'}.` };
      return;
    }
    const closed = closedPeriodOf(c.date);
    if (closed) {
      actionError = { id: c.id, message: `The claim is in the closed period ${closed.name}.` };
      return;
    }
    if (action === 'settle' && c.openedBy === session.user) {
      actionError = { id: c.id, message: 'The user who opened a claim cannot settle it.' };
      return;
    }
    try {
      await changeStatus(c.id, action);
    } catch (e) {
      const refused = e instanceof HttpError && e.status === 409;
      actionError = {
        id: c.id,
        message: refused && action === 'settle'
          ? 'The claim cannot be settled: its due is above the clerk limit, or it is not yours to settle.'
          : 'The claim\'s status could not be changed.',
      };
    }
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (submitting) return;
    error = '';
    if (!SIGNED_AMOUNT.test(amount.trim())) {
      error = 'Type an amount with up to two decimals.';
      return;
    }
    const negative = amount.trim().startsWith('-');
    const f = { amount: amount.trim(), date: date.trim(), note, corrects: corrects.trim() };
    if (f.corrects !== '' && !NUMBER.test(f.corrects)) {
      error = 'Name the claim corrected by its number.';
      return;
    }
    if (negative && f.corrects === '') {
      error = 'A negative amount is a correction: name the settled claim it corrects.';
      return;
    }
    if (!negative && f.corrects !== '') {
      error = 'Only a correction (a negative amount) names a claim it corrects.';
      return;
    }
    const closed = closedPeriodOf(f.date === '' ? (session.today ?? '') : f.date);
    if (closed) {
      error = `The date is in the closed period ${closed.name}.`;
      return;
    }
    submitting = true;
    try {
      if (editingId === null) await addClaim(personId, f);
      else await updateClaim(editingId, f);
      reset();
    } catch (e) {
      const refused = e instanceof HttpError && e.status === 409;
      error = refused && negative ? 'The correction must name a settled claim of this person.'
        : editingId === null ? 'The claim could not be added.' : 'The claim could not be saved.';
    } finally {
      submitting = false;
    }
  }
</script>

<form data-testid="claim-form" onsubmit={submit}>
  <label>Amount <input data-testid="claim-form-amount" inputmode="decimal" bind:value={amount} oninput={() => (error = '')} /></label>
  <label>Date <input type="date" data-testid="claim-form-date" bind:value={date} oninput={() => (error = '')} /></label>
  <label>Note <input data-testid="claim-form-note" bind:value={note} oninput={() => (error = '')} /></label>
  <label>Corrects <input data-testid="claim-form-corrects" inputmode="numeric" bind:value={corrects} oninput={() => (error = '')} /></label>
  <button type="submit" data-testid="claim-form-submit">{editingId === null ? 'Add claim' : 'Save claim'}</button>
  {#if error}<p data-testid="claim-form-error" role="alert">{error}</p>{/if}
</form>

<ul data-testid="claims-list">
  {#each list as c (c.id)}
    <li data-testid="claim-row-{c.id}">
      <input type="checkbox" data-testid="claim-select" aria-label="Select claim" checked={isSelected(c.id)}
        onchange={(e) => setSelected(c.id, e.currentTarget.checked)} />
      <span data-testid="claim-number">{c.number ?? ''}</span>
      <span data-testid="claim-amount">{c.amount}</span>
      <span data-testid="claim-due">{dueOf(c)}</span>
      <span data-testid="claim-date">{c.date}</span>
      <span data-testid="claim-due-by">{dueBy(c)}</span>
      <span data-testid="claim-overdue">{isOverdue(c, session.today) ? 'yes' : 'no'}</span>
      <span data-testid="claim-period">{periodOf(c.date)?.name ?? ''}</span>
      <span data-testid="claim-note" style="white-space: pre">{c.note}</span>
      <span data-testid="claim-corrects">{c.corrects ?? ''}</span>
      <span data-testid="claim-status">{c.status}</span>
      <span data-testid="claim-stated">{c.stated ? 'yes' : 'no'}</span>
      <span data-testid="claim-opened-by">{c.openedBy ?? ''}</span>
      <button type="button" data-testid="claim-open" onclick={() => act(c, 'open')}>Open</button>
      <button type="button" data-testid="claim-settle" onclick={() => act(c, 'settle')}>Settle</button>
      <button type="button" data-testid="claim-void" onclick={() => act(c, 'void')}>Void</button>
      {#if editingId === c.id}
        <button type="button" data-testid="claim-cancel" onclick={reset}>Cancel</button>
      {:else}
        <button type="button" data-testid="claim-edit" onclick={() => openEditor(c)}>Edit</button>
      {/if}
      {#if actionError?.id === c.id}<p data-testid="claim-error" role="alert">{actionError.message}</p>{/if}
    </li>
  {/each}
</ul>
