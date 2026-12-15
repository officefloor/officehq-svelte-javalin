<script lang="ts">
  import { fig } from '../locale.svelte';
  import { PROOF_KINDS, policyVersionOn, type ProofKind } from '../settings.svelte';
  import { untrack } from 'svelte';
  import {
    addClaim,
    updateClaim,
    lockClaim,
    unlockClaim,
    changeClaimStatus,
    reassignClaim,
    resettleClaim,
    deferClaim,
    redateClaim,
    setClaimDueBy,
    addClaimProof,
    addClaimComment,
    commentText,
    addClaimLine,
    lineText,
    remindClaim,
    waiveClaim,
    assignClaimReview,
    holdClaim,
    shareClaim,
    sharesText,
    claimTimeline,
    splitClaim,
    settlePartClaim,
    cents,
    deferred,
    shownDeferred,
    reassignable,
    actionAllowed,
    claimsOf,
    dueBy,
    tagsText,
    logText,
    overdue,
    reviewLate,
    pendingLate,
    deferredNow,
    validAmount,
    isCorrection,
    claimSelection,
    toggleSelected,
    type Claim,
    type ClaimAction,
  } from '../claims.svelte';
  import { claimDueCents, dueText } from '../rates.svelte';
  import { periodOf } from '../periods.svelte';
  import { people, type GradeFrom } from '../people.svelte';
  import { session } from '../session.svelte';
  import { HttpError } from '../api/http';
  import { voidReasons } from '../voidReasons.svelte';
  import { templates, addClaimFromTemplate } from '../templates.svelte';

  let { sheet, personId, grades }: { sheet: string; personId: number; grades: GradeFrom[] } = $props();

  const list = $derived(claimsOf(personId));

  let editingId = $state<number | null>(null);
  let amount = $state('');
  let date = $state('');
  let note = $state('');
  let corrects = $state('');
  let ref = $state('');
  let tags = $state('');
  let error = $state('');
  let saving = $state(false);
  /** The refused status change, per claim id; cleared by the next action on that claim. */
  let claimErrors = $state<Record<number, string>>({});

  const ACTIONS: { action: ClaimAction; label: string }[] = [
    { action: 'open', label: 'Open' },
    { action: 'settle', label: 'Settle' },
    { action: 'approve', label: 'Approve' },
    { action: 'review', label: 'Review' },
    { action: 'void', label: 'Void' },
    { action: 'delete', label: 'Delete' },
    { action: 'restore', label: 'Restore' },
  ];

  /** The person picked to move each claim to, by claim id. */
  let reassignTo = $state<Record<number, string>>({});
  const others = $derived(people.list.filter((p) => p.id !== personId));

  async function reassign(c: Claim): Promise<void> {
    delete claimErrors[c.id];
    const to = Number(reassignTo[c.id] ?? '');
    if (!to) {
      claimErrors[c.id] = 'Pick the person to move the claim to.';
      return;
    }
    if (!reassignable(c)) {
      claimErrors[c.id] = `A ${c.status} claim cannot be moved to another person.`;
      return;
    }
    try {
      await reassignClaim(sheet, c.id, to);
      delete reassignTo[c.id];
    } catch (e) {
      const title = e instanceof HttpError && e.status === 409 ? (e.body as { title?: unknown } | null)?.title : null;
      claimErrors[c.id] = typeof title === 'string' && title !== '' ? `Refused: ${title}.` : 'That move was refused.';
    }
  }

  async function resettle(c: Claim): Promise<void> {
    delete claimErrors[c.id];
    if (c.status !== 'SETTLED') {
      claimErrors[c.id] = `A ${c.status} claim cannot be re-settled.`;
      return;
    }
    try {
      await resettleClaim(sheet, c.id);
    } catch (e) {
      const title = e instanceof HttpError && e.status === 409 ? (e.body as { title?: unknown } | null)?.title : null;
      claimErrors[c.id] = typeof title === 'string' && title !== '' ? `Refused: ${title}.` : 'That re-settle was refused.';
    }
  }

  /** The date typed to defer each claim until, by claim id. */
  let deferDates = $state<Record<number, string>>({});

  async function defer(c: Claim): Promise<void> {
    delete claimErrors[c.id];
    const until = (deferDates[c.id] ?? '').trim();
    if (!/^\d{4}-\d{2}-\d{2}$/.test(until)) {
      claimErrors[c.id] = 'Give the date to defer the claim until, yyyy-mm-dd.';
      return;
    }
    if (c.status !== 'OPEN') {
      claimErrors[c.id] = `A ${c.status} claim cannot be deferred.`;
      return;
    }
    if (session.today !== null && until <= session.today) {
      claimErrors[c.id] = 'A claim can be deferred only to a date after the sheet\'s today.';
      return;
    }
    try {
      await deferClaim(sheet, c.id, until);
      delete deferDates[c.id];
    } catch (e) {
      const title = e instanceof HttpError && e.status === 409 ? (e.body as { title?: unknown } | null)?.title : null;
      claimErrors[c.id] = typeof title === 'string' && title !== '' ? `Refused: ${title}.` : 'That deferral was refused.';
    }
  }

  /** The new due-by typed for each claim, by claim id. */
  let dueBys = $state<Record<number, string>>({});

  async function setDueBy(c: Claim): Promise<void> {
    delete claimErrors[c.id];
    const to = (dueBys[c.id] ?? '').trim();
    if (!/^\d{4}-\d{2}-\d{2}$/.test(to)) {
      claimErrors[c.id] = 'Give the new due-by of the claim, yyyy-mm-dd.';
      return;
    }
    if (c.status !== 'DRAFT' && c.status !== 'OPEN' && c.status !== 'PENDING') {
      claimErrors[c.id] = `A ${c.status} claim's due-by cannot be set.`;
      return;
    }
    try {
      await setClaimDueBy(sheet, c.id, to);
      delete dueBys[c.id];
    } catch (e) {
      const title = e instanceof HttpError && (e.status === 409 || e.status === 400) ? (e.body as { title?: unknown } | null)?.title : null;
      claimErrors[c.id] = typeof title === 'string' && title !== '' ? `Refused: ${title}.` : 'Setting that due-by was refused.';
    }
  }

  /** The new date typed for each claim, by claim id. */
  let redates = $state<Record<number, string>>({});

  async function redate(c: Claim): Promise<void> {
    delete claimErrors[c.id];
    const to = (redates[c.id] ?? '').trim();
    if (!/^\d{4}-\d{2}-\d{2}$/.test(to)) {
      claimErrors[c.id] = 'Give the new date of the claim, yyyy-mm-dd.';
      return;
    }
    if (c.status !== 'OPEN' && c.status !== 'PENDING') {
      claimErrors[c.id] = `A ${c.status} claim cannot be re-dated.`;
      return;
    }
    try {
      await redateClaim(sheet, c.id, to);
      delete redates[c.id];
    } catch (e) {
      const title = e instanceof HttpError && (e.status === 409 || e.status === 400) ? (e.body as { title?: unknown } | null)?.title : null;
      claimErrors[c.id] = typeof title === 'string' && title !== '' ? `Refused: ${title}.` : 'That re-date was refused.';
    }
  }

  /** The amount typed to split off each claim, by claim id. */
  let splitAmounts = $state<Record<number, string>>({});

  async function split(c: Claim): Promise<void> {
    delete claimErrors[c.id];
    const part = (splitAmounts[c.id] ?? '').trim();
    if (!/^\d+(\.\d{1,2})?$/.test(part)) {
      claimErrors[c.id] = 'Give the amount to split off, a number with up to two decimals.';
      return;
    }
    if (c.status !== 'OPEN') {
      claimErrors[c.id] = `A ${c.status} claim cannot be split.`;
      return;
    }
    if (deferredNow(c)) {
      claimErrors[c.id] = 'A deferred claim cannot be split.';
      return;
    }
    if (cents(part) <= 0 || cents(part) >= cents(c.amount)) {
      claimErrors[c.id] = 'The amount split off must be more than 0.00 and less than the claim\'s amount.';
      return;
    }
    try {
      await splitClaim(sheet, c.id, part);
      delete splitAmounts[c.id];
    } catch (e) {
      const title = e instanceof HttpError && e.status === 409 ? (e.body as { title?: unknown } | null)?.title : null;
      claimErrors[c.id] = typeof title === 'string' && title !== '' ? `Refused: ${title}.` : 'That split was refused.';
    }
  }

  /** The amount typed to part-settle off each claim, by claim id. */
  let settlePartAmounts = $state<Record<number, string>>({});

  async function settlePart(c: Claim): Promise<void> {
    delete claimErrors[c.id];
    const part = (settlePartAmounts[c.id] ?? '').trim();
    if (!/^\d+(\.\d{1,2})?$/.test(part)) {
      claimErrors[c.id] = 'Give the amount to settle, a number with up to two decimals.';
      return;
    }
    if (c.status !== 'OPEN') {
      claimErrors[c.id] = `A ${c.status} claim cannot be part-settled.`;
      return;
    }
    if (deferredNow(c)) {
      claimErrors[c.id] = 'A deferred claim cannot be part-settled.';
      return;
    }
    if (c.openedBy !== null && c.openedBy === session.user) {
      claimErrors[c.id] = 'The user who opened a claim cannot settle it.';
      return;
    }
    if (cents(part) <= 0 || cents(part) >= cents(c.amount)) {
      claimErrors[c.id] = 'The amount settled must be more than 0.00 and less than the claim\'s amount.';
      return;
    }
    try {
      await settlePartClaim(sheet, c.id, part);
      delete settlePartAmounts[c.id];
    } catch (e) {
      const title = e instanceof HttpError && (e.status === 409 || e.status === 400) ? (e.body as { title?: unknown } | null)?.title : null;
      claimErrors[c.id] = typeof title === 'string' && title !== '' ? `Refused: ${title}.` : 'That part-settle was refused.';
    }
  }

  /** The comment being written on each claim, by claim id. */
  let commentTexts = $state<Record<number, string>>({});

  async function addComment(c: Claim): Promise<void> {
    delete claimErrors[c.id];
    const text = (commentTexts[c.id] ?? '').trim();
    if (text === '') {
      claimErrors[c.id] = 'A comment cannot be empty.';
      return;
    }
    try {
      await addClaimComment(sheet, c.id, text);
      delete commentTexts[c.id];
    } catch (e) {
      const title = e instanceof HttpError ? (e.body as { title?: unknown } | null)?.title : null;
      claimErrors[c.id] = typeof title === 'string' && title !== '' ? `Refused: ${title}.` : 'That comment was refused.';
    }
  }

  /** The line being written on each claim, by claim id. */
  let lineInputs = $state<Record<number, { label: string; qty: string; unit: string }>>({});

  function lineInput(id: number): { label: string; qty: string; unit: string } {
    return lineInputs[id] ?? { label: '', qty: '', unit: '' };
  }

  function setLineInput(id: number, key: 'label' | 'qty' | 'unit', value: string): void {
    lineInputs[id] = { ...lineInput(id), [key]: value };
    delete claimErrors[id];
  }

  /** Adds a line to a DRAFT claim; the store decides (status, closed period, another user's lock). */
  async function addLine(c: Claim): Promise<void> {
    delete claimErrors[c.id];
    const f = lineInput(c.id);
    const label = f.label.trim();
    const qty = f.qty.trim();
    const unit = f.unit.trim();
    if (label === '') {
      claimErrors[c.id] = 'A line needs a label.';
      return;
    }
    if (!/^[0-9]+$/.test(qty) || Number(qty) < 1) {
      claimErrors[c.id] = 'A line\'s quantity is a whole number, at least 1.';
      return;
    }
    if (!/^[0-9]+(\.[0-9]{1,2})?$/.test(unit)) {
      claimErrors[c.id] = 'A line\'s unit amount is a number with up to two decimals.';
      return;
    }
    if (c.status !== 'DRAFT') {
      claimErrors[c.id] = `A ${c.status} claim cannot gain a line.`;
      return;
    }
    try {
      await addClaimLine(sheet, c.id, { label, qty, unit });
      delete lineInputs[c.id];
    } catch (e) {
      const title = e instanceof HttpError ? (e.body as { title?: unknown } | null)?.title : null;
      claimErrors[c.id] = typeof title === 'string' && title !== '' ? `Refused: ${title}.` : 'That line was refused.';
    }
  }

  /** The kind chosen for each claim's next proof; none chosen ('') adds a receipt. */
  let proofKinds = $state<Record<number, ProofKind | ''>>({});

  async function addProof(c: Claim): Promise<void> {
    delete claimErrors[c.id];
    if (c.status === 'SETTLED' || c.status === 'VOID' || c.status === 'DELETED') {
      claimErrors[c.id] = `A ${c.status} claim cannot gain a proof.`;
      return;
    }
    try {
      await addClaimProof(sheet, c.id, proofKinds[c.id] ?? '');
      delete proofKinds[c.id];
    } catch (e) {
      const title = e instanceof HttpError && e.status === 409 ? (e.body as { title?: unknown } | null)?.title : null;
      claimErrors[c.id] = typeof title === 'string' && title !== '' ? `Refused: ${title}.` : 'That proof was refused.';
    }
  }

  async function remind(c: Claim): Promise<void> {
    delete claimErrors[c.id];
    if (c.status !== 'OPEN' && c.status !== 'PENDING') {
      claimErrors[c.id] = `A ${c.status} claim cannot be reminded.`;
      return;
    }
    try {
      await remindClaim(sheet, c.id);
    } catch (e) {
      const title = e instanceof HttpError && e.status === 409 ? (e.body as { title?: unknown } | null)?.title : null;
      claimErrors[c.id] = typeof title === 'string' && title !== '' ? `Refused: ${title}.` : 'That reminder was refused.';
    }
  }

  async function waive(c: Claim): Promise<void> {
    delete claimErrors[c.id];
    if (c.status !== 'OPEN' && c.status !== 'PENDING') {
      claimErrors[c.id] = `A ${c.status} claim's late charge cannot be waived.`;
      return;
    }
    if (c.waived) {
      claimErrors[c.id] = "The claim's late charge is already waived.";
      return;
    }
    try {
      await waiveClaim(sheet, c.id);
    } catch (e) {
      const title = e instanceof HttpError && e.status === 409 ? (e.body as { title?: unknown } | null)?.title : null;
      claimErrors[c.id] = typeof title === 'string' && title !== '' ? `Refused: ${title}.` : 'That waiver was refused.';
    }
  }

  /** The user typed to assign each claim's review to, by claim id. */
  let reviewUser = $state<Record<number, string>>({});

  async function assignReview(c: Claim): Promise<void> {
    delete claimErrors[c.id];
    const to = (reviewUser[c.id] ?? '').trim();
    if (to === '') {
      claimErrors[c.id] = 'Type the user to assign the review to.';
      return;
    }
    if (/\s/.test(to)) {
      claimErrors[c.id] = 'A user name has no spaces.';
      return;
    }
    if (c.status !== 'REVIEW') {
      claimErrors[c.id] = `A ${c.status} claim's review cannot be assigned.`;
      return;
    }
    try {
      await assignClaimReview(sheet, c.id, to);
      delete reviewUser[c.id];
    } catch (e) {
      const title = e instanceof HttpError && (e.status === 409 || e.status === 400) ? (e.body as { title?: unknown } | null)?.title : null;
      claimErrors[c.id] = typeof title === 'string' && title !== '' ? `Refused: ${title}.` : 'That assignment was refused.';
    }
  }

  async function toggleHold(c: Claim): Promise<void> {
    delete claimErrors[c.id];
    if (c.status !== 'OPEN' && c.status !== 'PENDING') {
      claimErrors[c.id] = `A ${c.status} claim cannot be held or released.`;
      return;
    }
    try {
      await holdClaim(sheet, c.id);
    } catch (e) {
      const title = e instanceof HttpError && e.status === 409 ? (e.body as { title?: unknown } | null)?.title : null;
      claimErrors[c.id] = typeof title === 'string' && title !== '' ? `Refused: ${title}.` : 'That hold was refused.';
    }
  }

  /** The person picked and the share typed to share each claim with, by claim id. */
  let shareWith = $state<Record<number, string>>({});
  let sharePct = $state<Record<number, string>>({});

  async function share(c: Claim): Promise<void> {
    delete claimErrors[c.id];
    const to = Number(shareWith[c.id] ?? '');
    const pct = (sharePct[c.id] ?? '').trim();
    if (!to) {
      claimErrors[c.id] = 'Pick the person to share the claim with.';
      return;
    }
    if (!/^\d{1,3}(\.\d{1,2})?$/.test(pct) || cents(pct) <= 0) {
      claimErrors[c.id] = 'The share must be a number with up to two decimals, more than 0.00.';
      return;
    }
    if (c.status === 'SETTLED' || c.status === 'VOID' || c.status === 'DELETED') {
      claimErrors[c.id] = `A ${c.status} claim cannot be shared.`;
      return;
    }
    if (to === c.personId) {
      claimErrors[c.id] = "A claim cannot be shared with its own person.";
      return;
    }
    if (c.shares.some((s) => s.personId === to)) {
      claimErrors[c.id] = 'That person already holds a share of the claim.';
      return;
    }
    if (c.shares.reduce((sum, s) => sum + cents(s.share), cents(pct)) > 10_000) {
      claimErrors[c.id] = "The claim's shares would total more than 100.00.";
      return;
    }
    try {
      await shareClaim(sheet, c.id, to, pct);
      delete shareWith[c.id];
      delete sharePct[c.id];
    } catch (e) {
      const title = e instanceof HttpError && (e.status === 409 || e.status === 400) ? (e.body as { title?: unknown } | null)?.title : null;
      claimErrors[c.id] = typeof title === 'string' && title !== '' ? `Refused: ${title}.` : 'That share was refused.';
    }
  }

  /** The timeline shown for a claim, per claim id (absent until its button is pressed). */
  let timelines = $state<Record<number, string[]>>({});

  async function showTimeline(c: Claim): Promise<void> {
    delete claimErrors[c.id];
    delete timelines[c.id];
    try {
      timelines[c.id] = await claimTimeline(sheet, c.id);
    } catch {
      claimErrors[c.id] = 'Could not read the claim\'s timeline.';
    }
  }

  /** The reason typed for rejecting a pending claim, per claim id. */
  let rejectReasons = $state<Record<number, string>>({});

  /** The date typed to settle a claim as of, per claim id (blank: as it stands now). */
  let settleDates = $state<Record<number, string>>({});

  /** The void reason chosen for a claim, per claim id (from the sheet's void reasons). */
  let voidChoices = $state<Record<number, string>>({});

  const DONE: Record<ClaimAction, string> = {
    open: 'opened', settle: 'settled', approve: 'approved', reject: 'rejected', review: 'reviewed', void: 'voided', delete: 'deleted', restore: 'restored',
  };

  async function act(c: Claim, action: ClaimAction): Promise<void> {
    delete claimErrors[c.id];
    if (!actionAllowed(c, action)) {
      claimErrors[c.id] = `A ${c.status} claim cannot be ${DONE[action]}.`;
      return;
    }
    if (action === 'settle' && deferredNow(c)) {
      claimErrors[c.id] = `A deferred claim cannot be settled before ${c.deferredUntil}.`;
      return;
    }
    if ((action === 'settle' || action === 'approve') && c.openedBy !== null && c.openedBy === session.user) {
      claimErrors[c.id] = `The user who opened a claim cannot ${action} it.`;
      return;
    }
    let reason = action === 'reject' ? (rejectReasons[c.id] ?? '').trim() : undefined;
    if (reason === '') {
      claimErrors[c.id] = 'Give a reason to reject the claim.';
      return;
    }
    if (action === 'void' && voidReasons.list.length > 0) {
      reason = voidChoices[c.id] ?? '';
      if (!voidReasons.list.some((r) => r.reason === reason)) {
        claimErrors[c.id] = 'Choose a reason from the list to void the claim.';
        return;
      }
    }
    const on = action === 'settle' ? (settleDates[c.id] ?? '').trim() : '';
    if (on !== '' && !/^\d{4}-\d{2}-\d{2}$/.test(on)) {
      claimErrors[c.id] = 'The settle date must be a date yyyy-mm-dd.';
      return;
    }
    try {
      await changeClaimStatus(sheet, c.id, action, reason, on);
      if (action === 'settle') delete settleDates[c.id];
      if (action === 'reject') delete rejectReasons[c.id];
      if (action === 'void') delete voidChoices[c.id];
    } catch (e) {
      const title = e instanceof HttpError && e.status === 409 ? (e.body as { title?: unknown } | null)?.title : null;
      claimErrors[c.id] = typeof title === 'string' && title !== '' ? `Refused: ${title}.` : 'That status change was refused.';
    }
  }

  /** Fill the form with a claim this user's editor holds. */
  function fillEditor(c: Claim): void {
    editingId = c.id;
    amount = c.amount;
    date = c.date;
    note = c.note;
    corrects = c.corrects ?? '';
    ref = c.ref ?? '';
    tags = c.tags.join(', ');
    error = '';
  }

  /** The edit button: takes the claim's lock in the store, then opens its editor. Refused (an error
   *  on the claim, no lock taken) when it cannot be edited or another user's editor holds it. */
  async function openEditor(c: Claim): Promise<void> {
    delete claimErrors[c.id];
    if (c.status !== 'DRAFT') {
      claimErrors[c.id] = `A ${c.status} claim cannot be edited. To change it, void it and add a new one.`;
      return;
    }
    // refused at once when the screen already shows its period closed (the store decides otherwise)
    const period = periodOf(c.dueBy);
    if (period?.closed) {
      claimErrors[c.id] = `Refused: the period ${period.name} is closed.`;
      return;
    }
    try {
      fillEditor(await lockClaim(sheet, c.id));
    } catch (e) {
      const title = e instanceof HttpError && e.status === 409 ? (e.body as { title?: unknown } | null)?.title : null;
      claimErrors[c.id] = typeof title === 'string' && title !== '' ? `Refused: ${title}.` : 'That claim cannot be edited.';
    }
  }

  /** The inline amount entered on each claim's row, by claim id. */
  let inlineAmounts = $state<Record<number, string>>({});

  /** The row's save button: changes a DRAFT claim's amount, keeping its date, note and corrects —
   *  the claim form's rules and the store's refusals apply exactly as for the editor's save. */
  async function saveInline(c: Claim): Promise<void> {
    delete claimErrors[c.id];
    const value = (inlineAmounts[c.id] ?? '').trim();
    const number = (c.corrects ?? '').trim();
    if (!validAmount(value)) {
      claimErrors[c.id] = 'An amount is a number with up to two decimals (below zero for a correction).';
      return;
    }
    if (isCorrection(value) && number === '') {
      claimErrors[c.id] = 'A negative amount is a correction: name the number of the settled claim it corrects.';
      return;
    }
    if (!isCorrection(value) && number !== '') {
      claimErrors[c.id] = 'Only a correction (a negative amount) corrects a claim.';
      return;
    }
    if (c.status !== 'DRAFT') {
      claimErrors[c.id] = `A ${c.status} claim cannot be edited. To change it, void it and add a new one.`;
      return;
    }
    try {
      await updateClaim(sheet, c.id, { amount: value, date: c.date, note: c.note, corrects: number, ref: c.ref ?? '', tags: c.tags.join(',') });
      delete inlineAmounts[c.id];
    } catch (e) {
      const title = e instanceof HttpError && e.status === 409 ? (e.body as { title?: unknown } | null)?.title : null;
      claimErrors[c.id] = typeof title === 'string' && title !== '' ? `Refused: ${title}.` : 'That amount was refused.';
    }
  }

  /** The cancel button: closes the editor and releases the claim's lock. */
  async function cancel(c: Claim): Promise<void> {
    delete claimErrors[c.id];
    reset();
    try {
      await unlockClaim(sheet, c.id);
    } catch {
      claimErrors[c.id] = 'Could not release the claim.';
    }
  }

  // The editor follows the store's lock: one this user holds is reopened when the sheet is re-read,
  // and an editor whose lock has ended (a change of the sheet's today) closes.
  $effect(() => {
    const mine = list.find((c) => c.lockedBy !== null && c.lockedBy === session.user);
    const current = untrack(() => editingId);
    if (current !== null && !list.some((c) => c.id === current && c.lockedBy === session.user)) reset();
    else if (current === null && mine !== undefined) untrack(() => fillEditor(mine));
  });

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

  /** The template picked to add a claim from. */
  let templateName = $state('');

  /** Adds a DRAFT claim from the picked template; a refusal shows on the claim form's error. */
  async function addFromTemplate(): Promise<void> {
    if (saving) return;
    error = '';
    if (!templates.list.some((t) => t.name === templateName)) {
      error = 'Pick the template to add a claim from.';
      return;
    }
    saving = true;
    try {
      await addClaimFromTemplate(sheet, personId, templateName);
    } catch {
      error = 'Could not add a claim from that template.';
    } finally {
      saving = false;
    }
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second submit before the first has answered stores nothing
    error = '';
    if (!validAmount(amount)) {
      error = 'An amount is a number with up to two decimals (below zero for a correction).';
      return;
    }
    const correction = isCorrection(amount);
    const number = corrects.trim();
    if (number.length > 600) {
      error = 'Corrects is the number of a settled claim.';
      return;
    }
    if (correction && number === '') {
      error = 'A negative amount is a correction: name the number of the settled claim it corrects.';
      return;
    }
    if (!correction && number !== '') {
      error = 'Only a correction (a negative amount) corrects a claim.';
      return;
    }
    if (date.trim() !== '' && !/^\d{4}-\d{2}-\d{2}$/.test(date.trim())) {
      error = 'A date is yyyy-mm-dd, or blank for the entry date (else the sheet\'s today).';
      return;
    }
    saving = true;
    const input = { amount: amount.trim(), date: date.trim(), note, corrects: number, ref: ref.trim(), tags };
    try {
      if (editingId === null) await addClaim(sheet, personId, input);
      else await updateClaim(sheet, editingId, input);
      reset();
    } catch {
      const editing = editingId;
      if (editing === null) {
        error = 'Could not add that claim.';
      } else {
        // a refused save changes nothing; the editor closes (releasing its lock) so the form is
        // back to adding, and the refusal stays shown until the form is next changed
        reset();
        error = 'Could not save that claim.';
        unlockClaim(sheet, editing).catch(() => { claimErrors[editing] = 'Could not release the claim.'; });
      }
    } finally {
      saving = false;
    }
  }
