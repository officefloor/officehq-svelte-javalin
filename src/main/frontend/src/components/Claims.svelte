<script lang="ts">
  import { fig } from '../state/locale.svelte';
  import { floor } from '../state/floor.svelte';
  import { versionOn } from '../state/policy.svelte';
  import { late } from '../state/late.svelte';
  import { session, viewDay } from '../state/session.svelte';
  import { voidReasons } from '../state/voidReasons.svelte';
  import { templates } from '../state/templates.svelte';
  import { claimFromTemplate } from '../api/templates';
  import { selection, select } from '../state/selection.svelte';
  import { HttpError } from '../api/http';
  import { getClaimTimeline } from '../api/audit';
  import {
    AMOUNT, CLAIM_AMOUNT, addClaim, deferClaim, remindClaim, waiveClaim, holdClaim, assignReviewClaim, deferred, dueBy, overdue, reviewLate, pendingLate, changeClaimStatus, redateClaim, setClaimDueBy, resettleClaim, splitClaim, settlePartClaim, addClaimProof, PROOF_KINDS, type ProofKind, addClaimComment, addClaimLine, updateClaim, lockClaim, unlockClaim, lockedBy, refTaken, tagList, shareClaim, sharesText, type Claim, type ClaimAction,
  } from '../api/claims';
  import { claimDueCents, dueText, type Rates } from '../api/rates';
  import { reassignClaim, type GradeFrom, type Person } from '../api/people';
  import { periodOf, type Period } from '../api/periods';

  // What a claim's late charge is worked out from.
  let lateTerms = $derived({ today: viewDay(), pct: late.pct, policyDate: late.policyDate, rounding: late.rounding });

  let { personId, claims, rates, periods, grades, people, reviewSla, pendingSla, onchange, onreassign }: {
    personId: number;
    claims: Claim[];
    /** Every rate on the sheet; a claim's due uses its person's grade's rate in force on its date. */
    rates: Rates;
    /** The sheet's periods; a claim belongs to the one whose dates contain its due-by. */
    periods: Period[];
    /** The person's grades by from-date; a claim uses the one in force on its date. */
    grades: GradeFrom[];
    /** Everyone on the sheet: a claim may be moved to any of them but its own person. */
    people: Person[];
    /** The sheet's review SLA in days; null for none. */
    reviewSla: number | null;
    pendingSla: number | null;
    onchange: (claims: Claim[]) => void;
    /** Both people a claim moved between, as they now are. */
    onreassign: (people: Person[]) => void;
  } = $props();

  /** The person chosen to share each claim with (a person id, or blank), and the share typed, by claim id. */
  let shareWith = $state<Record<number, string>>({});
  let sharePcts = $state<Record<number, string>>({});

  // The server decides whether the claim may be shared (not its own person, nor one already holding a
  // share; shares adding up to at most 100.00; not a SETTLED, VOID or DELETED claim).
  async function share(c: Claim): Promise<void> {
    actionError = null;
    const to = Number(shareWith[c.id] ?? '');
    const pct = (sharePcts[c.id] ?? '').trim();
    if (!to) {
      actionError = { id: c.id, message: 'Choose the person to share this claim with.' };
      return;
    }
    if (!/^\d{1,3}(\.\d{1,2})?$/.test(pct) || Number(pct) <= 0) {
      actionError = { id: c.id, message: 'Type a share in percent, more than 0.00, with up to two decimals.' };
      return;
    }
    try {
      const saved = await shareClaim(session.sheet, c.id, to, pct);
      delete shareWith[c.id];
      delete sharePcts[c.id];
      onchange(claims.map((x) => (x.id === saved.id ? saved : x)));
    } catch (e) {
      actionError = {
        id: c.id,
        message: e instanceof HttpError && e.status === 409
          ? 'A settled, void or deleted claim cannot be shared, nor shared again with the same person.'
          : e instanceof HttpError && e.status === 400
          ? 'A claim cannot be shared with its own person, nor its shares add up to more than 100.00.'
          : 'Could not share this claim.',
      };
    }
  }

  /** The person chosen to move each claim to, by claim id (a person id, or blank). */
  let reassignTo = $state<Record<number, string>>({});

  // The server decides whether the claim may move (only a role the sheet's permissions allow moves
  // a DRAFT, OPEN or PENDING claim), so a screen showing a stale status never refuses a move another user made allowed.
  async function reassign(c: Claim): Promise<void> {
    actionError = null;
    const to = Number(reassignTo[c.id] ?? '');
    if (!to) {
      actionError = { id: c.id, message: 'Choose the person to move this claim to.' };
      return;
    }
    try {
      const moved = await reassignClaim(session.sheet, c.id, to);
      delete reassignTo[c.id];
      onreassign(moved);
    } catch (e) {
      actionError = {
        id: c.id,
        message: e instanceof HttpError && e.status === 403
          ? 'Your role may not move a claim to another person on this sheet.'
          : e instanceof HttpError && e.status === 409
          ? 'A settled or voided claim, or a correction, cannot move to another person.'
          : e instanceof HttpError && e.status === 423
          ? 'This claim falls due in a closed period, so it cannot move.'
          : e instanceof HttpError && e.status === 422
          ? 'That person is retired before this claim\'s date.'
          : e instanceof HttpError && e.status === 400
          ? 'Choose another person to move this claim to.'
          : 'Could not move this claim.',
      };
    }
  }

  let editingId = $state<number | null>(null);
  let amount = $state('');
  let date = $state('');
  let note = $state('');
  let corrects = $state('');
  let ref = $state('');
  let tags = $state('');
  let error = $state('');
  let saving = $state(false);

  /** The claim whose last status change was refused, and why. */
  let actionError = $state<{ id: number; message: string } | null>(null);

  const DONE: Record<ClaimAction, string> = {
    open: 'opened', settle: 'settled', void: 'voided', approve: 'approved', reject: 'rejected',
    delete: 'deleted', restore: 'restored', review: 'reviewed',
  };

  /** The reason chosen from the sheet's list for voiding each claim, by claim id. */
  let voidChoices = $state<Record<number, string>>({});
  /** The proof kind chosen on each claim for its next proof, by claim id ('' or missing: none, a receipt). */
  let proofChoices = $state<Record<number, ProofKind | ''>>({});

  /** The reason typed for rejecting each pending claim, by claim id. */
  let rejectReasons = $state<Record<number, string>>({});

  /** The date typed to settle each claim as of (blank: settled as it stands now), by claim id. */
  let settleDates = $state<Record<number, string>>({});

  // The server decides whether the claim's status allows the change (a VOID claim cannot
  // change; a steward may void a SETTLED one within 7 days of its settlement), so a screen showing
  // a stale status never refuses a change another user made allowed.
  async function act(c: Claim, action: ClaimAction): Promise<void> {
    actionError = null;
    let reason: string | undefined;
    if (action === 'void' && voidReasons.list.length > 0) {
      reason = voidChoices[c.id] ?? '';
      if (!voidReasons.list.includes(reason)) {
        actionError = { id: c.id, message: 'Choose a reason to void this claim.' };
        return;
      }
    }
    if (action === 'reject') {
      reason = (rejectReasons[c.id] ?? '').trim();
      if (!reason) {
        actionError = { id: c.id, message: 'Type a reason to reject this claim.' };
        return;
      }
    }
    let on: string | undefined;
    if (action === 'settle') {
      on = (settleDates[c.id] ?? '').trim() || undefined;
      if (on !== undefined && !/^\d{4}-\d{2}-\d{2}$/.test(on)) {
        actionError = { id: c.id, message: 'Type the date to settle this claim as of (YYYY-MM-DD), or leave it blank.' };
        return;
      }
    }
    try {
      const saved = await changeClaimStatus(session.sheet, c.id, action, reason, on);
      if (action === 'reject') delete rejectReasons[c.id];
      if (action === 'settle') delete settleDates[c.id];
      if (action === 'void') delete voidChoices[c.id];
      onchange(claims.map((x) => (x.id === saved.id ? saved : x)));
    } catch (e) {
      actionError = {
        id: c.id,
        message: e instanceof HttpError && e.status === 423
          ? `This claim falls due in a closed period, so it cannot be ${DONE[action]}.`
          : e instanceof HttpError && e.status === 422 && action === 'open'
          ? `This claim's due is above the note threshold, so it needs a note before it can be opened.`
          : e instanceof HttpError && e.status === 422
          ? `This claim's due is above the proof threshold, so it needs a proof (of each of the sheet's proof kinds, when it lists any) before it can be ${DONE[action]}.`
          : e instanceof HttpError && e.status === 400 && action === 'settle' && on !== undefined
          ? 'A claim cannot be settled as of a date after the sheet\'s today.'
          : e instanceof HttpError && e.status === 409 && action === 'settle' && on !== undefined && c.status === 'OPEN' && !deferred(c, session.today)
          ? `This claim was not on the sheet on ${on}, so it cannot be settled as of that date.`
          : e instanceof HttpError && e.status === 409 && action === 'settle' && deferred(c, session.today)
          ? `This claim is deferred until ${c.deferredUntil}, so it cannot be settled yet.`
          : e instanceof HttpError && e.status === 400 && action === 'void'
          ? 'Choose a reason from the sheet\'s list to void this claim.'
          : e instanceof HttpError && e.status === 409 && action === 'void' && c.status === 'SETTLED'
          ? 'A settled claim can be voided only within 7 days of its settlement.'
          : e instanceof HttpError && e.status === 409 && action === 'restore' && c.status === 'DELETED'
          ? 'A deleted claim can be restored only on the day it was deleted.'
          : e instanceof HttpError && e.status === 409 && action === 'open' && c.status === 'DRAFT'
          ? 'This person already has as many open claims in this claim\'s period as its cap allows.'
          : e instanceof HttpError && e.status === 409
          ? `This claim's status does not allow it to be ${DONE[action]}.`
          : e instanceof HttpError && e.status === 403 && (action === 'approve' || action === 'reject')
          ? (c.openedBy === session.user && action === 'approve'
            ? `You opened this claim, so another steward must approve it.`
            : c.editedBy === session.user && action === 'approve'
            ? `You last edited this claim, so another steward must approve it.`
            : `Only a steward can ${action} a pending claim.`)
          : e instanceof HttpError && e.status === 403 && action === 'review'
            ? 'Only a steward can review a claim.'
          : e instanceof HttpError && e.status === 403 && action === 'void' && c.status === 'SETTLED'
            ? 'Only a steward can void a settled claim.'
          : e instanceof HttpError && e.status === 403 && action === 'settle' && c.openedBy === session.user
            ? `You opened this claim, so someone else must settle it.`
          : e instanceof HttpError && e.status === 403 && action === 'settle' && c.editedBy === session.user
            ? `You last edited this claim, so someone else must settle it.`
          : e instanceof HttpError && e.status === 403
            ? `Your role may not ${action} a claim on this sheet.`
            : `Could not change this claim's status.`,
      };
    }
  }

  /** The date typed to defer each claim until, by claim id. */
  let deferDates = $state<Record<number, string>>({});
  let reviewUsers = $state<Record<number, string>>({});

  // The server decides whether the claim may be deferred (only an OPEN claim, not in a closed period,
  // to a date after the sheet's today), as for a status change.
  async function defer(c: Claim): Promise<void> {
    actionError = null;
    const until = (deferDates[c.id] ?? '').trim();
    if (!/^\d{4}-\d{2}-\d{2}$/.test(until)) {
      actionError = { id: c.id, message: 'Type the date to defer this claim until (YYYY-MM-DD).' };
      return;
    }
    try {
      const saved = await deferClaim(session.sheet, c.id, until);
      delete deferDates[c.id];
      onchange(claims.map((x) => (x.id === saved.id ? saved : x)));
    } catch (e) {
      actionError = {
        id: c.id,
        message: e instanceof HttpError && e.status === 409
          ? 'Only an open claim can be deferred.'
          : e instanceof HttpError && e.status === 423
          ? 'This claim falls due in a closed period, so it cannot be deferred.'
          : e instanceof HttpError && e.status === 400
          ? 'A claim can only be deferred to a date after today.'
          : 'Could not defer this claim.',
      };
    }
  }

  // The server decides whether the claim may be reminded (only an OPEN or PENDING claim, once per
  // sheet-today), as for a status change.
  async function remind(c: Claim): Promise<void> {
    actionError = null;
    try {
      const saved = await remindClaim(session.sheet, c.id);
      onchange(claims.map((x) => (x.id === saved.id ? saved : x)));
    } catch (e) {
      actionError = {
        id: c.id,
        message: e instanceof HttpError && e.status === 409
          ? (c.remindedOn === session.today
            ? 'This claim was already reminded today.'
            : 'Only an open or pending claim can be reminded.')
          : e instanceof HttpError && e.status === 403
          ? 'Your role may not remind a claim on this sheet.'
          : 'Could not remind this claim.',
      };
    }
  }

  // The server decides whether the claim may be held or released (only an OPEN or PENDING claim),
  // as for a status change.
  async function toggleHold(c: Claim): Promise<void> {
    actionError = null;
    try {
      const saved = await holdClaim(session.sheet, c.id);
      onchange(claims.map((x) => (x.id === saved.id ? saved : x)));
    } catch (e) {
      actionError = {
        id: c.id,
        message: e instanceof HttpError && e.status === 409
          ? 'Only an open or pending claim can be held or released.'
          : 'Could not hold or release this claim.',
      };
    }
  }

  // The server decides whether the claim's review may be assigned (only by a steward, only a REVIEW
  // claim, to a user who is not blank), as for a status change.
  async function assignReview(c: Claim): Promise<void> {
    actionError = null;
    try {
      const saved = await assignReviewClaim(session.sheet, c.id, reviewUsers[c.id] ?? '');
      onchange(claims.map((x) => (x.id === saved.id ? saved : x)));
    } catch (e) {
      actionError = {
        id: c.id,
        message: e instanceof HttpError && e.status === 409
          ? 'Only a claim in review can have its review assigned.'
          : e instanceof HttpError && e.status === 403
          ? 'Only a steward may assign a claim\'s review.'
          : e instanceof HttpError && e.status === 400
          ? 'Name the user to assign the review to.'
          : 'Could not assign this claim\'s review.',
      };
    }
  }

  // The server decides whether the claim's late charge may be waived (only by a steward, only an
  // OPEN or PENDING claim, once), as for a status change.
  async function waive(c: Claim): Promise<void> {
    actionError = null;
    try {
      const saved = await waiveClaim(session.sheet, c.id);
      onchange(claims.map((x) => (x.id === saved.id ? saved : x)));
    } catch (e) {
      actionError = {
        id: c.id,
        message: e instanceof HttpError && e.status === 409
          ? (c.waived
            ? 'This claim\'s late charge is already waived.'
            : 'Only an open or pending claim can have its late charge waived.')
          : e instanceof HttpError && e.status === 403
          ? 'Only a steward may waive a claim\'s late charge.'
          : 'Could not waive this claim\'s late charge.',
      };
    }
  }

  // The server decides whether the claim may gain a proof (not a SETTLED or VOID claim, nor one in a
  // closed period), as for a status change.
  async function addProof(c: Claim): Promise<void> {
    actionError = null;
    try {
      const saved = await addClaimProof(session.sheet, c.id, proofChoices[c.id] ?? '');
      delete proofChoices[c.id];
      onchange(claims.map((x) => (x.id === saved.id ? saved : x)));
    } catch (e) {
      actionError = {
        id: c.id,
        message: e instanceof HttpError && e.status === 409
          ? 'A settled or void claim cannot gain a proof.'
          : e instanceof HttpError && e.status === 423
          ? 'This claim falls due in a closed period, so it cannot gain a proof.'
          : 'Could not add a proof to this claim.',
      };
    }
  }

  /** The comment typed on each claim, by claim id. */
  /** The audit lines shown for each claim whose timeline was asked for, by claim id. */
  let timelines = $state<Record<number, string[]>>({});

  async function showTimeline(c: Claim): Promise<void> {
    if (actionError?.id === c.id) actionError = null;
    delete timelines[c.id];
    try {
      timelines[c.id] = await getClaimTimeline(session.sheet, c.id);
    } catch {
      actionError = { id: c.id, message: 'Could not read the claim\'s timeline.' };
    }
  }

  let commentTexts = $state<Record<number, string>>({});

  // The server refuses a blank comment, and a comment by a viewer, on an archived sheet or in the
  // as-of view, as for any change.
  async function addComment(c: Claim): Promise<void> {
    actionError = null;
    const text = (commentTexts[c.id] ?? '').trim();
    if (text === '') {
      actionError = { id: c.id, message: 'Type a comment before adding it.' };
      return;
    }
    try {
      const saved = await addClaimComment(session.sheet, c.id, text);
      delete commentTexts[c.id];
      onchange(claims.map((x) => (x.id === saved.id ? saved : x)));
    } catch (e) {
      actionError = {
        id: c.id,
        message: e instanceof HttpError && e.status === 403
          ? 'Your role may not comment on a claim on this sheet.'
          : e instanceof HttpError && e.status === 409
          ? 'This sheet cannot be changed now, so the claim cannot be commented.'
          : e instanceof HttpError && e.status === 400
          ? 'Type a comment before adding it.'
          : 'Could not add this comment.',
      };
    }
  }

  /** The line typed on each claim, by claim id. */
  let lineInputs = $state<Record<number, { label: string; qty: string; unit: string }>>({});

  function lineInput(id: number): { label: string; qty: string; unit: string } {
    return lineInputs[id] ?? { label: '', qty: '', unit: '' };
  }

  function setLine(id: number, key: 'label' | 'qty' | 'unit', v: string): void {
    lineInputs[id] = { ...lineInput(id), [key]: v };
    if (actionError?.id === id) actionError = null;
  }

  const LINE_HINT = 'Type a label, a whole quantity of at least 1 and a unit amount with up to two decimals.';

  // Adding a line is an edit of the claim: the server decides by the same rules (a DRAFT only, not
  // locked by another user's editor, not due in a closed period, a role that may edit).
  async function addLine(c: Claim): Promise<void> {
    actionError = null;
    const { label, qty, unit } = lineInput(c.id);
    const input = { label: label.trim(), qty: qty.trim(), unit: unit.trim() };
    if (input.label === '' || !/^\d+$/.test(input.qty) || Number(input.qty) < 1 || !/^\d+(\.\d{1,2})?$/.test(input.unit)) {
      actionError = { id: c.id, message: LINE_HINT };
      return;
    }
    try {
      const saved = await addClaimLine(session.sheet, c.id, input);
      delete lineInputs[c.id];
      onchange(claims.map((x) => (x.id === saved.id ? saved : x)));
    } catch (e) {
      const holder = e instanceof HttpError ? lockedBy(e.body) : null;
      actionError = {
        id: c.id,
        message: holder !== null
          ? `${holder} is editing this claim, so it cannot gain a line until they save or cancel.`
          : e instanceof HttpError && e.status === 409
          ? 'Only a draft claim can have lines added.'
          : e instanceof HttpError && e.status === 423
          ? 'This claim falls due in a closed period, so it cannot gain a line.'
          : e instanceof HttpError && e.status === 403
          ? 'Your role may not edit a claim on this sheet.'
          : e instanceof HttpError && e.status === 400
          ? LINE_HINT
          : 'Could not add this line.',
      };
    }
  }

  /** Whether an amount typed for a claim with lines differs from their total (which it keeps). */
  function offLines(c: Claim | undefined, typed: string): boolean {
    return c !== undefined && c.lines.length > 0 && typed !== '' && Number(typed) !== Number(c.amount);
  }

  const LINES_AMOUNT = 'This claim has lines: its amount is their total and cannot be typed.';

  /** The amount typed to split off each claim, by claim id. */
  let splitAmounts = $state<Record<number, string>>({});

  // The server decides whether the claim may be split (only an OPEN claim, not deferred, not in a
  // closed period, by a role that may open a claim), as for a status change.
  async function split(c: Claim): Promise<void> {
    actionError = null;
    const part = (splitAmounts[c.id] ?? '').trim();
    if (!AMOUNT.test(part)) {
      actionError = { id: c.id, message: 'Type an amount above 0.00 and below the claim\'s amount to split off.' };
      return;
    }
    try {
      const [added, saved] = await splitClaim(session.sheet, c.id, part);
      delete splitAmounts[c.id];
      onchange([added, ...claims.map((x) => (x.id === saved.id ? saved : x))]);
    } catch (e) {
      actionError = {
        id: c.id,
        message: e instanceof HttpError && e.status === 403
          ? 'Your role may not open a claim, so it may not split one on this sheet.'
          : e instanceof HttpError && e.status === 409
          ? 'Only an open claim that is not deferred can be split.'
          : e instanceof HttpError && e.status === 423
          ? 'This claim falls due in a closed period, so it cannot be split.'
          : e instanceof HttpError && e.status === 400
          ? 'Type an amount above 0.00 and below the claim\'s amount to split off.'
          : 'Could not split this claim.',
      };
    }
  }

  /** The amount typed to part-settle each claim, by claim id. */
  let settlePartAmounts = $state<Record<number, string>>({});

  // The server decides whether the split and the settle may both go through; either refused refuses both.
  async function settlePart(c: Claim): Promise<void> {
    actionError = null;
    const part = (settlePartAmounts[c.id] ?? '').trim();
    if (!AMOUNT.test(part)) {
      actionError = { id: c.id, message: 'Type an amount above 0.00 and below the claim\'s amount to settle.' };
      return;
    }
    try {
      const [added, saved] = await settlePartClaim(session.sheet, c.id, part);
      delete settlePartAmounts[c.id];
      onchange([added, ...claims.map((x) => (x.id === saved.id ? saved : x))]);
    } catch (e) {
      actionError = {
        id: c.id,
        message: e instanceof HttpError && e.status === 403
          ? 'You may not settle part of this claim: your role, or you opened or last edited it.'
          : e instanceof HttpError && e.status === 409
          ? 'Only an open claim that is not deferred can be part-settled.'
          : e instanceof HttpError && e.status === 422
          ? 'This claim\'s due is above the proof threshold: add a proof before settling part of it.'
          : e instanceof HttpError && e.status === 423
          ? 'This claim falls due in a closed period, so it cannot be part-settled.'
          : e instanceof HttpError && e.status === 400
          ? 'Type an amount above 0.00 and below the claim\'s amount to settle.'
          : 'Could not settle part of this claim.',
      };
    }
  }

  /** The new date typed for each claim, by claim id. */
  let redateDates = $state<Record<number, string>>({});

  // The server decides who may re-date (a steward) and whether the claim and dates allow it.
  async function redate(c: Claim): Promise<void> {
    actionError = null;
    try {
      const saved = await redateClaim(session.sheet, c.id, (redateDates[c.id] ?? '').trim());
      delete redateDates[c.id];
      onchange(claims.map((x) => (x.id === saved.id ? saved : x)));
    } catch (e) {
      actionError = {
        id: c.id,
        message: e instanceof HttpError && e.status === 403
          ? 'Only a steward can re-date a claim.'
          : e instanceof HttpError && e.status === 409
          ? 'Only an open or pending claim can be re-dated.'
          : e instanceof HttpError && e.status === 423
          ? 'This claim falls due in a closed period, so it cannot be re-dated.'
          : e instanceof HttpError && e.status === 422
          ? 'The new date is after the person\'s retirement.'
          : e instanceof HttpError && e.status === 400
          ? 'Type a valid date.'
          : 'Could not re-date this claim.',
      };
    }
  }

  /** The new due-by typed for each claim, by claim id. */
  let dueByDates = $state<Record<number, string>>({});

  // The server decides who may set a due-by (a steward) and whether the claim and dates allow it.
  async function setDueBy(c: Claim): Promise<void> {
    actionError = null;
    try {
      const saved = await setClaimDueBy(session.sheet, c.id, (dueByDates[c.id] ?? '').trim());
      delete dueByDates[c.id];
      onchange(claims.map((x) => (x.id === saved.id ? saved : x)));
    } catch (e) {
      actionError = {
        id: c.id,
        message: e instanceof HttpError && e.status === 403
          ? 'Only a steward can set a claim\'s due-by.'
          : e instanceof HttpError && e.status === 409
          ? 'Only a draft, open or pending claim can have its due-by set.'
          : e instanceof HttpError && e.status === 423
          ? 'That due-by is in a closed period.'
          : e instanceof HttpError && e.status === 400
          ? 'Type a valid date.'
          : 'Could not set this claim\'s due-by.',
      };
    }
  }

  // The server decides who may re-settle and whether the claim allows it, as for a status change.
  async function resettle(c: Claim): Promise<void> {
    actionError = null;
    try {
      const saved = await resettleClaim(session.sheet, c.id);
      onchange(claims.map((x) => (x.id === saved.id ? saved : x)));
    } catch (e) {
      actionError = {
        id: c.id,
        message: e instanceof HttpError && e.status === 403
          ? 'Only a steward can re-settle a claim.'
          : e instanceof HttpError && e.status === 409
          ? 'Only a settled claim can be re-settled.'
          : e instanceof HttpError && e.status === 423
          ? 'This claim falls due in a closed period, so it cannot be re-settled.'
          : 'Could not re-settle this claim.',
      };
    }
  }

  /** The amount typed in each claim's row, by claim id. */
  let inlineAmounts = $state<Record<number, string>>({});

  // Saving a row's amount is the claim form's edit with only the amount changed: the server decides,
  // by the same rules (a DRAFT only, not locked by another user's editor, not due in a closed
  // period, a role that may edit), and writes CLAIM_EDITED as the form does.
  async function saveInline(c: Claim): Promise<void> {
    actionError = null;
    const value = (inlineAmounts[c.id] ?? '').trim();
    const corrects = c.corrects === null ? '' : String(c.corrects);
    if (!CLAIM_AMOUNT.test(value)) {
      actionError = { id: c.id, message: 'Type an amount with up to two decimals (below zero only for a correction).' };
      return;
    }
    if (offLines(c, value)) {
      actionError = { id: c.id, message: LINES_AMOUNT };
      return;
    }
    if (value.startsWith('-') !== Boolean(corrects)) {
      actionError = {
        id: c.id,
        message: value.startsWith('-')
          ? 'A negative amount is a correction: this claim corrects no settled claim.'
          : 'A correction keeps a negative amount.',
      };
      return;
    }
    try {
      const saved = await updateClaim(session.sheet, c.id, { amount: value, date: c.date, note: c.note, corrects, ref: c.ref ?? '', tags: c.tags ?? '' });
      delete inlineAmounts[c.id];
      if (editingId === c.id) reset();
      onchange(claims.map((x) => (x.id === saved.id ? saved : x)));
    } catch (e) {
      const holder = e instanceof HttpError ? lockedBy(e.body) : null;
      actionError = {
        id: c.id,
        message: holder !== null
          ? `${holder} is editing this claim, so it cannot be saved until they save or cancel.`
          : e instanceof HttpError && e.status === 409
          ? 'Only a draft claim can be edited. Void it and add a new one.'
          : e instanceof HttpError && e.status === 423
          ? 'This claim falls due in a closed period, so it cannot be edited.'
          : e instanceof HttpError && e.status === 403
          ? 'Your role may not edit a claim on this sheet.'
          : e instanceof HttpError && e.status === 400
          ? 'Type an amount with up to two decimals (below zero only for a correction).'
          : e instanceof HttpError && e.status === 422
          ? 'This person is retired; a claim cannot be dated after their retirement date.'
          : 'Could not save this claim.',
      };
    }
  }

  /** The claim whose edit button is waiting for the server's answer; the form is not typed in meanwhile. */
  let locking = $state<number | null>(null);
  /** Whether the open editor's edit button was refused: it holds no lock, and its edit button shows again. */
  let refused = $state(false);

  // The server decides whether the editor may open: only a DRAFT not due in a closed period, and
  // not while another user's editor holds it. Opening locks the claim for every other user. A refused
  // editor stays on the claim (its error showing) with an empty form, so a save from it is refused
  // as well, until it is cancelled.
  async function startEdit(c: Claim): Promise<void> {
    if (locking !== null) return;
    const previous = editingId;
    actionError = null;
    locking = c.id;
    editingId = c.id;
    refused = false;
    amount = '';
    date = '';
    note = '';
    corrects = '';
    ref = '';
    tags = '';
    error = '';
    try {
      const fresh = await lockClaim(session.sheet, c.id);
      if (previous !== null && previous !== c.id) unlockClaim(session.sheet, previous).catch(() => undefined);
      onchange(claims.map((x) => (x.id === fresh.id ? fresh : x.id === previous ? { ...x, lockedBy: null } : x)));
      fill(fresh);
    } catch (e) {
      refused = true;
      const holder = e instanceof HttpError ? lockedBy(e.body) : null;
      actionError = {
        id: c.id,
        message: holder !== null
          ? `${holder} is editing this claim, so it cannot be edited until they save or cancel.`
          : e instanceof HttpError && e.status === 409 && c.status === 'DRAFT'
          ? 'Another user is editing this claim, so it cannot be edited until they save or cancel.'
          : e instanceof HttpError && e.status === 409
          ? 'Only a draft claim can be edited. Void it and add a new one.'
          : e instanceof HttpError && e.status === 423
          ? 'This claim falls due in a closed period, so it cannot be edited.'
          : e instanceof HttpError && e.status === 403
          ? 'Your role may not edit a claim on this sheet.'
          : 'Could not open this claim for editing.',
      };
    } finally {
      locking = null;
    }
  }

  function fill(c: Claim): void {
    editingId = c.id;
    refused = false;
    amount = c.amount;
    date = c.date;
    note = c.note;
    corrects = c.corrects === null ? '' : String(c.corrects);
    ref = c.ref ?? '';
    tags = c.tags ?? '';
    error = '';
  }

  // An editor this user left open (its lock is still theirs, e.g. after the sheet is re-loaded)
  // shows open again.
  $effect(() => {
    if (editingId !== null || locking !== null) return;
    const held = claims.find((c) => c.lockedBy === session.user && c.status === 'DRAFT');
    if (held) fill(held);
  });

  // Cancelling the editor releases its lock, so another user may edit the claim.
  function cancelEdit(): void {
    const id = editingId;
    if (id !== null) {
      if (actionError?.id === id) actionError = null;
    }
    if (id !== null && !refused) {
      unlockClaim(session.sheet, id).catch(() => undefined);
      onchange(claims.map((x) => (x.id === id && x.lockedBy === session.user ? { ...x, lockedBy: null } : x)));
    }
    reset();
  }

  function reset(): void {
    editingId = null;
    refused = false;
    amount = '';
    date = '';
    note = '';
    corrects = '';
    ref = '';
    tags = '';
    error = '';
  }

  /** The template chosen to add a claim from (its name, or blank). */
  let templateName = $state('');

  // A claim from a template is added by every rule of the claim form, so a refusal shows on it.
  async function addFromTemplate(): Promise<void> {
    if (saving) return;
    error = '';
    actionError = null;
    if (!templateName) {
      error = 'Choose a template to add a claim from.';
      return;
    }
    saving = true;
    try {
      const added = await claimFromTemplate(session.sheet, personId, templateName);
      onchange([added, ...claims]);
    } catch (e) {
      error = e instanceof HttpError && e.status === 404
        ? 'That template is no longer on the sheet.'
        : e instanceof HttpError && e.status === 423
        ? 'A claim due in a closed period cannot be added or changed.'
        : e instanceof HttpError && e.status === 422
        ? 'This person is retired; a claim cannot be dated after their retirement date.'
        : 'Could not add a claim from this template.';
    } finally {
      saving = false;
    }
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second submit before the first has answered stores nothing more
    error = '';
    actionError = null;
    const input = { amount: amount.trim(), date: date.trim(), note: note.trim(), corrects: corrects.trim(), ref: ref.trim(), tags: tags.trim() };
    const editing = editingId === null ? undefined : claims.find((c) => c.id === editingId);
    if (editing !== undefined && offLines(editing, input.amount)) {
      // A claim with lines can never take a typed amount: the refusal is the claim's, shown on its
      // row, and its editor closes (nothing is saved), so the form is back to adding.
      cancelEdit();
      actionError = { id: editing.id, message: LINES_AMOUNT };
      return;
    }
    const lined = editing !== undefined && editing.lines.length > 0 && input.amount === '';
    if (!lined && !CLAIM_AMOUNT.test(input.amount)) {
      error = 'Type an amount with up to two decimals (below zero only for a correction).';
      return;
    }
    if (input.amount.startsWith('-') && !input.corrects) {
      error = 'A negative amount is a correction: type the number of the settled claim it corrects.';
      return;
    }
    if (!input.amount.startsWith('-') && input.corrects) {
      error = 'Only a negative amount (a correction) can correct a claim.';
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
    } catch (e) {
      if (e instanceof HttpError && e.status === 409 && refTaken(e.body)) {
        error = 'This reference is already used on the sheet.';
        return;
      }
      if (editingId !== null && e instanceof HttpError && e.status === 409) {
        // Only a draft can be edited, and not while another user's editor holds it: the refusal is
        // shown on the claim, and the editor stays open.
        const holder = lockedBy(e.body);
        actionError = {
          id: editingId,
          message: holder !== null
            ? `${holder} is editing this claim, so it cannot be saved until they save or cancel.`
            : 'Only a draft claim can be edited. Void it and add a new one.',
        };
        return;
      }
      error = e instanceof HttpError && e.status === 400 && input.amount.startsWith('-')
        ? 'A correction must name the number of a settled claim of this person.'
        : e instanceof HttpError && e.status === 423
        ? 'A claim due in a closed period cannot be added or changed.'
        : e instanceof HttpError && e.status === 422
        ? 'This person is retired; a claim cannot be dated after their retirement date.'
        : editingId === null ? 'Could not add this claim.' : 'Could not save this claim.';
    } finally {
      saving = false;
    }
  }
