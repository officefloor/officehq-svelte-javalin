<script lang="ts">
  import { fig } from '../locale.svelte';
  import { addClaim, updateClaim, lockClaim, unlockClaim, changeClaimStatus, reassignClaim, deferClaim, holdClaim, redateClaim, setClaimDueBy, addClaimProof, remindClaim, waiveClaim, assignClaimReview, commentClaim, addClaimLine, splitClaim, settlePartClaim, deferred, people, selection, toggleSelected, money, type Claim, type ClaimAction, type Person } from '../people.svelte';
  import { claimDue, dueBy, overdue, pendingLate, reviewLate } from '../rates.svelte';
  import { session } from '../session.svelte';
  import { getJson } from '../api/http';
  import { periodOf } from '../periods.svelte';
  import { voidReasons } from '../voidReasons.svelte';
  import { templates, addClaimFromTemplate } from '../templates.svelte';
  import { PROOF_KINDS, policyVersionOn, type ProofKind } from '../settings.svelte';
  import { shareClaim, sharesOf } from '../shares.svelte';

  let { sheet, person }: { sheet: string; person: Person } = $props();

  let editingId = $state<number | null>(null);
  let amount = $state('');
  let date = $state('');
  let note = $state('');
  let corrects = $state('');
  let ref = $state('');
  let tags = $state('');
  let error = $state('');
  let saving = $state(false);
  // The edit button's lock has not answered yet; `typed`: the form was typed into since it filled.
  let locking = $state(false);
  let typed = false;
  // A refused action on a claim, shown on that claim's row until its next action is taken.
  let claimErrors = $state<Record<number, string>>({});
  let acting = $state<number | null>(null);
  // The reason typed for rejecting each pending claim.
  let rejectReasons = $state<Record<number, string>>({});
  // The date typed to settle each claim as of (blank: as of now).
  let settleDates = $state<Record<number, string>>({});
  // The void reason chosen for each claim, from the sheet's list.
  let voidChoices = $state<Record<number, string>>({});
  // Each claim's timeline as last shown: its audit lines, newest first, as the file holds them.
  let timelines = $state<Record<number, string[]>>({});

  async function showTimeline(c: Claim): Promise<void> {
    delete timelines[c.id];
    delete claimErrors[c.id];
    try {
      const res = await getJson<{ lines: string[] }>(`/api/sheets/${encodeURIComponent(sheet)}/claims/${c.id}/timeline`);
      timelines[c.id] = res.lines;
    } catch (e) {
      claimErrors[c.id] = (e as Error).message;
    }
  }

  async function act(c: Claim, action: ClaimAction): Promise<void> {
    if (acting === c.id) return; // the last action on this claim has not answered yet
    delete claimErrors[c.id];
    acting = c.id;
    try {
      await changeClaimStatus(sheet, c.id, action, action === 'reject' ? (rejectReasons[c.id] ?? '') : action === 'void' ? (voidChoices[c.id] ?? '') : '',
        action === 'settle' ? (settleDates[c.id] ?? '') : '');
      if (action === 'reject') delete rejectReasons[c.id];
      if (action === 'void') delete voidChoices[c.id];
    } catch (e) {
      claimErrors[c.id] = (e as Error).message;
    } finally {
      // A settle date is for the one settle it was typed for, taken or refused.
      if (action === 'settle') delete settleDates[c.id];
      acting = null;
    }
  }

  // The person chosen to move each claim to.
  let reassignTo = $state<Record<number, number | null>>({});
  const others = $derived(people.list.filter((p) => p.id !== person.id));

  async function reassign(c: Claim): Promise<void> {
    if (acting === c.id) return;
    delete claimErrors[c.id];
    acting = c.id;
    try {
      await reassignClaim(sheet, c.id, reassignTo[c.id] ?? null);
      delete reassignTo[c.id];
    } catch (e) {
      claimErrors[c.id] = (e as Error).message;
    } finally {
      acting = null;
    }
  }

  // The person chosen and the share typed to share each claim with.
  let shareWith = $state<Record<number, number | null>>({});
  let sharePcts = $state<Record<number, string>>({});

  /** The claim's holders as shown: <name> <share>, comma and space separated. */
  function sharesShown(c: Claim): string {
    return sharesOf(c.id)
      .map((s) => `${people.list.find((p) => p.id === s.personId)?.name ?? ''} ${s.share}`)
      .join(', ');
  }

  async function share(c: Claim): Promise<void> {
    if (acting === c.id) return;
    delete claimErrors[c.id];
    acting = c.id;
    try {
      await shareClaim(sheet, c.id, shareWith[c.id] ?? null, sharePcts[c.id] ?? '');
      delete shareWith[c.id];
      delete sharePcts[c.id];
    } catch (e) {
      claimErrors[c.id] = (e as Error).message;
    } finally {
      acting = null;
    }
  }

  // The date typed to defer each claim until.
  let deferUntil = $state<Record<number, string>>({});

  // The new date typed to re-date each claim.
  let redateTo = $state<Record<number, string>>({});

  async function redate(c: Claim): Promise<void> {
    if (acting === c.id) return;
    delete claimErrors[c.id];
    acting = c.id;
    try {
      await redateClaim(sheet, c.id, redateTo[c.id] ?? '');
      delete redateTo[c.id];
    } catch (e) {
      claimErrors[c.id] = (e as Error).message;
    } finally {
      acting = null;
    }
  }

  // The due-by typed to set on each claim.
  let dueByTo = $state<Record<number, string>>({});

  async function setDueBy(c: Claim): Promise<void> {
    if (acting === c.id) return;
    delete claimErrors[c.id];
    acting = c.id;
    try {
      await setClaimDueBy(sheet, c.id, dueByTo[c.id] ?? '');
      delete dueByTo[c.id];
    } catch (e) {
      claimErrors[c.id] = (e as Error).message;
    } finally {
      acting = null;
    }
  }

  async function toggleHold(c: Claim): Promise<void> {
    if (acting === c.id) return;
    delete claimErrors[c.id];
    acting = c.id;
    try {
      await holdClaim(sheet, c.id);
    } catch (e) {
      claimErrors[c.id] = (e as Error).message;
    } finally {
      acting = null;
    }
  }

  async function defer(c: Claim): Promise<void> {
    if (acting === c.id) return;
    delete claimErrors[c.id];
    acting = c.id;
    try {
      await deferClaim(sheet, c.id, deferUntil[c.id] ?? '');
      delete deferUntil[c.id];
    } catch (e) {
      claimErrors[c.id] = (e as Error).message;
    } finally {
      acting = null;
    }
  }

  // The amount typed to split off each claim.
  let splitAmounts = $state<Record<number, string>>({});

  async function split(c: Claim): Promise<void> {
    if (acting === c.id) return;
    delete claimErrors[c.id];
    acting = c.id;
    try {
      await splitClaim(sheet, c.id, splitAmounts[c.id] ?? '');
      delete splitAmounts[c.id];
    } catch (e) {
      claimErrors[c.id] = (e as Error).message;
    } finally {
      acting = null;
    }
  }

  // The amount typed to part-settle each claim.
  let settlePartAmounts = $state<Record<number, string>>({});

  async function settlePart(c: Claim): Promise<void> {
    if (acting === c.id) return;
    delete claimErrors[c.id];
    acting = c.id;
    try {
      await settlePartClaim(sheet, c.id, settlePartAmounts[c.id] ?? '');
      delete settlePartAmounts[c.id];
    } catch (e) {
      claimErrors[c.id] = (e as Error).message;
    } finally {
      acting = null;
    }
  }

  async function remind(c: Claim): Promise<void> {
    if (acting === c.id) return;
    delete claimErrors[c.id];
    acting = c.id;
    try {
      await remindClaim(sheet, c.id);
    } catch (e) {
      claimErrors[c.id] = (e as Error).message;
    } finally {
      acting = null;
    }
  }

  async function waive(c: Claim): Promise<void> {
    if (acting === c.id) return;
    delete claimErrors[c.id];
    acting = c.id;
    try {
      await waiveClaim(sheet, c.id);
    } catch (e) {
      claimErrors[c.id] = (e as Error).message;
    } finally {
      acting = null;
    }
  }

  // The user typed on each claim to assign its review to.
  let reviewUsers = $state<Record<number, string>>({});

  async function assignReview(c: Claim): Promise<void> {
    if (acting === c.id) return;
    delete claimErrors[c.id];
    acting = c.id;
    try {
      await assignClaimReview(sheet, c.id, reviewUsers[c.id] ?? '');
    } catch (e) {
      claimErrors[c.id] = (e as Error).message;
    } finally {
      acting = null;
    }
  }

  // The comment typed on each claim.
  let commentTexts = $state<Record<number, string>>({});

  async function comment(c: Claim): Promise<void> {
    if (acting === c.id) return;
    delete claimErrors[c.id];
    acting = c.id;
    try {
      await commentClaim(sheet, c.id, commentTexts[c.id] ?? '');
      delete commentTexts[c.id];
    } catch (e) {
      claimErrors[c.id] = (e as Error).message;
    } finally {
      acting = null;
    }
  }

  // The line typed on each claim: its label, quantity and unit amount.
  let lineLabels = $state<Record<number, string>>({});
  let lineQtys = $state<Record<number, string>>({});
  let lineUnits = $state<Record<number, string>>({});

  async function addLine(c: Claim): Promise<void> {
    if (acting === c.id) return;
    delete claimErrors[c.id];
    acting = c.id;
    try {
      await addClaimLine(sheet, c.id, lineLabels[c.id] ?? '', lineQtys[c.id] ?? '', lineUnits[c.id] ?? '');
      delete lineLabels[c.id];
      delete lineQtys[c.id];
      delete lineUnits[c.id];
    } catch (e) {
      claimErrors[c.id] = (e as Error).message;
    } finally {
      acting = null;
    }
  }

  // The kind chosen in each claim's row for its next proof ('' : a receipt, with no kind recorded).
  let proofKinds = $state<Record<number, ProofKind | ''>>({});

  async function addProof(c: Claim): Promise<void> {
    if (acting === c.id) return;
    delete claimErrors[c.id];
    acting = c.id;
    try {
      await addClaimProof(sheet, c.id, proofKinds[c.id] ?? '');
      delete proofKinds[c.id];
    } catch (e) {
      claimErrors[c.id] = (e as Error).message;
    } finally {
      acting = null;
    }
  }

  // The amount typed into each draft's own row to change it in place.
  let inlineAmounts = $state<Record<number, string>>({});

  async function saveInline(c: Claim): Promise<void> {
    if (acting === c.id) return;
    delete claimErrors[c.id];
    acting = c.id;
    try {
      await updateClaim(sheet, c.id, inlineAmounts[c.id] ?? '', c.date, c.note ?? '', c.corrects ?? '', c.ref ?? '', (c.tags ?? []).join(','));
      delete inlineAmounts[c.id];
    } catch (e) {
      claimErrors[c.id] = (e as Error).message;
    } finally {
      acting = null;
    }
  }

  function reset(): void {
    editingId = null;
    amount = '';
    date = '';
    note = '';
    corrects = '';
    ref = '';
    tags = '';
    error = '';
  }

  /** Fill the editor with the claim's values: from now on the form saves to it. */
  function fill(c: Claim): void {
    editingId = c.id;
    amount = c.amount;
    date = c.date;
    note = c.note;
    corrects = c.corrects === null ? '' : String(c.corrects);
    ref = c.ref ?? '';
    tags = (c.tags ?? []).join(', ');
    error = '';
  }

  // The edit button locks the claim for everyone else (the server refuses a claim that cannot be
  // edited, or that another user is editing, and then takes no lock). Opening another claim's
  // editor gives up the lock on the one open before.
  async function openEditor(c: Claim): Promise<void> {
    if (acting === c.id) return;
    delete claimErrors[c.id];
    // Only a draft can be edited: to change an open claim, void it and add a new one.
    if (c.status !== 'DRAFT') {
      if (editingId === c.id) reset();
      claimErrors[c.id] = 'Only a draft claim can be edited; void an open claim and add a new one instead.';
      return;
    }
    acting = c.id;
    // The editor fills at once with the claim as shown, so what is typed while the lock is being
    // taken is kept; saving waits for the lock's answer.
    const before = editingId;
    fill(c);
    typed = false;
    locking = true;
    try {
      const locked = await lockClaim(sheet, c.id);
      if (!typed && editingId === c.id) fill(locked);
      if (before !== null && before !== c.id) unlockClaim(sheet, before).catch(() => undefined);
    } catch (e) {
      if (editingId === c.id) {
        reset();
        // The editor open before has been closed: give up its lock too.
        if (before !== null && before !== c.id) unlockClaim(sheet, before).catch(() => undefined);
      }
      claimErrors[c.id] = (e as Error).message;
    } finally {
      acting = null;
      locking = false;
    }
  }

  /** The cancel button: close the editor without saving and give up the claim's lock. */
  function cancel(): void {
    const id = editingId;
    reset();
    if (id !== null) {
      delete claimErrors[id];
      unlockClaim(sheet, id).catch(() => undefined);
    }
  }

  // The editor follows the claim's lock: a claim this user still holds the lock on (the sheet
  // re-loaded with its editor open) opens in the editor again, and an editor whose lock is gone
  // (the sheet's today changed) closes.
  $effect(() => {
    if (saving || acting !== null) return;
    if (editingId === null) {
      const mine = person.claims.find((c) => c.status === 'DRAFT' && c.lockedBy !== null && c.lockedBy === session.user);
      if (mine) fill(mine);
    } else {
      const open = person.claims.find((c) => c.id === editingId);
      if (!open || open.lockedBy !== session.user) reset();
    }
  });

  // The template chosen for adding a claim from it.
  let templateName = $state('');

  /** Add a DRAFT claim from the chosen template; a refusal shows on the claim form. */
  async function addFromTemplate(): Promise<void> {
    if (saving || locking) return; // a press before the last action has answered
    error = '';
    saving = true;
    try {
      await addClaimFromTemplate(sheet, person.id, templateName);
    } catch (e) {
      error = (e as Error).message;
    } finally {
      saving = false;
    }
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving || locking) return; // a second submit before the first has answered, or the lock has not
    error = '';
    saving = true;
    try {
      if (editingId === null) await addClaim(sheet, person.id, amount, date, note, corrects, ref, tags);
      else await updateClaim(sheet, editingId, amount, date, note, corrects, ref, tags);
      reset();
    } catch (e) {
      error = (e as Error).message;
    } finally {
      saving = false;
    }
  }
