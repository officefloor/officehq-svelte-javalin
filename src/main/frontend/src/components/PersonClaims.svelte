<script lang="ts">
  import { figure } from '../state/locale.svelte';
  import {
    addClaim,
    updateClaim,
    lockClaim,
    unlockClaim,
    claims,
    changeClaimStatus,
    reassignClaim,
    resettleClaim,
    deferClaim,
    remindClaim,
    waiveClaim,
    assignClaimReview,
    holdClaim,
    shareClaim,
    claimTimeline,
    commentClaim,
    commentLine,
    addClaimLine,
    lineText,
    redateClaim,
    setClaimDueBy,
    addClaimProof,
    PROOF_KINDS,
    type ProofKind,
    splitClaim,
    settleClaimPart,
    isDeferred,
    isReviewLate,
    isPendingLate,
    claimsOf,
    claimSelection,
    setClaimSelected,
    AMOUNT,
    cents,
    logLine,
    type Claim,
    type ClaimAction,
    tagsShown,
  } from '../state/claims.svelte';
  import { claimDue, dueBy, isOverdue } from '../state/rates.svelte';
  import { periodOf } from '../state/periods.svelte';
  import { people, type Person } from '../state/people.svelte';
  import { session } from '../state/session.svelte';
  import { HttpError } from '../api/http';
  import { voidReasons, refreshVoidReasons } from '../state/voidReasons.svelte';
  import { templates, claimFromTemplate } from '../state/templates.svelte';
  import { policyVersionOn } from '../state/settings.svelte';

  let { person }: { person: Person } = $props();
  const personId = $derived(person.id);

  const list = $derived(claimsOf(personId));

  let amount = $state('');
  let date = $state('');
  let note = $state('');
  let corrects = $state('');
  let ref = $state('');
  let tags = $state('');
  let editingId = $state<number | null>(null);
  let error = $state('');
  // A submit waiting for its answer: another submit meanwhile is ignored, so it stores one record.
  let busy = false;
  // A refused status change, shown on the claim it belongs to.
  let actionError = $state<{ id: number; message: string } | null>(null);

  const ACTIONS: { action: ClaimAction; label: string }[] = [
    { action: 'open', label: 'Open' },
    { action: 'review', label: 'Review' },
    { action: 'settle', label: 'Settle' },
    { action: 'approve', label: 'Approve' },
    { action: 'void', label: 'Void' },
    { action: 'delete', label: 'Delete' },
    { action: 'restore', label: 'Restore' },
  ];

  // The reason typed for rejecting each pending claim, by claim id.
  let rejectReasons = $state<Record<number, string>>({});
  // The void reason chosen for each claim from the sheet's list, by claim id.
  let voidChoices = $state<Record<number, string>>({});
  // The as-of date typed to settle each claim at, by claim id (blank: the sheet's today).
  let settleDates = $state<Record<number, string>>({});

  function refusal(claim: Claim, action: ClaimAction): string {
    const on = (settleDates[claim.id] ?? '').trim();
    if (action === 'settle' && on)
      return `This claim cannot be settled as of ${on}: the date must be on or before the sheet's today and the claim must have existed then; nor can the user who opened it settle it, nor a role not allowed to settle.`;
    if (action === 'settle' && claim.status === 'OPEN' && isDeferred(claim))
      return `This claim is deferred until ${claim.deferredUntil}: it cannot be settled before then.`;
    // A due above the proof threshold needs a proof before it is settled or approved.
    const proof = claim.proofs === 0
      ? ' A claim whose due is above the proof threshold needs a proof first.'
      : ' A claim whose due is above the proof threshold needs a proof of each of the sheet\'s proof kinds first.';
    if (action === 'settle' && claim.status === 'OPEN')
      return 'This claim cannot be settled: the user who opened it cannot settle it, nor a role not allowed to settle.' + proof;
    if ((action === 'approve' || action === 'reject') && claim.status === 'PENDING')
      return action === 'approve'
        ? 'Only a steward or the person\'s approver, who did not open this claim, can approve it.' + proof
        : 'Only a steward or the person\'s approver can reject this claim.';
    if (action === 'review' && claim.status === 'REVIEW')
      return 'Only a steward can review this claim.';
    if (action === 'delete' && claim.status === 'DRAFT')
      return 'This claim cannot be deleted: it is in a closed period.';
    if (action === 'restore' && claim.status === 'DELETED')
      return 'A deleted claim can be restored only on the day it was deleted, and not in a closed period.';
    if (action === 'void' && claim.status === 'SETTLED')
      return 'Only a steward can void a settled claim, within 7 days of its settlement and not in a closed period.';
    return `A ${claim.status} claim cannot be changed that way, or your role may not ${action} a claim.`;
  }

  async function act(claim: Claim, action: ClaimAction): Promise<void> {
    actionError = null;
    const reason = (rejectReasons[claim.id] ?? '').trim();
    if (action === 'reject' && claim.status === 'PENDING' && !reason) {
      actionError = { id: claim.id, message: 'Type a reason for rejecting the claim.' };
      return;
    }
    const voidReason = voidChoices[claim.id] ?? '';
    if (action === 'void' && voidReasons.list.length > 0 && !voidReasons.list.some((r) => r.reason === voidReason)) {
      actionError = { id: claim.id, message: 'Choose a reason for voiding the claim.' };
      return;
    }
    try {
      await changeClaimStatus(
        claim.id,
        action,
        action === 'void' ? voidReason : action === 'settle' ? (settleDates[claim.id] ?? '').trim() : reason,
      );
      if (action === 'reject') delete rejectReasons[claim.id];
      if (action === 'void') {
        delete voidChoices[claim.id];
        if (voidReason) void refreshVoidReasons().catch(() => undefined);
      }
    } catch {
      actionError = { id: claim.id, message: refusal(claim, action) };
    } finally {
      // A typed settle date is for that one settle only.
      if (action === 'settle') delete settleDates[claim.id];
    }
  }

  async function resettle(claim: Claim): Promise<void> {
    actionError = null;
    try {
      await resettleClaim(claim.id);
    } catch {
      actionError = {
        id: claim.id,
        message:
          claim.status === 'SETTLED'
            ? 'Only a steward can re-settle this claim, and not in a closed period.'
            : `A ${claim.status} claim cannot be re-settled.`,
      };
    }
  }

  // The kind chosen for each claim's next proof, by claim id (none: a receipt).
  let proofKind = $state<Record<number, ProofKind | ''>>({});

  async function addProof(claim: Claim): Promise<void> {
    actionError = null;
    try {
      await addClaimProof(claim.id, proofKind[claim.id] || null);
      // The choice is for one proof: the next one is chosen afresh.
      proofKind[claim.id] = '';
    } catch {
      actionError = {
        id: claim.id,
        message:
          claim.status === 'SETTLED' || claim.status === 'VOID' || claim.status === 'DELETED'
            ? `A ${claim.status} claim cannot be given a proof.`
            : 'Could not add a proof: the claim is in a closed period.',
      };
    }
  }

  // The date typed to defer each claim until, by claim id.
  let deferUntil = $state<Record<number, string>>({});

  async function defer(claim: Claim): Promise<void> {
    actionError = null;
    const until = (deferUntil[claim.id] ?? '').trim();
    if (!/^\d{4}-\d{2}-\d{2}$/.test(until)) {
      actionError = { id: claim.id, message: 'Type the date to defer the claim until (yyyy-mm-dd).' };
      return;
    }
    try {
      await deferClaim(claim.id, until);
      delete deferUntil[claim.id];
    } catch {
      actionError = {
        id: claim.id,
        message:
          claim.status !== 'OPEN'
            ? `A ${claim.status} claim cannot be deferred.`
            : 'Could not defer the claim: the date must be after today, and the claim not in a closed period.',
      };
    }
  }

  async function remind(claim: Claim): Promise<void> {
    actionError = null;
    try {
      await remindClaim(claim.id);
    } catch {
      actionError = {
        id: claim.id,
        message:
          claim.status !== 'OPEN' && claim.status !== 'PENDING'
            ? `A ${claim.status} claim cannot be reminded.`
            : 'Could not remind the claim: it was already reminded today, or your role may not change the sheet.',
      };
    }
  }

  async function waive(claim: Claim): Promise<void> {
    actionError = null;
    try {
      await waiveClaim(claim.id);
    } catch {
      actionError = {
        id: claim.id,
        message:
          claim.status !== 'OPEN' && claim.status !== 'PENDING'
            ? `A ${claim.status} claim's late charge cannot be waived.`
            : claim.waived
              ? "The claim's late charge is already waived."
              : "Could not waive the claim's late charge: only a steward can.",
      };
    }
  }

  // The user typed to assign each claim's review to, by claim id.
  let reviewUser = $state<Record<number, string>>({});

  async function assignReview(claim: Claim): Promise<void> {
    actionError = null;
    const user = (reviewUser[claim.id] ?? '').trim();
    if (user === '') {
      actionError = { id: claim.id, message: 'Type the user to assign the review to.' };
      return;
    }
    try {
      await assignClaimReview(claim.id, user);
      delete reviewUser[claim.id];
    } catch {
      actionError = {
        id: claim.id,
        message:
          claim.status !== 'REVIEW'
            ? `A ${claim.status} claim has no review to assign.`
            : 'Could not assign the review: only a steward can.',
      };
    }
  }

  async function toggleHold(claim: Claim): Promise<void> {
    actionError = null;
    try {
      await holdClaim(claim.id);
    } catch {
      actionError = {
        id: claim.id,
        message:
          claim.status !== 'OPEN' && claim.status !== 'PENDING'
            ? `A ${claim.status} claim cannot be held or released.`
            : 'Could not hold or release the claim.',
      };
    }
  }

  // The timeline shown for each claim, by claim id: its audit lines, newest first, read on each show.
  let timelines = $state<Record<number, string[]>>({});
  // Each show of a claim's timeline replaces the one before: an older answer is dropped.
  const timelineRequests: Record<number, number> = {};

  async function showTimeline(claim: Claim): Promise<void> {
    actionError = null;
    const mine = (timelineRequests[claim.id] ?? 0) + 1;
    timelineRequests[claim.id] = mine;
    delete timelines[claim.id];
    try {
      const lines = await claimTimeline(claim.id);
      if (timelineRequests[claim.id] === mine) timelines[claim.id] = lines;
    } catch {
      if (timelineRequests[claim.id] === mine) {
        actionError = { id: claim.id, message: 'Could not read the claim timeline.' };
      }
    }
  }

  // The comment typed for each claim, by claim id.
  let commentText = $state<Record<number, string>>({});

  async function comment(claim: Claim): Promise<void> {
    actionError = null;
    const text = (commentText[claim.id] ?? '').trim();
    if (!text) {
      actionError = { id: claim.id, message: 'Type a comment for the claim.' };
      return;
    }
    try {
      await commentClaim(claim.id, text);
      commentText[claim.id] = '';
    } catch {
      actionError = { id: claim.id, message: 'Could not add the comment: your role may not change the sheet.' };
    }
  }

  // The line typed for each claim, by claim id.
  let lineInput = $state<Record<number, { label: string; qty: string; unit: string }>>({});

  function lineOf(id: number): { label: string; qty: string; unit: string } {
    return lineInput[id] ?? { label: '', qty: '', unit: '' };
  }

  function typeLine(claim: Claim, key: 'label' | 'qty' | 'unit', value: string): void {
    lineInput[claim.id] = { ...lineOf(claim.id), [key]: value };
    if (actionError?.id === claim.id) actionError = null;
  }

  async function addLine(claim: Claim): Promise<void> {
    actionError = null;
    const l = lineOf(claim.id);
    const label = l.label.trim();
    const qty = l.qty.trim();
    const unit = l.unit.trim();
    if (!label) {
      actionError = { id: claim.id, message: 'Type a label for the line.' };
      return;
    }
    if (!/^\d+$/.test(qty) || Number(qty) < 1) {
      actionError = { id: claim.id, message: "A line's quantity is a whole number of at least 1." };
      return;
    }
    if (!AMOUNT.test(unit) || unit.startsWith('-')) {
      actionError = { id: claim.id, message: "A line's unit amount has up to two decimals." };
      return;
    }
    if (claim.status !== 'DRAFT') {
      actionError = { id: claim.id, message: `A ${claim.status} claim cannot be edited.` };
      return;
    }
    try {
      await addClaimLine(claim.id, { label, qty, unit });
      delete lineInput[claim.id];
    } catch (e) {
      const title = e instanceof HttpError ? (e.body as { title?: string } | null)?.title : undefined;
      actionError = {
        id: claim.id,
        message:
          e instanceof HttpError && e.status === 403
            ? 'A viewer cannot edit a claim.'
            : (title ?? 'Could not add the line.'),
      };
    }
  }

  // The new date typed for each claim, by claim id.
  let redateTo = $state<Record<number, string>>({});

  async function redate(claim: Claim): Promise<void> {
    actionError = null;
    const to = (redateTo[claim.id] ?? '').trim();
    if (!/^\d{4}-\d{2}-\d{2}$/.test(to)) {
      actionError = { id: claim.id, message: 'Type the new date for the claim (yyyy-mm-dd).' };
      return;
    }
    try {
      await redateClaim(claim.id, to);
      delete redateTo[claim.id];
    } catch {
      actionError = {
        id: claim.id,
        message:
          claim.status !== 'OPEN' && claim.status !== 'PENDING'
            ? `A ${claim.status} claim cannot be re-dated.`
            : "Could not re-date the claim: only a steward can, not a claim due by a date in a closed period, nor after the person's retirement.",
      };
    }
  }

  // The new due-by typed for each claim, by claim id.
  let dueByTo = $state<Record<number, string>>({});

  async function setDueBy(claim: Claim): Promise<void> {
    actionError = null;
    const to = (dueByTo[claim.id] ?? '').trim();
    if (!/^\d{4}-\d{2}-\d{2}$/.test(to)) {
      actionError = { id: claim.id, message: 'Type the new due-by for the claim (yyyy-mm-dd).' };
      return;
    }
    try {
      await setClaimDueBy(claim.id, to);
      delete dueByTo[claim.id];
    } catch {
      actionError = {
        id: claim.id,
        message:
          claim.status !== 'DRAFT' && claim.status !== 'OPEN' && claim.status !== 'PENDING'
            ? `A ${claim.status} claim's due-by cannot be set.`
            : "Could not set the claim's due-by: only a steward can, and not to or from a date in a closed period.",
      };
    }
  }

  // The amount typed to split off each claim, by claim id.
  let splitAmount = $state<Record<number, string>>({});

  async function split(claim: Claim): Promise<void> {
    actionError = null;
    const a = (splitAmount[claim.id] ?? '').trim();
    if (!/^(\d+(\.\d{1,2})?|\.\d{1,2})$/.test(a) || cents(a) <= 0 || cents(a) >= cents(claim.amount)) {
      actionError = { id: claim.id, message: "Type an amount above 0.00 and below the claim's amount to split off." };
      return;
    }
    try {
      await splitClaim(claim.id, a);
      delete splitAmount[claim.id];
    } catch {
      actionError = {
        id: claim.id,
        message:
          claim.status !== 'OPEN'
            ? `A ${claim.status} claim cannot be split.`
            : 'Could not split the claim: not a deferred claim, nor one in a closed period, nor by a role that may not open a claim.',
      };
    }
  }

  // The amount typed to settle off each claim, by claim id.
  let settlePartAmount = $state<Record<number, string>>({});

  async function settlePart(claim: Claim): Promise<void> {
    actionError = null;
    const a = (settlePartAmount[claim.id] ?? '').trim();
    if (!/^(\d+(\.\d{1,2})?|\.\d{1,2})$/.test(a) || cents(a) <= 0 || cents(a) >= cents(claim.amount)) {
      actionError = { id: claim.id, message: "Type an amount above 0.00 and below the claim's amount to settle." };
      return;
    }
    try {
      await settleClaimPart(claim.id, a);
      delete settlePartAmount[claim.id];
    } catch {
      actionError = {
        id: claim.id,
        message:
          claim.status !== 'OPEN'
            ? `A ${claim.status} claim cannot be part-settled.`
            : 'Could not settle part of the claim: it could not be split, or the part could not be settled by you.',
      };
    }
  }

  // The amount typed in each claim's own row, by claim id.
  let inlineAmount = $state<Record<number, string>>({});

  /** Saves a DRAFT's amount typed in its row, by the claim form's rules (the rest stays as it is). */
  async function saveInline(claim: Claim): Promise<void> {
    actionError = null;
    const a = (inlineAmount[claim.id] ?? '').trim();
    if (!AMOUNT.test(a)) {
      actionError = { id: claim.id, message: 'Type an amount with up to two decimals.' };
      return;
    }
    const k = (claim.corrects ?? '').trim();
    if (a.startsWith('-') && Number(a) < 0 && !/^(\d+|\S.*-\d+)$/.test(k)) {
      actionError = {
        id: claim.id,
        message: 'A negative amount is a correction: only a claim that corrects a settled claim can have one.',
      };
      return;
    }
    if (claim.status !== 'DRAFT') {
      actionError = { id: claim.id, message: `A ${claim.status} claim cannot be edited.` };
      return;
    }
    try {
      await updateClaim(claim.id, { amount: a, date: claim.date, note: claim.note, corrects: k, ref: claim.ref ?? '', tags: claim.tags ?? '' });
      delete inlineAmount[claim.id];
    } catch (e) {
      const title = e instanceof HttpError ? (e.body as { title?: string } | null)?.title : undefined;
      actionError = {
        id: claim.id,
        message:
          e instanceof HttpError && e.status === 403
            ? 'A viewer cannot edit a claim.'
            : `This claim cannot be edited${title ? `: ${title}` : ' now'}.`,
      };
    }
  }

  // The person chosen to move each claim to, by claim id.
  let reassignTo = $state<Record<number, string>>({});

  async function reassign(claim: Claim): Promise<void> {
    actionError = null;
    const to = Number(reassignTo[claim.id] ?? '');
    if (!to) {
      actionError = { id: claim.id, message: 'Choose the person to move the claim to.' };
      return;
    }
    try {
      await reassignClaim(claim.id, to);
      delete reassignTo[claim.id];
    } catch {
      actionError = {
        id: claim.id,
        message:
          claim.status === 'SETTLED' || claim.status === 'VOID'
            ? `A ${claim.status} claim cannot be moved.`
            : 'Could not move the claim: only a role allowed to reassign can, to another person.',
      };
    }
  }

  // The person and share typed to share each claim with, by claim id.
  let shareWith = $state<Record<number, string>>({});
  let sharePct = $state<Record<number, string>>({});
  const SHARE = /^\d{1,3}(\.\d{1,2})?$/;

  /** The claim's holders as shown: `<name> <share>`, comma and space separated. */
  function sharesShown(claim: Claim): string {
    return (claim.shares ?? [])
      .map((s) => `${people.list.find((p) => p.id === s.personId)?.name ?? '?'} ${s.share}`)
      .join(', ');
  }

  async function share(claim: Claim): Promise<void> {
    actionError = null;
    const to = Number(shareWith[claim.id] ?? '');
    const pct = (sharePct[claim.id] ?? '').trim();
    if (!to) {
      actionError = { id: claim.id, message: 'Choose the person to share the claim with.' };
      return;
    }
    if (!SHARE.test(pct) || cents(pct) <= 0) {
      actionError = { id: claim.id, message: 'A share is a percent with up to two decimals, more than 0.00.' };
      return;
    }
    try {
      await shareClaim(claim.id, to, pct);
      delete sharePct[claim.id];
    } catch {
      actionError = {
        id: claim.id,
        message:
          claim.status === 'SETTLED' || claim.status === 'VOID' || claim.status === 'DELETED'
            ? `A ${claim.status} claim cannot be shared.`
            : 'Could not share the claim: the person already holds a share, or the shares would total more than 100.00.',
      };
    }
  }

  function reset(): void {
    amount = '';
    date = '';
    note = '';
    corrects = '';
    ref = '';
    tags = '';
    editingId = null;
  }

  function fillEditor(claim: Claim): void {
    editingId = claim.id;
    amount = claim.amount;
    date = claim.date;
    note = claim.note;
    corrects = claim.corrects ?? '';
    ref = claim.ref ?? '';
    tags = claim.tags ?? '';
  }

  // An editor this user held open (the claim locked by them) is open again when the sheet is loaded.
  {
    const held = list.find((c) => c.status === 'DRAFT' && claims.locks[c.id] === session.user);
    if (held) fillEditor(held);
  }

  // The editor closes once its lock is gone (the sheet's today changed).
  $effect(() => {
    if (editingId !== null && claims.locks[editingId] !== session.user) reset();
  });

  async function openEditor(claim: Claim): Promise<void> {
    error = '';
    actionError = null;
    // Only a DRAFT can be edited: to change an open claim, void it and add a new one.
    if (claim.status !== 'DRAFT') {
      actionError = { id: claim.id, message: `A ${claim.status} claim cannot be edited.` };
      return;
    }
    // The editor opens at once with the claim's values, so what is typed straight after is kept;
    // it closes again (back to the editor open before) when the lock is refused.
    const previous = editingId;
    const held = claims.locks[claim.id];
    claims.locks[claim.id] = session.user;
    fillEditor(claim);
    try {
      await lockClaim(claim.id);
    } catch (e) {
      if (claims.locks[claim.id] === session.user) {
        if (held === undefined) delete claims.locks[claim.id];
        else claims.locks[claim.id] = held;
      }
      if (editingId === claim.id) {
        reset();
        const back = previous === null ? undefined : list.find((c) => c.id === previous);
        if (back && claims.locks[back.id] === session.user) fillEditor(back);
      }
      const title = e instanceof HttpError ? (e.body as { title?: string } | null)?.title : undefined;
      actionError = {
        id: claim.id,
        message:
          e instanceof HttpError && e.status === 403
            ? 'A viewer cannot edit a claim.'
            : `This claim cannot be edited${title ? `: ${title}` : ' now'}.`,
      };
      return;
    }
    if (previous !== null && previous !== claim.id) void unlockClaim(previous).catch(() => undefined);
  }

  function cancel(): void {
    error = '';
    if (editingId !== null) void unlockClaim(editingId).catch(() => undefined);
    reset();
  }

  // The template chosen to add a claim from.
  let templateName = $state('');

  async function addFromTemplate(): Promise<void> {
    if (busy) return;
    error = '';
    actionError = null;
    if (!templates.list.some((t) => t.name === templateName)) {
      error = 'Choose a template.';
      return;
    }
    busy = true;
    try {
      await claimFromTemplate(personId, templateName);
    } catch (e) {
      const title = e instanceof HttpError ? (e.body as { title?: string } | null)?.title : undefined;
      error = `Could not add the claim from the template${title ? `: ${title}` : '.'}`;
    } finally {
      busy = false;
    }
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
    if (a.startsWith('-') && Number(a) < 0 && !/^(\d+|\S.*-\d+)$/.test(k)) {
      error = 'A negative amount is a correction: type the number of the settled claim it corrects.';
      return;
    }
    if (date.trim() && !/^\d{4}-\d{2}-\d{2}$/.test(date.trim())) {
      error = 'Type a date (yyyy-mm-dd), or leave it blank for today.';
      return;
    }
    const input = { amount: a, date: date.trim(), note: note.trim(), corrects: k, ref: ref.trim(), tags: tags.trim() };
    busy = true;
    try {
      if (editingId === null) await addClaim(personId, input);
      else await updateClaim(editingId, input);
      reset();
    } catch (e) {
      const title = e instanceof HttpError ? (e.body as { title?: string } | null)?.title : undefined;
      error = `${editingId === null ? 'Could not add the claim' : 'Could not save the claim'}${title ? `: ${title}` : '.'}`;
      // A save the stored claim refuses (409) cannot go through as typed: the editor closes, its
      // lock released, and the form is back to adding (the error stays until the form changes).
      if (editingId !== null && e instanceof HttpError && e.status === 409) {
        const closing = editingId;
        void unlockClaim(closing).catch(() => undefined);
        reset();
      }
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
    <input data-testid="claim-form-corrects" bind:value={corrects} oninput={() => (error = '')} />
  </label>
  <label>
    Reference
    <input data-testid="claim-form-ref" bind:value={ref} oninput={() => (error = '')} />
  </label>
  <label>
    Tags
    <input data-testid="claim-form-tags" bind:value={tags} oninput={() => (error = '')} />
  </label>
  <button type="submit" data-testid="claim-form-submit">{editingId === null ? 'Add claim' : 'Save claim'}</button>
  {#if error}<p data-testid="claim-form-error" role="alert">{error}</p>{/if}
</form>

<div data-testid="claim-template">
  <select data-testid="claim-template-select" bind:value={templateName} onchange={() => (error = '')}>
    <option value="">Template…</option>
    {#each templates.list as t (t.name)}
      <option value={t.name}>{t.name}</option>
    {/each}
  </select>
  <button type="button" data-testid="claim-template-add" onclick={addFromTemplate}>Add from template</button>
</div>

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
        <td data-testid="claim-amount">{figure(claim.amount)}</td>
        <td data-testid="claim-date">{claim.date}</td>
        <td data-testid="claim-note">{claim.note}</td>
        <td data-testid="claim-corrects">{claim.corrects ?? ''}</td>
        <td data-testid="claim-ref">{claim.ref ?? ''}</td>
        <td data-testid="claim-tags">{tagsShown(claim)}</td>
        <td data-testid="claim-due">{figure(claimDue(claim, person))}</td>
        <td data-testid="claim-policy" title="Policy version in force on the claim's date">{policyVersionOn(claim.date)}</td>
        <td data-testid="claim-status">{claim.status}</td>
        <td data-testid="claim-opened-by">{claim.openedBy ?? ''}</td>
        <td data-testid="claim-stated">{claim.stated ? 'yes' : 'no'}</td>
        <td data-testid="claim-period">{periodOf(claim.dueBy)?.name ?? ''}</td>
        <td data-testid="claim-due-by">{dueBy(claim)}</td>
        <td data-testid="claim-overdue">{isOverdue(claim) ? 'yes' : 'no'}</td>
        <td data-testid="claim-review-late">{isReviewLate(claim) ? 'yes' : 'no'}</td>
        <td data-testid="claim-pending-late">{isPendingLate(claim) ? 'yes' : 'no'}</td>
        <td data-testid="claim-deferred">{isDeferred(claim) ? 'yes' : 'no'}</td>
        <td data-testid="claim-deferred-until">{claim.deferredUntil ?? ''}</td>
        <td data-testid="claim-reminded">{claim.remindedOn ?? ''}</td>
        <td data-testid="claim-batch">{claim.batch ?? ''}</td>
        <td data-testid="claim-proofs">{claim.proofs}</td>
        <td data-testid="claim-proofs-receipt">{claim.proofReceipts}</td>
        <td data-testid="claim-proofs-photo">{claim.proofPhotos}</td>
        <td data-testid="claim-split-from">{claim.splitFrom ?? ''}</td>
        <td data-testid="claim-late-entry">{claim.lateEntry ? 'yes' : 'no'}</td>
        <td data-testid="claim-waived">{claim.waived ? 'yes' : 'no'}</td>
        <td data-testid="claim-held">{claim.held ? 'yes' : 'no'}</td>
        <td data-testid="claim-review-assigned">{claim.reviewUser ?? ''}</td>
        <td data-testid="claim-shares">{sharesShown(claim)}</td>
        <td>
          <ol data-testid="claim-log">
            {#each claim.log as entry, i (i)}
              <li data-testid="claim-log-line">{logLine(entry)}</li>
            {/each}
          </ol>
        </td>
        <td>
          <button type="button" data-testid="claim-timeline" onclick={() => showTimeline(claim)}>Timeline</button>
          <ol data-testid="claim-timeline-lines">
            {#each timelines[claim.id] ?? [] as line, i (i)}
              <li data-testid="claim-timeline-line">{line}</li>
            {/each}
          </ol>
        </td>
        <td>
          <ol data-testid="claim-comments">
            {#each claim.comments as c, i (i)}
              <li data-testid="claim-comments-line">{commentLine(c)}</li>
            {/each}
          </ol>
          <input
            data-testid="claim-comment-text"
            aria-label="Comment"
            placeholder="Comment"
            value={commentText[claim.id] ?? ''}
            oninput={(e) => {
              commentText[claim.id] = e.currentTarget.value;
              if (actionError?.id === claim.id) actionError = null;
            }}
          />
          <button type="button" data-testid="claim-comment-add" onclick={() => comment(claim)}>Comment</button>
        </td>
        <td>
          <ol data-testid="claim-lines">
            {#each claim.lines as l, i (i)}
              <li data-testid="claim-lines-line">{lineText(l)}</li>
            {/each}
          </ol>
          <input
            data-testid="claim-line-label"
            aria-label="Line label"
            placeholder="Label"
            value={lineOf(claim.id).label}
            oninput={(e) => typeLine(claim, 'label', e.currentTarget.value)}
          />
          <input
            data-testid="claim-line-qty"
            aria-label="Line quantity"
            placeholder="Qty"
            inputmode="numeric"
            value={lineOf(claim.id).qty}
            oninput={(e) => typeLine(claim, 'qty', e.currentTarget.value)}
          />
          <input
            data-testid="claim-line-unit"
            aria-label="Line unit amount"
            placeholder="Unit"
            inputmode="decimal"
            value={lineOf(claim.id).unit}
            oninput={(e) => typeLine(claim, 'unit', e.currentTarget.value)}
          />
          <button type="button" data-testid="claim-line-add" onclick={() => addLine(claim)}>Add line</button>
        </td>
        <td>
          {#each ACTIONS as { action, label } (action)}
            <button type="button" data-testid="claim-{action}" onclick={() => act(claim, action)}>{label}</button>
            {#if action === 'settle'}
              <input
                type="date"
                data-testid="claim-settle-date"
                aria-label="Settle as of"
                value={settleDates[claim.id] ?? ''}
                oninput={(e) => {
                  settleDates[claim.id] = e.currentTarget.value;
                  if (actionError?.id === claim.id) actionError = null;
                }}
              />
            {/if}
          {/each}
          <select
            data-testid="claim-void-reason"
            aria-label="Reason for voiding"
            value={voidChoices[claim.id] ?? ''}
            onchange={(e) => {
              voidChoices[claim.id] = e.currentTarget.value;
              if (actionError?.id === claim.id) actionError = null;
            }}
          >
            <option value="">No reason</option>
            {#each voidReasons.list as r (r.reason)}
              <option value={r.reason}>{r.reason}</option>
            {/each}
          </select>
          <button type="button" data-testid="claim-resettle" onclick={() => resettle(claim)}>Re-settle</button>
          <input
            data-testid="claim-reject-reason"
            aria-label="Reason for rejecting"
            placeholder="Reason"
            value={rejectReasons[claim.id] ?? ''}
            oninput={(e) => {
              rejectReasons[claim.id] = e.currentTarget.value;
              if (actionError?.id === claim.id) actionError = null;
            }}
          />
          <button type="button" data-testid="claim-reject" onclick={() => act(claim, 'reject')}>Reject</button>
          <input
            type="date"
            data-testid="claim-defer-date"
            aria-label="Defer until"
            value={deferUntil[claim.id] ?? ''}
            oninput={(e) => {
              deferUntil[claim.id] = e.currentTarget.value;
              if (actionError?.id === claim.id) actionError = null;
            }}
          />
          <button type="button" data-testid="claim-defer" onclick={() => defer(claim)}>Defer</button>
          <button type="button" data-testid="claim-remind" onclick={() => remind(claim)}>Remind</button>
          <button type="button" data-testid="claim-waive" onclick={() => waive(claim)}>Waive late charge</button>
          <input
            data-testid="claim-review-user"
            aria-label="Assign review to"
            placeholder="Reviewer"
            value={reviewUser[claim.id] ?? ''}
            oninput={(e) => {
              reviewUser[claim.id] = e.currentTarget.value;
              if (actionError?.id === claim.id) actionError = null;
            }}
          />
          <button type="button" data-testid="claim-review-assign" onclick={() => assignReview(claim)}>Assign review</button>
          <button type="button" data-testid="claim-hold" onclick={() => toggleHold(claim)}>{claim.held ? 'Release' : 'Hold'}</button>
          <input
            type="date"
            data-testid="claim-date-new"
            aria-label="New date"
            value={redateTo[claim.id] ?? ''}
            oninput={(e) => {
              redateTo[claim.id] = e.currentTarget.value;
              if (actionError?.id === claim.id) actionError = null;
            }}
          />
          <button type="button" data-testid="claim-redate" onclick={() => redate(claim)}>Re-date</button>
          <input
            type="date"
            data-testid="claim-due-by-new"
            aria-label="New due-by"
            value={dueByTo[claim.id] ?? ''}
            oninput={(e) => {
              dueByTo[claim.id] = e.currentTarget.value;
              if (actionError?.id === claim.id) actionError = null;
            }}
          />
          <button type="button" data-testid="claim-set-due-by" onclick={() => setDueBy(claim)}>Set due-by</button>
          <select
            data-testid="claim-proof-kind"
            aria-label="Proof kind"
            value={proofKind[claim.id] ?? ''}
            onchange={(e) => {
              proofKind[claim.id] = e.currentTarget.value as ProofKind | '';
              if (actionError?.id === claim.id) actionError = null;
            }}
          >
            <option value="">Kind (receipt)</option>
            {#each PROOF_KINDS as kind (kind)}
              <option value={kind}>{kind}</option>
            {/each}
          </select>
          <button type="button" data-testid="claim-proof" onclick={() => addProof(claim)}>Add proof</button>
          <input
            data-testid="claim-split-amount"
            aria-label="Amount to split off"
            placeholder="Split amount"
            inputmode="decimal"
            value={splitAmount[claim.id] ?? ''}
            oninput={(e) => {
              splitAmount[claim.id] = e.currentTarget.value;
              if (actionError?.id === claim.id) actionError = null;
            }}
          />
          <button type="button" data-testid="claim-split" onclick={() => split(claim)}>Split</button>
          <input
            data-testid="claim-settle-part-amount"
            aria-label="Amount to settle"
            placeholder="Settle part"
            inputmode="decimal"
            value={settlePartAmount[claim.id] ?? ''}
            oninput={(e) => {
              settlePartAmount[claim.id] = e.currentTarget.value;
              if (actionError?.id === claim.id) actionError = null;
            }}
          />
          <button type="button" data-testid="claim-settle-part" onclick={() => settlePart(claim)}>Settle part</button>
          <select
            data-testid="claim-reassign-to"
            aria-label="Move to"
            value={reassignTo[claim.id] ?? ''}
            onchange={(e) => {
              reassignTo[claim.id] = e.currentTarget.value;
              if (actionError?.id === claim.id) actionError = null;
            }}
          >
            <option value="">Move to…</option>
            {#each people.list.filter((p) => p.id !== personId) as other (other.id)}
              <option value={String(other.id)}>{other.name}</option>
            {/each}
          </select>
          <button type="button" data-testid="claim-reassign" onclick={() => reassign(claim)}>Move</button>
          <select
            data-testid="claim-share-select"
            aria-label="Share with"
            value={shareWith[claim.id] ?? ''}
            onchange={(e) => {
              shareWith[claim.id] = e.currentTarget.value;
              if (actionError?.id === claim.id) actionError = null;
            }}
          >
            <option value="">Share with…</option>
            {#each people.list.filter((p) => p.id !== personId) as other (other.id)}
              <option value={String(other.id)}>{other.name}</option>
            {/each}
          </select>
          <input
            data-testid="claim-share-pct"
            aria-label="Share percent"
            placeholder="Share %"
            inputmode="decimal"
            value={sharePct[claim.id] ?? ''}
            oninput={(e) => {
              sharePct[claim.id] = e.currentTarget.value;
              if (actionError?.id === claim.id) actionError = null;
            }}
          />
          <button type="button" data-testid="claim-share-add" onclick={() => share(claim)}>Share</button>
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
          <input
            data-testid="claim-inline-amount"
            aria-label="New amount"
            placeholder="Amount"
            inputmode="decimal"
            value={inlineAmount[claim.id] ?? ''}
            oninput={(e) => {
              inlineAmount[claim.id] = e.currentTarget.value;
              if (actionError?.id === claim.id) actionError = null;
            }}
          />
          <button type="button" data-testid="claim-inline-save" onclick={() => saveInline(claim)}>Save amount</button>
        </td>
      </tr>
    {/each}
  </tbody>
</table>
