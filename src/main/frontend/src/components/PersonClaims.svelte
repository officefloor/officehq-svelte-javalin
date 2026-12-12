<script lang="ts">
  import {
    addClaim,
    updateClaim,
    changeClaimStatus,
    claimsOf,
    claimSelection,
    setClaimSelected,
    AMOUNT,
    type Claim,
    type ClaimAction,
  } from '../state/claims.svelte';
  import { claimDue, dueBy, isOverdue } from '../state/rates.svelte';
  import { periodOf } from '../state/periods.svelte';
  import type { Person } from '../state/people.svelte';

  let { person }: { person: Person } = $props();
  const personId = $derived(person.id);

  const list = $derived(claimsOf(personId));

  let amount = $state('');
  let date = $state('');
  let note = $state('');
  let corrects = $state('');
  let editingId = $state<number | null>(null);
  let error = $state('');
  // A submit waiting for its answer: another submit meanwhile is ignored, so it stores one record.
  let busy = false;
  // A refused status change, shown on the claim it belongs to.
  let actionError = $state<{ id: number; message: string } | null>(null);

  const ACTIONS: { action: ClaimAction; label: string }[] = [
    { action: 'open', label: 'Open' },
    { action: 'settle', label: 'Settle' },
    { action: 'void', label: 'Void' },
  ];

  async function act(claim: Claim, action: ClaimAction): Promise<void> {
    actionError = null;
    try {
      await changeClaimStatus(claim.id, action);
    } catch {
      actionError = {
        id: claim.id,
        message:
          action === 'settle' && claim.status === 'OPEN'
            ? 'The user who opened this claim cannot settle it.'
            : `A ${claim.status} claim cannot be changed that way.`,
      };
    }
  }

  function reset(): void {
    amount = '';
    date = '';
    note = '';
    corrects = '';
    editingId = null;
  }

  function openEditor(claim: Claim): void {
    error = '';
    actionError = null;
    // Only a DRAFT can be edited: to change an open claim, void it and add a new one.
    if (claim.status !== 'DRAFT') {
      actionError = { id: claim.id, message: `A ${claim.status} claim cannot be edited.` };
      return;
    }
    editingId = claim.id;
    amount = claim.amount;
    date = claim.date;
    note = claim.note;
    corrects = claim.corrects === null ? '' : String(claim.corrects);
  }

  function cancel(): void {
    error = '';
    reset();
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (busy) return;
    error = '';
    const a = amount.trim();
    if (!AMOUNT.test(a)) {
      error = 'Type an amount with up to two decimals.';
      return;
    }
    const k = corrects.trim();
    if (a.startsWith('-') && Number(a) < 0 && !/^\d+$/.test(k)) {
      error = 'A negative amount is a correction: type the number of the settled claim it corrects.';
      return;
    }
    if (date.trim() && !/^\d{4}-\d{2}-\d{2}$/.test(date.trim())) {
      error = 'Type a date (yyyy-mm-dd), or leave it blank for today.';
      return;
    }
    const input = { amount: a, date: date.trim(), note: note.trim(), corrects: k };
    busy = true;
    try {
      if (editingId === null) await addClaim(personId, input);
      else await updateClaim(editingId, input);
      reset();
    } catch {
      error = editingId === null ? 'Could not add the claim.' : 'Could not save the claim.';
    } finally {
      busy = false;
    }
  }
</script>

<form data-testid="claim-form" onsubmit={submit}>
  <label>
    Amount
    <input data-testid="claim-form-amount" inputmode="decimal" bind:value={amount} oninput={() => (error = '')} />
  </label>
  <label>
    Date
    <input type="date" data-testid="claim-form-date" bind:value={date} oninput={() => (error = '')} />
  </label>
  <label>
    Note
    <input data-testid="claim-form-note" bind:value={note} oninput={() => (error = '')} />
  </label>
  <label>
    Corrects claim no.
    <input data-testid="claim-form-corrects" inputmode="numeric" bind:value={corrects} oninput={() => (error = '')} />
  </label>
  <button type="submit" data-testid="claim-form-submit">{editingId === null ? 'Add claim' : 'Save claim'}</button>
  {#if error}<p data-testid="claim-form-error" role="alert">{error}</p>{/if}
</form>

<table data-testid="claim-list">
  <tbody>
    {#each list as claim (claim.id)}
      <tr data-testid="claim-row-{claim.id}">
        <td>
          <input
            type="checkbox"
            data-testid="claim-select"
            aria-label="Select claim"
            checked={claimSelection.ids.includes(claim.id)}
            onchange={(e) => setClaimSelected(claim.id, e.currentTarget.checked)}
          />
        </td>
        <td data-testid="claim-number">{claim.number ?? ''}</td>
        <td data-testid="claim-amount">{claim.amount}</td>
        <td data-testid="claim-date">{claim.date}</td>
        <td data-testid="claim-note">{claim.note}</td>
        <td data-testid="claim-corrects">{claim.corrects ?? ''}</td>
        <td data-testid="claim-due">{claimDue(claim, person)}</td>
        <td data-testid="claim-status">{claim.status}</td>
        <td data-testid="claim-opened-by">{claim.openedBy ?? ''}</td>
        <td data-testid="claim-stated">{claim.stated ? 'yes' : 'no'}</td>
        <td data-testid="claim-period">{periodOf(claim.date)?.name ?? ''}</td>
        <td data-testid="claim-due-by">{dueBy(claim)}</td>
        <td data-testid="claim-overdue">{isOverdue(claim) ? 'yes' : 'no'}</td>
        <td>
          {#each ACTIONS as { action, label } (action)}
            <button type="button" data-testid="claim-{action}" onclick={() => act(claim, action)}>{label}</button>
          {/each}
          {#if actionError?.id === claim.id}
            <p data-testid="claim-error" role="alert">{actionError.message}</p>
          {/if}
        </td>
        <td>
          {#if editingId === claim.id}
            <button type="button" data-testid="claim-cancel" onclick={cancel}>Cancel</button>
          {:else}
            <button type="button" data-testid="claim-edit" onclick={() => openEditor(claim)}>Edit</button>
          {/if}
        </td>
      </tr>
    {/each}
  </tbody>
</table>