</script>

<div data-testid="claims">
  {#if list.length > 0}
    <table data-testid="claims-list">
      <thead>
        <tr><th></th><th>No.</th><th>Amount</th><th>Date</th><th>Note</th><th>Period</th><th>Due</th><th>Policy</th><th>Due by</th><th>Overdue</th><th>Review late</th><th>Pending late</th><th>Reviewer</th><th>Stated</th><th>Deferred</th><th>Until</th><th>Corrects</th><th>Split from</th><th>Late entry</th><th>Opened by</th><th>Proofs</th><th>Reminded</th><th>Waived</th><th>Held</th><th>Ref</th><th>Tags</th><th>Status</th><th>Batch</th><th>Log</th><th>Lines</th><th>Comments</th><th></th></tr>
      </thead>
      <tbody>
        {#each list as c (c.id)}
          <tr data-testid="claim-row-{c.id}">
            <td>
              <input
                type="checkbox"
                data-testid="claim-select"
                aria-label="Select claim"
                checked={claimSelection.ids.includes(c.id)}
                onchange={(e) => toggleSelected(c.id, e.currentTarget.checked)}
              />
            </td>
            <td data-testid="claim-number">{c.number ?? ''}</td>
            <td data-testid="claim-amount">{fig(c.amount)}</td>
            <td data-testid="claim-date">{c.date}</td>
            <td data-testid="claim-note">{c.note}</td>
            <td data-testid="claim-period">{periodOf(c.dueBy)?.name ?? ''}</td>
            <td data-testid="claim-due">{fig(dueText(claimDueCents(c, grades)))}</td>
            <td data-testid="claim-policy">{policyVersionOn(c.date)}</td>
            <td data-testid="claim-due-by">{dueBy(c)}</td>
            <td data-testid="claim-overdue">{overdue(c) ? 'yes' : 'no'}</td>
            <td data-testid="claim-review-late">{reviewLate(c) ? 'yes' : 'no'}</td>
            <td data-testid="claim-pending-late">{pendingLate(c) ? 'yes' : 'no'}</td>
            <td>
              <span data-testid="claim-review-assigned">{c.reviewAssigned ?? ''}</span>
              <input
                data-testid="claim-review-user"
                aria-label="Assign review to"
                value={reviewUser[c.id] ?? ''}
                oninput={(e) => { reviewUser[c.id] = e.currentTarget.value; delete claimErrors[c.id]; }}
              />
              <button type="button" data-testid="claim-review-assign" onclick={() => assignReview(c)}>Assign review</button>
            </td>
            <td data-testid="claim-stated">{c.stated ? 'yes' : 'no'}</td>
            <td data-testid="claim-deferred">{shownDeferred(c) ? 'yes' : 'no'}</td>
            <td data-testid="claim-deferred-until">{c.deferredUntil ?? ''}</td>
            <td data-testid="claim-corrects">{c.corrects ?? ''}</td>
            <td data-testid="claim-split-from">{c.splitFrom ?? ''}</td>
            <td data-testid="claim-late-entry">{c.lateEntry ? 'yes' : 'no'}</td>
            <td data-testid="claim-opened-by">{c.openedBy ?? ''}</td>
            <td>
              <span data-testid="claim-proofs">{c.proofs}</span>
              (receipt <span data-testid="claim-proofs-receipt">{c.proofs - c.proofPhotos}</span>,
              photo <span data-testid="claim-proofs-photo">{c.proofPhotos}</span>)
              <select data-testid="claim-proof-kind" aria-label="Proof kind" value={proofKinds[c.id] ?? ''}
                onchange={(e) => { proofKinds[c.id] = e.currentTarget.value as ProofKind | ''; delete claimErrors[c.id]; }}>
                <option value="">kind: receipt</option>
                {#each PROOF_KINDS as kind (kind)}<option value={kind}>{kind}</option>{/each}
              </select>
              <button type="button" data-testid="claim-proof" onclick={() => addProof(c)}>Add proof</button>
            </td>
            <td>
              <span data-testid="claim-reminded">{c.reminded ?? ''}</span>
              <button type="button" data-testid="claim-remind" onclick={() => remind(c)}>Remind</button>
            </td>
            <td>
              <span data-testid="claim-waived">{c.waived ? 'yes' : 'no'}</span>
              <button type="button" data-testid="claim-waive" onclick={() => waive(c)}>Waive late charge</button>
            </td>
            <td>
              <span data-testid="claim-held">{c.held ? 'yes' : 'no'}</span>
              <button type="button" data-testid="claim-hold" onclick={() => toggleHold(c)}>{c.held ? 'Release' : 'Hold'}</button>
            </td>
            <td data-testid="claim-ref">{c.ref ?? ''}</td>
            <td data-testid="claim-tags">{tagsText(c)}</td>
            <td>
              <span data-testid="claim-status">{c.status}</span>
              {#each ACTIONS as a (a.action)}
                <button type="button" data-testid="claim-{a.action}" onclick={() => act(c, a.action)}>{a.label}</button>
                {#if a.action === 'settle'}
                  <input
                    data-testid="claim-settle-date"
                    placeholder="as of yyyy-mm-dd"
                    aria-label="Settle as of"
                    value={settleDates[c.id] ?? ''}
                    oninput={(e) => { settleDates[c.id] = e.currentTarget.value; delete claimErrors[c.id]; }}
                  />
                {/if}
              {/each}
              <input
                data-testid="claim-defer-date"
                placeholder="defer until yyyy-mm-dd"
                aria-label="Defer until"
                value={deferDates[c.id] ?? ''}
                oninput={(e) => { deferDates[c.id] = e.currentTarget.value; delete claimErrors[c.id]; }}
              />
              <button type="button" data-testid="claim-defer" onclick={() => defer(c)}>Defer</button>
              <input
                data-testid="claim-date-new"
                placeholder="new date yyyy-mm-dd"
                aria-label="New date"
                value={redates[c.id] ?? ''}
                oninput={(e) => { redates[c.id] = e.currentTarget.value; delete claimErrors[c.id]; }}
              />
              <button type="button" data-testid="claim-redate" onclick={() => redate(c)}>Re-date</button>
              <input
                data-testid="claim-due-by-new"
                placeholder="due by yyyy-mm-dd"
                aria-label="New due-by"
                value={dueBys[c.id] ?? ''}
                oninput={(e) => { dueBys[c.id] = e.currentTarget.value; delete claimErrors[c.id]; }}
              />
              <button type="button" data-testid="claim-set-due-by" onclick={() => setDueBy(c)}>Set due-by</button>
              <input
                data-testid="claim-split-amount"
                placeholder="split off"
                aria-label="Amount to split off"
                inputmode="decimal"
                value={splitAmounts[c.id] ?? ''}
                oninput={(e) => { splitAmounts[c.id] = e.currentTarget.value; delete claimErrors[c.id]; }}
              />
              <button type="button" data-testid="claim-split" onclick={() => split(c)}>Split</button>
              <input
                data-testid="claim-settle-part-amount"
                placeholder="settle part"
                aria-label="Amount to settle"
                inputmode="decimal"
                value={settlePartAmounts[c.id] ?? ''}
                oninput={(e) => { settlePartAmounts[c.id] = e.currentTarget.value; delete claimErrors[c.id]; }}
              />
              <button type="button" data-testid="claim-settle-part" onclick={() => settlePart(c)}>Settle part</button>
              <button type="button" data-testid="claim-resettle" onclick={() => resettle(c)}>Re-settle</button>
              <input
                data-testid="claim-reject-reason"
                placeholder="reason"
                aria-label="Reject reason"
                value={rejectReasons[c.id] ?? ''}
                oninput={(e) => { rejectReasons[c.id] = e.currentTarget.value; delete claimErrors[c.id]; }}
              />
              <button type="button" data-testid="claim-reject" onclick={() => act(c, 'reject')}>Reject</button>
              {#if voidReasons.list.length > 0}
                <select
                  data-testid="claim-void-reason"
                  aria-label="Void reason"
                  value={voidChoices[c.id] ?? ''}
                  onchange={(e) => { voidChoices[c.id] = e.currentTarget.value; delete claimErrors[c.id]; }}
                >
                  <option value="">void reason…</option>
                  {#each voidReasons.list as r (r.reason)}<option value={r.reason}>{r.reason}</option>{/each}
                </select>
              {/if}
              <select
                data-testid="claim-reassign-to"
                aria-label="Move to"
                value={reassignTo[c.id] ?? ''}
                onchange={(e) => { reassignTo[c.id] = e.currentTarget.value; delete claimErrors[c.id]; }}
              >
                <option value="">move to…</option>
                {#each others as p (p.id)}<option value={String(p.id)}>{p.name}</option>{/each}
              </select>
              <button type="button" data-testid="claim-reassign" onclick={() => reassign(c)}>Move</button>
              <span data-testid="claim-shares">{sharesText(c)}</span>
              <select
                data-testid="claim-share-select"
                aria-label="Share with"
                value={shareWith[c.id] ?? ''}
                onchange={(e) => { shareWith[c.id] = e.currentTarget.value; delete claimErrors[c.id]; }}
              >
                <option value="">share with…</option>
                {#each people.list as p (p.id)}<option value={String(p.id)}>{p.name}</option>{/each}
              </select>
              <input
                data-testid="claim-share-pct"
                aria-label="Share percent"
                inputmode="decimal"
                value={sharePct[c.id] ?? ''}
                oninput={(e) => { sharePct[c.id] = e.currentTarget.value; delete claimErrors[c.id]; }}
              />
              <button type="button" data-testid="claim-share-add" onclick={() => share(c)}>Share</button>
              {#if claimErrors[c.id]}<p data-testid="claim-error" role="alert">{claimErrors[c.id]}</p>{/if}
            </td>
            <td data-testid="claim-batch">{c.batch ?? ''}</td>
            <td>
              <button type="button" data-testid="claim-timeline" onclick={() => showTimeline(c)}>Timeline</button>
              {#if timelines[c.id]}
                <ol data-testid="claim-timeline-lines">
                  {#each timelines[c.id] as line, i (i)}<li data-testid="claim-timeline-line">{line}</li>{/each}
                </ol>
              {/if}
              <ol data-testid="claim-log">
                {#each c.log as l, i (i)}<li data-testid="claim-log-line">{logText(l)}</li>{/each}
              </ol>
            </td>
            <td>
              <ol data-testid="claim-lines">
                {#each c.lines as l, i (i)}<li data-testid="claim-lines-line">{lineText(l)}</li>{/each}
              </ol>
              <input
                data-testid="claim-line-label"
                placeholder="label"
                aria-label="Line label"
                value={lineInput(c.id).label}
                oninput={(e) => setLineInput(c.id, 'label', e.currentTarget.value)}
              />
              <input
                data-testid="claim-line-qty"
                placeholder="qty"
                aria-label="Line quantity"
                inputmode="numeric"
                value={lineInput(c.id).qty}
                oninput={(e) => setLineInput(c.id, 'qty', e.currentTarget.value)}
              />
              <input
                data-testid="claim-line-unit"
                placeholder="unit"
                aria-label="Line unit amount"
                inputmode="decimal"
                value={lineInput(c.id).unit}
                oninput={(e) => setLineInput(c.id, 'unit', e.currentTarget.value)}
              />
              <button type="button" data-testid="claim-line-add" onclick={() => addLine(c)}>Add line</button>
            </td>
            <td>
              <ol data-testid="claim-comments">
                {#each c.comments as m, i (i)}<li data-testid="claim-comments-line">{commentText(m)}</li>{/each}
              </ol>
              <input
                data-testid="claim-comment-text"
                placeholder="comment"
                aria-label="Comment"
                value={commentTexts[c.id] ?? ''}
                oninput={(e) => { commentTexts[c.id] = e.currentTarget.value; delete claimErrors[c.id]; }}
              />
              <button type="button" data-testid="claim-comment-add" onclick={() => addComment(c)}>Comment</button>
            </td>
            <td>
              {#if editingId === c.id}
                <button type="button" data-testid="claim-cancel" onclick={() => cancel(c)}>Cancel</button>
              {:else}
                <button type="button" data-testid="claim-edit" onclick={() => openEditor(c)}>Edit</button>
              {/if}
              <input
                data-testid="claim-inline-amount"
                placeholder="amount"
                aria-label="New amount"
                inputmode="decimal"
                value={inlineAmounts[c.id] ?? ''}
                oninput={(e) => { inlineAmounts[c.id] = e.currentTarget.value; delete claimErrors[c.id]; }}
              />
              <button type="button" data-testid="claim-inline-save" onclick={() => saveInline(c)}>Save</button>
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
    <label>
      Corrects
      <input data-testid="claim-form-corrects" placeholder="settled claim no." bind:value={corrects} oninput={() => (error = '')} />
    </label>
    <label>
      Reference
      <input data-testid="claim-form-ref" bind:value={ref} oninput={() => (error = '')} />
    </label>
    <label>
      Tags
      <input data-testid="claim-form-tags" placeholder="comma separated" bind:value={tags} oninput={() => (error = '')} />
    </label>
    <button type="submit" data-testid="claim-form-submit" disabled={saving}>
      {editingId === null ? 'Add claim' : 'Save claim'}
    </button>
    {#if error}<p data-testid="claim-form-error" role="alert">{error}</p>{/if}
  </form>
  <div data-testid="claim-template">
    <label>
      From template
      <select data-testid="claim-template-select" bind:value={templateName} onchange={() => (error = '')}>
        <option value="">Pick a template</option>
        {#each templates.list as t (t.name)}
          <option value={t.name}>{t.name}</option>
        {/each}
      </select>
    </label>
    <button type="button" data-testid="claim-template-add" disabled={saving} onclick={addFromTemplate}>
      Add from template
    </button>
  </div>
</div>