</script>

<form data-testid="claim-form" onsubmit={submit} oninput={() => { error = ''; if (editingId !== null && actionError?.id === editingId) actionError = null; }}>
  <label>
    Amount
    <input data-testid="claim-form-amount" disabled={locking !== null} inputmode="decimal" bind:value={amount} />
  </label>
  <label>
    Date
    <input type="date" data-testid="claim-form-date" disabled={locking !== null} bind:value={date} />
  </label>
  <label>
    Note
    <input data-testid="claim-form-note" disabled={locking !== null} bind:value={note} />
  </label>
  <label>
    Corrects claim #
    <input data-testid="claim-form-corrects" disabled={locking !== null} bind:value={corrects} />
  </label>
  <label>
    Reference
    <input data-testid="claim-form-ref" disabled={locking !== null} bind:value={ref} />
  </label>
  <label>
    Tags
    <input data-testid="claim-form-tags" disabled={locking !== null} placeholder="comma separated" bind:value={tags} />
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
      <option value="">(choose)</option>
      {#each templates.list as t (t.name)}
        <option value={t.name}>{t.name}</option>
      {/each}
    </select>
  </label>
  <button type="button" data-testid="claim-template-add" disabled={saving} onclick={addFromTemplate}>Add from template</button>
</div>

{#if claims.length > 0}
  <ul data-testid="claims-list">
    {#each claims as c (c.id)}
      <li data-testid="claim-row-{c.id}">
        <input type="checkbox" data-testid="claim-select" aria-label="Select claim"
          checked={selection.ids.includes(c.id)} onchange={(e) => select(c.id, e.currentTarget.checked)} />
        <span>#<span data-testid="claim-number">{c.number ?? ''}</span></span>
        <span data-testid="claim-amount">{fig(c.amount)}</span>
        <span data-testid="claim-date">{c.date}</span>
        <span>period <span data-testid="claim-period">{periodOf(periods, c.dueBy)?.name ?? ''}</span></span>
        <span data-testid="claim-note">{c.note}</span>
        <span>ref <span data-testid="claim-ref">{c.ref ?? ''}</span></span>
        <span>tags <span data-testid="claim-tags">{tagList(c).join(', ')}</span></span>
        <span>corrects #<span data-testid="claim-corrects">{c.corrects ?? ''}</span></span>
        <span>policy <span data-testid="claim-policy">{versionOn(c.date)}</span></span>
        <span>due <span data-testid="claim-due">{fig(dueText(claimDueCents(c, rates, grades, floor.dated, lateTerms)))}</span></span>
        <span>due by <span data-testid="claim-due-by">{dueBy(c)}</span></span>
        <span>overdue <span data-testid="claim-overdue">{overdue(c, viewDay()) ? 'yes' : 'no'}</span></span>
        <span data-testid="claim-status">{c.status}</span>
        <span>review late <span data-testid="claim-review-late">{reviewLate(c, viewDay(), reviewSla) ? 'yes' : 'no'}</span></span>
        <span>pending late <span data-testid="claim-pending-late">{pendingLate(c, viewDay(), pendingSla) ? 'yes' : 'no'}</span></span>
        <span>batch <span data-testid="claim-batch">{c.settleBatch ?? ''}</span></span>
        <span>stated <span data-testid="claim-stated">{c.stated ? 'yes' : 'no'}</span></span>
        <span>opened by <span data-testid="claim-opened-by">{c.openedBy ?? ''}</span></span>
        <span>deferred <span data-testid="claim-deferred">{deferred(c, viewDay()) ? 'yes' : 'no'}</span></span>
        <span>until <span data-testid="claim-deferred-until">{c.deferredUntil ?? ''}</span></span>
        <span>split from #<span data-testid="claim-split-from">{c.splitFrom ?? ''}</span></span>
        <span>late entry <span data-testid="claim-late-entry">{c.lateEntry ? 'yes' : 'no'}</span></span>
        <span>proofs <span data-testid="claim-proofs">{c.proofs}</span></span>
        <span>receipts <span data-testid="claim-proofs-receipt">{c.proofs - c.photoProofs}</span></span>
        <span>photos <span data-testid="claim-proofs-photo">{c.photoProofs}</span></span>
        <select data-testid="claim-proof-kind" aria-label="Proof kind"
          bind:value={() => proofChoices[c.id] ?? '', (v) => { proofChoices[c.id] = v; if (actionError?.id === c.id) actionError = null; }}>
          <option value="">receipt (default)</option>
          {#each PROOF_KINDS as kind (kind)}
            <option value={kind}>{kind}</option>
          {/each}
        </select>
        <button type="button" data-testid="claim-proof" onclick={() => addProof(c)}>Add proof</button>
        <button type="button" data-testid="claim-open" onclick={() => act(c, 'open')}>Open</button>
        <input type="date" data-testid="claim-settle-date" aria-label="Settle as of"
          bind:value={() => settleDates[c.id] ?? '', (v) => { settleDates[c.id] = v; if (actionError?.id === c.id) actionError = null; }} />
        <button type="button" data-testid="claim-settle" onclick={() => act(c, 'settle')}>Settle</button>
        <input type="date" data-testid="claim-defer-date" aria-label="Defer until"
          bind:value={() => deferDates[c.id] ?? '', (v) => { deferDates[c.id] = v; if (actionError?.id === c.id) actionError = null; }} />
        <button type="button" data-testid="claim-defer" onclick={() => defer(c)}>Defer</button>
        <span>reminded <span data-testid="claim-reminded">{c.remindedOn ?? ''}</span></span>
        <button type="button" data-testid="claim-remind" onclick={() => remind(c)}>Remind</button>
        <span>waived <span data-testid="claim-waived">{c.waived ? 'yes' : 'no'}</span></span>
        <button type="button" data-testid="claim-waive" onclick={() => waive(c)}>Waive late charge</button>
        <span>reviewer <span data-testid="claim-review-assigned">{c.reviewAssignee ?? ''}</span></span>
        <input data-testid="claim-review-user" aria-label="Assign review to"
          bind:value={() => reviewUsers[c.id] ?? '', (v) => { reviewUsers[c.id] = v; if (actionError?.id === c.id) actionError = null; }} />
        <button type="button" data-testid="claim-review-assign" onclick={() => assignReview(c)}>Assign review</button>
        <span>held <span data-testid="claim-held">{c.held ? 'yes' : 'no'}</span></span>
        <button type="button" data-testid="claim-hold" onclick={() => toggleHold(c)}>{c.held ? 'Release' : 'Hold'}</button>
        <input type="date" data-testid="claim-date-new" aria-label="New date"
          bind:value={() => redateDates[c.id] ?? '', (v) => { redateDates[c.id] = v; if (actionError?.id === c.id) actionError = null; }} />
        <button type="button" data-testid="claim-redate" onclick={() => redate(c)}>Re-date</button>
        <input type="date" data-testid="claim-due-by-new" aria-label="New due-by"
          bind:value={() => dueByDates[c.id] ?? '', (v) => { dueByDates[c.id] = v; if (actionError?.id === c.id) actionError = null; }} />
        <button type="button" data-testid="claim-set-due-by" onclick={() => setDueBy(c)}>Set due-by</button>
        <input data-testid="claim-split-amount" inputmode="decimal" aria-label="Amount to split off"
          bind:value={() => splitAmounts[c.id] ?? '', (v) => { splitAmounts[c.id] = v; if (actionError?.id === c.id) actionError = null; }} />
        <button type="button" data-testid="claim-split" onclick={() => split(c)}>Split</button>
        <input data-testid="claim-settle-part-amount" inputmode="decimal" aria-label="Amount to settle"
          bind:value={() => settlePartAmounts[c.id] ?? '', (v) => { settlePartAmounts[c.id] = v; if (actionError?.id === c.id) actionError = null; }} />
        <button type="button" data-testid="claim-settle-part" onclick={() => settlePart(c)}>Settle part</button>
        <button type="button" data-testid="claim-resettle" onclick={() => resettle(c)}>Re-settle</button>
        <label>
          Void reason
          <select data-testid="claim-void-reason"
            bind:value={() => voidChoices[c.id] ?? '', (v) => { voidChoices[c.id] = v; if (actionError?.id === c.id) actionError = null; }}>
            <option value="">—</option>
            {#each voidReasons.list as r (r)}<option value={r}>{r}</option>{/each}
          </select>
        </label>
        <button type="button" data-testid="claim-void" onclick={() => act(c, 'void')}>Void</button>
        <button type="button" data-testid="claim-delete" onclick={() => act(c, 'delete')}>Delete</button>
        <button type="button" data-testid="claim-restore" onclick={() => act(c, 'restore')}>Restore</button>
        <button type="button" data-testid="claim-approve" onclick={() => act(c, 'approve')}>Approve</button>
        <button type="button" data-testid="claim-review" onclick={() => act(c, 'review')}>Review</button>
        <input data-testid="claim-reject-reason" aria-label="Reason to reject" placeholder="Reason to reject"
          bind:value={() => rejectReasons[c.id] ?? '', (v) => { rejectReasons[c.id] = v; if (actionError?.id === c.id) actionError = null; }} />
        <button type="button" data-testid="claim-reject" onclick={() => act(c, 'reject')}>Reject</button>
        <label>
          Move to
          <select data-testid="claim-reassign-to"
            bind:value={() => reassignTo[c.id] ?? '', (v) => { reassignTo[c.id] = v; if (actionError?.id === c.id) actionError = null; }}>
            <option value="">—</option>
            {#each people.filter((o) => o.id !== personId) as other (other.id)}<option value={String(other.id)}>{other.name}</option>{/each}
          </select>
        </label>
        <button type="button" data-testid="claim-reassign" onclick={() => reassign(c)}>Move</button>
        <span>shared with <span data-testid="claim-shares">{sharesText(c)}</span></span>
        <label>
          Share with
          <select data-testid="claim-share-select"
            bind:value={() => shareWith[c.id] ?? '', (v) => { shareWith[c.id] = v; if (actionError?.id === c.id) actionError = null; }}>
            <option value="">—</option>
            {#each people as other (other.id)}<option value={String(other.id)}>{other.name}</option>{/each}
          </select>
        </label>
        <input data-testid="claim-share-pct" inputmode="decimal" aria-label="Share percent" placeholder="Share %"
          bind:value={() => sharePcts[c.id] ?? '', (v) => { sharePcts[c.id] = v; if (actionError?.id === c.id) actionError = null; }} />
        <button type="button" data-testid="claim-share-add" onclick={() => share(c)}>Share</button>
        <input data-testid="claim-inline-amount" inputmode="decimal" aria-label="New amount"
          bind:value={() => inlineAmounts[c.id] ?? '', (v) => { inlineAmounts[c.id] = v; if (actionError?.id === c.id) actionError = null; }} />
        <button type="button" data-testid="claim-inline-save" onclick={() => saveInline(c)}>Save amount</button>
        {#if editingId === c.id}
          <button type="button" data-testid="claim-cancel" onclick={cancelEdit}>Cancel</button>
        {/if}
        {#if editingId !== c.id || refused}
          <button type="button" data-testid="claim-edit" disabled={locking === c.id} onclick={() => startEdit(c)}>Edit</button>
        {/if}
        {#if c.log.length > 0}
          <ol data-testid="claim-log" aria-label="Status log">
            {#each c.log as line, i (i)}<li data-testid="claim-log-line">{line}</li>{/each}
          </ol>
        {/if}
        <ol data-testid="claim-lines" aria-label="Lines">
          {#each c.lines as line, i (i)}<li data-testid="claim-lines-line">{line}</li>{/each}
        </ol>
        <input data-testid="claim-line-label" aria-label="Line label" placeholder="Label"
          bind:value={() => lineInput(c.id).label, (v) => setLine(c.id, 'label', v)} />
        <input data-testid="claim-line-qty" inputmode="numeric" aria-label="Line quantity" placeholder="Qty"
          bind:value={() => lineInput(c.id).qty, (v) => setLine(c.id, 'qty', v)} />
        <input data-testid="claim-line-unit" inputmode="decimal" aria-label="Line unit amount" placeholder="Unit"
          bind:value={() => lineInput(c.id).unit, (v) => setLine(c.id, 'unit', v)} />
        <button type="button" data-testid="claim-line-add" onclick={() => addLine(c)}>Add line</button>
        <ol data-testid="claim-comments" aria-label="Comments">
          {#each c.comments as line, i (i)}<li data-testid="claim-comments-line">{line}</li>{/each}
        </ol>
        <input data-testid="claim-comment-text" aria-label="Comment" placeholder="Comment"
          bind:value={() => commentTexts[c.id] ?? '', (v) => { commentTexts[c.id] = v; if (actionError?.id === c.id) actionError = null; }} />
        <button type="button" data-testid="claim-comment-add" onclick={() => addComment(c)}>Comment</button>
        <button type="button" data-testid="claim-timeline" onclick={() => showTimeline(c)}>Timeline</button>
        {#if timelines[c.id]}
          <ol data-testid="claim-timeline-lines" aria-label="Timeline">
            {#each timelines[c.id] as line, i (i)}<li data-testid="claim-timeline-line">{line}</li>{/each}
          </ol>
        {/if}
        {#if actionError?.id === c.id}<p data-testid="claim-error" role="alert">{actionError.message}</p>{/if}
      </li>
    {/each}
  </ul>
{/if}
