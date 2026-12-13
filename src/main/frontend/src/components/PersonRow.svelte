<script lang="ts">
  import { shows } from '../columns.svelte';
  import { fig } from '../locale.svelte';
  import { getJson, HttpError, isPeriodClosed, isPeriodCap, isPersonRetired, isClerkLimit, isNotSteward, isNotAllowed, isNeedsProof, neededProofKind, isVoidWindow, isClaimLocked, isClaimLined, isNeedsVoidReason, settleOnReason } from '../api/http';
  import { untrack } from 'svelte';
  import { grades, isGradeRetired } from '../grades.svelte';
  import {
    takeStatement, cancelStatement, setPersonGrade, type Grade, retirePerson, unretirePerson, flagPerson, setApprover, holdPerson, movePerson, addPatron, addAlias, toggleWatch, mergePerson, undoMerge, transferPerson, undoTransfer, liveClaims, claimedClaims, isActive, people, gradeOf, gradeNow, displayName, selectedPeople, type Person,
  } from '../people.svelte';
  import {
    claimsOf, addClaim, updateClaim, changeClaimStatus, reassignClaim, deferClaim, redateClaim, setClaimDueBy, assignReview, splitClaim, settlePartClaim, addProof, PROOF_KINDS, type ProofKind, remindClaim, waiveClaim, toggleClaimHold, commentClaim, addClaimLine, shareClaim, lockClaim, unlockClaim, isDeferred, sumAmounts, AMOUNT, SIGNED_AMOUNT, type Claim, type ClaimAction,
    selectedClaims, loadClaims,
  } from '../claims.svelte';
  import { csvValue, downloadCsv } from '../csv';
  import { session, figureDay } from '../session.svelte';
  import PersonPlans from './PersonPlans.svelte';
  import { personCutCents } from '../pools.svelte';
  import { settings, isViewer, policyVersionOn } from '../settings.svelte';
  import { voidReasons } from '../voidReasons.svelte';
  import { templates, claimFromTemplate } from '../templates.svelte';
  import { periodOf, periods, personPeriodDueCents, personPeriodCarriedCents } from '../periods.svelte';
  import { claimDueCents, personDueCents, hundredths, personExcessCents, showDue, showHundredths, dueBy, isOverdue, isReviewLate, isPendingLate, overdueOf, agedOf, settledOpenOf, scoreSettledOf, scoreOf, bandOf, NA } from '../rates.svelte';

  let { person, claims, onEdit }: { person: Person; claims: Claim[]; onEdit: (p: Person) => void } = $props();

  // The person's timeline: one line per dated thing about them, in date order; on one date their
  // grade changes, then claims, then holds, then retirements, then unretirements;
  // things of one kind on one date go in the order of their lines.
  const timeline = $derived.by(() => {
    const items: { date: string; kind: number; text: string }[] = [];
    for (const g of person.grades ?? []) {
      if (g.from !== null) items.push({ date: g.from, kind: 0, text: `grade ${g.grade}` });
    }
    for (const c of claims) {
      items.push({ date: c.date, kind: 1, text: `claim ${c.amount} ${c.status}` });
    }
    (person.holds ?? []).forEach((h) =>
      items.push({ date: h.from, kind: 2, text: h.to === null ? 'hold' : `hold to ${h.to}` }));
    for (const r of person.retirements ?? []) {
      items.push({ date: r.from, kind: 3, text: 'retired' });
      items.push({ date: r.to, kind: 4, text: 'unretired' });
    }
    if (person.retiredFrom) items.push({ date: person.retiredFrom, kind: 3, text: 'retired' });
    items.sort((a, b) => (a.date < b.date ? -1 : a.date > b.date ? 1 : a.kind - b.kind || (a.text < b.text ? -1 : a.text > b.text ? 1 : 0)));
    return items.map((t) => `${t.date} ${t.text}`);
  });
  // The claims that count in the due figures (holds leave them counting).
  const live = $derived(liveClaims(person, claims));
  // Claimed counts held claims too, and leaves out corrections (claims that correct another).
  const claimed = $derived(sumAmounts(claimedClaims(person, claims).filter((c) => c.corrects === null)));
  const dueTotal = $derived(showDue(personDueCents(live, person)));
  // How many of their claims are OPEN, and how many SETTLED.
  const openCount = $derived(claims.filter((c) => c.status === 'OPEN').length);
  const settledCount = $derived(claims.filter((c) => c.status === 'SETTLED').length);
  // How far the sum of their figures is above the sheet's cap (0.00 when it is not).
  const excess = $derived(showHundredths(personExcessCents(live, person)));
  // The counting claims that are OPEN past their due-by.
  const overdue = $derived(overdueOf(live, person));
  // The dues of the counting OPEN and PENDING claims, by the claim's age on the sheet's today.
  const aged = $derived(agedOf(live, person));
  // The dues of the counting SETTLED claims, and of the counting OPEN and PENDING ones (before the cap).
  const settledOpen = $derived(settledOpenOf(live, person));
  // Their score: settled figures (corrections left out) / 100, minus 5 per overdue claim, rounded half to even.
  const score = $derived(scoreOf(scoreSettledOf(live, person), overdue.count));
  const band = $derived(bandOf(score, settings.scoreMid, settings.scoreHigh));

  // The people this person names as patrons, in the order they were named, each with a share (in
  // hundredths of a percent): 100.00 split equally, each rounded half to even to two decimals, the
  // remainder going to the first-named. Shown by name.
  const patrons = $derived(
    person.patrons.map((id) => people.list.find((p) => p.id === id)).filter((p): p is Person => p !== undefined),
  );
  const shares = $derived.by(() => {
    const n = BigInt(patrons.length);
    if (n === 0n) return [] as bigint[];
    let each = 10000n / n;
    const rest = 10000n % n;
    if (rest * 2n > n || (rest * 2n === n && each % 2n === 1n)) each += 1n;
    const list = patrons.map(() => each);
    list[0] += 10000n - each * n;
    return list;
  });
  const patronNames = $derived(
    patrons
      .map((p, i) => ({ name: p.name, shown: displayName(p), share: shares[i] }))
      .sort((a, b) => a.name.localeCompare(b.name))
      .map((x) => `${x.shown} ${showHundredths(x.share)}`)
      .join(', '),
  );
  // Backing: over the patrons, the frozen figures of their SETTLED claims dated within the
  // BACKING_DAYS days up to and including the sheet's today, added up, times their share / 100;
  // the sum rounded half to even to the cent.
  const BACKING_DAYS = 90;
  const backing = $derived.by(() => {
    const today = figureDay();
    if (!today) return showHundredths(0n);
    const from = new Date(Date.parse(`${today}T00:00:00Z`) - (BACKING_DAYS - 1) * 86_400_000).toISOString().slice(0, 10);
    let scaled = 0n; // cents × 10000
    patrons.forEach((p, i) => {
      let cents = 0n;
      for (const c of claimsOf(p.id)) {
        if (c.status === 'SETTLED' && c.due !== null && c.date >= from && c.date <= today) cents += hundredths(c.due);
      }
      scaled += cents * shares[i];
    });
    const neg = scaled < 0n;
    const a = neg ? -scaled : scaled;
    let r = a / 10000n;
    const rest = a % 10000n;
    if (rest > 5000n || (rest === 5000n && r % 2n === 1n)) r += 1n;
    return showHundredths(neg ? -r : r);
  });
  // Anyone else on the sheet may be chosen; one already named is refused by the store.
  const candidates = $derived(people.list.filter((p) => p.id !== person.id));

  let patronChoice = $state('');
  let patronError = $state('');
  let naming = false;

  async function namePatron(): Promise<void> {
    if (naming) return;
    patronError = '';
    personError = '';
    rowError = null;
    if (!patronChoice) {
      patronError = 'Choose a patron.';
      return;
    }
    naming = true;
    try {
      await addPatron(person.id, Number(patronChoice));
      patronChoice = '';
    } catch (e) {
      patronError = e instanceof HttpError && e.status === 409
        ? 'That person is already a patron.'
        : 'Could not add the patron.';
    } finally {
      naming = false;
    }
  }

  // The person's aliases, as the store keeps them sorted.
  const aliasNames = $derived((person.aliases ?? []).join(', '));
  let aliasText = $state('');
  let aliasing = false;

  async function nameAlias(): Promise<void> {
    if (aliasing) return;
    personError = '';
    patronError = '';
    rowError = null;
    const alias = aliasText.trim();
    if (!alias) {
      personError = 'Type an alias.';
      return;
    }
    aliasing = true;
    try {
      await addAlias(person.id, alias);
      aliasText = '';
    } catch (e) {
      personError = e instanceof HttpError && e.status === 409
        ? 'That alias is already in use as a name or alias on this sheet.'
        : 'Could not add the alias.';
    } finally {
      aliasing = false;
    }
  }

  // The claim whose editor is open here: the DRAFT of this person this user holds the lock on (so
  // the editor comes back when the sheet is re-loaded, and goes when the lock is released).
  const editingId = $derived(claims.find((c) => c.lockedBy === session.user && c.status === 'DRAFT')?.id ?? null);
  // The claim the form fields were last filled from (null: the form is for adding).
  let filledFor: number | null = null;
  // The lock request of the editor last opened, while it is waiting for its answer: true once granted.
  let locking: Promise<boolean> | null = null;
  let amount = $state('');
  let date = $state('');
  let note = $state('');
  let corrects = $state('');
  let ref = $state('');
  let tags = $state('');
  let formError = $state('');
  // A submit still waiting for its answer: a second submit meanwhile is ignored.
  let submitting = false;
  // The refusal of the last action taken on a claim, shown on that claim's row.
  let rowError = $state<{ id: number; message: string } | null>(null);

  // The refusal of the last statement taken on this person.
  let personError = $state('');
  let stating = false;
  // The date the next statement is taken as of; blank takes it now.
  let statementAsOf = $state('');

  async function statement(): Promise<void> {
    if (stating) return;
    personError = '';
    patronError = '';
    rowError = null;
    const asOf = statementAsOf.trim();
    if (asOf && !/^\d{4}-\d{2}-\d{2}$/.test(asOf)) {
      personError = 'Type the statement date as yyyy-mm-dd.';
      return;
    }
    stating = true;
    try {
      await takeStatement(person.id, asOf);
    } catch (e) {
      personError = asOf && e instanceof HttpError && e.status === 409
        ? 'The statement could not be taken as of that date.'
        : 'Could not take the statement.';
    } finally {
      // The as-of date was for this statement only, taken or refused: the next one starts blank.
      statementAsOf = '';
      stating = false;
    }
  }

  async function unstate(): Promise<void> {
    if (stating) return;
    stating = true;
    personError = '';
    patronError = '';
    rowError = null;
    try {
      await cancelStatement(person.id);
    } catch (e) {
      personError = e instanceof HttpError && e.status === 403
        ? 'Only a steward can cancel a statement.'
        : e instanceof HttpError && e.status === 409
          ? 'The person has no statement to cancel.'
          : 'Could not cancel the statement.';
    } finally {
      stating = false;
    }
  }

  // The person chosen to merge this one into.
  let mergeChoice = $state('');
  let merging = false;

  async function merge(): Promise<void> {
    if (merging) return;
    personError = '';
    patronError = '';
    rowError = null;
    if (!mergeChoice) {
      personError = 'Choose the person to merge into.';
      return;
    }
    merging = true;
    try {
      await mergePerson(person.id, Number(mergeChoice));
    } catch (e) {
      personError = e instanceof HttpError && e.status === 403
        ? 'Only a steward can merge people.'
        : e instanceof HttpError && e.status === 409
          ? 'A retired person cannot be merged.'
          : Number(mergeChoice) === person.id
            ? 'A person cannot be merged into themselves.'
            : 'Could not merge the person.';
    } finally {
      merging = false;
    }
  }

  let undoingMerge = false;

  async function mergeUndo(): Promise<void> {
    if (undoingMerge) return;
    personError = '';
    patronError = '';
    rowError = null;
    undoingMerge = true;
    try {
      await undoMerge(person.id);
    } catch (e) {
      personError = e instanceof HttpError && typeof (e.body as { title?: unknown } | null)?.title === 'string'
        ? `${(e.body as { title: string }).title}.`
        : e instanceof HttpError && e.status === 403
          ? 'Only the steward who made the merge can undo it.'
          : 'Could not undo the merge.';
    } finally {
      undoingMerge = false;
    }
  }

  // The id of the sheet to transfer this person to.
  let transferTo = $state('');
  let transferring = false;

  async function transfer(): Promise<void> {
    if (transferring) return;
    personError = '';
    patronError = '';
    rowError = null;
    const to = transferTo.trim();
    if (!to) {
      personError = 'Type the id of the sheet to transfer to.';
      return;
    }
    transferring = true;
    try {
      await transferPerson(person.id, to);
    } catch (e) {
      personError = e instanceof HttpError && e.status === 403
        ? 'Only a steward can transfer a person.'
        : e instanceof HttpError && typeof (e.body as { title?: unknown } | null)?.title === 'string'
          ? `${(e.body as { title: string }).title}.`
          : 'Could not transfer the person.';
    } finally {
      transferring = false;
    }
  }

  let undoingTransfer = false;

  async function transferUndo(): Promise<void> {
    if (undoingTransfer) return;
    personError = '';
    patronError = '';
    rowError = null;
    undoingTransfer = true;
    try {
      await undoTransfer(person.id);
    } catch (e) {
      personError = e instanceof HttpError && e.status === 403
        ? 'Only a steward can undo a transfer.'
        : e instanceof HttpError && typeof (e.body as { title?: unknown } | null)?.title === 'string'
          ? `${(e.body as { title: string }).title}.`
          : 'Could not undo the transfer.';
    } finally {
      undoingTransfer = false;
    }
  }

  let watching = false;

  async function watch(): Promise<void> {
    if (watching) return;
    personError = '';
    patronError = '';
    rowError = null;
    watching = true;
    try {
      await toggleWatch(person.id);
    } catch {
      personError = person.watched ? 'Could not stop watching the person.' : 'Could not watch the person.';
    } finally {
      watching = false;
    }
  }

  let holdFrom = $state('');
  let holdTo = $state('');
  let holding = false;

  async function addHold(): Promise<void> {
    if (holding) return;
    personError = '';
    patronError = '';
    rowError = null;
    const from = holdFrom.trim();
    const to = holdTo.trim();
    if ((from && !/^\d{4}-\d{2}-\d{2}$/.test(from)) || (to && !/^\d{4}-\d{2}-\d{2}$/.test(to))) {
      personError = 'Type the hold dates as yyyy-mm-dd.';
      return;
    }
    holding = true;
    try {
      await holdPerson(person.id, from, to);
      holdFrom = '';
      holdTo = '';
    } catch {
      personError = 'Could not put the person on hold.';
    } finally {
      holding = false;
    }
  }

  let reordering = false;

  async function move(direction: 'up' | 'down'): Promise<void> {
    if (reordering) return;
    personError = '';
    patronError = '';
    rowError = null;
    reordering = true;
    try {
      await movePerson(person.id, direction);
    } catch (e) {
      personError = e instanceof HttpError && e.status === 400
        ? (direction === 'up' ? 'The person is already at the top of the list.' : 'The person is already at the bottom of the list.')
        : 'Could not move the person.';
    } finally {
      reordering = false;
    }
  }

  let inlineGrade = $state<Grade | ''>('');
  let gradeSaving = false;

  async function saveInlineGrade(): Promise<void> {
    if (gradeSaving) return;
    personError = '';
    patronError = '';
    rowError = null;
    const g = inlineGrade || gradeNow(person);
    if (!g) {
      personError = 'Choose a grade.';
      return;
    }
    gradeSaving = true;
    try {
      await setPersonGrade(person.id, g);
      inlineGrade = '';
    } catch {
      personError = 'Could not save the grade.';
    } finally {
      gradeSaving = false;
    }
  }

  let retireDate = $state('');
  let retiring = false;

  async function retire(): Promise<void> {
    if (retiring) return;
    personError = '';
    patronError = '';
    rowError = null;
    const d = retireDate.trim();
    if (d && !/^\d{4}-\d{2}-\d{2}$/.test(d)) {
      personError = 'Type the retirement date as yyyy-mm-dd.';
      return;
    }
    retiring = true;
    try {
      await retirePerson(person.id, d);
      retireDate = '';
    } catch {
      personError = 'Could not retire the person.';
    } finally {
      retiring = false;
    }
  }

  let flagReason = $state('');
  let flagUntil = $state('');
  let flagging = false;

  async function flag(): Promise<void> {
    if (flagging) return;
    personError = '';
    patronError = '';
    rowError = null;
    const reason = flagReason.trim();
    const d = flagUntil.trim();
    if (!reason) {
      personError = 'Give a reason to flag the person.';
      return;
    }
    if (d && !/^\d{4}-\d{2}-\d{2}$/.test(d)) {
      personError = 'Type the until date as yyyy-mm-dd.';
      return;
    }
    flagging = true;
    try {
      await flagPerson(person.id, reason, d);
      flagReason = '';
      flagUntil = '';
    } catch {
      personError = 'Could not flag the person: only a steward can.';
    } finally {
      flagging = false;
    }
  }

  let approverInput = $state('');
  let savingApprover = false;

  async function saveApprover(): Promise<void> {
    if (savingApprover) return;
    personError = '';
    patronError = '';
    rowError = null;
    savingApprover = true;
    try {
      await setApprover(person.id, approverInput.trim());
      approverInput = '';
    } catch {
      personError = 'Could not set the approver.';
    } finally {
      savingApprover = false;
    }
  }

  let unretiring = false;

  async function unretire(): Promise<void> {
    if (unretiring) return;
    personError = '';
    patronError = '';
    rowError = null;
    unretiring = true;
    try {
      await unretirePerson(person.id);
    } catch {
      personError = 'Could not unretire the person: they are not retired.';
    } finally {
      unretiring = false;
    }
  }

  const ACTIONS: { action: ClaimAction; label: string }[] = [
    { action: 'open', label: 'Open' },
    { action: 'settle', label: 'Settle' },
    { action: 'void', label: 'Void' },
    { action: 'approve', label: 'Approve' },
    { action: 'reject', label: 'Reject' },
    { action: 'review', label: 'Review' },
    { action: 'resettle', label: 'Re-settle' },
    { action: 'delete', label: 'Delete' },
    { action: 'restore', label: 'Restore' },
  ];

  // The reason typed for rejecting each claim, by claim id.
  let rejectReasons = $state<Record<number, string>>({});
  // The void reason chosen for each claim, by claim id.
  let voidChoices = $state<Record<number, string>>({});
  // The date each claim is to be settled as of, by claim id ('': the sheet's today).
  let settleDates = $state<Record<number, string>>({});

  async function act(c: Claim, action: ClaimAction): Promise<void> {
    rowError = null;
    personError = '';
    patronError = '';
    const reason = action === 'void' ? (voidChoices[c.id] ?? '')
      : action === 'settle' ? (settleDates[c.id] ?? '').trim()
      : (rejectReasons[c.id] ?? '').trim();
    if (action === 'settle' && reason && !/^\d{4}-\d{2}-\d{2}$/.test(reason)) {
      rowError = { id: c.id, message: 'Type the date to settle as of as yyyy-mm-dd.' };
      return;
    }
    if (action === 'reject' && !reason) {
      rowError = { id: c.id, message: 'Give a reason to reject the claim.' };
      return;
    }
    if (action === 'void' && voidReasons.list.length > 0 && !voidReasons.list.some((r) => r.reason === reason)) {
      rowError = { id: c.id, message: 'Choose a reason from the list to void the claim.' };
      return;
    }
    try {
      await changeClaimStatus(c.id, action, reason);
      if (action === 'reject') rejectReasons[c.id] = '';
      if (action === 'void') voidChoices[c.id] = '';
      if (action === 'settle') delete settleDates[c.id];
    } catch (e) {
      rowError = {
        id: c.id,
        message: settleOnReason(e) === 'SETTLE_AFTER_TODAY'
          ? 'A claim cannot be settled as of a date after today.'
          : settleOnReason(e) === 'SETTLE_BEFORE_CLAIM'
          ? 'The claim did not exist on that date.'
          : e instanceof HttpError && e.status === 400 && action === 'settle'
          ? 'Type the date to settle as of as yyyy-mm-dd.'
          : isPeriodClosed(e)
          ? 'The claim is due inside a closed period.'
          : isPeriodCap(e)
          ? 'The person already has as many open claims in this period as its cap allows.'
          : isNeedsVoidReason(e)
          ? 'Choose a reason from the list to void the claim.'
          : isVoidWindow(e)
          ? 'A settled claim can only be voided within 7 days of its settlement.'
          : isNeedsProof(e)
          ? 'The claim is due above the proof threshold; add a proof before it is settled.'
          : neededProofKind(e) !== null
          ? `The claim is due above the proof threshold; add a ${neededProofKind(e)} proof before it is settled.`
          : e instanceof HttpError && e.status === 409 && action === 'restore' && c.status === 'DELETED'
          ? 'A deleted claim can only be restored on the day it was deleted.'
          : e instanceof HttpError && e.status === 409 && action === 'settle' && isDeferred(c)
          ? `The claim is deferred until ${c.deferredUntil}; it cannot be settled before then.`
          : e instanceof HttpError && e.status === 409
          ? `A ${c.status} claim cannot be changed that way.`
          : isClerkLimit(e)
          ? 'The claim is due above the clerk limit; a steward must settle it.'
          : isNotSteward(e)
          ? `Only a steward can ${action} ${action === 'void' && c.status === 'SETTLED' ? 'a settled' : 'a'} claim.`
          : isNotAllowed(e)
          ? `Your role may not ${action} a claim.`
          : e instanceof HttpError && e.status === 403
          ? `The user who opened a claim cannot ${action} it.`
          : `Could not ${action} the claim.`,
      };
    }
  }

  let proving = false;
  // The kind chosen for each claim's next proof, by claim id ('': none chosen, a receipt).
  let proofKinds = $state<Record<number, ProofKind | ''>>({});

  async function proof(c: Claim): Promise<void> {
    if (proving) return;
    rowError = null;
    personError = '';
    patronError = '';
    proving = true;
    try {
      await addProof(c.id, proofKinds[c.id] || undefined);
      proofKinds[c.id] = '';
    } catch (e) {
      rowError = {
        id: c.id,
        message: isPeriodClosed(e)
          ? 'The claim is due inside a closed period.'
          : e instanceof HttpError && e.status === 409
          ? `A ${c.status} claim takes no more proofs.`
          : 'Could not add a proof to the claim.',
      };
    } finally {
      proving = false;
    }
  }

  // The comment being written on each claim, by claim id.
  let commentTexts = $state<Record<number, string>>({});
  let commenting = false;

  async function comment(c: Claim): Promise<void> {
    if (commenting) return;
    rowError = null;
    personError = '';
    patronError = '';
    const text = (commentTexts[c.id] ?? '').trim();
    if (!text) {
      rowError = { id: c.id, message: 'Write a comment first.' };
      return;
    }
    commenting = true;
    try {
      await commentClaim(c.id, text);
      delete commentTexts[c.id];
    } catch (e) {
      rowError = {
        id: c.id,
        message: e instanceof HttpError && e.status === 403
          ? 'You may not comment on this claim.'
          : 'Could not add the comment.',
      };
    } finally {
      commenting = false;
    }
  }

  // Each claim's timeline as last shown (absent: not shown); each press re-reads it, only the latest answer kept.
  let timelines = $state<Record<number, string[]>>({});
  let timelineError = $state<{ id: number; message: string } | null>(null);
  let timelineRequest = 0;

  async function showTimeline(c: Claim): Promise<void> {
    const mine = ++timelineRequest;
    timelineError = null;
    delete timelines[c.id];
    try {
      const got = await getJson<string[]>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/claims/${c.id}/timeline`);
      if (mine === timelineRequest) timelines[c.id] = got;
    } catch {
      if (mine === timelineRequest) timelineError = { id: c.id, message: 'Could not read the claim timeline.' };
    }
  }

  let reminding = false;

  async function remind(c: Claim): Promise<void> {
    if (reminding) return;
    rowError = null;
    personError = '';
    patronError = '';
    reminding = true;
    try {
      await remindClaim(c.id);
    } catch (e) {
      rowError = {
        id: c.id,
        message: e instanceof HttpError && e.status === 409
          ? (c.status === 'OPEN' || c.status === 'PENDING'
            ? 'The claim was already reminded today.'
            : `A ${c.status} claim cannot be reminded.`)
          : e instanceof HttpError && e.status === 403
          ? 'Your role may not remind a claim.'
          : 'Could not remind the claim.',
      };
    } finally {
      reminding = false;
    }
  }

  let waiving = false;

  async function waive(c: Claim): Promise<void> {
    if (waiving) return;
    rowError = null;
    personError = '';
    patronError = '';
    waiving = true;
    try {
      await waiveClaim(c.id);
    } catch (e) {
      rowError = {
        id: c.id,
        message: e instanceof HttpError && e.status === 403
          ? "Only a steward can waive a claim's late charge."
          : e instanceof HttpError && e.status === 409
          ? (c.waived ? "The claim's late charge is already waived."
            : `A ${c.status} claim's late charge cannot be waived; only an OPEN or PENDING one's can.`)
          : "Could not waive the claim's late charge.",
      };
    } finally {
      waiving = false;
    }
  }

  let holdingClaim = false;

  async function toggleHold(c: Claim): Promise<void> {
    if (holdingClaim) return;
    rowError = null;
    personError = '';
    patronError = '';
    holdingClaim = true;
    try {
      await toggleClaimHold(c.id);
    } catch (e) {
      rowError = {
        id: c.id,
        message: e instanceof HttpError && e.status === 409
          ? `A ${c.status} claim cannot be ${c.held ? 'released' : 'held'}; only an OPEN or PENDING one can.`
          : `Could not ${c.held ? 'release' : 'hold'} the claim.`,
      };
    } finally {
      holdingClaim = false;
    }
  }

  // The person chosen and the share typed to share each claim, by claim id.
  let shareWith = $state<Record<number, string>>({});
  let sharePcts = $state<Record<number, string>>({});
  let sharing = false;

  /** The claim's holders as <name> <share>, comma and space separated. */
  function sharesText(c: Claim): string {
    return (c.shares ?? [])
      .map((s) => `${people.list.find((p) => p.id === s.personId)?.name ?? s.name} ${s.share}`)
      .join(', ');
  }

  async function share(c: Claim): Promise<void> {
    if (sharing) return;
    rowError = null;
    personError = '';
    patronError = '';
    const withId = Number(shareWith[c.id] ?? '');
    const pct = (sharePcts[c.id] ?? '').trim();
    if (!withId) {
      rowError = { id: c.id, message: 'Choose a person to share the claim with.' };
      return;
    }
    if (!/^\d{1,3}(\.\d{1,2})?$/.test(pct) || hundredths(pct) <= 0n || hundredths(pct) > 10000n) {
      rowError = { id: c.id, message: 'The share must be a percent above 0.00, with up to two decimals.' };
      return;
    }
    sharing = true;
    try {
      await shareClaim(c.id, withId, pct);
      delete sharePcts[c.id];
    } catch (e) {
      rowError = {
        id: c.id,
        message: e instanceof HttpError && e.status === 409
          ? (c.status === 'SETTLED' || c.status === 'VOID' || c.status === 'DELETED'
            ? `A ${c.status} claim cannot be shared.`
            : 'The claim cannot be shared with its own person, a person already holding a share, or beyond 100.00 in all.')
          : 'Could not share the claim.',
      };
    } finally {
      sharing = false;
    }
  }

  // The date typed to defer each claim to, by claim id.
  let deferDates = $state<Record<number, string>>({});
  let deferring = false;

  async function defer(c: Claim): Promise<void> {
    if (deferring) return;
    rowError = null;
    personError = '';
    patronError = '';
    const until = (deferDates[c.id] ?? '').trim();
    if (!/^\d{4}-\d{2}-\d{2}$/.test(until)) {
      rowError = { id: c.id, message: 'Type the date to defer to as yyyy-mm-dd.' };
      return;
    }
    deferring = true;
    try {
      await deferClaim(c.id, until);
      delete deferDates[c.id];
    } catch (e) {
      rowError = {
        id: c.id,
        message: isPeriodClosed(e)
          ? 'The claim is due inside a closed period.'
          : e instanceof HttpError && e.status === 409
          ? `A ${c.status} claim cannot be deferred; only an OPEN one can.`
          : e instanceof HttpError && e.status === 400
          ? 'A claim can only be deferred to a date after today.'
          : 'Could not defer the claim.',
      };
    } finally {
      deferring = false;
    }
  }

  // The new date typed for each claim, by claim id.
  let reviewUsers = $state<Record<number, string>>({});
  let assigning = false;

  async function assign(c: Claim): Promise<void> {
    if (assigning) return;
    rowError = null;
    personError = '';
    patronError = '';
    const user = (reviewUsers[c.id] ?? '').trim();
    if (user === '') {
      rowError = { id: c.id, message: 'Type the user to assign the review to.' };
      return;
    }
    assigning = true;
    try {
      await assignReview(c.id, user);
      delete reviewUsers[c.id];
    } catch (e) {
      rowError = {
        id: c.id,
        message: isNotSteward(e)
          ? 'Only a steward can assign a review.'
          : e instanceof HttpError && e.status === 409
          ? `A ${c.status} claim cannot be assigned for review; only a REVIEW one can.`
          : 'Could not assign the review.',
      };
    } finally {
      assigning = false;
    }
  }

  let redateDates = $state<Record<number, string>>({});
  let redating = false;

  async function redate(c: Claim): Promise<void> {
    if (redating) return;
    rowError = null;
    personError = '';
    patronError = '';
    const date = (redateDates[c.id] ?? '').trim();
    if (!/^\d{4}-\d{2}-\d{2}$/.test(date)) {
      rowError = { id: c.id, message: 'Type the new date as yyyy-mm-dd.' };
      return;
    }
    redating = true;
    try {
      await redateClaim(c.id, date);
      delete redateDates[c.id];
    } catch (e) {
      rowError = {
        id: c.id,
        message: isPeriodClosed(e)
          ? 'The claim is due inside a closed period.'
          : isPersonRetired(e)
          ? 'The new date is after the person\'s retirement.'
          : isNotSteward(e)
          ? 'Only a steward can re-date a claim.'
          : e instanceof HttpError && e.status === 409
          ? `A ${c.status} claim cannot be re-dated; only an OPEN or PENDING one can.`
          : 'Could not re-date the claim.',
      };
    } finally {
      redating = false;
    }
  }

  // The due-by typed for each claim, by claim id.
  let dueByDates = $state<Record<number, string>>({});
  let settingDueBy = false;

  async function setDue(c: Claim): Promise<void> {
    if (settingDueBy) return;
    rowError = null;
    personError = '';
    patronError = '';
    const date = (dueByDates[c.id] ?? '').trim();
    if (!/^\d{4}-\d{2}-\d{2}$/.test(date)) {
      rowError = { id: c.id, message: 'Type the new due-by as yyyy-mm-dd.' };
      return;
    }
    settingDueBy = true;
    try {
      await setClaimDueBy(c.id, date);
      delete dueByDates[c.id];
    } catch (e) {
      rowError = {
        id: c.id,
        message: isPeriodClosed(e)
          ? 'The claim, or its new due-by, is inside a closed period.'
          : isNotSteward(e)
          ? 'Only a steward can set a claim\'s due-by.'
          : e instanceof HttpError && e.status === 409
          ? `A ${c.status} claim's due-by cannot be set; only a DRAFT, OPEN or PENDING one's can.`
          : 'Could not set the claim\'s due-by.',
      };
    } finally {
      settingDueBy = false;
    }
  }

  // The person chosen to move each claim to, by claim id.
  let moveTo = $state<Record<number, string>>({});
  let moving = false;

  async function reassign(c: Claim): Promise<void> {
    if (moving) return;
    rowError = null;
    personError = '';
    patronError = '';
    const to = moveTo[c.id] ?? '';
    if (!to) {
      rowError = { id: c.id, message: 'Choose the person to move the claim to.' };
      return;
    }
    moving = true;
    try {
      await reassignClaim(c.id, Number(to));
      delete moveTo[c.id];
    } catch (e) {
      rowError = {
        id: c.id,
        message: isNotSteward(e)
          ? 'Your role may not move a claim.'
          : isPeriodClosed(e)
          ? 'The claim is due inside a closed period.'
          : isPersonRetired(e)
          ? 'That person is retired before the claim\'s date.'
          : e instanceof HttpError && e.status === 409
          ? `A ${c.status} claim cannot be moved.`
          : 'Could not move the claim.',
      };
    } finally {
      moving = false;
    }
  }

  // The amount typed to split off each claim, by claim id.
  let splitAmounts = $state<Record<number, string>>({});
  let splitting = false;

  async function split(c: Claim): Promise<void> {
    if (splitting) return;
    rowError = null;
    personError = '';
    patronError = '';
    const part = (splitAmounts[c.id] ?? '').trim();
    if (!AMOUNT.test(part) || !/[1-9]/.test(part)) {
      rowError = { id: c.id, message: 'Type an amount above 0.00, with up to two decimals, to split off.' };
      return;
    }
    splitting = true;
    try {
      await splitClaim(c.id, part);
      delete splitAmounts[c.id];
    } catch (e) {
      rowError = {
        id: c.id,
        message: isPeriodClosed(e)
          ? 'The claim is due inside a closed period.'
          : isNotAllowed(e)
          ? 'Your role may not open a claim, so it may not split one.'
          : e instanceof HttpError && e.status === 409
          ? isDeferred(c) ? 'A deferred claim cannot be split.' : `A ${c.status} claim cannot be split; only an OPEN one can.`
          : e instanceof HttpError && e.status === 400
          ? 'The amount to split off must be above 0.00 and below the claim\'s amount.'
          : 'Could not split the claim.',
      };
    } finally {
      splitting = false;
    }
  }

  // The amount typed to part-settle each claim, by claim id.
  let settlePartAmounts = $state<Record<number, string>>({});
  let settlingPart = false;

  async function settlePart(c: Claim): Promise<void> {
    if (settlingPart) return;
    rowError = null;
    personError = '';
    patronError = '';
    const part = (settlePartAmounts[c.id] ?? '').trim();
    if (!AMOUNT.test(part) || !/[1-9]/.test(part)) {
      rowError = { id: c.id, message: 'Type an amount above 0.00, with up to two decimals, to settle.' };
      return;
    }
    settlingPart = true;
    try {
      await settlePartClaim(c.id, part);
      delete settlePartAmounts[c.id];
    } catch (e) {
      rowError = {
        id: c.id,
        message: isPeriodClosed(e)
          ? 'The claim is due inside a closed period.'
          : isNeedsProof(e)
          ? 'The claim is due above the proof threshold; add a proof before part of it is settled.'
          : neededProofKind(e) !== null
          ? `The claim is due above the proof threshold; add a ${neededProofKind(e)} proof before part of it is settled.`
          : isNotAllowed(e)
          ? 'Your role may not open and settle a claim, so it may not part-settle one.'
          : e instanceof HttpError && e.status === 409
          ? isDeferred(c) ? 'A deferred claim cannot be part-settled.' : `A ${c.status} claim cannot be part-settled; only an OPEN one can.`
          : e instanceof HttpError && e.status === 400
          ? 'The amount to settle must be above 0.00 and below the claim\'s amount.'
          : e instanceof HttpError && e.status === 403
          ? 'The user who opened or last edited a claim cannot settle part of it.'
          : 'Could not part-settle the claim.',
      };
    } finally {
      settlingPart = false;
    }
  }

  // The line being typed on each claim, by claim id.
  let lineLabels = $state<Record<number, string>>({});
  let lineQtys = $state<Record<number, string>>({});
  let lineUnits = $state<Record<number, string>>({});
  let addingLine = false;

  /** The claim's add-line button: a line counts as an edit, so it is refused as an edit would be. */
  async function addLine(c: Claim): Promise<void> {
    if (addingLine) return;
    rowError = null;
    personError = '';
    patronError = '';
    const label = (lineLabels[c.id] ?? '').trim();
    const qty = (lineQtys[c.id] ?? '').trim();
    const unit = (lineUnits[c.id] ?? '').trim();
    const refusal = isViewer(session.user)
      ? 'A viewer may change nothing.'
      : c.lockedBy !== null && c.lockedBy !== session.user
      ? `${c.lockedBy} is editing this claim.`
      : c.status !== 'DRAFT'
      ? 'Only a DRAFT claim takes lines.'
      : periodOf(c.dueBy)?.closed
      ? 'The claim is due inside a closed period, so it cannot be edited.'
      : c.corrects
      ? 'A correction takes no lines.'
      : !label
      ? 'A line needs a label.'
      : !/^\d+$/.test(qty) || Number(qty) < 1
      ? 'The quantity must be a whole number, at least 1.'
      : !AMOUNT.test(unit)
      ? 'The unit amount must be a number with up to two decimals.'
      : null;
    if (refusal !== null) {
      rowError = { id: c.id, message: refusal };
      return;
    }
    addingLine = true;
    try {
      await addClaimLine(c.id, label, qty, unit);
      delete lineLabels[c.id];
      delete lineQtys[c.id];
      delete lineUnits[c.id];
    } catch (e) {
      rowError = {
        id: c.id,
        message: isClaimLocked(e)
          ? 'Someone else is editing this claim.'
          : isPeriodClosed(e)
          ? 'The claim is due inside a closed period, so it cannot be edited.'
          : isNotAllowed(e) || (e instanceof HttpError && e.status === 403)
          ? 'Your role may not edit the claim.'
          : e instanceof HttpError && e.status === 409
          ? 'Only a DRAFT claim takes lines.'
          : e instanceof HttpError && e.status === 400
          ? 'Could not add the line: check its label, quantity and unit amount.'
          : 'Could not add the line.',
      };
    } finally {
      addingLine = false;
    }
  }

  /** Whether a typed amount is not what the claim's lines add up to (a claim with lines takes its amount from them). */
  function againstLines(c: Claim, typed: string): boolean {
    return (c.lines ?? []).length > 0 && hundredths(typed) !== hundredths(c.amount);
  }

  // The amount typed in each claim's own amount entry, by claim id.
  let inlineAmounts = $state<Record<number, string>>({});
  let savingInline = false;

  /** The claim's own save button: changes a DRAFT's amount by the claim form's rules, keeping its date,
   *  note and correction; a refusal shows the claim's error. */
  async function saveInline(c: Claim): Promise<void> {
    if (savingInline) return;
    rowError = null;
    personError = '';
    patronError = '';
    const typed = (inlineAmounts[c.id] ?? '').trim();
    const negative = typed.startsWith('-') && /[1-9]/.test(typed);
    const refusal = isViewer(session.user)
      ? 'A viewer may change nothing.'
      : c.lockedBy !== null && c.lockedBy !== session.user
      ? `${c.lockedBy} is editing this claim.`
      : c.status !== 'DRAFT'
      ? 'Only a DRAFT claim can be edited; void it and add a new one.'
      : periodOf(c.dueBy)?.closed
      ? 'The claim is due inside a closed period, so it cannot be edited.'
      : !typed
      ? 'An amount is required.'
      : !SIGNED_AMOUNT.test(typed)
      ? 'The amount must be a number with up to two decimals.'
      : negative && !c.corrects
      ? 'A negative amount is a correction: give the number of the settled claim it corrects.'
      : !negative && c.corrects
      ? 'Only a negative amount corrects a claim.'
      : againstLines(c, typed)
      ? 'The claim\'s amount is the total of its lines.'
      : null;
    if (refusal !== null) {
      rowError = { id: c.id, message: refusal };
      return;
    }
    savingInline = true;
    try {
      await updateClaim(c.id, { amount: typed, date: c.date, note: c.note, corrects: c.corrects ?? '', ref: c.ref ?? '', tags: (c.tags ?? []).join(',') });
      // The save releases the claim's lock, so an editor this user had open on it closes.
      delete inlineAmounts[c.id];
    } catch (e) {
      rowError = {
        id: c.id,
        message: isClaimLocked(e)
          ? 'Someone else is editing this claim.'
          : isClaimLined(e)
          ? 'The claim\'s amount is the total of its lines.'
          : isPersonRetired(e)
          ? 'Could not save the claim: the person is retired before its date.'
          : isPeriodClosed(e)
          ? 'The claim is due inside a closed period, so it cannot be edited.'
          : isNotAllowed(e) || (e instanceof HttpError && e.status === 403)
          ? 'Your role may not edit the claim.'
          : e instanceof HttpError && e.status === 409
          ? 'Only a DRAFT claim can be edited; void it and add a new one.'
          : e instanceof HttpError && e.status === 400
          ? 'Could not save the claim: check the amount.'
          : 'Could not save the claim.',
      };
    } finally {
      savingInline = false;
    }
  }

  // The form follows the editor: filled from the claim when it opens, cleared when it closes.
  $effect(() => {
    const id = editingId;
    untrack(() => {
      if (id === filledFor) return;
      const c = id === null ? undefined : claims.find((x) => x.id === id);
      if (c) fill(c);
      else clearForm();
    });
  });

  function fill(c: Claim): void {
    filledFor = c.id;
    amount = c.amount;
    date = c.date;
    note = c.note;
    corrects = c.corrects ?? '';
    ref = c.ref ?? '';
    tags = (c.tags ?? []).join(', ');
    formError = '';
  }

  function clearForm(): void {
    filledFor = null;
    amount = '';
    date = '';
    note = '';
    corrects = '';
    ref = '';
    tags = '';
    formError = '';
  }

  /** The cancel button: closes the editor, releasing the lock. */
  function cancel(): void {
    const id = editingId;
    reset();
    if (id !== null) unlockClaim(id).catch(() => {});
  }

  function reset(): void {
    if (rowError?.id === editingId) rowError = null;
    filledFor = null;
    amount = '';
    date = '';
    note = '';
    corrects = '';
    ref = '';
    tags = '';
    formError = '';
  }

  /** The edit button: opens the claim's editor, locking it for everyone else; a claim that cannot be
   *  edited, or that another user has open, is refused here and takes no lock. */
  function openEditor(c: Claim): void {
    rowError = null;
    personError = '';
    patronError = '';
    const refusal = isViewer(session.user)
      ? 'A viewer may change nothing.'
      : c.lockedBy !== null && c.lockedBy !== session.user
      ? `${c.lockedBy} is editing this claim.`
      : c.status !== 'DRAFT'
      ? 'Only a DRAFT claim can be edited; void it and add a new one.'
      : periodOf(c.dueBy)?.closed
      ? 'The claim is due inside a closed period, so it cannot be edited.'
      : null;
    if (refusal !== null) {
      rowError = { id: c.id, message: refusal };
      return;
    }
    const previous = editingId;
    if (previous !== null && previous !== c.id) unlockClaim(previous).catch(() => {});
    fill(c);
    const request = lockClaim(c.id).then(
      () => true,
      (e) => {
        rowError = {
          id: c.id,
          message: isClaimLocked(e)
            ? 'Someone else is editing this claim.'
            : isPeriodClosed(e)
            ? 'The claim is dated inside a closed period, so it cannot be edited.'
            : isNotAllowed(e) || (e instanceof HttpError && e.status === 403)
            ? 'Your role may not edit the claim.'
            : e instanceof HttpError && e.status === 409
            ? 'Only a DRAFT claim can be edited; void it and add a new one.'
            : 'Could not open the claim\'s editor.',
        };
        return false;
      },
    );
    locking = request;
    request.then(() => { if (locking === request) locking = null; });
  }

  /** A refusal because the reference is already used on the sheet. */
  function isRefUsed(e: unknown): boolean {
    if (!(e instanceof HttpError) || e.status !== 400) return false;
    const title = (e.body as { title?: unknown } | null)?.title;
    return typeof title === 'string' && title.includes('already used');
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (submitting) return;
    formError = '';
    rowError = null;
    personError = '';
    patronError = '';
    const input = { amount: amount.trim(), date: date.trim(), note: note.trim(), corrects: corrects.trim(), ref: ref.trim(), tags: tags.trim() };
    if (!input.amount) {
      formError = 'An amount is required.';
      return;
    }
    if (!SIGNED_AMOUNT.test(input.amount)) {
      formError = 'The amount must be a number with up to two decimals.';
      return;
    }
    const negative = input.amount.startsWith('-') && /[1-9]/.test(input.amount);
    if (negative && !input.corrects) {
      formError = 'A negative amount is a correction: give the number of the settled claim it corrects.';
      return;
    }
    if (!negative && input.corrects) {
      formError = 'Only a negative amount corrects a claim.';
      return;
    }
    if (input.date && !/^\d{4}-\d{2}-\d{2}$/.test(input.date)) {
      formError = 'Type the date as yyyy-mm-dd.';
      return;
    }
    const lined = editingId === null ? undefined : claimsOf(person.id).find((x) => x.id === editingId);
    if (lined && againstLines(lined, input.amount)) {
      // Nothing about the claim can be saved this way: the editor closes (its lock released), so
      // the form is back to adding, and the refusal shows.
      cancel();
      formError = 'The claim\'s amount is the total of its lines; add a line to change it.';
      return;
    }
    submitting = true;
    try {
      // An editor just opened waits for its lock; a refused one has closed, and its error shows.
      const editing = editingId;
      if (editing !== null && locking !== null && !(await locking)) return;
      if (editing === null) {
        await addClaim(person.id, input);
      } else {
        await updateClaim(editing, input);
      }
      reset();
    } catch (e) {
      const what = editingId === null ? 'add' : 'save';
      if (editingId !== null && e instanceof HttpError && e.status === 409 && !isPersonRetired(e)) {
        // Only a DRAFT can be edited: an open claim is voided and added again instead.
        rowError = { id: editingId, message: isClaimLocked(e)
          ? 'Someone else is editing this claim.'
          : isClaimLined(e)
          ? 'The claim\'s amount is the total of its lines.'
          : 'Only a DRAFT claim can be edited; void it and add a new one.' };
        return;
      }
      formError = claimRefusal(e, what, input);
    } finally {
      submitting = false;
    }
  }

  // The template chosen on this row for the next claim made from one.
  let templateChoice = $state('');

  /** The template button: adds a DRAFT claim with the chosen template's amount and note as they are now. */
  async function addFromTemplate(): Promise<void> {
    if (submitting) return;
    formError = '';
    rowError = null;
    personError = '';
    patronError = '';
    if (!templateChoice) {
      formError = 'Choose a template.';
      return;
    }
    submitting = true;
    try {
      await claimFromTemplate(person.id, templateChoice);
    } catch (e) {
      formError = claimRefusal(e, 'add', { ref: '', corrects: '' });
    } finally {
      submitting = false;
    }
  }

  /** The message a refused add or save of a claim shows on the claim form. */
  function claimRefusal(e: unknown, what: string, input: { ref: string; corrects: string }): string {
    return isPersonRetired(e)
        ? `Could not ${what} the claim: the person is retired before that date.`
        : isPeriodClosed(e)
        ? `Could not ${what} the claim: it is dated inside a closed period.`
        : isRefUsed(e)
        ? `Could not ${what} the claim: the reference ${input.ref} is already used on this sheet.`
        : e instanceof HttpError && e.status === 400 && input.corrects
        ? `Could not ${what} the claim: a correction must name a settled claim of this person.`
        : e instanceof HttpError && e.status === 400
        ? `Could not ${what} the claim: check the amount and date.`
        : `Could not ${what} the claim.`;
  }
  // Downloads the person's statement: the claims their last statement bound, oldest first, each
  // with the figure it was bound to as the claim shows it. The claims are re-read from the store
  // first, so the file carries what the store holds now.
  let exportingStatement = false;
  // Downloads the row as the screen shows it: one cell,value line per figure.
  function exportRow(): void {
    personError = '';
    patronError = '';
    rowError = null;
    const cells: [string, string][] = [
      ['person-name', displayName(person)],
      ['person-grade', gradeOf(person) ?? ''],
      ['person-claimed', fig(claimed)],
      ['person-due-total', fig(dueTotal)],
      ['person-statement-count', String(person.statementCount)],
      ['person-overdue-total', fig(showHundredths(overdue.cents))],
      ['person-hold', person.holds.length > 0 ? 'yes' : 'no'],
      ['person-retired', person.retiredFrom === null ? 'no' : 'yes'],
      ['person-aliases', aliasNames],
      ['person-score', score.toString()],
    ];
    const lines = ['cell,value', ...cells.map((c) => c.map(csvValue).join(','))];
    downloadCsv(lines, `person-${session.sheet}-${person.id}.csv`);
  }

  async function exportStatement(): Promise<void> {
    if (exportingStatement) return;
    exportingStatement = true;
    personError = '';
    patronError = '';
    rowError = null;
    const sheet = session.sheet;
    try {
      await loadClaims(sheet);
    } catch {
      personError = 'Could not read the statement.';
      return;
    } finally {
      exportingStatement = false;
    }
    if (session.sheet !== sheet) return;
    const lines = ['number,date,amount,figure,status'];
    for (const c of [...claimsOf(person.id)].reverse()) {
      if (!c.stated) continue;
      lines.push([c.number ?? '', c.date, c.amount, showDue(c.statedDue === null ? null : hundredths(c.statedDue)), c.status].map(csvValue).join(','));
    }
    downloadCsv(lines, `statement-${sheet}-${person.id}.csv`);
  }
</script>

<li data-testid="person-row-{person.id}" class="person">
  <div class="person-head">
    <input type="checkbox" data-testid="person-select" aria-label="Select {person.name}"
      checked={selectedPeople.has(person.id)}
      onchange={(e) => (e.currentTarget.checked ? selectedPeople.add(person.id) : selectedPeople.delete(person.id))} />
    <span data-testid="person-name">{displayName(person)}</span>
    <button type="button" data-testid="person-move-up" aria-label="Move up" onclick={() => move('up')}>↑</button>
    <button type="button" data-testid="person-move-down" aria-label="Move down" onclick={() => move('down')}>↓</button>
    {#if shows('aliases')}<span>Aliases <span data-testid="person-aliases">{aliasNames}</span></span>{/if}
    <span>Clashing <span data-testid="person-clashing">{person.clashing ? 'yes' : 'no'}</span></span>
    <label>Alias <input data-testid="person-alias-input" bind:value={aliasText}
      oninput={() => (personError = '')} /></label>
    <button type="button" data-testid="person-alias-add" onclick={nameAlias}>Add alias</button>
    <span>Grade <span data-testid="person-grade">{gradeOf(person) ?? ''}</span></span>
    <select data-testid="person-inline-grade" aria-label="Grade" value={inlineGrade || (gradeNow(person) ?? '')}
      onchange={(e) => { inlineGrade = e.currentTarget.value as Grade; personError = ''; }}>
      {#each grades.list as g (g)}<option value={g}>{g}{isGradeRetired(g) ? ' (retired)' : ''}</option>{/each}
    </select>
    <button type="button" data-testid="person-inline-grade-save" onclick={saveInlineGrade}>Save grade</button>
    {#if shows('terms')}<span>Terms <span data-testid="person-terms">{person.terms ?? ''}</span></span>{/if}
    {#if shows('contact')}<span>Contact <span data-testid="person-contact">{person.contact ?? ''}</span></span>{/if}
    <span>Tags <span data-testid="person-tags">{(person.tags ?? []).join(', ')}</span></span>
    <span>From sheet <span data-testid="person-origin">{person.transferredFrom ?? ''}</span></span>
    {#if shows('claimed')}<span>Claimed <span data-testid="person-claimed">{fig(claimed)}</span></span>{/if}
    <span>Open claims <span data-testid="person-claims-OPEN-count">{openCount}</span></span>
    <span>Settled claims <span data-testid="person-claims-SETTLED-count">{settledCount}</span></span>
    {#if shows('due-total')}<span>Due <span data-testid="person-due-total">{fig(dueTotal)}</span></span>{/if}
    <span>Snapshots
      {#each person.snapshots ?? [] as line, i (i)}
        <span data-testid="person-snapshot-line">{line}</span>
      {/each}
    </span>
    <span>Statements
      {#each person.statements ?? [] as line, i (i)}
        <span data-testid="person-statement-line-line">{line}</span>
      {/each}
    </span>
    <span>Settled <span data-testid="person-settled-total">{fig(showHundredths(settledOpen.settled))}</span></span>
    <span>Score <span data-testid="person-score">{score.toString()}</span></span>
    <span>Band <span data-testid="person-band">{band}</span></span>
    <span>Open <span data-testid="person-open-total">{fig(showHundredths(settledOpen.open))}</span></span>
    {#each periods.list as period (period.id)}
      <span>{period.name} <span data-testid="person-period-{period.name}-due-total">{fig(showHundredths(personPeriodDueCents(period, person)))}</span>
        carried <span data-testid="person-period-{period.name}-carried">{fig(showHundredths(personPeriodCarriedCents(period, person)))}</span></span>
    {/each}
    {#if shows('excess')}<span>Excess <span data-testid="person-excess">{fig(excess)}</span></span>{/if}
    <span>Cut total <span data-testid="person-cut-total">{fig(showHundredths(personCutCents(person.id)))}</span></span>
    {#if shows('overdue-count')}<span>Overdue <span data-testid="person-overdue-count">{overdue.count}</span></span>{/if}
    {#if shows('overdue-total')}<span>Overdue totalling <span data-testid="person-overdue-total">{fig(showHundredths(overdue.cents))}</span></span>{/if}
    <span>Aged 0–30 <span data-testid="person-aged-0-30">{fig(showHundredths(aged.upTo30))}</span>,
      31–60 <span data-testid="person-aged-31-60">{fig(showHundredths(aged.upTo60))}</span>,
      61+ <span data-testid="person-aged-61">{fig(showHundredths(aged.over60))}</span></span>
    {#if shows('statement-count')}<span>Statements <span data-testid="person-statement-count">{person.statementCount}</span></span>{/if}
    {#if shows('stated-total')}<span>Last stated <span data-testid="person-stated-total">{fig(person.statementCount === 0 ? '' : (person.statedTotal ?? NA))}</span></span>{/if}
    {#if shows('statement-date')}<span>Stated on <span data-testid="person-statement-date">{person.statementDate ?? ''}</span></span>{/if}
    {#if shows('retired')}<span>Retired <span data-testid="person-retired">{person.retiredFrom === null ? 'no' : 'yes'}</span></span>{/if}
    <span>Retired from <span data-testid="person-retired-from">{person.retiredFrom ?? ''}</span></span>
    <ul class="timeline">
      {#each timeline as line, i (i)}
        <li data-testid="person-timeline-line">{line}</li>
      {/each}
    </ul>
    <ul class="retirements">
      {#each person.retirements ?? [] as r, i (i)}
        <li data-testid="person-retirement-line">{r.from} to {r.to}</li>
      {/each}
    </ul>
    <span>Active <span data-testid="person-active">{isActive(person, claims) ? 'yes' : 'no'}</span></span>
    <span>Watched <span data-testid="person-watched">{person.watched ? 'yes' : 'no'}</span></span>
    <button type="button" data-testid="person-watch" onclick={watch}>{person.watched ? 'Unwatch' : 'Watch'}</button>
    {#if shows('hold')}<span>Held <span data-testid="person-hold">{person.holds.length > 0 ? 'yes' : 'no'}</span></span>{/if}
    <ul class="holds">
      {#each person.holds as h, i (i)}
        <li data-testid="person-hold-line">from {h.from}{h.to === null ? ' on' : ` to ${h.to}`}</li>
      {/each}
    </ul>
    <label>Hold from <input data-testid="person-hold-from" placeholder="today" bind:value={holdFrom}
      oninput={() => (personError = '')} /></label>
    <label>to <input data-testid="person-hold-to" placeholder="no end" bind:value={holdTo}
      oninput={() => (personError = '')} /></label>
    <button type="button" data-testid="person-hold-toggle" onclick={addHold}>Hold</button>
    <label>Retire from <input data-testid="person-retire-date" placeholder="yyyy-mm-dd" bind:value={retireDate}
      oninput={() => (personError = '')} /></label>
    <button type="button" data-testid="person-retire" onclick={retire}>Retire</button>
    <button type="button" data-testid="person-unretire" onclick={unretire}>Unretire</button>
    <span class="flag">Flag <span data-testid="person-flag-shown">{person.flag ?? ''}</span></span>
    <label>Flag reason <input data-testid="person-flag-reason" bind:value={flagReason}
      oninput={() => (personError = '')} /></label>
    <label>until <input data-testid="person-flag-until" placeholder="today" bind:value={flagUntil}
      oninput={() => (personError = '')} /></label>
    <button type="button" data-testid="person-flag" onclick={flag}>Flag</button>
    <span class="approver">Approver <span data-testid="person-approver">{person.approver ?? ''}</span></span>
    <label>Approver <input data-testid="person-approver-input" placeholder="user name" bind:value={approverInput}
      oninput={() => (personError = '')} /></label>
    <button type="button" data-testid="person-approver-save" onclick={saveApprover}>Set approver</button>
    <button type="button" data-testid="person-edit-{person.id}" onclick={() => onEdit(person)}>Edit</button>
    <label>Statement as of <input data-testid="person-statement-asof" placeholder="yyyy-mm-dd" bind:value={statementAsOf}
      oninput={() => (personError = '')} /></label>
    <button type="button" data-testid="person-statement" onclick={statement}>Statement</button>
    <button type="button" data-testid="person-unstate" onclick={unstate}>Cancel statement</button>
    <button type="button" data-testid="person-export-statement" onclick={exportStatement}>Export statement</button>
    <button type="button" data-testid="person-export" onclick={exportRow}>Export row</button>
    {#if shows('patrons')}<span>Patrons <span data-testid="person-patrons">{patronNames}</span></span>{/if}
    {#if shows('backing')}<span>Backing <span data-testid="person-backing">{fig(backing)}</span></span>{/if}
    <select data-testid="person-patron-select" bind:value={patronChoice} onchange={() => (patronError = '')}>
      <option value="">Choose a patron…</option>
      {#each candidates as p (p.id)}<option value={String(p.id)}>{p.name}</option>{/each}
    </select>
    <button type="button" data-testid="person-patron-add" onclick={namePatron}>Add patron</button>
    {#if patronError}<p data-testid="person-patron-error" role="alert">{patronError}</p>{/if}
    <select data-testid="person-merge-into" bind:value={mergeChoice} onchange={() => (personError = '')}>
      <option value="">Merge into…</option>
      {#each people.list as p (p.id)}<option value={String(p.id)}>{p.name}</option>{/each}
    </select>
    <button type="button" data-testid="person-merge" onclick={merge}>Merge</button>
    <button type="button" data-testid="person-merge-undo" onclick={mergeUndo}>Undo merge</button>
    <input data-testid="person-transfer-to" placeholder="Sheet id" bind:value={transferTo} oninput={() => (personError = '')} />
    <button type="button" data-testid="person-transfer" onclick={transfer}>Transfer</button>
    <button type="button" data-testid="person-transfer-undo" onclick={transferUndo}>Undo transfer</button>
    {#if personError}<p data-testid="person-error" role="alert">{personError}</p>{/if}
  </div>

  <form data-testid="claim-form" onsubmit={submit} oninput={() => (formError = '')}>
    <label>Amount <input data-testid="claim-form-amount" inputmode="decimal" bind:value={amount} /></label>
    <label>Date <input data-testid="claim-form-date" placeholder="yyyy-mm-dd" bind:value={date} /></label>
    <label>Note <input data-testid="claim-form-note" bind:value={note} /></label>
    <label>Corrects no. <input data-testid="claim-form-corrects" bind:value={corrects} /></label>
    <label>Reference <input data-testid="claim-form-ref" bind:value={ref} /></label>
    <label>Tags <input data-testid="claim-form-tags" placeholder="comma separated" bind:value={tags} /></label>
    <button type="submit" data-testid="claim-form-submit">{editingId === null ? 'Add claim' : 'Save claim'}</button>
    {#if formError}<p data-testid="claim-form-error" role="alert">{formError}</p>{/if}
  </form>
  <div class="claim-template">
    <select data-testid="claim-template-select" aria-label="Claim template" bind:value={templateChoice}
      onchange={() => (formError = '')}>
      <option value="">Choose a template…</option>
      {#each templates.list as t (t.name)}<option value={t.name}>{t.name}</option>{/each}
    </select>
    <button type="button" data-testid="claim-template-add" onclick={addFromTemplate}>Add from template</button>
  </div>

  <table data-testid="claims-list">
    <thead><tr><th></th><th>No.</th><th>Amount</th><th>Date</th><th>Policy</th><th>Note</th><th>Due</th><th>Due by</th><th>Overdue</th><th>Status</th><th>Reviewer</th><th>Review late</th><th>Pending late</th><th>Batch</th><th>Corrects</th><th>Reference</th><th>Tags</th><th>Shares</th><th>Opened by</th><th>Stated</th><th>Deferred</th><th>Proofs</th><th>Split from</th><th>Period</th><th>Late entry</th><th>Waived</th><th>Held</th><th>Reminded</th><th>Timeline</th><th>Log</th><th>Comments</th><th>Lines</th><th></th></tr></thead>
    <tbody>
      {#each claims as c (c.id)}
        <tr data-testid="claim-row-{c.id}" class:editing={editingId === c.id}>
          <td><input type="checkbox" data-testid="claim-select" aria-label="Select claim"
            checked={selectedClaims.has(c.id)}
            onchange={(e) => (e.currentTarget.checked ? selectedClaims.add(c.id) : selectedClaims.delete(c.id))} /></td>
          <td data-testid="claim-number">{c.number ?? ''}</td>
          <td data-testid="claim-amount">{fig(c.amount)}</td>
          <td data-testid="claim-date">{c.date}</td>
          <td data-testid="claim-policy">{policyVersionOn(c.date)}</td>
          <td data-testid="claim-note">{c.note}</td>
          <td data-testid="claim-due">{fig(showDue(claimDueCents(c, person)))}</td>
          <td data-testid="claim-due-by">{dueBy(c)}</td>
          <td data-testid="claim-overdue">{isOverdue(c, person) ? 'yes' : 'no'}</td>
          <td data-testid="claim-status">{c.status}</td>
          <td data-testid="claim-review-assigned">{c.reviewAssignee ?? ''}</td>
          <td data-testid="claim-review-late">{isReviewLate(c) ? 'yes' : 'no'}</td>
          <td data-testid="claim-pending-late">{isPendingLate(c) ? 'yes' : 'no'}</td>
          <td data-testid="claim-batch">{c.batch ?? ''}</td>
          <td data-testid="claim-corrects">{c.corrects ?? ''}</td>
          <td data-testid="claim-ref">{c.ref ?? ''}</td>
          <td data-testid="claim-tags">{(c.tags ?? []).join(', ')}</td>
          <td><span data-testid="claim-shares">{sharesText(c)}</span>
            <select data-testid="claim-share-select" aria-label="Share with"
              value={shareWith[c.id] ?? ''}
              onchange={(e) => { shareWith[c.id] = e.currentTarget.value; if (rowError?.id === c.id) rowError = null; }}>
              <option value="">Share with…</option>
              {#each people.list as p (p.id)}<option value={String(p.id)}>{p.name}</option>{/each}
            </select>
            <input data-testid="claim-share-pct" aria-label="Share percent" placeholder="Share %" inputmode="decimal"
              value={sharePcts[c.id] ?? ''}
              oninput={(e) => { sharePcts[c.id] = e.currentTarget.value; if (rowError?.id === c.id) rowError = null; }} />
            <button type="button" data-testid="claim-share-add" onclick={() => share(c)}>Share</button></td>
          <td data-testid="claim-opened-by">{c.openedBy ?? ''}</td>
          <td data-testid="claim-stated">{c.stated ? 'yes' : 'no'}</td>
          <td><span data-testid="claim-deferred">{!c.stated && c.deferredUntil !== null && c.deferredUntil > figureDay() ? 'yes' : 'no'}</span>
            <span data-testid="claim-deferred-until">{c.deferredUntil ?? ''}</span></td>
          <td><span data-testid="claim-proofs">{c.proofs}</span>
            {#each PROOF_KINDS as k (k)}
              <span>{k}: <span data-testid="claim-proofs-{k}">{c.proofsByKind?.[k] ?? 0}</span></span>
            {/each}
            <select data-testid="claim-proof-kind" bind:value={() => proofKinds[c.id] ?? '', (v) => (proofKinds[c.id] = v)}
              onchange={() => { if (rowError?.id === c.id) rowError = null; }}>
              <option value="">kind</option>
              {#each PROOF_KINDS as k (k)}<option value={k}>{k}</option>{/each}
            </select>
            <button type="button" data-testid="claim-proof" onclick={() => proof(c)}>Add proof</button></td>
          <td data-testid="claim-split-from">{c.splitFrom ?? ''}</td>
          <td data-testid="claim-period">{periodOf(c.dueBy)?.name ?? ''}</td>
          <td data-testid="claim-late-entry">{c.lateEntry ? 'yes' : 'no'}</td>
          <td><span data-testid="claim-waived">{c.waived ? 'yes' : 'no'}</span>
            <button type="button" data-testid="claim-waive" onclick={() => waive(c)}>Waive</button></td>
          <td><span data-testid="claim-held">{c.held ? 'yes' : 'no'}</span>
            <button type="button" data-testid="claim-hold" onclick={() => toggleHold(c)}>{c.held ? 'Release' : 'Hold'}</button></td>
          <td><span data-testid="claim-reminded">{c.reminded ?? ''}</span>
            <button type="button" data-testid="claim-remind" onclick={() => remind(c)}>Remind</button></td>
          <td>
            <button type="button" data-testid="claim-timeline" onclick={() => showTimeline(c)}>Timeline</button>
            {#if timelineError?.id === c.id}<p data-testid="claim-timeline-error" role="alert">{timelineError.message}</p>{/if}
            <ol class="claim-timeline">
              {#each timelines[c.id] ?? [] as line, i (i)}<li data-testid="claim-timeline-line">{line}</li>{/each}
            </ol>
          </td>
          <td>
            <ol class="claim-log">
              {#each c.log as line, i (i)}<li data-testid="claim-log-line">{line}</li>{/each}
            </ol>
          </td>
          <td>
            <ol class="claim-comments">
              {#each c.comments ?? [] as line, i (i)}<li data-testid="claim-comments-line">{line}</li>{/each}
            </ol>
            <input data-testid="claim-comment-text" aria-label="Comment" placeholder="Comment"
              value={commentTexts[c.id] ?? ''}
              oninput={(e) => { commentTexts[c.id] = e.currentTarget.value; if (rowError?.id === c.id) rowError = null; }} />
            <button type="button" data-testid="claim-comment-add" onclick={() => comment(c)}>Comment</button>
          </td>
          <td>
            <ol class="claim-lines">
              {#each c.lines ?? [] as line, i (i)}<li data-testid="claim-lines-line">{line}</li>{/each}
            </ol>
            <input data-testid="claim-line-label" aria-label="Line label" placeholder="Label"
              value={lineLabels[c.id] ?? ''}
              oninput={(e) => { lineLabels[c.id] = e.currentTarget.value; if (rowError?.id === c.id) rowError = null; }} />
            <input data-testid="claim-line-qty" aria-label="Line quantity" placeholder="Qty" inputmode="numeric"
              value={lineQtys[c.id] ?? ''}
              oninput={(e) => { lineQtys[c.id] = e.currentTarget.value; if (rowError?.id === c.id) rowError = null; }} />
            <input data-testid="claim-line-unit" aria-label="Line unit amount" placeholder="Unit" inputmode="decimal"
              value={lineUnits[c.id] ?? ''}
              oninput={(e) => { lineUnits[c.id] = e.currentTarget.value; if (rowError?.id === c.id) rowError = null; }} />
            <button type="button" data-testid="claim-line-add" onclick={() => addLine(c)}>Add line</button>
          </td>
          <td>
            <input data-testid="claim-reject-reason" aria-label="Reason to reject" placeholder="Reject reason"
              value={rejectReasons[c.id] ?? ''}
              oninput={(e) => { rejectReasons[c.id] = e.currentTarget.value; if (rowError?.id === c.id) rowError = null; }} />
            {#if voidReasons.list.length > 0}
              <select data-testid="claim-void-reason" aria-label="Reason to void"
                value={voidChoices[c.id] ?? ''}
                onchange={(e) => { voidChoices[c.id] = e.currentTarget.value; if (rowError?.id === c.id) rowError = null; }}>
                <option value="">Void reason…</option>
                {#each voidReasons.list as r (r.reason)}<option value={r.reason}>{r.reason}</option>{/each}
              </select>
            {/if}
            <input data-testid="claim-settle-date" aria-label="Settle as of" placeholder="Settle as of yyyy-mm-dd"
              value={settleDates[c.id] ?? ''}
              oninput={(e) => { settleDates[c.id] = e.currentTarget.value; if (rowError?.id === c.id) rowError = null; }} />
            {#each ACTIONS as a (a.action)}
              <button type="button" data-testid="claim-{a.action}" onclick={() => act(c, a.action)}>{a.label}</button>
            {/each}
            <input data-testid="claim-defer-date" aria-label="Defer until" placeholder="Defer until yyyy-mm-dd"
              value={deferDates[c.id] ?? ''}
              oninput={(e) => { deferDates[c.id] = e.currentTarget.value; if (rowError?.id === c.id) rowError = null; }} />
            <button type="button" data-testid="claim-defer" onclick={() => defer(c)}>Defer</button>
            <input data-testid="claim-review-user" aria-label="Assign review to" placeholder="Assign review to"
              value={reviewUsers[c.id] ?? ''}
              oninput={(e) => { reviewUsers[c.id] = e.currentTarget.value; if (rowError?.id === c.id) rowError = null; }} />
            <button type="button" data-testid="claim-review-assign" onclick={() => assign(c)}>Assign review</button>
            <input data-testid="claim-date-new" aria-label="New date" placeholder="New date yyyy-mm-dd"
              value={redateDates[c.id] ?? ''}
              oninput={(e) => { redateDates[c.id] = e.currentTarget.value; if (rowError?.id === c.id) rowError = null; }} />
            <button type="button" data-testid="claim-redate" onclick={() => redate(c)}>Re-date</button>
            <input data-testid="claim-due-by-new" aria-label="New due-by" placeholder="Due by yyyy-mm-dd"
              value={dueByDates[c.id] ?? ''}
              oninput={(e) => { dueByDates[c.id] = e.currentTarget.value; if (rowError?.id === c.id) rowError = null; }} />
            <button type="button" data-testid="claim-set-due-by" onclick={() => setDue(c)}>Set due-by</button>
            <input data-testid="claim-split-amount" aria-label="Amount to split off" placeholder="Split off"
              inputmode="decimal" value={splitAmounts[c.id] ?? ''}
              oninput={(e) => { splitAmounts[c.id] = e.currentTarget.value; if (rowError?.id === c.id) rowError = null; }} />
            <button type="button" data-testid="claim-split" onclick={() => split(c)}>Split</button>
            <input data-testid="claim-settle-part-amount" aria-label="Amount to settle" placeholder="Settle part"
              inputmode="decimal" value={settlePartAmounts[c.id] ?? ''}
              oninput={(e) => { settlePartAmounts[c.id] = e.currentTarget.value; if (rowError?.id === c.id) rowError = null; }} />
            <button type="button" data-testid="claim-settle-part" onclick={() => settlePart(c)}>Settle part</button>
            <select data-testid="claim-reassign-to" aria-label="Move to"
              value={moveTo[c.id] ?? ''}
              onchange={(e) => { moveTo[c.id] = e.currentTarget.value; if (rowError?.id === c.id) rowError = null; }}>
              <option value="">Move to…</option>
              {#each candidates as p (p.id)}<option value={String(p.id)}>{p.name}</option>{/each}
            </select>
            <button type="button" data-testid="claim-reassign" onclick={() => reassign(c)}>Move</button>
            <input data-testid="claim-inline-amount" aria-label="New amount" placeholder="Amount"
              inputmode="decimal" value={inlineAmounts[c.id] ?? ''}
              oninput={(e) => { inlineAmounts[c.id] = e.currentTarget.value; if (rowError?.id === c.id) rowError = null; }} />
            <button type="button" data-testid="claim-inline-save" onclick={() => saveInline(c)}>Save amount</button>
            {#if editingId === c.id}
              <button type="button" data-testid="claim-cancel" onclick={cancel}>Cancel</button>
            {:else}
              <button type="button" data-testid="claim-edit" onclick={() => openEditor(c)}>Edit</button>
            {/if}
            {#if rowError?.id === c.id}<p data-testid="claim-error" role="alert">{rowError.message}</p>{/if}
          </td>
        </tr>
      {/each}
    </tbody>
  </table>
  <PersonPlans personId={person.id} />
</li>

<style>
  .person { margin-bottom: 1rem; }
  .person-head { display: flex; gap: 1rem; align-items: baseline; }
  .editing { background: #fff6d5; }
  .claim-log, .claim-comments, .claim-lines { margin: 0; padding-left: 1.2rem; font-size: 0.85em; white-space: nowrap; }
</style>
