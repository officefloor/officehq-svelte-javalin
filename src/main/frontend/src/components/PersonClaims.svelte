<script lang="ts">
  import { figure } from '../locale.svelte';
  import { voidReasons, countVoided } from '../voidReasons.svelte';
  import {
    claims,
    claimsOf,
    addClaim,
    updateClaim,
    lockClaim,
    unlockClaim,
    changeStatus,
    reassignClaim,
    resettleClaim,
    deferClaim,
    remindClaim,
    holdClaim,
    waiveClaim,
    redateClaim,
    setClaimDueBy,
    addProof,
    proofsOfKind,
    addComment,
    commentsOf,
    addLine,
    linesOf,
    sharesOf,
    shareClaim,
    assigneeOf,
    assignReview,
    splitClaim,
    settlePartClaim,
    AMOUNT,
    isDeferred,
    isSelected,
    setSelected,
    money,
    cents,
    SIGNED_AMOUNT,
    NUMBER,
    shownTags,
    type Claim,
    type ClaimAction,
  } from '../claims.svelte';
  import { people, type GradeFrom } from '../people.svelte';
  import { session, shownToday } from '../session.svelte';
  import { HttpError } from '../api/http';
  import { claimDueCents, dueBy, gradeOn, isOverdue, NA } from '../rates.svelte';
  import { periodOf, closedPeriodOf } from '../periods.svelte';
  import { policyVersionOn, proofThresholdOn, noteThresholdOn, proofKindList, PROOF_KINDS } from '../settings.svelte';
  import { templates, claimFromTemplate } from '../templates.svelte';
  import { isReviewLate, isPendingLate } from '../totals.svelte';
  import ClaimTimeline from './ClaimTimeline.svelte';

  let { personId, grades }: { personId: number; grades: GradeFrom[] } = $props();

  /** A claim's due: the one fixed when it was settled, else the one its last statement bound, else live at the rate of the person's grade in force on the claim's date. */
  function dueOf(c: Claim): string {
    const d = claimDueCents(c, grades);
    return d === null ? NA : money(d);
  }

  const list = $derived(claimsOf(personId));

  /** Whether a claim lacks a proof the sheet asks for while its due is above the proof threshold in force on its date:
   *  with proof kinds set, one of each listed kind; else any one. */
  function needsProof(c: Claim): boolean {
    const threshold = proofThresholdOn(c.date, gradeOn(grades, c.date));
    const d = claimDueCents(c, grades);
    const kinds = proofKindList();
    const lacking = kinds.length === 0 ? c.proofs === 0 : kinds.some((k) => proofsOfKind(c, k) === 0);
    return lacking && threshold !== null && d !== null && d > cents(threshold);
  }

  /** Whether a claim has an empty note while its due is above the note threshold in force on its date. */
  function needsNote(c: Claim): boolean {
    const threshold = noteThresholdOn(c.date);
    const d = claimDueCents(c, grades);
    return (c.note ?? '').trim() === '' && threshold !== null && d !== null && d > cents(threshold);
  }

  let editingId = $state<number | null>(null);
  let amount = $state('');
  let date = $state('');
  let note = $state('');
  let corrects = $state('');
  let ref = $state('');
  let tags = $state('');
  let error = $state('');
  let submitting = false; // a submit is waiting for its answer: a second one is dropped

  let locking = false; // a lock is waiting for its answer: a second press is dropped

  async function openEditor(c: Claim): Promise<void> {
    actionError = null;
    if (c.status !== 'DRAFT') {
      actionError = { id: c.id, message: `A ${c.status} claim cannot be edited; void it and add a new one.` };
      return;
    }
    const closed = closedPeriodOf(c.dueBy);
    if (closed) {
      actionError = { id: c.id, message: `The claim is in the closed period ${closed.name}.` };
      return;
    }
    if (locking) return;
    locking = true;
    try {
      await lockClaim(c.id);
    } catch {
      actionError = { id: c.id, message: c.lockedBy && c.lockedBy !== session.user
        ? `The claim is being edited by ${c.lockedBy}.` : 'The claim cannot be edited now: another user may be editing it.' };
      return;
    } finally {
      locking = false;
    }
    fill(c);
  }

  /** Fill the form with a claim's values: its editor is open. */
  function fill(c: Claim): void {
    editingId = c.id;
    amount = c.amount;
    date = c.date;
    note = c.note;
    corrects = c.corrects === null ? '' : String(c.corrects);
    ref = c.ref ?? '';
    tags = shownTags(c);
    error = '';
  }

  /** Cancel the open editor: its lock is released. */
  function cancel(): void {
    const id = editingId;
    reset();
    if (id !== null) unlockClaim(id).catch(() => undefined);
  }

  // An editor this user left open (its lock is still theirs in the store) opens again when the claims load.
  $effect(() => {
    if (editingId !== null) return;
    const mine = list.find((c) => c.lockedBy === session.user && c.status === 'DRAFT');
    if (mine) fill(mine);
  });

  // A change of the sheet's today releases every lock: the open editor closes.
  let todayWas: string | null = session.today;
  $effect(() => {
    const today = session.today;
    if (today !== todayWas) {
      todayWas = today;
      for (const c of list) if (c.lockedBy) c.lockedBy = null;
      reset();
    }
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

  // The claim whose last status change was refused, and why.
  let actionError = $state<{ id: number; message: string } | null>(null);

  const ALLOWED: Record<ClaimAction, Claim['status'][]> = {
    open: ['DRAFT'],
    settle: ['OPEN'],
    approve: ['PENDING'],
    reject: ['PENDING'],
    // A SETTLED claim is voided only by a steward within 7 days of its settlement: the store decides.
    void: ['DRAFT', 'OPEN', 'PENDING', 'SETTLED', 'REVIEW'],
    delete: ['DRAFT'],
    restore: ['DELETED'],
    // Only a steward reviews a REVIEW claim: the store decides.
    review: ['REVIEW'],
  };

  const VERB: Record<ClaimAction, string> = {
    open: 'opened', settle: 'settled', approve: 'approved', reject: 'rejected', void: 'voided',
    delete: 'deleted', restore: 'restored', review: 'reviewed',
  };

  /** The sheet's today a claim was last deleted on (its log's last DELETED line); null when never deleted. */
  function deletedOn(c: Claim): string | null {
    let on: string | null = null;
    for (const l of c.log) if (l.status === 'DELETED') on = l.date;
    return on;
  }

  // The reason typed for rejecting each claim, by id.
  let rejectReasons = $state<Record<number, string>>({});
  // The void reason chosen for each claim, by id.
  let voidChoices = $state<Record<number, string>>({});

  async function act(c: Claim, action: ClaimAction): Promise<void> {
    actionError = null;
    if (!ALLOWED[action].includes(c.status)) {
      actionError = { id: c.id, message: `A ${c.status} claim cannot be ${VERB[action]}.` };
      return;
    }
    const closed = closedPeriodOf(c.dueBy);
    if (closed) {
      actionError = { id: c.id, message: `The claim is in the closed period ${closed.name}.` };
      return;
    }
    if (action === 'restore' && deletedOn(c) !== session.today) {
      actionError = { id: c.id, message: 'A deleted claim can be restored only on the day it was deleted.' };
      return;
    }
    if (action === 'settle' && isDeferred(c)) {
      actionError = { id: c.id, message: `The claim is deferred until ${c.deferredUntil}.` };
      return;
    }
    if (action === 'settle' && c.openedBy === session.user) {
      actionError = { id: c.id, message: 'The user who opened a claim cannot settle it.' };
      return;
    }
    if (action === 'approve' && c.openedBy === session.user) {
      actionError = { id: c.id, message: 'The user who opened a claim cannot approve it.' };
      return;
    }
    const reason = action === 'reject' ? (rejectReasons[c.id] ?? '').trim()
      : action === 'void' ? (voidChoices[c.id] ?? '') : '';
    if (action === 'reject' && reason === '') {
      actionError = { id: c.id, message: 'Type a reason to reject the claim.' };
      return;
    }
    if (action === 'void' && voidReasons.list.length > 0 && !voidReasons.list.some((v) => v.reason === reason)) {
      actionError = { id: c.id, message: 'Choose a reason to void the claim.' };
      return;
    }
    const on = action === 'settle' ? (settleDates[c.id] ?? '').trim() : '';
    if (on !== '' && session.today && on > session.today) {
      actionError = { id: c.id, message: `A claim cannot be settled as of a date after today (${session.today}).` };
      return;
    }
    try {
      await changeStatus(c.id, action, reason, on);
      if (action === 'settle') settleDates[c.id] = '';
      if (action === 'reject') rejectReasons[c.id] = '';
      if (action === 'void') {
        if (reason !== '') countVoided(reason);
        voidChoices[c.id] = '';
      }
    } catch (e) {
      const refused = e instanceof HttpError && e.status === 409;
      actionError = {
        id: c.id,
        message: refused && (action === 'settle' || action === 'approve') && needsProof(c)
          ? `The claim cannot be ${VERB[action]}: its due is above the proof threshold and it lacks a proof${proofKindList().length > 0 ? ` of each kind: ${proofKindList().join(', ')}` : ''}.`
          : refused && action === 'open' && needsNote(c)
          ? 'The claim cannot be opened: its due is above the note threshold and its note is empty.'
          : refused && action === 'void' && c.status === 'SETTLED'
          ? 'The claim cannot be voided: only a steward may void a settled claim, within 7 days of its settlement.'
          : refused && action === 'settle' && on !== ''
          ? `The claim cannot be settled as of ${on}: it did not exist then, or you opened or last edited it, or your role may not settle.`
          : refused && action === 'settle'
          ? 'The claim cannot be settled: you opened or last edited it, or your role may not settle.'
          : refused && (action === 'approve' || action === 'reject')
          ? `The claim cannot be ${VERB[action]}: only a steward or the person's approver may, and not the user who opened or last edited it.`
          : refused && (action === 'open' || action === 'void')
          ? `The claim cannot be ${VERB[action]}: your role may not ${action} a claim.`
          : refused && (action === 'open' || action === 'void')
          ? `The claim cannot be ${VERB[action]}: your role may not ${action} a claim.`
          : refused && action === 'review'
          ? 'The claim cannot be reviewed: only a steward may review it.'
          : refused && action === 'restore'
          ? 'A deleted claim can be restored only on the day it was deleted.'
          : 'The claim\'s status could not be changed.',
      };
    }
  }

  async function resettle(c: Claim): Promise<void> {
    actionError = null;
    if (c.status !== 'SETTLED') {
      actionError = { id: c.id, message: `A ${c.status} claim cannot be re-settled.` };
      return;
    }
    const closed = closedPeriodOf(c.dueBy);
    if (closed) {
      actionError = { id: c.id, message: `The claim is in the closed period ${closed.name}.` };
      return;
    }
    try {
      await resettleClaim(c.id);
    } catch (e) {
      const refused = e instanceof HttpError && e.status === 409;
      actionError = {
        id: c.id,
        message: refused ? 'The claim cannot be re-settled: only a steward may re-settle a settled claim.'
          : 'The claim could not be re-settled.',
      };
    }
  }

  async function proof(c: Claim): Promise<void> {
    actionError = null;
    if (c.status === 'SETTLED' || c.status === 'VOID' || c.status === 'DELETED') {
      actionError = { id: c.id, message: `A ${c.status} claim cannot gain a proof.` };
      return;
    }
    const closed = closedPeriodOf(c.dueBy);
    if (closed) {
      actionError = { id: c.id, message: `The claim is in the closed period ${closed.name}.` };
      return;
    }
    try {
      await addProof(c.id, proofKinds[c.id] ?? '');
      proofKinds[c.id] = ''; // the next proof is a receipt unless a kind is chosen
    } catch {
      actionError = { id: c.id, message: 'The proof could not be added.' };
    }
  }

  // The kind chosen for each claim's next proof, by claim id ('': none chosen, a receipt).
  let proofKinds = $state<Record<number, string>>({});

  // The comment typed on each claim, by claim id.
  let commentTexts = $state<Record<number, string>>({});

  async function comment(c: Claim): Promise<void> {
    actionError = null;
    const text = (commentTexts[c.id] ?? '').trim();
    if (text === '') {
      actionError = { id: c.id, message: 'A comment needs some text.' };
      return;
    }
    try {
      await addComment(c.id, text);
      commentTexts[c.id] = '';
    } catch {
      actionError = { id: c.id, message: 'The comment could not be added.' };
    }
  }

  // The line typed on each claim (label, quantity, unit amount), by claim id.
  let lineInputs = $state<Record<number, { label: string; qty: string; unit: string }>>({});
  let addingLine = false; // a line is waiting for its answer: a second press is dropped

  function lineInput(id: number): { label: string; qty: string; unit: string } {
    return (lineInputs[id] ??= { label: '', qty: '', unit: '' });
  }

  /** Add the line typed on a DRAFT claim: a label, a whole quantity of at least 1 and a unit amount. */
  async function line(c: Claim): Promise<void> {
    actionError = null;
    const f = lineInput(c.id);
    const typed = { label: f.label.trim(), qty: f.qty.trim(), unit: f.unit.trim() };
    if (typed.label === '') {
      actionError = { id: c.id, message: 'A line needs a label.' };
      return;
    }
    if (!/^\d+$/.test(typed.qty) || Number(typed.qty) < 1) {
      actionError = { id: c.id, message: 'The quantity must be a whole number of at least 1.' };
      return;
    }
    if (!AMOUNT.test(typed.unit)) {
      actionError = { id: c.id, message: 'Type a unit amount with up to two decimals.' };
      return;
    }
    if (c.status !== 'DRAFT') {
      actionError = { id: c.id, message: `A ${c.status} claim cannot gain a line.` };
      return;
    }
    const closed = closedPeriodOf(c.dueBy);
    if (closed) {
      actionError = { id: c.id, message: `The claim is in the closed period ${closed.name}.` };
      return;
    }
    if (addingLine) return;
    addingLine = true;
    try {
      await addLine(c.id, typed);
      lineInputs[c.id] = { label: '', qty: '', unit: '' };
      // The claim's amount is now its lines' total: an editor open on it shows that amount.
      if (editingId === c.id) amount = list.find((x) => x.id === c.id)?.amount ?? amount;
    } catch (e) {
      actionError = { id: c.id, message: e instanceof HttpError && e.status === 409
        ? (c.lockedBy && c.lockedBy !== session.user ? `The claim is being edited by ${c.lockedBy}.`
          : 'The line could not be added: the claim may be locked by another user, or no longer a draft.')
        : 'The line could not be added.' };
    } finally {
      addingLine = false;
    }
  }

  // The date typed to defer each claim until, by claim id.
  let deferDates = $state<Record<number, string>>({});
  /** The date typed beside each claim's settle button: settle as of that day (blank: as of today). */
  let settleDates = $state<Record<number, string>>({});

  async function defer(c: Claim): Promise<void> {
    actionError = null;
    const until = (deferDates[c.id] ?? '').trim();
    if (c.status !== 'OPEN') {
      actionError = { id: c.id, message: `A ${c.status} claim cannot be deferred.` };
      return;
    }
    if (!/^\d{4}-\d{2}-\d{2}$/.test(until)) {
      actionError = { id: c.id, message: 'Pick the date to defer the claim until.' };
      return;
    }
    if (session.today !== null && until <= session.today) {
      actionError = { id: c.id, message: 'A claim can only be deferred to a date after the sheet\'s today.' };
      return;
    }
    const closed = closedPeriodOf(c.dueBy);
    if (closed) {
      actionError = { id: c.id, message: `The claim is in the closed period ${closed.name}.` };
      return;
    }
    try {
      await deferClaim(c.id, until);
      delete deferDates[c.id];
    } catch {
      actionError = { id: c.id, message: 'The claim could not be deferred.' };
    }
  }

  async function remind(c: Claim): Promise<void> {
    actionError = null;
    if (c.status !== 'OPEN' && c.status !== 'PENDING') {
      actionError = { id: c.id, message: `A ${c.status} claim cannot be reminded.` };
      return;
    }
    if (session.today !== null && c.remindedOn === session.today) {
      actionError = { id: c.id, message: `The claim was already reminded on ${session.today}.` };
      return;
    }
    try {
      await remindClaim(c.id);
    } catch {
      actionError = { id: c.id, message: 'The claim could not be reminded.' };
    }
  }

  async function toggleHold(c: Claim): Promise<void> {
    actionError = null;
    if (c.status !== 'OPEN' && c.status !== 'PENDING') {
      actionError = { id: c.id, message: `A ${c.status} claim cannot be held or released.` };
      return;
    }
    try {
      await holdClaim(c.id);
    } catch {
      actionError = { id: c.id, message: 'The claim could not be held or released.' };
    }
  }

  async function waive(c: Claim): Promise<void> {
    actionError = null;
    if (c.status !== 'OPEN' && c.status !== 'PENDING') {
      actionError = { id: c.id, message: `A ${c.status} claim's late charge cannot be waived.` };
      return;
    }
    if (c.waived) {
      actionError = { id: c.id, message: "The claim's late charge is already waived." };
      return;
    }
    try {
      await waiveClaim(c.id);
    } catch {
      actionError = { id: c.id, message: "The claim's late charge could not be waived (only a steward may waive it)." };
    }
  }

  // The new due-by typed to set on each claim, by claim id.
  let dueByDates = $state<Record<number, string>>({});

  async function setDueBy(c: Claim): Promise<void> {
    actionError = null;
    const to = (dueByDates[c.id] ?? '').trim();
    if (c.status !== 'DRAFT' && c.status !== 'OPEN' && c.status !== 'PENDING') {
      actionError = { id: c.id, message: `A ${c.status} claim's due-by cannot be set.` };
      return;
    }
    if (!/^\d{4}-\d{2}-\d{2}$/.test(to)) {
      actionError = { id: c.id, message: 'Pick the new due-by for the claim.' };
      return;
    }
    const closed = closedPeriodOf(c.dueBy) ?? closedPeriodOf(to);
    if (closed) {
      actionError = { id: c.id, message: `The closed period ${closed.name} cannot be changed.` };
      return;
    }
    try {
      await setClaimDueBy(c.id, to);
      delete dueByDates[c.id];
    } catch (e) {
      const refused = e instanceof HttpError && e.status === 409;
      actionError = {
        id: c.id,
        message: refused ? "The claim's due-by cannot be set: only a steward may, and not from or into a closed period."
          : "The claim's due-by could not be set.",
      };
    }
  }

  // The new date typed to re-date each claim to, by claim id.
  let redateDates = $state<Record<number, string>>({});

  async function redate(c: Claim): Promise<void> {
    actionError = null;
    const to = (redateDates[c.id] ?? '').trim();
    if (c.status !== 'OPEN' && c.status !== 'PENDING') {
      actionError = { id: c.id, message: `A ${c.status} claim cannot be re-dated.` };
      return;
    }
    if (!/^\d{4}-\d{2}-\d{2}$/.test(to)) {
      actionError = { id: c.id, message: 'Pick the new date for the claim.' };
      return;
    }
    const closed = closedPeriodOf(c.dueBy);
    if (closed) {
      actionError = { id: c.id, message: `The closed period ${closed.name} cannot be changed.` };
      return;
    }
    try {
      await redateClaim(c.id, to);
      delete redateDates[c.id];
    } catch (e) {
      const refused = e instanceof HttpError && e.status === 409;
      actionError = {
        id: c.id,
        message: refused ? 'The claim cannot be re-dated: only a steward may, and not after the person\'s retirement or into a closed period.'
          : 'The claim could not be re-dated.',
      };
    }
  }

  // The amount typed to split off each claim, by claim id.
  let splitAmounts = $state<Record<number, string>>({});

  async function split(c: Claim): Promise<void> {
    actionError = null;
    const part = (splitAmounts[c.id] ?? '').trim();
    if (c.status !== 'OPEN') {
      actionError = { id: c.id, message: `A ${c.status} claim cannot be split.` };
      return;
    }
    if (isDeferred(c)) {
      actionError = { id: c.id, message: `The claim is deferred until ${c.deferredUntil}.` };
      return;
    }
    if (!AMOUNT.test(part) || cents(part) <= 0 || cents(part) >= cents(c.amount)) {
      actionError = { id: c.id, message: 'Type an amount more than 0.00 and less than the claim\'s amount.' };
      return;
    }
    const closed = closedPeriodOf(c.dueBy);
    if (closed) {
      actionError = { id: c.id, message: `The claim is in the closed period ${closed.name}.` };
      return;
    }
    try {
      await splitClaim(c.id, part);
      delete splitAmounts[c.id];
    } catch (e) {
      const refused = e instanceof HttpError && e.status === 409;
      actionError = {
        id: c.id,
        message: refused ? 'The claim cannot be split: your role may not open a claim, or it is not open.'
          : 'The claim could not be split.',
      };
    }
  }

  // The amount typed to part-settle off each claim, by claim id.
  let settlePartAmounts = $state<Record<number, string>>({});

  async function settlePart(c: Claim): Promise<void> {
    actionError = null;
    const part = (settlePartAmounts[c.id] ?? '').trim();
    if (c.status !== 'OPEN') {
      actionError = { id: c.id, message: `A ${c.status} claim cannot be part-settled.` };
      return;
    }
    if (isDeferred(c)) {
      actionError = { id: c.id, message: `The claim is deferred until ${c.deferredUntil}.` };
      return;
    }
    if (!AMOUNT.test(part) || cents(part) <= 0 || cents(part) >= cents(c.amount)) {
      actionError = { id: c.id, message: 'Type an amount more than 0.00 and less than the claim\'s amount.' };
      return;
    }
    const closed = closedPeriodOf(c.dueBy);
    if (closed) {
      actionError = { id: c.id, message: `The claim is in the closed period ${closed.name}.` };
      return;
    }
    if (c.openedBy === session.user) {
      actionError = { id: c.id, message: 'The user who opened a claim cannot settle part of it.' };
      return;
    }
    try {
      await settlePartClaim(c.id, part);
      delete settlePartAmounts[c.id];
    } catch (e) {
      const refused = e instanceof HttpError && e.status === 409;
      actionError = {
        id: c.id,
        message: refused ? 'The claim cannot be part-settled: the split or the settle is not allowed.'
          : 'The claim could not be part-settled.',
      };
    }
  }

  // The person picked to move each claim to, by claim id.
  let reassignTo = $state<Record<number, string>>({});

  /** Everyone else on the sheet a claim can be moved to. */
  const others = $derived(people.list.filter((p) => p.id !== personId));

  async function reassign(c: Claim): Promise<void> {
    actionError = null;
    if (!['DRAFT', 'OPEN', 'PENDING'].includes(c.status)) {
      actionError = { id: c.id, message: `A ${c.status} claim cannot be moved to another person.` };
      return;
    }
    const to = Number(reassignTo[c.id] ?? '');
    if (!to) {
      actionError = { id: c.id, message: 'Pick the person to move the claim to.' };
      return;
    }
    const closed = closedPeriodOf(c.dueBy);
    if (closed) {
      actionError = { id: c.id, message: `The claim is in the closed period ${closed.name}.` };
      return;
    }
    try {
      await reassignClaim(c.id, to);
      delete reassignTo[c.id];
    } catch (e) {
      const refused = e instanceof HttpError && e.status === 409;
      actionError = {
        id: c.id,
        message: refused ? 'The claim cannot be moved: your role may not move a claim, or it is not open or draft.'
          : 'The claim could not be moved.',
      };
    }
  }

  // The person picked and the percent typed to share each claim with, by claim id.
  let shareWith = $state<Record<number, string>>({});
  let sharePcts = $state<Record<number, string>>({});

  /** A share the form accepts: a percent with up to two decimals. */
  const SHARE = /^\d{1,3}(\.\d{1,2})?$/;

  /** A claim's holders as the claim shows them: <name> <share>, comma and space separated. */
  function shownShares(c: Claim): string {
    return sharesOf(c.id)
      .map((s) => `${people.list.find((p) => p.id === s.personId)?.name ?? ''} ${s.share}`)
      .join(', ');
  }

  async function share(c: Claim): Promise<void> {
    actionError = null;
    if (['SETTLED', 'VOID', 'DELETED'].includes(c.status)) {
      actionError = { id: c.id, message: `A ${c.status} claim cannot be shared.` };
      return;
    }
    const to = Number(shareWith[c.id] ?? '');
    if (!to) {
      actionError = { id: c.id, message: 'Pick the person to share the claim with.' };
      return;
    }
    if (to === c.personId) {
      actionError = { id: c.id, message: "A claim cannot be shared with its own person." };
      return;
    }
    const pct = (sharePcts[c.id] ?? '').trim();
    if (!SHARE.test(pct) || cents(pct) <= 0) {
      actionError = { id: c.id, message: 'Type a share more than 0.00 with up to two decimals.' };
      return;
    }
    const held = sharesOf(c.id);
    if (held.some((s) => s.personId === to)) {
      actionError = { id: c.id, message: 'That person already holds a share of the claim.' };
      return;
    }
    if (held.reduce((sum, s) => sum + cents(s.share), 0) + cents(pct) > 10_000) {
      actionError = { id: c.id, message: 'The shares would total more than 100.00.' };
      return;
    }
    try {
      await shareClaim(c.id, to, pct);
      delete sharePcts[c.id];
    } catch {
      actionError = { id: c.id, message: 'The claim could not be shared.' };
    }
  }

  // The user typed to assign each REVIEW claim's review to, by claim id.
  let reviewUsers = $state<Record<number, string>>({});

  async function assignTo(c: Claim): Promise<void> {
    actionError = null;
    const to = (reviewUsers[c.id] ?? '').trim();
    if (to === '') {
      actionError = { id: c.id, message: 'Type the user to assign the review to.' };
      return;
    }
    if (c.status !== 'REVIEW') {
      actionError = { id: c.id, message: `A ${c.status} claim cannot be assigned for review.` };
      return;
    }
    try {
      await assignReview(c.id, to);
      delete reviewUsers[c.id];
    } catch {
      actionError = { id: c.id, message: 'The review could not be assigned (only a steward can assign one).' };
    }
  }

  // The amount typed to change each draft's amount in its row, by claim id.
  let inlineAmounts = $state<Record<number, string>>({});
  let inlineSaving = false; // an inline save is waiting for its answer: a second press is dropped

  /** Save a draft's amount typed in its row: the claim form's rules, its other fields kept as they are. */
  async function saveInline(c: Claim): Promise<void> {
    actionError = null;
    const typed = (inlineAmounts[c.id] ?? '').trim();
    if (!AMOUNT.test(typed)) {
      actionError = { id: c.id, message: 'Type an amount with up to two decimals.' };
      return;
    }
    if (c.status !== 'DRAFT') {
      actionError = { id: c.id, message: `A ${c.status} claim cannot be edited; void it and add a new one.` };
      return;
    }
    const closed = closedPeriodOf(c.dueBy);
    if (closed) {
      actionError = { id: c.id, message: `The claim is in the closed period ${closed.name}.` };
      return;
    }
    if (linesOf(c.id).length > 0 && cents(typed) !== cents(c.amount)) {
      actionError = { id: c.id, message: 'The claim takes its amount from its lines.' };
      return;
    }
    if (inlineSaving) return;
    inlineSaving = true;
    try {
      await updateClaim(c.id, { amount: typed, date: c.date, note: c.note, corrects: c.corrects === null ? '' : String(c.corrects), ref: c.ref ?? '', tags: c.tags ?? '' });
      inlineAmounts[c.id] = '';
      // The store released the claim's lock on save: an editor this user had open on it is closed.
      if (editingId === c.id) reset();
    } catch (e) {
      actionError = { id: c.id, message: e instanceof HttpError && e.status === 409
        ? (c.lockedBy && c.lockedBy !== session.user ? `The claim is being edited by ${c.lockedBy}.`
          : 'The claim cannot be saved: it may be locked by another user, or your role may not edit it.')
        : 'The claim could not be saved.' };
    } finally {
      inlineSaving = false;
    }
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (submitting) return;
    error = '';
    // Submitting the person's claim form is the next action on their claims: an earlier claim's refusal is cleared.
    actionError = null;
    if (!SIGNED_AMOUNT.test(amount.trim())) {
      error = 'Type an amount with up to two decimals.';
      return;
    }
    const negative = amount.trim().startsWith('-');
    const f = { amount: amount.trim(), date: date.trim(), note, corrects: corrects.trim(), ref: ref.trim(), tags };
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
    // A claim belongs to the period of its due-by: an edit keeps the one fixed when it was added; for a new
    // claim the store works it out (its date plus the terms it would get) and refuses one in a closed period.
    const editing = editingId === null ? undefined : list.find((c) => c.id === editingId);
    const closed = editing ? closedPeriodOf(editing.dueBy) : undefined;
    if (closed) {
      error = `The claim is in the closed period ${closed.name}.`;
      return;
    }
    if (editing && linesOf(editing.id).length > 0 && cents(f.amount) !== cents(editing.amount)) {
      // The amount is not the editor's to change: the editor closes (its lock released) and the form is back to adding.
      cancel();
      error = 'The claim takes its amount from its lines.';
      return;
    }
    submitting = true;
    try {
      if (editingId === null) await addClaim(personId, f);
      else await updateClaim(editingId, f);
      reset();
    } catch (e) {
      const refused = e instanceof HttpError && e.status === 409;
      // The store refuses a reference another claim on the sheet already carries (compared without regard to case).
      const refUsed = f.ref !== '' && claims.list.some((c) => c.id !== editingId && (c.ref ?? '').toLowerCase() === f.ref.toLowerCase());
      error = refused && refUsed ? `The reference ${f.ref} is already used on this sheet.`
        : refused && negative ? 'The correction must name a settled claim of this person.'
        : editingId === null ? 'The claim could not be added.' : 'The claim could not be saved.';
    } finally {
      submitting = false;
    }
  }

  let templateName = $state('');
  let addingFromTemplate = false; // an add from a template is waiting for its answer: a second press is dropped

  /** Add a DRAFT claim from the chosen template, as the store holds it now, by every rule of the claim form. */
  async function addFromTemplate(): Promise<void> {
    if (addingFromTemplate) return;
    error = '';
    if (templateName === '') {
      error = 'Choose a template.';
      return;
    }
    addingFromTemplate = true;
    try {
      await claimFromTemplate(personId, templateName);
    } catch {
      error = 'The claim could not be added from the template.';
    } finally {
      addingFromTemplate = false;
    }
  }
</script>

<form data-testid="claim-form" onsubmit={submit}>
  <label>Amount <input data-testid="claim-form-amount" inputmode="decimal" bind:value={amount} oninput={() => (error = '')} /></label>
  <label>Date <input type="date" data-testid="claim-form-date" bind:value={date} oninput={() => (error = '')} /></label>
  <label>Note <input data-testid="claim-form-note" bind:value={note} oninput={() => (error = '')} /></label>
  <label>Corrects <input data-testid="claim-form-corrects" inputmode="numeric" bind:value={corrects} oninput={() => (error = '')} /></label>
  <label>Reference <input data-testid="claim-form-ref" bind:value={ref} oninput={() => (error = '')} /></label>
  <label>Tags <input data-testid="claim-form-tags" placeholder="comma separated" bind:value={tags} oninput={() => (error = '')} /></label>
  <label>Template
    <select data-testid="claim-template-select" bind:value={templateName} onchange={() => (error = '')}>
      <option value="">—</option>
      {#each templates.list as t (t.name)}<option value={t.name}>{t.name}</option>{/each}
    </select></label>
  <button type="button" data-testid="claim-template-add" onclick={addFromTemplate}>Add from template</button>
  <button type="submit" data-testid="claim-form-submit">{editingId === null ? 'Add claim' : 'Save claim'}</button>
  {#if error}<p data-testid="claim-form-error" role="alert">{error}</p>{/if}
</form>

<ul data-testid="claims-list">
  {#each list as c (c.id)}
    <li data-testid="claim-row-{c.id}">
      <input type="checkbox" data-testid="claim-select" aria-label="Select claim" checked={isSelected(c.id)}
        onchange={(e) => setSelected(c.id, e.currentTarget.checked)} />
      <span data-testid="claim-number">{c.number ?? ''}</span>
      <span data-testid="claim-amount">{figure(c.amount)}</span>
      <span data-testid="claim-due">{figure(dueOf(c))}</span>
      <span data-testid="claim-date">{c.date}</span>
      <span data-testid="claim-policy" title="Policy version in force on the claim's date">{policyVersionOn(c.date)}</span>
      <span data-testid="claim-due-by">{dueBy(c)}</span>
      <span data-testid="claim-overdue">{isOverdue(c, shownToday()) ? 'yes' : 'no'}</span>
      <span data-testid="claim-review-late">{isReviewLate(c, shownToday()) ? 'yes' : 'no'}</span>
      <span data-testid="claim-pending-late">{isPendingLate(c, shownToday()) ? 'yes' : 'no'}</span>
      <span data-testid="claim-period">{periodOf(c.dueBy)?.name ?? ''}</span>
      <span data-testid="claim-note" style="white-space: pre">{c.note}</span>
      <span data-testid="claim-corrects">{c.corrects ?? ''}</span>
      <span data-testid="claim-ref">{c.ref ?? ''}</span>
      <span data-testid="claim-tags">{shownTags(c)}</span>
      <span data-testid="claim-split-from">{c.splitFrom ?? ''}</span>
      <span data-testid="claim-late-entry">{c.lateEntry ? 'yes' : 'no'}</span>
      <span data-testid="claim-status">{c.status}</span>
      <span data-testid="claim-batch" title="Settle batch">{c.batch ?? ''}</span>
      <span data-testid="claim-stated">{c.stated ? 'yes' : 'no'}</span>
      <span data-testid="claim-opened-by">{c.openedBy ?? ''}</span>
      <span data-testid="claim-deferred">{isDeferred(c) ? 'yes' : 'no'}</span>
      <span data-testid="claim-deferred-until">{c.deferredUntil ?? ''}</span>
      <span data-testid="claim-proofs">{c.proofs ?? 0}</span>
      <span title="Receipts">receipts <span data-testid="claim-proofs-receipt">{proofsOfKind(c, 'receipt')}</span></span>
      <span title="Photos">photos <span data-testid="claim-proofs-photo">{proofsOfKind(c, 'photo')}</span></span>
      <select data-testid="claim-proof-kind" aria-label="Kind of proof" bind:value={proofKinds[c.id]} onchange={() => (actionError = null)}>
        <option value="">(receipt)</option>
        {#each PROOF_KINDS as k (k)}
          <option value={k}>{k}</option>
        {/each}
      </select>
      <span data-testid="claim-held" title="Held">{c.held ? 'yes' : 'no'}</span>
      <button type="button" data-testid="claim-hold" onclick={() => toggleHold(c)}>{c.held ? 'Release' : 'Hold'}</button>
      <span data-testid="claim-reminded">{c.remindedOn ?? ''}</span>
      <button type="button" data-testid="claim-remind" onclick={() => remind(c)}>Remind</button>
      <span data-testid="claim-waived" title="Late charge waived">{c.waived ? 'yes' : 'no'}</span>
      <button type="button" data-testid="claim-waive" onclick={() => waive(c)}>Waive late charge</button>
      <button type="button" data-testid="claim-proof" onclick={() => proof(c)}>Add proof</button>
      <button type="button" data-testid="claim-open" onclick={() => act(c, 'open')}>Open</button>
      <button type="button" data-testid="claim-review" onclick={() => act(c, 'review')}>Review</button>
      <input type="date" data-testid="claim-settle-date" aria-label="Settle as of" value={settleDates[c.id] ?? ''}
        oninput={(e) => { settleDates[c.id] = e.currentTarget.value; if (actionError?.id === c.id) actionError = null; }} />
      <button type="button" data-testid="claim-settle" onclick={() => act(c, 'settle')}>Settle</button>
      <button type="button" data-testid="claim-resettle" onclick={() => resettle(c)}>Re-settle</button>
      <button type="button" data-testid="claim-approve" onclick={() => act(c, 'approve')}>Approve</button>
      <input data-testid="claim-reject-reason" aria-label="Reason to reject" placeholder="Reason"
        value={rejectReasons[c.id] ?? ''}
        oninput={(e) => { rejectReasons[c.id] = e.currentTarget.value; if (actionError?.id === c.id) actionError = null; }} />
      <button type="button" data-testid="claim-reject" onclick={() => act(c, 'reject')}>Reject</button>
      <input type="date" data-testid="claim-defer-date" aria-label="Defer until" value={deferDates[c.id] ?? ''}
        oninput={(e) => { deferDates[c.id] = e.currentTarget.value; if (actionError?.id === c.id) actionError = null; }} />
      <button type="button" data-testid="claim-defer" onclick={() => defer(c)}>Defer</button>
      <input type="date" data-testid="claim-due-by-new" aria-label="New due-by" value={dueByDates[c.id] ?? ''}
        oninput={(e) => { dueByDates[c.id] = e.currentTarget.value; if (actionError?.id === c.id) actionError = null; }} />
      <button type="button" data-testid="claim-set-due-by" onclick={() => setDueBy(c)}>Set due-by</button>
      <input type="date" data-testid="claim-date-new" aria-label="New date" value={redateDates[c.id] ?? ''}
        oninput={(e) => { redateDates[c.id] = e.currentTarget.value; if (actionError?.id === c.id) actionError = null; }} />
      <button type="button" data-testid="claim-redate" onclick={() => redate(c)}>Re-date</button>
      <input data-testid="claim-split-amount" aria-label="Amount to split off" inputmode="decimal" placeholder="Split amount"
        value={splitAmounts[c.id] ?? ''}
        oninput={(e) => { splitAmounts[c.id] = e.currentTarget.value; if (actionError?.id === c.id) actionError = null; }} />
      <button type="button" data-testid="claim-split" onclick={() => split(c)}>Split</button>
      <input data-testid="claim-settle-part-amount" aria-label="Amount to settle" inputmode="decimal" placeholder="Settle part"
        value={settlePartAmounts[c.id] ?? ''}
        oninput={(e) => { settlePartAmounts[c.id] = e.currentTarget.value; if (actionError?.id === c.id) actionError = null; }} />
      <button type="button" data-testid="claim-settle-part" onclick={() => settlePart(c)}>Settle part</button>
      {#if voidReasons.list.length > 0}
        <select data-testid="claim-void-reason" aria-label="Reason to void" value={voidChoices[c.id] ?? ''}
          onchange={(e) => { voidChoices[c.id] = e.currentTarget.value; if (actionError?.id === c.id) actionError = null; }}>
          <option value="">Void reason…</option>
          {#each voidReasons.list as v (v.reason)}<option value={v.reason}>{v.reason}</option>{/each}
        </select>
      {/if}
      <button type="button" data-testid="claim-void" onclick={() => act(c, 'void')}>Void</button>
      <button type="button" data-testid="claim-delete" onclick={() => act(c, 'delete')}>Delete</button>
      <button type="button" data-testid="claim-restore" onclick={() => act(c, 'restore')}>Restore</button>
      <select data-testid="claim-reassign-to" aria-label="Move to person" value={reassignTo[c.id] ?? ''}
        onchange={(e) => { reassignTo[c.id] = e.currentTarget.value; if (actionError?.id === c.id) actionError = null; }}>
        <option value="">Move to…</option>
        {#each others as p (p.id)}<option value={String(p.id)}>{p.name}</option>{/each}
      </select>
      <button type="button" data-testid="claim-reassign" onclick={() => reassign(c)}>Move</button>
      <span data-testid="claim-shares" title="Shared with">{shownShares(c)}</span>
      <select data-testid="claim-share-select" aria-label="Share with person" value={shareWith[c.id] ?? ''}
        onchange={(e) => { shareWith[c.id] = e.currentTarget.value; if (actionError?.id === c.id) actionError = null; }}>
        <option value="">Share with…</option>
        {#each people.list as p (p.id)}<option value={String(p.id)}>{p.name}</option>{/each}
      </select>
      <input data-testid="claim-share-pct" aria-label="Share percent" inputmode="decimal" placeholder="Share %"
        value={sharePcts[c.id] ?? ''}
        oninput={(e) => { sharePcts[c.id] = e.currentTarget.value; if (actionError?.id === c.id) actionError = null; }} />
      <button type="button" data-testid="claim-share-add" onclick={() => share(c)}>Share</button>
      <span data-testid="claim-review-assigned" title="Review assigned to">{assigneeOf(c.id)}</span>
      <input data-testid="claim-review-user" aria-label="Assign review to user" placeholder="Reviewer"
        value={reviewUsers[c.id] ?? ''}
        oninput={(e) => { reviewUsers[c.id] = e.currentTarget.value; if (actionError?.id === c.id) actionError = null; }} />
      <button type="button" data-testid="claim-review-assign" onclick={() => assignTo(c)}>Assign review</button>
      <input data-testid="claim-inline-amount" aria-label="New amount" inputmode="decimal" placeholder="Amount"
        value={inlineAmounts[c.id] ?? ''}
        oninput={(e) => { inlineAmounts[c.id] = e.currentTarget.value; if (actionError?.id === c.id) actionError = null; }} />
      <button type="button" data-testid="claim-inline-save" onclick={() => saveInline(c)}>Save amount</button>
      {#if editingId === c.id}
        <button type="button" data-testid="claim-cancel" onclick={cancel}>Cancel</button>
      {:else}
        <button type="button" data-testid="claim-edit" onclick={() => openEditor(c)}>Edit</button>
      {/if}
      {#if actionError?.id === c.id}<p data-testid="claim-error" role="alert">{actionError.message}</p>{/if}
      <input data-testid="claim-comment-text" aria-label="Comment" placeholder="Comment"
        value={commentTexts[c.id] ?? ''}
        oninput={(e) => { commentTexts[c.id] = e.currentTarget.value; if (actionError?.id === c.id) actionError = null; }} />
      <button type="button" data-testid="claim-comment-add" onclick={() => comment(c)}>Comment</button>
      <input data-testid="claim-line-label" aria-label="Line label" placeholder="Label"
        value={lineInputs[c.id]?.label ?? ''}
        oninput={(e) => { lineInput(c.id).label = e.currentTarget.value; if (actionError?.id === c.id) actionError = null; }} />
      <input data-testid="claim-line-qty" aria-label="Line quantity" inputmode="numeric" placeholder="Qty"
        value={lineInputs[c.id]?.qty ?? ''}
        oninput={(e) => { lineInput(c.id).qty = e.currentTarget.value; if (actionError?.id === c.id) actionError = null; }} />
      <input data-testid="claim-line-unit" aria-label="Line unit amount" inputmode="decimal" placeholder="Unit"
        value={lineInputs[c.id]?.unit ?? ''}
        oninput={(e) => { lineInput(c.id).unit = e.currentTarget.value; if (actionError?.id === c.id) actionError = null; }} />
      <button type="button" data-testid="claim-line-add" onclick={() => line(c)}>Add line</button>
      <ol data-testid="claim-lines">
        {#each linesOf(c.id) as l (l.id)}
          <li data-testid="claim-lines-line">{l.label} {l.qty} x {l.unit}</li>
        {/each}
      </ol>
      <ol data-testid="claim-comments">
        {#each commentsOf(c.id) as m (m.id)}
          <li data-testid="claim-comments-line">{m.by} on {m.date}: {m.text}</li>
        {/each}
      </ol>
      <ol data-testid="claim-log">
        {#each c.log as l, i (i)}
          <li data-testid="claim-log-line">{l.status} by {l.by} on {l.date} due={l.due}</li>
        {/each}
      </ol>
      <ClaimTimeline claimId={c.id} />
    </li>
  {/each}
</ul>