</script>

<form data-testid="claim-form" onsubmit={submit}>
  <label>Amount <input data-testid="claim-form-amount" inputmode="decimal" bind:value={amount} oninput={() => { error = ''; typed = true; }} /></label>
  <label>Date <input data-testid="claim-form-date" placeholder="YYYY-MM-DD" bind:value={date} oninput={() => { error = ''; typed = true; }} /></label>
  <label>Note <input data-testid="claim-form-note" bind:value={note} oninput={() => { error = ''; typed = true; }} /></label>
  <label>Corrects # <input data-testid="claim-form-corrects" placeholder="for a negative amount" bind:value={corrects} oninput={() => { error = ''; typed = true; }} /></label>
  <label>Reference <input data-testid="claim-form-ref" bind:value={ref} oninput={() => { error = ''; typed = true; }} /></label>
  <label>Tags <input data-testid="claim-form-tags" placeholder="comma separated" bind:value={tags} oninput={() => { error = ''; typed = true; }} /></label>
  <button type="submit" data-testid="claim-form-submit" disabled={saving || locking}>
    {editingId === null ? 'Add claim' : 'Save claim'}
  </button>
  {#if error}<p role="alert" data-testid="claim-form-error">{error}</p>{/if}
</form>
<p>
  <label>
    Template
    <select data-testid="claim-template-select" bind:value={templateName} onchange={() => (error = '')}>
      <option value="">—</option>
      {#each templates.list as t (t.name)}
        <option value={t.name}>{t.name}</option>
      {/each}
    </select>
  </label>
  <button type="button" data-testid="claim-template-add" disabled={saving || locking} onclick={addFromTemplate}>Add from template</button>
</p>

<ul data-testid="claim-list">
  {#each person.claims as c (c.id)}
    {@const due = claimDue(c, person)}
    <!-- Shown while the deferral date is ahead and no statement binds the claim, whatever its status since. -->
    {@const isDeferred = deferred(c, session.today) && session.today !== null}
    <li data-testid="claim-row-{c.id}">
      <input type="checkbox" data-testid="claim-select" aria-label="Select claim"
        checked={selection.claims.includes(c.id)} onchange={(e) => toggleSelected(c.id, e.currentTarget.checked)} />
      <span>#<span data-testid="claim-number">{c.number ?? ''}</span></span>
      <span data-testid="claim-amount">{fig(c.amount)}</span>
      <span data-testid="claim-date">{c.date}</span>
      <span>policy v<span data-testid="claim-policy">{policyVersionOn(c.date)}</span></span>
      <span data-testid="claim-note">{c.note}</span>
      <span>ref <span data-testid="claim-ref">{c.ref ?? ''}</span></span>
      <span>tags <span data-testid="claim-tags">{(c.tags ?? []).join(', ')}</span></span>
      <span>corrects #<span data-testid="claim-corrects">{c.corrects ?? ''}</span></span>
      <span data-testid="claim-status">{c.status}</span>
      <span>batch <span data-testid="claim-batch">{c.batch ?? ''}</span></span>
      <span>opened by <span data-testid="claim-opened-by">{c.openedBy ?? ''}</span></span>
      <span>due <span data-testid="claim-due">{fig(due === null ? 'n/a' : money(due))}</span></span>
      <span>due by <span data-testid="claim-due-by">{dueBy(c)}</span></span>
      <span>overdue <span data-testid="claim-overdue">{fig(overdue(c, session.today) ? 'yes' : 'no')}</span></span>
      <span>review late <span data-testid="claim-review-late">{reviewLate(c, session.today) ? 'yes' : 'no'}</span></span>
      <span>pending late <span data-testid="claim-pending-late">{pendingLate(c, session.today) ? 'yes' : 'no'}</span></span>
      <span>period <span data-testid="claim-period">{periodOf(dueBy(c))?.name ?? ''}</span></span>
      <span>stated <span data-testid="claim-stated">{c.stated ? 'yes' : 'no'}</span></span>
      <span>held <span data-testid="claim-held">{c.held ? 'yes' : 'no'}</span></span>
      <span>deferred <span data-testid="claim-deferred">{isDeferred ? 'yes' : 'no'}</span></span>
      <span>until <span data-testid="claim-deferred-until">{c.deferredUntil ?? ''}</span></span>
      <span>split from #<span data-testid="claim-split-from">{c.splitFrom ?? ''}</span></span>
      <span>late entry <span data-testid="claim-late-entry">{c.lateEntry ? 'yes' : 'no'}</span></span>
      <span>proofs <span data-testid="claim-proofs">{c.proofs ?? 0}</span>
        (receipts <span data-testid="claim-proofs-receipt">{c.proofReceipts ?? c.proofs ?? 0}</span>,
        photos <span data-testid="claim-proofs-photo">{c.proofPhotos ?? 0}</span>)</span>
      <span>waived <span data-testid="claim-waived">{c.waived ? 'yes' : 'no'}</span></span>
      <span>reminded <span data-testid="claim-reminded">{c.reminded ?? ''}</span></span>
      <button type="button" data-testid="claim-edit" disabled={acting === c.id} onclick={() => openEditor(c)}>Edit</button>
      <label>Amount <input data-testid="claim-inline-amount" inputmode="decimal" bind:value={inlineAmounts[c.id]} oninput={() => delete claimErrors[c.id]} /></label>
      <button type="button" data-testid="claim-inline-save" disabled={acting === c.id} onclick={() => saveInline(c)}>Save amount</button>
      {#if editingId === c.id}
        <button type="button" data-testid="claim-cancel" onclick={cancel}>Cancel</button>
      {/if}
      <button type="button" data-testid="claim-open" disabled={acting === c.id} onclick={() => act(c, 'open')}>Open</button>
      <button type="button" data-testid="claim-review" disabled={acting === c.id} onclick={() => act(c, 'review')}>Review</button>
      <label>Settle as of <input data-testid="claim-settle-date" placeholder="YYYY-MM-DD" bind:value={settleDates[c.id]} oninput={() => delete claimErrors[c.id]} /></label>
      <button type="button" data-testid="claim-settle" disabled={acting === c.id} onclick={() => act(c, 'settle')}>Settle</button>
      <button type="button" data-testid="claim-approve" disabled={acting === c.id} onclick={() => act(c, 'approve')}>Approve</button>
      <label>Reason <input data-testid="claim-reject-reason" bind:value={rejectReasons[c.id]} oninput={() => delete claimErrors[c.id]} /></label>
      <button type="button" data-testid="claim-reject" disabled={acting === c.id} onclick={() => act(c, 'reject')}>Reject</button>
      <button type="button" data-testid="claim-resettle" disabled={acting === c.id} onclick={() => act(c, 'resettle')}>Re-settle</button>
      {#if voidReasons.list.length > 0}
        <label>Void reason
          <select data-testid="claim-void-reason" bind:value={voidChoices[c.id]} onchange={() => delete claimErrors[c.id]}>
            <option value="">—</option>
            {#each voidReasons.list as r (r)}<option value={r}>{r}</option>{/each}
          </select>
        </label>
      {/if}
      <button type="button" data-testid="claim-void" disabled={acting === c.id} onclick={() => act(c, 'void')}>Void</button>
      <button type="button" data-testid="claim-delete" disabled={acting === c.id} onclick={() => act(c, 'delete')}>Delete</button>
      <button type="button" data-testid="claim-restore" disabled={acting === c.id} onclick={() => act(c, 'restore')}>Restore</button>
      <button type="button" data-testid="claim-hold" disabled={acting === c.id} onclick={() => toggleHold(c)}>{c.held ? 'Release' : 'Hold'}</button>
      <label>Defer until <input data-testid="claim-defer-date" placeholder="YYYY-MM-DD" bind:value={deferUntil[c.id]} oninput={() => delete claimErrors[c.id]} /></label>
      <button type="button" data-testid="claim-defer" disabled={acting === c.id} onclick={() => defer(c)}>Defer</button>
      <label>New date <input data-testid="claim-date-new" placeholder="YYYY-MM-DD" bind:value={redateTo[c.id]} oninput={() => delete claimErrors[c.id]} /></label>
      <button type="button" data-testid="claim-redate" disabled={acting === c.id} onclick={() => redate(c)}>Re-date</button>
      <label>Due by <input data-testid="claim-due-by-new" placeholder="YYYY-MM-DD" bind:value={dueByTo[c.id]} oninput={() => delete claimErrors[c.id]} /></label>
      <button type="button" data-testid="claim-set-due-by" disabled={acting === c.id} onclick={() => setDueBy(c)}>Set due-by</button>
      <label>Split off <input data-testid="claim-split-amount" inputmode="decimal" bind:value={splitAmounts[c.id]} oninput={() => delete claimErrors[c.id]} /></label>
      <button type="button" data-testid="claim-split" disabled={acting === c.id} onclick={() => split(c)}>Split</button>
      <label>Settle part <input data-testid="claim-settle-part-amount" inputmode="decimal" bind:value={settlePartAmounts[c.id]} oninput={() => delete claimErrors[c.id]} /></label>
      <button type="button" data-testid="claim-settle-part" disabled={acting === c.id} onclick={() => settlePart(c)}>Settle part</button>
      <label>Proof kind
        <select data-testid="claim-proof-kind" bind:value={proofKinds[c.id]} onchange={() => delete claimErrors[c.id]}>
          <option value="">— (receipt)</option>
          {#each PROOF_KINDS as k (k)}<option value={k}>{k}</option>{/each}
        </select>
      </label>
      <button type="button" data-testid="claim-proof" disabled={acting === c.id} onclick={() => addProof(c)}>Add proof</button>
      <button type="button" data-testid="claim-remind" disabled={acting === c.id} onclick={() => remind(c)}>Remind</button>
      <button type="button" data-testid="claim-waive" disabled={acting === c.id} onclick={() => waive(c)}>Waive late charge</button>
      <span>review assigned to <span data-testid="claim-review-assigned">{c.reviewAssignee ?? ''}</span></span>
      <label>Assign review to <input data-testid="claim-review-user" bind:value={reviewUsers[c.id]} oninput={() => delete claimErrors[c.id]} /></label>
      <button type="button" data-testid="claim-review-assign" disabled={acting === c.id} onclick={() => assignReview(c)}>Assign review</button>
      <label>Comment <input data-testid="claim-comment-text" bind:value={commentTexts[c.id]} oninput={() => delete claimErrors[c.id]} /></label>
      <button type="button" data-testid="claim-comment-add" disabled={acting === c.id} onclick={() => comment(c)}>Add comment</button>
      <label>Line <input data-testid="claim-line-label" bind:value={lineLabels[c.id]} oninput={() => delete claimErrors[c.id]} /></label>
      <label>Qty <input data-testid="claim-line-qty" inputmode="numeric" bind:value={lineQtys[c.id]} oninput={() => delete claimErrors[c.id]} /></label>
      <label>Unit <input data-testid="claim-line-unit" inputmode="decimal" bind:value={lineUnits[c.id]} oninput={() => delete claimErrors[c.id]} /></label>
      <button type="button" data-testid="claim-line-add" disabled={acting === c.id} onclick={() => addLine(c)}>Add line</button>
      <label>Move to
        <select data-testid="claim-reassign-to" bind:value={reassignTo[c.id]} onchange={() => delete claimErrors[c.id]}>
          <option value={null}>—</option>
          {#each others as o (o.id)}<option value={o.id}>{o.name}</option>{/each}
        </select>
      </label>
      <button type="button" data-testid="claim-reassign" disabled={acting === c.id} onclick={() => reassign(c)}>Move</button>
      <span>shared with <span data-testid="claim-shares">{sharesShown(c)}</span></span>
      <label>Share with
        <select data-testid="claim-share-select" bind:value={shareWith[c.id]} onchange={() => delete claimErrors[c.id]}>
          <option value={null}>—</option>
          {#each people.list as o (o.id)}<option value={o.id}>{o.name}</option>{/each}
        </select>
      </label>
      <label>Share % <input data-testid="claim-share-pct" inputmode="decimal" bind:value={sharePcts[c.id]} oninput={() => delete claimErrors[c.id]} /></label>
      <button type="button" data-testid="claim-share-add" disabled={acting === c.id} onclick={() => share(c)}>Share</button>
      {#if claimErrors[c.id]}<p role="alert" data-testid="claim-error">{claimErrors[c.id]}</p>{/if}
      <ol data-testid="claim-log" aria-label="Status log">
        {#each c.log as line, i (i)}<li data-testid="claim-log-line">{line}</li>{/each}
      </ol>
      <ol data-testid="claim-lines" aria-label="Lines">
        {#each c.lines ?? [] as line, i (i)}<li data-testid="claim-lines-line">{line}</li>{/each}
      </ol>
      <ol data-testid="claim-comments" aria-label="Comments">
        {#each c.comments ?? [] as line, i (i)}<li data-testid="claim-comments-line">{line}</li>{/each}
      </ol>
      <button type="button" data-testid="claim-timeline" onclick={() => showTimeline(c)}>Timeline</button>
      {#if timelines[c.id]}
        <ol aria-label="Timeline">
          {#each timelines[c.id] as line, i (i)}<li data-testid="claim-timeline-line">{line}</li>{/each}
        </ol>
      {/if}
    </li>
  {/each}
</ul>
