<script lang="ts">
  import { fig } from '../locale.svelte';
  import { HttpError } from '../api/http';
  import { session } from '../session.svelte';
  import {
    addClaim,
    addClaimLine,
    addClaimProof,
    missingProofKinds,
    proofsOf,
    PROOF_KINDS,
    type ProofKind,
    changeClaimStatus,
    settleClaimAsOf,
    deferClaim,
    isAmount,
    isDeferred,
    boundByStatement,
    isCorrection,
    lockClaim,
    unlockClaim,
    reassignClaim,
    redateClaim,
    setClaimDueBy,
    remindClaim,
    waiveClaim,
    assignReview,
    holdClaim,
    shareClaim,
    resettleClaim,
    splitClaim,
    settleClaimPart,
    formatTags,
    toCents,
    updateClaim,
    type Claim,
    type ClaimAction,
    isReviewLate,
    isPendingLate,
  } from '../api/claims';
  import { addComment } from '../api/comments';
  import { claimTimeline } from '../api/audit';
  import type { Retirement } from '../api/people';
  import { addClaimFromTemplate } from '../api/templates';
  import { policyVersionOn } from '../api/settings';

  // One person's claims, listed newest first, with the one claim form: it adds a claim, or saves
  // the claim being edited (`editingId`). Every claim the store returns goes to `onsaved`, which
  // keeps the sheet's list of claims.
  let {
    sheetId,
    personId,
    claims,
    onsaved,
    due,
    period,
    capped,
    dueBy,
    overdue,
    closedOn,
    retiredFrom,
    retirements,
    others,
    everyone,
    selected,
    onselect,
    refTaken,
    voidReasons,
    onvoided,
    templates,
    comments,
    oncommented,
  }: {
    sheetId: string;
    personId: number;
    claims: Claim[];
    onsaved: (claim: Claim) => void;
    /** The claim's due as the screen shows it. */
    due: (claim: Claim) => string;
    /** The name of the period the claim belongs to; empty when none. */
    period: (claim: Claim) => string;
    /** The name of the claim's period when that period has a cap the person's OPEN or PENDING claims in
     *  it already reach (so the claim cannot be opened); null otherwise. */
    capped: (claim: Claim) => string | null;
    /** The claim's due-by date (YYYY-MM-DD), fixed when the claim was created. */
    dueBy: (claim: Claim) => string;
    /** Whether the claim is overdue: OPEN or PENDING, with its due-by before the sheet's today. */
    overdue: (claim: Claim) => boolean;
    /** Whether `date` (YYYY-MM-DD) lies in a closed period: no claim due by it may change. */
    closedOn: (date: string) => boolean;
    /** The date the person is retired from; no claim of theirs may be dated after it. */
    retiredFrom: string | null;
    /** The person's past retirements: no claim of theirs may be dated after one's from and before its to. */
    retirements: Retirement[];
    /** The other people on the sheet, any of whom a claim may be moved to. */
    others: { id: number; name: string }[];
    /** Everyone on the sheet, any of whom (but the claim's own person) a claim may be shared with. */
    everyone: { id: number; name: string }[];
    /** The claims selected for a bulk action, by claim id. */
    selected: Record<number, boolean>;
    /** Select (true) or unselect (false) a claim for a bulk action. */
    onselect: (id: number, on: boolean) => void;
    /** Whether `ref` is already on a claim of the sheet other than `exceptId` (regardless of case). */
    refTaken: (ref: string, exceptId: number | null) => boolean;
    /** The sheet's void reasons; while there are any, a void needs one of them. */
    voidReasons: string[];
    /** The names of the sheet's claim templates. */
    templates: string[];
    /** A claim was voided with this reason. */
    onvoided: (reason: string) => void;
    /** Every claim's comment lines, by claim id, oldest first. */
    comments: Record<number, string[]>;
    /** A comment was added to a claim, which now has these comment lines. */
    oncommented: (claimId: number, lines: string[]) => void;
  } = $props();

  /** The past retirement `date` (YYYY-MM-DD) falls strictly within, if any. */
  function pastRetirement(date: string): Retirement | undefined {
    return retirements.find((r) => date > r.from && date < r.to);
  }

  const CLOSED = 'This claim is due by a day in a closed period and cannot be changed.';
  const NOT_DRAFT = (status: string): string =>
    `A ${status} claim cannot be edited; only a draft can. To change an open claim, void it and add a new one.`;

  let editingId = $state<number | null>(null);
  let amount = $state('');
  let date = $state('');
  let note = $state('');
  let corrects = $state('');
  let ref = $state('');
  let tags = $state('');
  let formError = $state('');
  let saving = $state(false);

  // The error of the last status change refused on each claim, by claim id.
  let claimErrors = $state<Record<number, string>>({});
  // The timeline shown for each claim, by claim id: its audit lines, newest first.
  let timelines = $state<Record<number, string[]>>({});

  async function showTimeline(claim: Claim) {
    delete timelines[claim.id];
    delete claimErrors[claim.id];
    try {
      timelines[claim.id] = await claimTimeline(sheetId, claim.id);
    } catch (e) {
      claimErrors[claim.id] = e instanceof Error ? e.message : String(e);
    }
  }
  let changing = $state<number | null>(null);
  // The reason typed for rejecting each pending claim, by claim id.
  let rejectReasons = $state<Record<number, string>>({});
  // The void reason chosen for each claim, by claim id.
  let voidChoices = $state<Record<number, string>>({});
  // The date typed to settle each claim as of, by claim id (blank: the sheet's today).
  let settleDates = $state<Record<number, string>>({});

  const DONE: Record<ClaimAction, string> = {
    open: 'opened',
    review: 'reviewed',
    settle: 'settled',
    approve: 'approved',
    reject: 'rejected',
    void: 'voided',
    delete: 'deleted',
    restore: 'restored',
  };

  async function changeStatus(claim: Claim, action: ClaimAction): Promise<void> {
    if (changing === claim.id) return; // a second press before the first has answered
    delete claimErrors[claim.id];
    if (closedOn(claim.dueBy)) {
      claimErrors[claim.id] = CLOSED;
      return;
    }
    const voidReason = action === 'void' && voidReasons.length > 0 ? (voidChoices[claim.id] ?? '') : undefined;
    const reason = action === 'reject' ? (rejectReasons[claim.id] ?? '').trim() : voidReason;
    if (action === 'reject' && claim.status === 'PENDING' && reason === '') {
      claimErrors[claim.id] = 'Give a reason to reject this claim.';
      return;
    }
    if (action === 'void' && voidReasons.length > 0 && !voidReasons.includes(voidReason ?? '')) {
      claimErrors[claim.id] = 'Choose a reason to void this claim.';
      return;
    }
    const settleOn = action === 'settle' ? (settleDates[claim.id] ?? '').trim() : '';
    if (settleOn !== '' && (!/^\d{4}-\d{2}-\d{2}$/.test(settleOn) || settleOn > session.sheetToday)) {
      claimErrors[claim.id] = `Give a date on or before the sheet's today (${session.sheetToday}) to settle this claim as of.`;
      return;
    }
    changing = claim.id;
    try {
      const saved = settleOn !== ''
        ? await settleClaimAsOf(sheetId, claim.id, settleOn)
        : await changeClaimStatus(sheetId, claim.id, action, reason);
      onsaved(saved);
      if (action === 'settle') delete settleDates[claim.id];
      if (action === 'reject') delete rejectReasons[claim.id];
      if (action === 'void') {
        if (voidReason && saved.status === 'VOID') onvoided(voidReason);
        delete voidChoices[claim.id];
      }
    } catch (e) {
      claimErrors[claim.id] =
        e instanceof HttpError && e.status === 403 && (action === 'settle' || action === 'approve') && claim.openedBy === session.user
          ? `Whoever opened a claim cannot ${action} it; another user must.`
          : e instanceof HttpError && e.status === 403 && (action === 'settle' || action === 'approve') && claim.editedBy === session.user
          ? `Whoever last edited a claim cannot ${action} it; another user must.`
          : e instanceof HttpError && e.status === 403 && (action === 'approve' || action === 'reject')
          ? 'Only a steward or the person\'s approver can approve or reject a pending claim.'
          : e instanceof HttpError && e.status === 403 && action === 'review'
          ? 'Only a steward can review a claim.'
          : e instanceof HttpError && e.status === 403 && action === 'void' && claim.status === 'SETTLED'
          ? 'Only a steward can void a settled claim.'
          : e instanceof HttpError && e.status === 403
          ? `Your role may not ${action} a claim on this sheet.`
          : e instanceof HttpError && e.status === 409 && closedOn(claim.dueBy)
          ? CLOSED
          : e instanceof HttpError && e.status === 409 && (action === 'settle' || action === 'approve') && missingProofKinds(claim, session.proofKinds).length > 0
            && (claim.status === 'OPEN' || claim.status === 'PENDING') && !isDeferred(claim, session.sheetToday)
          ? `This claim is due above the proof threshold; add ${session.proofKinds.trim() === '' ? 'a proof' : `a proof of each kind (${missingProofKinds(claim, session.proofKinds).join(', ')} missing)`} before it can be ${DONE[action]}.`
          : e instanceof HttpError && e.status === 409 && action === 'open' && claim.status === 'DRAFT' && capped(claim) !== null
          ? `Period ${capped(claim)} caps this person's open claims, and they already have that many in it.`
          : e instanceof HttpError && e.status === 409 && action === 'open' && claim.status === 'DRAFT' && !claim.note?.trim()
          ? 'This claim is due above the note threshold; add a note before it can be opened.'
          : e instanceof HttpError && e.status === 409 && action === 'settle' && isDeferred(claim, session.sheetToday)
          ? `This claim is deferred until ${claim.deferredUntil}; it cannot be settled before then.`
          : e instanceof HttpError && e.status === 409 && action === 'restore' && claim.status === 'DELETED'
          ? 'A deleted claim can be restored only on the day it was deleted.'
          : e instanceof HttpError && e.status === 409 && action === 'void' && claim.status === 'SETTLED'
          ? 'A settled claim can be voided only within 7 days of its settlement.'
          : e instanceof HttpError && e.status === 409
          ? `A ${claim.status} claim cannot be ${DONE[action]}.`
          : e instanceof HttpError && e.status === 400 && action === 'void'
          ? 'Choose a reason from the sheet\'s void reasons to void this claim.'
          : e instanceof HttpError && e.status === 400 && action === 'settle' && settleOn !== ''
          ? `This claim cannot be settled as of ${settleOn}: it did not exist then, or the date is after the sheet's today.`
          : e instanceof HttpError && e.status === 400 && action === 'reject'
          ? 'Give a reason (at most 200 characters) to reject this claim.'
          : 'Could not change this claim.';
    } finally {
      changing = null;
    }
  }

  async function resettle(claim: Claim): Promise<void> {
    if (changing === claim.id) return;
    delete claimErrors[claim.id];
    if (claim.status !== 'SETTLED') {
      claimErrors[claim.id] = `A ${claim.status} claim cannot be re-settled; only a settled one can.`;
      return;
    }
    if (closedOn(claim.dueBy)) {
      claimErrors[claim.id] = CLOSED;
      return;
    }
    changing = claim.id;
    try {
      onsaved(await resettleClaim(sheetId, claim.id));
    } catch (e) {
      claimErrors[claim.id] =
        e instanceof HttpError && e.status === 403
          ? 'Only a steward can re-settle a claim.'
          : e instanceof HttpError && e.status === 409
          ? 'This claim cannot be re-settled (its status or a closed period forbids it).'
          : 'Could not re-settle this claim.';
    } finally {
      changing = null;
    }
  }

  async function remind(claim: Claim): Promise<void> {
    if (changing === claim.id) return;
    delete claimErrors[claim.id];
    if (claim.status !== 'OPEN' && claim.status !== 'PENDING') {
      claimErrors[claim.id] = `A ${claim.status} claim cannot be reminded; only an open or pending one can.`;
      return;
    }
    if (claim.reminded === session.sheetToday) {
      claimErrors[claim.id] = `This claim was already reminded today (${session.sheetToday}).`;
      return;
    }
    changing = claim.id;
    try {
      onsaved(await remindClaim(sheetId, claim.id));
    } catch (e) {
      claimErrors[claim.id] =
        e instanceof HttpError && e.status === 403
          ? 'Your role may not remind a claim on this sheet.'
          : e instanceof HttpError && e.status === 409
          ? 'This claim cannot be reminded (it is not open or pending, or was already reminded today); reload the sheet.'
          : 'Could not remind this claim.';
    } finally {
      changing = null;
    }
  }

  // The person chosen to share each claim with (their id) and the share percent typed, by claim id.
  let shareTo = $state<Record<number, string>>({});
  let sharePcts = $state<Record<number, string>>({});

  /** The claim's holders as shown: `<name> <share>`, comma and space separated. */
  function sharesText(claim: Claim): string {
    return (claim.shares ?? [])
      .map((s) => `${everyone.find((p) => p.id === s.personId)?.name ?? '?'} ${s.share}`)
      .join(', ');
  }

  /** Share the claim with the person chosen at the share percent typed. */
  async function share(claim: Claim): Promise<void> {
    if (changing === claim.id) return;
    delete claimErrors[claim.id];
    const to = shareTo[claim.id] ?? '';
    const pct = (sharePcts[claim.id] ?? '').trim();
    if (to === '') {
      claimErrors[claim.id] = 'Choose a person to share this claim with.';
      return;
    }
    const holderId = Number(to);
    if (claim.status === 'SETTLED' || claim.status === 'VOID' || claim.status === 'DELETED') {
      claimErrors[claim.id] = `A ${claim.status} claim cannot be shared.`;
      return;
    }
    if (holderId === claim.personId) {
      claimErrors[claim.id] = 'A claim cannot be shared with its own person.';
      return;
    }
    if (!/^\d+(\.\d{1,2})?$/.test(pct) || toCents(pct) <= 0) {
      claimErrors[claim.id] = 'A share is a percent more than 0.00, with up to two decimals.';
      return;
    }
    const shares = claim.shares ?? [];
    if (shares.some((s) => s.personId === holderId)) {
      claimErrors[claim.id] = 'That person already holds a share of this claim.';
      return;
    }
    if (shares.reduce((sum, s) => sum + toCents(s.share), toCents(pct)) > 10000) {
      claimErrors[claim.id] = 'The shares of a claim cannot total more than 100.00.';
      return;
    }
    changing = claim.id;
    try {
      onsaved(await shareClaim(sheetId, claim.id, holderId, pct));
    } catch (e) {
      claimErrors[claim.id] =
        e instanceof HttpError && e.status === 403
          ? 'Your role may not share a claim on this sheet.'
          : e instanceof HttpError && (e.status === 409 || e.status === 400)
          ? 'This claim cannot be shared so (its own person, a holder already, over 100.00 in all, or it is settled, void or deleted); reload the sheet.'
          : 'Could not share this claim.';
    } finally {
      changing = null;
    }
  }

  /** Hold the claim, or release it when it is held. */
  async function toggleHold(claim: Claim): Promise<void> {
    if (changing === claim.id) return;
    delete claimErrors[claim.id];
    const verb = claim.held ? 'released' : 'held';
    if (claim.status !== 'OPEN' && claim.status !== 'PENDING') {
      claimErrors[claim.id] = `A ${claim.status} claim cannot be ${verb}; only an open or pending one can.`;
      return;
    }
    changing = claim.id;
    try {
      onsaved(await holdClaim(sheetId, claim.id, !claim.held));
    } catch (e) {
      claimErrors[claim.id] =
        e instanceof HttpError && e.status === 409
          ? `This claim cannot be ${verb} (it is not open or pending, or was changed meanwhile); reload the sheet.`
          : `Could not ${claim.held ? 'release' : 'hold'} this claim.`;
    } finally {
      changing = null;
    }
  }

  // The user typed to assign each claim's review to, by claim id.
  let reviewUsers = $state<Record<number, string>>({});

  /** Assign the REVIEW claim's review to the user typed. */
  async function assign(claim: Claim): Promise<void> {
    if (changing === claim.id) return;
    delete claimErrors[claim.id];
    const to = (reviewUsers[claim.id] ?? '').trim();
    if (to === '' || to.includes(' ')) {
      claimErrors[claim.id] = 'Enter the user to assign the review to (a name without spaces).';
      return;
    }
    if (claim.status !== 'REVIEW') {
      claimErrors[claim.id] = `A ${claim.status} claim cannot be assigned for review; only a claim in review can.`;
      return;
    }
    changing = claim.id;
    try {
      onsaved(await assignReview(sheetId, claim.id, to));
    } catch (e) {
      claimErrors[claim.id] =
        e instanceof HttpError && e.status === 403
          ? "Only a steward can assign a claim's review."
          : e instanceof HttpError && e.status === 409
          ? 'This claim cannot be assigned for review (it is not in review); reload the sheet.'
          : "Could not assign this claim's review.";
    } finally {
      changing = null;
    }
  }

  async function waive(claim: Claim): Promise<void> {
    if (changing === claim.id) return;
    delete claimErrors[claim.id];
    if (claim.status !== 'OPEN' && claim.status !== 'PENDING') {
      claimErrors[claim.id] = `A ${claim.status} claim's late charge cannot be waived; only an open or pending one's can.`;
      return;
    }
    if (claim.waived) {
      claimErrors[claim.id] = "This claim's late charge is already waived.";
      return;
    }
    changing = claim.id;
    try {
      onsaved(await waiveClaim(sheetId, claim.id));
    } catch (e) {
      claimErrors[claim.id] =
        e instanceof HttpError && e.status === 403
          ? "Only a steward can waive a claim's late charge."
          : e instanceof HttpError && e.status === 409
          ? "This claim's late charge cannot be waived (it is not open or pending, or is already waived); reload the sheet."
          : "Could not waive this claim's late charge.";
    } finally {
      changing = null;
    }
  }

  // The date typed to defer each claim until, by claim id.
  let deferDates = $state<Record<number, string>>({});

  async function defer(claim: Claim): Promise<void> {
    if (changing === claim.id) return;
    delete claimErrors[claim.id];
    const until = (deferDates[claim.id] ?? '').trim();
    if (claim.status !== 'OPEN') {
      claimErrors[claim.id] = `A ${claim.status} claim cannot be deferred; only an open one can.`;
      return;
    }
    if (closedOn(claim.dueBy)) {
      claimErrors[claim.id] = CLOSED;
      return;
    }
    if (!/^\d{4}-\d{2}-\d{2}$/.test(until) || until <= session.sheetToday) {
      claimErrors[claim.id] = `Give a date after the sheet's today (${session.sheetToday}) to defer this claim until.`;
      return;
    }
    changing = claim.id;
    try {
      onsaved(await deferClaim(sheetId, claim.id, until));
      delete deferDates[claim.id];
    } catch (e) {
      claimErrors[claim.id] =
        e instanceof HttpError && e.status === 409 && closedOn(claim.dueBy)
          ? CLOSED
          : e instanceof HttpError && e.status === 409
          ? 'This claim is no longer open and cannot be deferred; reload the sheet.'
          : e instanceof HttpError && e.status === 400
          ? "A claim is deferred to a date after the sheet's today."
          : 'Could not defer this claim.';
    } finally {
      changing = null;
    }
  }

  // The new due-by typed to set each claim's due-by to, by claim id.
  let dueByDates = $state<Record<number, string>>({});

  async function setDueBy(claim: Claim): Promise<void> {
    if (changing === claim.id) return;
    delete claimErrors[claim.id];
    const to = (dueByDates[claim.id] ?? '').trim();
    if (claim.status !== 'DRAFT' && claim.status !== 'OPEN' && claim.status !== 'PENDING') {
      claimErrors[claim.id] = `A ${claim.status} claim's due-by cannot be set; only a draft, open or pending one's can.`;
      return;
    }
    if (!/^\d{4}-\d{2}-\d{2}$/.test(to)) {
      claimErrors[claim.id] = 'Give the new due-by (YYYY-MM-DD) for this claim.';
      return;
    }
    if (closedOn(claim.dueBy) || closedOn(to)) {
      claimErrors[claim.id] = CLOSED;
      return;
    }
    changing = claim.id;
    try {
      onsaved(await setClaimDueBy(sheetId, claim.id, to));
      delete dueByDates[claim.id];
    } catch (e) {
      claimErrors[claim.id] =
        e instanceof HttpError && e.status === 403
          ? "Only a steward can set a claim's due-by."
          : e instanceof HttpError && e.status === 409
          ? "This claim's due-by cannot be set (its status or a closed period forbids it); reload the sheet."
          : e instanceof HttpError && e.status === 400
          ? 'Give the new due-by (YYYY-MM-DD) for this claim.'
          : "Could not set this claim's due-by.";
    } finally {
      changing = null;
    }
  }

  // The new date typed to re-date each claim to, by claim id.
  let redates = $state<Record<number, string>>({});

  async function redate(claim: Claim): Promise<void> {
    if (changing === claim.id) return;
    delete claimErrors[claim.id];
    const to = (redates[claim.id] ?? '').trim();
    if (claim.status !== 'OPEN' && claim.status !== 'PENDING') {
      claimErrors[claim.id] = `A ${claim.status} claim cannot be re-dated; only an open or pending one can.`;
      return;
    }
    if (closedOn(claim.dueBy)) {
      claimErrors[claim.id] = CLOSED;
      return;
    }
    if (!/^\d{4}-\d{2}-\d{2}$/.test(to)) {
      claimErrors[claim.id] = 'Give the new date (YYYY-MM-DD) to re-date this claim to.';
      return;
    }
    if (retiredFrom && to > retiredFrom) {
      claimErrors[claim.id] = `This person is retired from ${retiredFrom}; no claim of theirs may be dated after it.`;
      return;
    }
    const past = pastRetirement(to);
    if (past) {
      claimErrors[claim.id] = `This person was retired from ${past.from} to ${past.to}; no claim of theirs may be dated between.`;
      return;
    }
    changing = claim.id;
    try {
      onsaved(await redateClaim(sheetId, claim.id, to));
      delete redates[claim.id];
    } catch (e) {
      claimErrors[claim.id] =
        e instanceof HttpError && e.status === 403
          ? 'Only a steward can re-date a claim.'
          : e instanceof HttpError && e.status === 409
          ? 'This claim cannot be re-dated (its status, a closed period or a retirement forbids it); reload the sheet.'
          : e instanceof HttpError && e.status === 400
          ? 'Give the new date (YYYY-MM-DD) to re-date this claim to.'
          : 'Could not re-date this claim.';
    } finally {
      changing = null;
    }
  }

  // The kind chosen for the next proof of each claim, by claim id ('' or absent: none, a receipt).
  let proofKinds = $state<Record<number, ProofKind | ''>>({});

  async function addProof(claim: Claim): Promise<void> {
    if (changing === claim.id) return;
    delete claimErrors[claim.id];
    if (claim.status === 'SETTLED' || claim.status === 'VOID') {
      claimErrors[claim.id] = `A ${claim.status} claim cannot take a proof.`;
      return;
    }
    if (closedOn(claim.dueBy)) {
      claimErrors[claim.id] = CLOSED;
      return;
    }
    changing = claim.id;
    try {
      const kind = proofKinds[claim.id] || undefined;
      onsaved(await addClaimProof(sheetId, claim.id, kind));
      delete proofKinds[claim.id];
    } catch (e) {
      claimErrors[claim.id] =
        e instanceof HttpError && e.status === 409
          ? 'This claim cannot take a proof (its status or a closed period forbids it); reload the sheet.'
          : e instanceof HttpError && e.status === 400
          ? 'A proof is a receipt or a photo.'
          : 'Could not add a proof to this claim.';
    } finally {
      changing = null;
    }
  }

  // The line being typed on each claim (label, quantity, unit amount), by claim id.
  let lineInputs = $state<Record<number, { label: string; qty: string; unit: string }>>({});

  function lineInput(id: number): { label: string; qty: string; unit: string } {
    return lineInputs[id] ?? { label: '', qty: '', unit: '' };
  }

  function typeLine(id: number, key: 'label' | 'qty' | 'unit', value: string): void {
    lineInputs[id] = { ...lineInput(id), [key]: value };
    delete claimErrors[id];
  }

  /** Whether the claim has lines: its amount is then theirs, and no edit may type another. */
  function hasLines(claim: Claim | undefined): boolean {
    return (claim?.lines ?? []).length > 0;
  }

  /** Whether `typed` is another amount than the claim's own. */
  function otherAmount(claim: Claim, typed: string): boolean {
    return toCents(typed.trim()) !== toCents(claim.amount);
  }

  const LINED = 'This claim has lines: its amount is the lines added up and cannot be typed.';

  /** Add a line to a draft claim; its amount becomes the lines added up. */
  async function addLine(claim: Claim): Promise<void> {
    if (changing === claim.id) return;
    delete claimErrors[claim.id];
    const typed = lineInput(claim.id);
    const label = typed.label.trim();
    const qty = typed.qty.trim();
    const unit = typed.unit.trim();
    if (claim.status !== 'DRAFT') {
      claimErrors[claim.id] = NOT_DRAFT(claim.status);
      return;
    }
    if (closedOn(claim.dueBy)) {
      claimErrors[claim.id] = CLOSED;
      return;
    }
    if (label === '') {
      claimErrors[claim.id] = 'A line needs a label.';
      return;
    }
    if (!/^\d{1,6}$/.test(qty) || Number(qty) < 1) {
      claimErrors[claim.id] = 'A quantity is a whole number, at least 1.';
      return;
    }
    if (!/^\d{1,10}(\.\d{1,2})?$/.test(unit)) {
      claimErrors[claim.id] = 'A unit amount is a number with at most two decimals.';
      return;
    }
    changing = claim.id;
    try {
      onsaved(await addClaimLine(sheetId, claim.id, { label, qty, unit }));
      delete lineInputs[claim.id];
    } catch (e) {
      claimErrors[claim.id] =
        e instanceof HttpError && e.status === 423
          ? 'Another user is editing this claim; try again once they have saved or cancelled.'
          : e instanceof HttpError && e.status === 403
          ? 'Your role may not edit a claim on this sheet.'
          : e instanceof HttpError && e.status === 409
          ? 'This claim cannot take a line (it is no longer a draft, or is due by a day in a closed period); reload the sheet.'
          : e instanceof HttpError && e.status === 400
          ? 'A line needs a label, a whole quantity of at least 1 and a unit amount with at most two decimals.'
          : 'Could not add this line.';
    } finally {
      changing = null;
    }
  }

  // The comment typed on each claim, by claim id.
  let commentTexts = $state<Record<number, string>>({});

  async function comment(claim: Claim): Promise<void> {
    if (changing === claim.id) return;
    delete claimErrors[claim.id];
    const text = (commentTexts[claim.id] ?? '').trim();
    if (text === '') {
      claimErrors[claim.id] = 'Type a comment to add to this claim.';
      return;
    }
    changing = claim.id;
    try {
      oncommented(claim.id, await addComment(sheetId, claim.id, text));
      delete commentTexts[claim.id];
    } catch (e) {
      claimErrors[claim.id] =
        e instanceof HttpError && e.status === 403
          ? 'Your role may not comment on a claim on this sheet.'
          : e instanceof HttpError && e.status === 409
          ? 'This sheet cannot be changed now, so this claim cannot be commented.'
          : e instanceof HttpError && e.status === 400
          ? 'A comment needs some text (at most 1000 characters).'
          : 'Could not add this comment.';
    } finally {
      changing = null;
    }
  }

  // The amount typed to split off each claim, by claim id.
  let splitAmounts = $state<Record<number, string>>({});

  async function split(claim: Claim): Promise<void> {
    if (changing === claim.id) return;
    delete claimErrors[claim.id];
    const part = (splitAmounts[claim.id] ?? '').trim();
    if (claim.status !== 'OPEN') {
      claimErrors[claim.id] = `A ${claim.status} claim cannot be split; only an open one can.`;
      return;
    }
    if (isDeferred(claim, session.sheetToday)) {
      claimErrors[claim.id] = `This claim is deferred until ${claim.deferredUntil}; it cannot be split.`;
      return;
    }
    if (closedOn(claim.dueBy)) {
      claimErrors[claim.id] = CLOSED;
      return;
    }
    if (!isAmount(part) || toCents(part) <= 0 || toCents(part) >= toCents(claim.amount)) {
      claimErrors[claim.id] = `Give an amount more than 0.00 and less than ${claim.amount} to split off this claim.`;
      return;
    }
    changing = claim.id;
    try {
      const done = await splitClaim(sheetId, claim.id, part);
      delete splitAmounts[claim.id];
      onsaved(done.original);
      onsaved(done.split);
    } catch (e) {
      claimErrors[claim.id] =
        e instanceof HttpError && e.status === 403
          ? 'Your role may not open a claim on this sheet, so it may not split one.'
          : e instanceof HttpError && e.status === 409
          ? 'This claim cannot be split (its status, a deferral or a closed period forbids it); reload the sheet.'
          : e instanceof HttpError && e.status === 400
          ? `Give an amount more than 0.00 and less than ${claim.amount} to split off this claim.`
          : 'Could not split this claim.';
    } finally {
      changing = null;
    }
  }

  // The amount typed to settle off each claim, by claim id.
  let settlePartAmounts = $state<Record<number, string>>({});

  async function settlePart(claim: Claim): Promise<void> {
    if (changing === claim.id) return;
    delete claimErrors[claim.id];
    const part = (settlePartAmounts[claim.id] ?? '').trim();
    if (claim.status !== 'OPEN') {
      claimErrors[claim.id] = `A ${claim.status} claim cannot be part-settled; only an open one can.`;
      return;
    }
    if (isDeferred(claim, session.sheetToday)) {
      claimErrors[claim.id] = `This claim is deferred until ${claim.deferredUntil}; it cannot be part-settled.`;
      return;
    }
    if (closedOn(claim.dueBy)) {
      claimErrors[claim.id] = CLOSED;
      return;
    }
    if (!isAmount(part) || toCents(part) <= 0 || toCents(part) >= toCents(claim.amount)) {
      claimErrors[claim.id] = `Give an amount more than 0.00 and less than ${claim.amount} to settle off this claim.`;
      return;
    }
    changing = claim.id;
    try {
      const done = await settleClaimPart(sheetId, claim.id, part);
      delete settlePartAmounts[claim.id];
      onsaved(done.original);
      onsaved(done.split);
    } catch (e) {
      claimErrors[claim.id] =
        e instanceof HttpError && e.status === 403
          ? 'You may not part-settle this claim (your role, or you opened or last edited it).'
          : e instanceof HttpError && e.status === 409
          ? 'This claim cannot be part-settled (its status, a deferral, a closed period or a missing proof forbids it).'
          : e instanceof HttpError && e.status === 400
          ? `Give an amount more than 0.00 and less than ${claim.amount} to settle off this claim.`
          : 'Could not part-settle this claim.';
    } finally {
      changing = null;
    }
  }

  // The person chosen to move each claim to, by claim id ('' for none).
  let reassignTo = $state<Record<number, string>>({});

  async function reassign(claim: Claim): Promise<void> {
    if (changing === claim.id) return;
    delete claimErrors[claim.id];
    const to = Number(reassignTo[claim.id] ?? '');
    if (!to) {
      claimErrors[claim.id] = 'Choose the person to move this claim to.';
      return;
    }
    if (claim.status !== 'DRAFT' && claim.status !== 'OPEN' && claim.status !== 'PENDING') {
      claimErrors[claim.id] = `A ${claim.status} claim cannot be moved to another person.`;
      return;
    }
    if (closedOn(claim.dueBy)) {
      claimErrors[claim.id] = CLOSED;
      return;
    }
    changing = claim.id;
    try {
      const moved = await reassignClaim(sheetId, claim.id, to);
      delete reassignTo[claim.id];
      if (editingId === claim.id) cancelEditor();
      onsaved(moved);
    } catch (e) {
      claimErrors[claim.id] =
        e instanceof HttpError && e.status === 403
          ? 'Your role may not move a claim to another person on this sheet.'
          : e instanceof HttpError && e.status === 409
          ? 'This claim cannot be moved to that person (its status, a closed period or their retirement forbids it).'
          : 'Could not move this claim.';
    } finally {
      changing = null;
    }
  }

  // The amount typed in each claim's own row, to save in place, by claim id.
  let inlineAmounts = $state<Record<number, string>>({});

  /** Save a draft's amount from its row: the claim form's rules, keeping its date, note and correction. */
  async function saveInline(claim: Claim): Promise<void> {
    if (changing === claim.id) return;
    delete claimErrors[claim.id];
    const typed = (inlineAmounts[claim.id] ?? '').trim();
    if (closedOn(claim.dueBy)) {
      claimErrors[claim.id] = CLOSED;
      return;
    }
    if (claim.status !== 'DRAFT') {
      claimErrors[claim.id] = NOT_DRAFT(claim.status);
      return;
    }
    if (!isAmount(typed)) {
      claimErrors[claim.id] = 'An amount is a number with at most two decimals.';
      return;
    }
    if (hasLines(claim) && otherAmount(claim, typed)) {
      claimErrors[claim.id] = LINED;
      return;
    }
    const correction = isCorrection(typed);
    if (correction && !claim.corrects) {
      claimErrors[claim.id] =
        'A negative amount is a correction: give the number of the settled claim it corrects in the claim form.';
      return;
    }
    changing = claim.id;
    try {
      const saved = await updateClaim(sheetId, claim.id, {
        amount: typed,
        date: claim.date,
        note: claim.note,
        corrects: correction ? (claim.corrects ?? '') : '',
        ref: claim.ref ?? '',
        tags: (claim.tags ?? []).join(','),
      });
      delete inlineAmounts[claim.id];
      if (editingId === claim.id) resetForm();
      onsaved(saved);
    } catch (e) {
      claimErrors[claim.id] =
        e instanceof HttpError && e.status === 423
          ? 'Another user is editing this claim; try again once they have saved or cancelled.'
          : e instanceof HttpError && e.status === 403
          ? 'Your role may not edit a claim on this sheet.'
          : e instanceof HttpError && e.status === 409 && closedOn(claim.dueBy)
          ? CLOSED
          : e instanceof HttpError && e.status === 409
          ? 'This claim cannot be edited (it is no longer a draft, or is due by a day in a closed period); reload the sheet.'
          : e instanceof HttpError && e.status === 400
          ? 'An amount is a number with at most two decimals.'
          : 'Could not save this claim.';
    } finally {
      changing = null;
    }
  }

  function resetForm(): void {
    editingId = null;
    amount = '';
    date = '';
    note = '';
    corrects = '';
    ref = '';
    tags = '';
    formError = '';
  }

  /** Close the editor (the cancel button), releasing the lock it holds on its claim. */
  function cancelEditor(): void {
    const id = editingId;
    resetForm();
    if (id !== null) unlockClaim(sheetId, id).catch(() => undefined);
  }

  // A claim this user's editor still locks (opened before the sheet was loaded again) comes back
  // with its editor open, once, when the claims first arrive.
  let restored = false;
  $effect(() => {
    if (restored || claims.length === 0) return;
    restored = true;
    const mine = claims.find((c) => c.lockedBy && c.lockedBy === session.user && c.status === 'DRAFT');
    if (mine && editingId === null) fillEditor(mine);
  });

  function fillEditor(claim: Claim): void {
    editingId = claim.id;
    amount = claim.amount;
    date = claim.date;
    note = claim.note;
    corrects = claim.corrects ?? '';
    ref = claim.ref ?? '';
    tags = formatTags(claim);
    formError = '';
  }

  async function openEditor(claim: Claim): Promise<void> {
    if (changing === claim.id) return;
    delete claimErrors[claim.id];
    if (closedOn(claim.dueBy)) {
      claimErrors[claim.id] = CLOSED;
      return;
    }
    if (claim.status !== 'DRAFT') {
      claimErrors[claim.id] = NOT_DRAFT(claim.status);
      return;
    }
    changing = claim.id;
    try {
      await lockClaim(sheetId, claim.id);
    } catch (e) {
      claimErrors[claim.id] =
        e instanceof HttpError && e.status === 423
          ? 'Another user is editing this claim; try again once they have saved or cancelled.'
          : e instanceof HttpError && e.status === 403
          ? 'Your role may not edit a claim on this sheet.'
          : e instanceof HttpError && e.status === 409 && closedOn(claim.dueBy)
          ? CLOSED
          : e instanceof HttpError && e.status === 409
          ? 'This claim cannot be edited (it is no longer a draft, or is due by a day in a closed period); reload the sheet.'
          : 'Could not open this claim for editing.';
      return;
    } finally {
      changing = null;
    }
    // Moving the editor to another claim releases the lock on the one it had.
    if (editingId !== null && editingId !== claim.id) unlockClaim(sheetId, editingId).catch(() => undefined);
    fillEditor(claim);
  }

  // The template chosen for a claim made from a template.
  let templateChoice = $state('');

  /** Add a draft claim from the chosen template, with the template's amount and note as they are now. */
  async function addFromTemplate(): Promise<void> {
    if (saving) return;
    formError = '';
    if (templateChoice === '') {
      formError = 'Choose a template to add a claim from.';
      return;
    }
    saving = true;
    try {
      onsaved(await addClaimFromTemplate(sheetId, personId, templateChoice));
    } catch (e) {
      formError =
        e instanceof HttpError && e.status === 404
          ? `There is no template ${templateChoice}; reload the sheet.`
          : e instanceof HttpError && e.status === 409 && retiredFrom !== null
          ? `This person is retired from ${retiredFrom}; no claim of theirs may be dated after it.`
          : e instanceof HttpError && e.status === 409
          ? 'That claim would be due by a day in a closed period, so it cannot be added.'
          : e instanceof HttpError && e.status === 403
          ? 'Your role may not add a claim on this sheet.'
          : 'Could not add a claim from this template.';
    } finally {
      saving = false;
    }
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second submit before the first has answered
    formError = '';
    if (!isAmount(amount)) {
      formError = 'An amount is a number with at most two decimals.';
      return;
    }
    const correction = isCorrection(amount);
    if (correction && corrects.trim() === '') {
      formError = 'A negative amount is a correction: give the number of the settled claim it corrects.';
      return;
    }
    const input = {
      amount: amount.trim(),
      date: date.trim(),
      note,
      corrects: correction ? corrects.trim() : '',
      ref: ref.trim(),
      tags,
    };
    const edited = editingId === null ? undefined : claims.find((c) => c.id === editingId);
    if (edited && closedOn(edited.dueBy)) {
      formError = CLOSED;
      return;
    }
    if (edited && hasLines(edited) && otherAmount(edited, input.amount)) {
      // Nothing about a claim with lines can be saved with another amount: the editor closes
      // (releasing its lock) and the form is back to adding, with the refusal showing.
      cancelEditor();
      formError = LINED;
      return;
    }
    saving = true;
    try {
      const saved =
        editingId === null
          ? await addClaim(sheetId, personId, input)
          : await updateClaim(sheetId, editingId, input);
      onsaved(saved);
      resetForm();
    } catch (e) {
      const editing = editingId === null ? undefined : claims.find((c) => c.id === editingId);
      formError =
        e instanceof HttpError && e.status === 423
          ? 'Another user is now editing this claim; cancel and try again once they are done.'
          : e instanceof HttpError && e.status === 409 && input.ref !== '' && refTaken(input.ref, editingId)
          ? `The reference ${input.ref} is already used on this sheet.`
          : e instanceof HttpError && e.status === 409 && correction && !claims.some(
          (c) => c.status === 'SETTLED' && c.number === input.corrects)
          ? `Claim ${input.corrects} is not a settled claim of this person; a correction must correct one.`
          : e instanceof HttpError && e.status === 409 && retiredFrom !== null && (input.date === '' || input.date > retiredFrom)
          ? `This person is retired from ${retiredFrom}; no claim of theirs may be dated after it.`
          : e instanceof HttpError && e.status === 409 && input.date !== '' && pastRetirement(input.date)
          ? `This person was retired then; no claim of theirs may be dated within a past retirement.`
          : e instanceof HttpError && e.status === 409 && editing && !closedOn(editing.dueBy)
          ? 'This claim is no longer a draft and cannot be edited; reload the sheet.'
          : e instanceof HttpError && e.status === 409
          ? 'That claim would be due by a day in a closed period, so it cannot be added or changed.'
          : editingId === null ? 'Could not add this claim.' : 'Could not save this claim.';
    } finally {
      saving = false;
    }
  }
</script>

<div data-testid="person-claims">
  <form data-testid="claim-form" onsubmit={submit}>
    <label>
      Amount
      <input data-testid="claim-form-amount" inputmode="decimal" bind:value={amount} oninput={() => (formError = '')} />
    </label>
    <label>
      Date
      <input type="date" data-testid="claim-form-date" bind:value={date} oninput={() => (formError = '')} />
    </label>
    <label>
      Note
      <input data-testid="claim-form-note" bind:value={note} oninput={() => (formError = '')} />
    </label>
    <label>
      Corrects claim no.
      <input data-testid="claim-form-corrects" bind:value={corrects} oninput={() => (formError = '')} />
    </label>
    <label>
      Reference
      <input data-testid="claim-form-ref" bind:value={ref} oninput={() => (formError = '')} />
    </label>
    <label>
      Tags
      <input data-testid="claim-form-tags" bind:value={tags} placeholder="comma separated" oninput={() => (formError = '')} />
    </label>
    <button type="submit" data-testid="claim-form-submit" disabled={saving}>
      {editingId === null ? 'Add claim' : 'Save claim'}
    </button>
    {#if formError}
      <p role="alert" data-testid="claim-form-error">{formError}</p>
    {/if}
  </form>

  <div data-testid="claim-template">
    <label>
      Template
      <select data-testid="claim-template-select" bind:value={templateChoice} onchange={() => (formError = '')}>
        <option value="">Choose a template</option>
        {#each templates as t (t)}
          <option value={t}>{t}</option>
        {/each}
      </select>
    </label>
    <button type="button" data-testid="claim-template-add" disabled={saving}
      onclick={addFromTemplate}>Add from template</button>
  </div>

  {#if claims.length > 0}
    <table data-testid="claim-list">
      <thead>
        <tr><th></th><th>No.</th><th>Amount</th><th>Date</th><th>Policy</th><th>Note</th><th>Reference</th><th>Tags</th><th>Period</th><th>Late entry</th><th>Due</th><th>Due by</th><th>Overdue</th><th>Stated</th><th>Opened by</th><th>Deferred</th><th>Reminded</th><th>Waived</th><th>Held</th><th>Proofs</th><th>Review late</th><th>Pending late</th><th>Review assigned</th><th>Status</th><th>Batch</th><th>Corrects</th><th>Split from</th><th>Log</th><th>Comments</th><th>Lines</th><th></th></tr>
      </thead>
      <tbody>
        {#each claims as claim (claim.id)}
          <tr data-testid="claim-row-{claim.id}">
            <td>
              <input type="checkbox" data-testid="claim-select" aria-label="Select claim"
                checked={selected[claim.id] === true}
                onchange={(e) => onselect(claim.id, e.currentTarget.checked)} />
            </td>
            <td data-testid="claim-number">{claim.number ?? ''}</td>
            <td data-testid="claim-amount">{fig(claim.amount)}</td>
            <td data-testid="claim-date">{claim.date}</td>
            <td data-testid="claim-policy">{policyVersionOn(session.policyVersions, claim.date)}</td>
            <td data-testid="claim-note">{claim.note}</td>
            <td data-testid="claim-ref">{claim.ref ?? ''}</td>
            <td data-testid="claim-tags">{formatTags(claim)}</td>
            <td data-testid="claim-period">{period(claim)}</td>
            <td data-testid="claim-late-entry">{claim.lateEntry ? 'yes' : 'no'}</td>
            <td data-testid="claim-due">{fig(due(claim))}</td>
            <td data-testid="claim-due-by">{dueBy(claim)}</td>
            <td data-testid="claim-overdue">{overdue(claim) ? 'yes' : 'no'}</td>
            <td data-testid="claim-stated">{claim.stated ? 'yes' : 'no'}</td>
            <td data-testid="claim-opened-by">{claim.openedBy ?? ''}</td>
            <td>
              <!-- whether the deferred-until date is still ahead, whatever the claim's status since,
                   and no statement binds the claim (the deferral takes effect once the binding ends) -->
              <span data-testid="claim-deferred">{claim.deferredUntil !== null && session.today < claim.deferredUntil && !boundByStatement(claim) ? 'yes' : 'no'}</span>
              <span data-testid="claim-deferred-until">{claim.deferredUntil ?? ''}</span>
            </td>
            <td>
              <span data-testid="claim-reminded">{claim.reminded ?? ''}</span>
              <button type="button" data-testid="claim-remind" disabled={changing === claim.id}
                onclick={() => remind(claim)}>Remind</button>
            </td>
            <td>
              <span data-testid="claim-waived">{claim.waived ? 'yes' : 'no'}</span>
              <button type="button" data-testid="claim-waive" disabled={changing === claim.id}
                onclick={() => waive(claim)}>Waive late charge</button>
            </td>
            <td>
              <span data-testid="claim-held">{claim.held ? 'yes' : 'no'}</span>
              <button type="button" data-testid="claim-hold" disabled={changing === claim.id}
                onclick={() => toggleHold(claim)}>{claim.held ? 'Release' : 'Hold'}</button>
            </td>
            <td>
              <span data-testid="claim-shares">{sharesText(claim)}</span>
              <select data-testid="claim-share-select" aria-label="Share with"
                value={shareTo[claim.id] ?? ''}
                onchange={(e) => {
                  shareTo[claim.id] = e.currentTarget.value;
                  delete claimErrors[claim.id];
                }}>
                <option value="">Share with…</option>
                {#each everyone as p (p.id)}
                  <option value={String(p.id)}>{p.name}</option>
                {/each}
              </select>
              <input data-testid="claim-share-pct" inputmode="decimal" aria-label="Share percent"
                placeholder="Share %" value={sharePcts[claim.id] ?? ''}
                oninput={(e) => {
                  sharePcts[claim.id] = e.currentTarget.value;
                  delete claimErrors[claim.id];
                }} />
              <button type="button" data-testid="claim-share-add" disabled={changing === claim.id}
                onclick={() => share(claim)}>Share</button>
            </td>
            <td>
              <span data-testid="claim-proofs">{claim.proofs ?? 0}</span>
              (receipts <span data-testid="claim-proofs-receipt">{proofsOf(claim, 'receipt')}</span>,
              photos <span data-testid="claim-proofs-photo">{proofsOf(claim, 'photo')}</span>)
              <select data-testid="claim-proof-kind" aria-label="Kind of proof" bind:value={
                () => proofKinds[claim.id] ?? '',
                (v) => { proofKinds[claim.id] = v; delete claimErrors[claim.id]; }
              }>
                <option value="">receipt (default)</option>
                {#each PROOF_KINDS as k (k)}<option value={k}>{k}</option>{/each}
              </select>
              <button type="button" data-testid="claim-proof" disabled={changing === claim.id}
                onclick={() => addProof(claim)}>Add proof</button>
            </td>
            <td data-testid="claim-review-late">{isReviewLate(claim, session.today, session.reviewSla) ? 'yes' : 'no'}</td>
            <td data-testid="claim-pending-late">{isPendingLate(claim, session.today, session.pendingSla) ? 'yes' : 'no'}</td>
            <td>
              <span data-testid="claim-review-assigned">{claim.reviewAssigned ?? ''}</span>
              <input data-testid="claim-review-user" aria-label="Assign review to" placeholder="User"
                value={reviewUsers[claim.id] ?? ''}
                oninput={(e) => {
                  reviewUsers[claim.id] = e.currentTarget.value;
                  delete claimErrors[claim.id];
                }} />
              <button type="button" data-testid="claim-review-assign" disabled={changing === claim.id}
                onclick={() => assign(claim)}>Assign review</button>
            </td>
            <td data-testid="claim-batch">{claim.batch ?? ''}</td>
            <td>
              <span data-testid="claim-status">{claim.status}</span>
              <button type="button" data-testid="claim-open" disabled={changing === claim.id}
                onclick={() => changeStatus(claim, 'open')}>Open</button>
              <button type="button" data-testid="claim-review" disabled={changing === claim.id}
                onclick={() => changeStatus(claim, 'review')}>Review</button>
              <input type="date" data-testid="claim-settle-date" aria-label="Settle as of"
                value={settleDates[claim.id] ?? ''}
                oninput={(e) => {
                  settleDates[claim.id] = e.currentTarget.value;
                  delete claimErrors[claim.id];
                }} />
              <button type="button" data-testid="claim-settle" disabled={changing === claim.id}
                onclick={() => changeStatus(claim, 'settle')}>Settle</button>
              <button type="button" data-testid="claim-approve" disabled={changing === claim.id}
                onclick={() => changeStatus(claim, 'approve')}>Approve</button>
              <input data-testid="claim-reject-reason" aria-label="Reason to reject"
                placeholder="Reason to reject" value={rejectReasons[claim.id] ?? ''}
                oninput={(e) => {
                  rejectReasons[claim.id] = e.currentTarget.value;
                  delete claimErrors[claim.id];
                }} />
              <button type="button" data-testid="claim-reject" disabled={changing === claim.id}
                onclick={() => changeStatus(claim, 'reject')}>Reject</button>
              <button type="button" data-testid="claim-resettle" disabled={changing === claim.id}
                onclick={() => resettle(claim)}>Re-settle</button>
              <input type="date" data-testid="claim-defer-date" aria-label="Defer until"
                value={deferDates[claim.id] ?? ''}
                oninput={(e) => {
                  deferDates[claim.id] = e.currentTarget.value;
                  delete claimErrors[claim.id];
                }} />
              <button type="button" data-testid="claim-defer" disabled={changing === claim.id}
                onclick={() => defer(claim)}>Defer</button>
              <input type="date" data-testid="claim-date-new" aria-label="New date"
                value={redates[claim.id] ?? ''}
                oninput={(e) => {
                  redates[claim.id] = e.currentTarget.value;
                  delete claimErrors[claim.id];
                }} />
              <button type="button" data-testid="claim-redate" disabled={changing === claim.id}
                onclick={() => redate(claim)}>Re-date</button>
              <input type="date" data-testid="claim-due-by-new" aria-label="New due-by"
                value={dueByDates[claim.id] ?? ''}
                oninput={(e) => {
                  dueByDates[claim.id] = e.currentTarget.value;
                  delete claimErrors[claim.id];
                }} />
              <button type="button" data-testid="claim-set-due-by" disabled={changing === claim.id}
                onclick={() => setDueBy(claim)}>Set due-by</button>
              <button type="button" data-testid="claim-void" disabled={changing === claim.id}
                onclick={() => changeStatus(claim, 'void')}>Void</button>
              <button type="button" data-testid="claim-delete" disabled={changing === claim.id}
                onclick={() => changeStatus(claim, 'delete')}>Delete</button>
              <button type="button" data-testid="claim-restore" disabled={changing === claim.id}
                onclick={() => changeStatus(claim, 'restore')}>Restore</button>
              {#if voidReasons.length > 0}
                <select data-testid="claim-void-reason" aria-label="Reason to void"
                  value={voidChoices[claim.id] ?? ''}
                  onchange={(e) => {
                    voidChoices[claim.id] = e.currentTarget.value;
                    delete claimErrors[claim.id];
                  }}>
                  <option value="">Void reason…</option>
                  {#each voidReasons as r (r)}
                    <option value={r}>{r}</option>
                  {/each}
                </select>
              {/if}
              <select data-testid="claim-reassign-to" aria-label="Move to"
                value={reassignTo[claim.id] ?? ''}
                onchange={(e) => {
                  reassignTo[claim.id] = e.currentTarget.value;
                  delete claimErrors[claim.id];
                }}>
                <option value="">Move to…</option>
                {#each others as other (other.id)}
                  <option value={String(other.id)}>{other.name}</option>
                {/each}
              </select>
              <button type="button" data-testid="claim-reassign" disabled={changing === claim.id}
                onclick={() => reassign(claim)}>Move</button>
              <input data-testid="claim-split-amount" inputmode="decimal" aria-label="Amount to split off"
                placeholder="Split off" value={splitAmounts[claim.id] ?? ''}
                oninput={(e) => {
                  splitAmounts[claim.id] = e.currentTarget.value;
                  delete claimErrors[claim.id];
                }} />
              <button type="button" data-testid="claim-split" disabled={changing === claim.id}
                onclick={() => split(claim)}>Split</button>
              <input data-testid="claim-settle-part-amount" inputmode="decimal" aria-label="Amount to settle"
                placeholder="Settle part" value={settlePartAmounts[claim.id] ?? ''}
                oninput={(e) => {
                  settlePartAmounts[claim.id] = e.currentTarget.value;
                  delete claimErrors[claim.id];
                }} />
              <button type="button" data-testid="claim-settle-part" disabled={changing === claim.id}
                onclick={() => settlePart(claim)}>Settle part</button>
              {#if claimErrors[claim.id]}
                <p role="alert" data-testid="claim-error">{claimErrors[claim.id]}</p>
              {/if}
            </td>
            <td data-testid="claim-corrects">{claim.corrects ?? ''}</td>
            <td data-testid="claim-split-from">{claim.splitFrom ?? ''}</td>
            <td>
              <ol data-testid="claim-log">
                {#each claim.log ?? [] as line, i (i)}
                  <li data-testid="claim-log-line">{line}</li>
                {/each}
              </ol>
              <button type="button" data-testid="claim-timeline"
                onclick={() => showTimeline(claim)}>Timeline</button>
              {#if timelines[claim.id]}
                <ol>
                  {#each timelines[claim.id] as line, i (i)}
                    <li data-testid="claim-timeline-line">{line}</li>
                  {/each}
                </ol>
              {/if}
            </td>
            <td>
              <ol data-testid="claim-comments">
                {#each comments[claim.id] ?? [] as line, i (i)}
                  <li data-testid="claim-comments-line">{line}</li>
                {/each}
              </ol>
              <input data-testid="claim-comment-text" aria-label="Comment" placeholder="Comment"
                value={commentTexts[claim.id] ?? ''}
                oninput={(e) => {
                  commentTexts[claim.id] = e.currentTarget.value;
                  delete claimErrors[claim.id];
                }} />
              <button type="button" data-testid="claim-comment-add" disabled={changing === claim.id}
                onclick={() => comment(claim)}>Comment</button>
            </td>
            <td>
              <ol data-testid="claim-lines">
                {#each claim.lines ?? [] as line, i (i)}
                  <li data-testid="claim-lines-line">{line}</li>
                {/each}
              </ol>
              <input data-testid="claim-line-label" aria-label="Line label" placeholder="Label"
                value={lineInput(claim.id).label}
                oninput={(e) => typeLine(claim.id, 'label', e.currentTarget.value)} />
              <input data-testid="claim-line-qty" inputmode="numeric" aria-label="Line quantity" placeholder="Qty"
                value={lineInput(claim.id).qty}
                oninput={(e) => typeLine(claim.id, 'qty', e.currentTarget.value)} />
              <input data-testid="claim-line-unit" inputmode="decimal" aria-label="Line unit amount" placeholder="Unit"
                value={lineInput(claim.id).unit}
                oninput={(e) => typeLine(claim.id, 'unit', e.currentTarget.value)} />
              <button type="button" data-testid="claim-line-add" disabled={changing === claim.id}
                onclick={() => addLine(claim)}>Add line</button>
            </td>
            <td>
              {#if editingId === claim.id}
                <button type="button" data-testid="claim-cancel" onclick={cancelEditor}>Cancel</button>
              {:else}
                <button type="button" data-testid="claim-edit" disabled={changing === claim.id}
                  onclick={() => openEditor(claim)}>Edit</button>
              {/if}
              <input data-testid="claim-inline-amount" inputmode="decimal" aria-label="New amount"
                placeholder="Amount" value={inlineAmounts[claim.id] ?? ''}
                oninput={(e) => {
                  inlineAmounts[claim.id] = e.currentTarget.value;
                  delete claimErrors[claim.id];
                }} />
              <button type="button" data-testid="claim-inline-save" disabled={changing === claim.id}
                onclick={() => saveInline(claim)}>Save amount</button>
            </td>
          </tr>
        {/each}
      </tbody>
    </table>
  {/if}
</div>
