<script lang="ts">
  import { fig } from '../locale.svelte';
  import { shows } from '../columns.svelte';
  import { session } from '../session.svelte';
  import { SIGNED_AMOUNT, active, agedCents, backingCents, claimedCents, deferred, dueBy, dueCents, excessCents, gradeOn, shownName, overdue, overdueCents, overdueClaims, personCutCents, openTotalCents, settledTotalCents, sharesShown, money, moneyOrNa, people, periodOf, patronsOf, personPeriodDueCents, personPeriodCarriedCents, personDueCents, personBand, personScore, personStatusCount, planNextDates, policyVersionOn, retired, reviewLate, pendingLate, selection, showTags, useTags, type Claim, type Share, type Person, type Plan, type Pool, type Crew } from '../people.svelte';
  import { HttpError, getJson, postJson } from '../api/http';
  import { untrack } from 'svelte';

  let { person, onEdit, onSaved }: {
    person: Person;
    onEdit: (p: Person) => void;
    /** Puts the person as the store returned them into the list. */
    onSaved: (p: Person) => void;
  } = $props();

  let amount = $state('');
  let date = $state('');
  let note = $state('');
  let corrects = $state('');
  let ref = $state('');
  let tags = $state('');
  let editingId = $state<number | null>(null);
  let formError = $state('');
  let saving = $state(false);
  /** The error of the last status change refused, by claim id. */
  let claimErrors = $state<Record<number, string>>({});
  let changing = $state<number | null>(null);
  /** The template chosen in this row's template select; '' for none. */
  let templateName = $state('');

  /** Adds this person to the bulk selection, or takes them out. */
  function togglePersonSelected(on: boolean): void {
    if (on && !selection.people.includes(person.id)) selection.people.push(person.id);
    else if (!on) selection.people = selection.people.filter((x) => x !== person.id);
  }

  /** Adds a claim to the bulk selection, or takes it out. */
  function toggleSelected(id: number, on: boolean): void {
    if (on && !selection.claims.includes(id)) selection.claims.push(id);
    else if (!on) selection.claims = selection.claims.filter((x) => x !== id);
  }

  type StatusAction = 'open' | 'settle' | 'approve' | 'reject' | 'review' | 'void' | 'delete' | 'restore';
  const DONE: Record<StatusAction, string> = {
    open: 'opened', settle: 'settled', approve: 'approved', reject: 'rejected', review: 'reviewed', void: 'voided',
    delete: 'deleted', restore: 'restored',
  };
  /** The reason typed for rejecting a pending claim, by claim id. */
  let rejectReasons = $state<Record<number, string>>({});
  /** The date typed to settle each claim as of (blank: the sheet's today), by claim id. */
  let settleDates = $state<Record<number, string>>({});
  /** The void reason chosen from the sheet's list, by claim id. */
  let voidReasons = $state<Record<number, string>>({});

  /** Whether a refusal is the four-eyes rule for the claim's last editor (the server's message says so). */
  function lastEditedByMe(e: HttpError): boolean {
    const title = (e.body as { title?: unknown } | undefined)?.title;
    return typeof title === 'string' && title.includes('last edited');
  }

  async function changeStatus(c: Claim, action: StatusAction): Promise<void> {
    if (changing !== null) return; // a second press before the first has answered
    patronError = '';
    personError = '';
    delete claimErrors[c.id];
    const reason = (rejectReasons[c.id] ?? '').trim();
    if (action === 'reject' && reason === '') {
      claimErrors[c.id] = 'Type a reason for rejecting this claim.';
      return;
    }
    const voidReason = voidReasons[c.id] ?? '';
    if (action === 'void' && people.voidReasons.length > 0 && voidReason === '') {
      claimErrors[c.id] = 'Choose a reason for voiding this claim.';
      return;
    }
    const settleOn = action === 'settle' ? (settleDates[c.id] ?? '').trim() : '';
    changing = c.id;
    try {
      const saved = await postJson<Claim>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/claims/${c.id}/${action}`,
        action === 'reject' ? { reason } : action === 'void' && voidReason !== '' ? { reason: voidReason }
          : action === 'settle' && settleOn !== '' ? { on: settleOn } : {});
      const list = people.list.find((p) => p.id === person.id)?.claims;
      const i = list?.findIndex((x) => x.id === c.id) ?? -1;
      if (list && i >= 0) list[i] = saved;
      if (action === 'reject') delete rejectReasons[c.id];
      if (action === 'settle') delete settleDates[c.id];
      if (action === 'void' && voidReason !== '') {
        const r = people.voidReasons.find((x) => x.reason === voidReason);
        if (r) r.count += 1;
        delete voidReasons[c.id];
      }
    } catch (e) {
      claimErrors[c.id] = e instanceof HttpError && e.status === 403
        ? c.openedBy === session.user && (action === 'settle' || action === 'approve')
          ? `You opened this claim, so someone else must ${action === 'approve' ? 'approve' : 'settle'} it.`
          : (action === 'settle' || action === 'approve') && lastEditedByMe(e)
          ? `You last edited this claim, so someone else must ${action === 'approve' ? 'approve' : 'settle'} it.`
          : action === 'review'
          ? 'Only a steward can review a claim.'
          : action === 'approve' || action === 'reject'
          ? 'Only a steward can approve or reject a pending claim.'
          : `Your role may not ${action} a claim on this sheet.`
        : e instanceof HttpError && e.status === 400 && action === 'settle'
        ? 'Type the date to settle as of as yyyy-MM-dd.'
        : e instanceof HttpError && e.status === 409 && action === 'settle' && settleOn !== '' && c.status === 'OPEN'
        ? `This claim cannot be settled as of ${settleOn} (the date must be on or before today, the claim must have existed then, and the claim must be settleable now).`
        : e instanceof HttpError && e.status === 400 && action === 'void'
        ? 'Choose a reason for voiding this claim from the sheet\'s list.'
        : e instanceof HttpError && e.status === 400
        ? 'Type a reason for rejecting this claim.'
        : e instanceof HttpError && action === 'void' && c.status === 'SETTLED'
        ? 'Only a steward can void a settled claim, within 7 days of its settlement and outside a closed period.'
        : e instanceof HttpError && e.status === 409 && action === 'delete'
        ? `Only a DRAFT claim outside a closed period can be deleted (it is ${c.status}).`
        : e instanceof HttpError && e.status === 409 && action === 'restore'
        ? `Only a DELETED claim can be restored, on the day it was deleted (it is ${c.status}).`
        : e instanceof HttpError && e.status === 409 && (action === 'settle' || action === 'approve') && lacksProof(c)
        ? `This claim cannot be ${DONE[action]} now (it is ${c.status}, its period is closed, its due is above the proof threshold without a proof${people.settings.proofKinds ? ` of each kind (${people.settings.proofKinds})` : ''}, or it was changed by someone else).`
        : e instanceof HttpError && e.status === 409 && action === 'open' && c.note.trim() === ''
        ? `This claim cannot be ${DONE[action]} now (it is ${c.status}, its period is closed, its due is above the note threshold with no note, its person already has as many open claims as its period's cap, or it was changed by someone else).`
        : e instanceof HttpError && e.status === 409 && action === 'open'
        ? `This claim cannot be ${DONE[action]} now (it is ${c.status}, its period is closed, its person already has as many open claims as its period's cap, or it was changed by someone else).`
        : e instanceof HttpError && e.status === 409
        ? `This claim cannot be ${DONE[action]} now (it is ${c.status}, its period is closed, or it was changed by someone else).`
        : 'The status could not be changed.';
    } finally {
      changing = null;
    }
  }

  /** The date typed to defer each claim until, by claim id. */
  let deferDates = $state<Record<number, string>>({});

  /** Defers an open claim until the date typed for it. */
  async function defer(c: Claim): Promise<void> {
    if (changing !== null) return; // a second press before the first has answered
    patronError = '';
    personError = '';
    delete claimErrors[c.id];
    const until = (deferDates[c.id] ?? '').trim();
    if (until === '') {
      claimErrors[c.id] = 'Type the date to defer this claim until.';
      return;
    }
    changing = c.id;
    try {
      const saved = await postJson<Claim>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/claims/${c.id}/defer`, { until });
      const list = people.list.find((p) => p.id === person.id)?.claims;
      const i = list?.findIndex((x) => x.id === c.id) ?? -1;
      if (list && i >= 0) list[i] = saved;
      delete deferDates[c.id];
    } catch (e) {
      claimErrors[c.id] = e instanceof HttpError && e.status === 400
        ? 'Type the date as yyyy-MM-dd.'
        : e instanceof HttpError && e.status === 409
        ? `This claim cannot be deferred to that date (it must be OPEN, outside a closed period, and the date after today).`
        : 'The claim could not be deferred.';
    } finally {
      changing = null;
    }
  }

  /** Reminds an OPEN or PENDING claim, once per sheet-today. */
  async function remind(c: Claim): Promise<void> {
    if (changing !== null) return; // a second press before the first has answered
    patronError = '';
    personError = '';
    delete claimErrors[c.id];
    changing = c.id;
    try {
      const saved = await postJson<Claim>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/claims/${c.id}/remind`, {});
      const list = people.list.find((p) => p.id === person.id)?.claims;
      const i = list?.findIndex((x) => x.id === c.id) ?? -1;
      if (list && i >= 0) list[i] = saved;
    } catch (e) {
      claimErrors[c.id] = e instanceof HttpError && e.status === 403
        ? 'Your role may not remind a claim on this sheet.'
        : e instanceof HttpError && e.status === 409
        ? 'This claim cannot be reminded now (it must be OPEN or PENDING, and not already reminded today).'
        : 'The claim could not be reminded.';
    } finally {
      changing = null;
    }
  }

  /** Waives an OPEN or PENDING claim's late charge (a steward only, once). */
  async function waive(c: Claim): Promise<void> {
    if (changing !== null) return; // a second press before the first has answered
    patronError = '';
    personError = '';
    delete claimErrors[c.id];
    changing = c.id;
    try {
      const saved = await postJson<Claim>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/claims/${c.id}/waive`, {});
      const list = people.list.find((p) => p.id === person.id)?.claims;
      const i = list?.findIndex((x) => x.id === c.id) ?? -1;
      if (list && i >= 0) list[i] = saved;
    } catch (e) {
      claimErrors[c.id] = e instanceof HttpError && e.status === 403
        ? 'Only a steward may waive a late charge.'
        : e instanceof HttpError && e.status === 409
        ? 'This claim\'s late charge cannot be waived (it must be OPEN or PENDING, and not already waived).'
        : 'The late charge could not be waived.';
    } finally {
      changing = null;
    }
  }

  /** Holds an OPEN or PENDING claim, or releases a held one. */
  // The user typed to assign each claim's review to, by claim id.
  let reviewUsers = $state<Record<number, string>>({});

  async function assignReview(c: Claim): Promise<void> {
    if (changing !== null) return; // a second press before the first has answered
    patronError = '';
    personError = '';
    delete claimErrors[c.id];
    const user = (reviewUsers[c.id] ?? '').trim();
    if (user === '') {
      claimErrors[c.id] = 'Type the user to assign this review to.';
      return;
    }
    changing = c.id;
    try {
      const saved = await postJson<Claim>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/claims/${c.id}/assign-review`, { user });
      const list = people.list.find((p) => p.id === person.id)?.claims;
      const i = list?.findIndex((x) => x.id === c.id) ?? -1;
      if (list && i >= 0) list[i] = saved;
      delete reviewUsers[c.id];
    } catch (e) {
      claimErrors[c.id] = e instanceof HttpError && e.status === 403
        ? 'Only a steward can assign a review.'
        : e instanceof HttpError && e.status === 409
        ? 'Only a REVIEW claim can be assigned for review.'
        : 'The review could not be assigned.';
    } finally {
      changing = null;
    }
  }

  async function toggleHold(c: Claim): Promise<void> {
    if (changing !== null) return; // a second press before the first has answered
    patronError = '';
    personError = '';
    delete claimErrors[c.id];
    changing = c.id;
    try {
      const saved = await postJson<Claim>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/claims/${c.id}/hold`, {});
      const list = people.list.find((p) => p.id === person.id)?.claims;
      const i = list?.findIndex((x) => x.id === c.id) ?? -1;
      if (list && i >= 0) list[i] = saved;
    } catch (e) {
      claimErrors[c.id] = e instanceof HttpError && e.status === 403
        ? 'Your role may not hold a claim on this sheet.'
        : e instanceof HttpError && e.status === 409
        ? 'Only an OPEN or PENDING claim can be held or released.'
        : 'The claim could not be held or released.';
    } finally {
      changing = null;
    }
  }

  /** The comment typed for each claim, by claim id. */
  let commentTexts = $state<Record<number, string>>({});

  /** Adds the comment typed for a claim; an empty one is refused. */
  async function addComment(c: Claim): Promise<void> {
    if (changing !== null) return; // a second press before the first has answered
    patronError = '';
    personError = '';
    delete claimErrors[c.id];
    const text = (commentTexts[c.id] ?? '').trim();
    if (text === '') {
      claimErrors[c.id] = 'Type a comment for this claim.';
      return;
    }
    changing = c.id;
    try {
      people.comments[c.id] = await postJson<string[]>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/claims/${c.id}/comments`, { text });
      delete commentTexts[c.id];
    } catch (e) {
      claimErrors[c.id] = e instanceof HttpError && e.status === 403
        ? 'Your role may not comment on a claim on this sheet now.'
        : e instanceof HttpError && e.status === 400
        ? 'Type a comment for this claim.'
        : 'The comment could not be added.';
    } finally {
      changing = null;
    }
  }

  /** The line typed for each claim (label, quantity, unit amount), by claim id. */
  let lineInputs = $state<Record<number, { label: string; qty: string; unit: string }>>({});

  function lineInput(id: number): { label: string; qty: string; unit: string } {
    return lineInputs[id] ?? { label: '', qty: '', unit: '' };
  }

  function typeLine(id: number, key: 'label' | 'qty' | 'unit', value: string): void {
    lineInputs[id] = { ...lineInput(id), [key]: value };
    delete claimErrors[id];
  }

  /** Adds the line typed for a draft claim: its amount becomes its lines' total. */
  async function addLine(c: Claim): Promise<void> {
    if (changing !== null) return; // a second press before the first has answered
    patronError = '';
    personError = '';
    delete claimErrors[c.id];
    const { label, qty, unit } = lineInput(c.id);
    if (c.status !== 'DRAFT') {
      claimErrors[c.id] = `Lines are added only to a draft; this claim is ${c.status}.`;
      return;
    }
    if (label.trim() === '') {
      claimErrors[c.id] = 'Type a label for the line.';
      return;
    }
    if (!/^\d+$/.test(qty.trim()) || Number(qty.trim()) < 1) {
      claimErrors[c.id] = "A line's quantity is a whole number, at least 1.";
      return;
    }
    if (!/^\d+(\.\d{1,2})?$/.test(unit.trim())) {
      claimErrors[c.id] = "Type the line's unit amount with up to two decimals.";
      return;
    }
    changing = c.id;
    try {
      const res = await postJson<{ claim: Claim; lines: string[] }>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/claims/${c.id}/lines`,
        { label: label.trim(), qty: qty.trim(), unit: unit.trim() });
      people.lines[c.id] = res.lines;
      const list = people.list.find((p) => p.id === person.id)?.claims;
      const i = list?.findIndex((x) => x.id === c.id) ?? -1;
      if (list && i >= 0) list[i] = res.claim;
      if (editingId === c.id) amount = res.claim.amount;
      delete lineInputs[c.id];
    } catch (e) {
      claimErrors[c.id] = e instanceof HttpError && e.status === 423
        ? 'Someone else is editing this claim: try again once they save or cancel.'
        : e instanceof HttpError && e.status === 403
        ? 'Your role may not edit a claim on this sheet.'
        : e instanceof HttpError && e.status === 409
        ? "Lines are added only to a draft whose due-by is outside a closed period and whose person had not retired by its date."
        : e instanceof HttpError && e.status === 400
        ? 'Type a label, a whole quantity of at least 1 and a unit amount with up to two decimals.'
        : 'The line could not be added.';
    } finally {
      changing = null;
    }
  }

  /** The person and share percent typed to share each claim with, by claim id. */
  let shareInputs = $state<Record<number, { personId: string; share: string }>>({});

  function shareInput(id: number): { personId: string; share: string } {
    return shareInputs[id] ?? { personId: '', share: '' };
  }

  function typeShare(id: number, key: 'personId' | 'share', value: string): void {
    shareInputs[id] = { ...shareInput(id), [key]: value };
    delete claimErrors[id];
  }

  /** Shares a claim with the person chosen, at the share percent typed. */
  async function addShare(c: Claim): Promise<void> {
    if (changing !== null) return; // a second press before the first has answered
    patronError = '';
    personError = '';
    delete claimErrors[c.id];
    const { personId, share } = shareInput(c.id);
    if (personId === '') {
      claimErrors[c.id] = 'Choose the person to share this claim with.';
      return;
    }
    if (!/^\d{1,3}(\.\d{1,2})?$/.test(share.trim()) || Number(share.trim()) <= 0) {
      claimErrors[c.id] = 'Type a share percent with up to two decimals, more than 0.00.';
      return;
    }
    changing = c.id;
    try {
      people.shares[c.id] = await postJson<Share[]>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/claims/${c.id}/shares`,
        { personId: Number(personId), share: share.trim() });
      delete shareInputs[c.id];
    } catch (e) {
      claimErrors[c.id] = e instanceof HttpError && e.status === 403
        ? 'Your role may not share a claim on this sheet.'
        : e instanceof HttpError && e.status === 409
        ? "A claim is shared only while not settled, void or deleted, with someone other than its own person who holds no share of it yet, and its shares total at most 100.00."
        : e instanceof HttpError && e.status === 400
        ? 'Choose a person and type a share percent with up to two decimals, more than 0.00.'
        : 'The claim could not be shared.';
    } finally {
      changing = null;
    }
  }

  /** The new date typed to re-date each claim to, by claim id. */
  // Each claim's timeline as last shown: the audit lines about it, newest first.
  let timelines = $state<Record<number, string[]>>({});
  let timelineErrors = $state<Record<number, string>>({});

  async function showTimeline(c: Claim): Promise<void> {
    timelines[c.id] = [];
    delete timelineErrors[c.id];
    try {
      const res = await getJson<{ lines: string[] }>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/claims/${c.id}/timeline`,
      );
      timelines[c.id] = res.lines;
    } catch {
      timelineErrors[c.id] = 'The claim\'s timeline could not be read.';
    }
  }

  let redateDates = $state<Record<number, string>>({});

  /** A steward re-dates an OPEN or PENDING claim to the date typed for it. */
  async function redate(c: Claim): Promise<void> {
    if (changing !== null) return; // a second press before the first has answered
    patronError = '';
    personError = '';
    delete claimErrors[c.id];
    const date = (redateDates[c.id] ?? '').trim();
    if (date === '') {
      claimErrors[c.id] = 'Type the new date for this claim.';
      return;
    }
    changing = c.id;
    try {
      const saved = await postJson<Claim>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/claims/${c.id}/redate`, { date });
      const list = people.list.find((p) => p.id === person.id)?.claims;
      const i = list?.findIndex((x) => x.id === c.id) ?? -1;
      if (list && i >= 0) list[i] = saved;
      delete redateDates[c.id];
    } catch (e) {
      claimErrors[c.id] = e instanceof HttpError && e.status === 400
        ? 'Type the date as yyyy-MM-dd.'
        : e instanceof HttpError && e.status === 403
        ? 'Only a steward can re-date a claim.'
        : e instanceof HttpError && e.status === 409
        ? `This claim cannot be re-dated to that date (it must be OPEN or PENDING, its due-by outside a closed period, and the new date not after the person's retirement).`
        : 'The claim could not be re-dated.';
    } finally {
      changing = null;
    }
  }

  /** The due-by typed for each claim, by claim id. */
  let dueByDates = $state<Record<number, string>>({});

  /** A steward sets a DRAFT, OPEN or PENDING claim's due-by to the date typed for it. */
  async function setDueBy(c: Claim): Promise<void> {
    if (changing !== null) return; // a second press before the first has answered
    patronError = '';
    personError = '';
    delete claimErrors[c.id];
    const date = (dueByDates[c.id] ?? '').trim();
    if (date === '') {
      claimErrors[c.id] = 'Type the new due-by for this claim.';
      return;
    }
    changing = c.id;
    try {
      const saved = await postJson<Claim>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/claims/${c.id}/due-by`, { date });
      const list = people.list.find((p) => p.id === person.id)?.claims;
      const i = list?.findIndex((x) => x.id === c.id) ?? -1;
      if (list && i >= 0) list[i] = saved;
      delete dueByDates[c.id];
    } catch (e) {
      claimErrors[c.id] = e instanceof HttpError && e.status === 400
        ? 'Type the due-by as yyyy-MM-dd.'
        : e instanceof HttpError && e.status === 403
        ? 'Only a steward can set a claim\'s due-by.'
        : e instanceof HttpError && e.status === 409
        ? 'This claim\'s due-by cannot be set to that date (it must be DRAFT, OPEN or PENDING, and neither due-by inside a closed period).'
        : 'The claim\'s due-by could not be set.';
    } finally {
      changing = null;
    }
  }

  /** The amount typed to split off each claim, by claim id. */
  let splitAmounts = $state<Record<number, string>>({});

  /** Splits the amount typed off an open claim: it keeps the rest, the new claim is listed first. */
  async function split(c: Claim): Promise<void> {
    if (changing !== null) return; // a second press before the first has answered
    patronError = '';
    personError = '';
    delete claimErrors[c.id];
    const amt = (splitAmounts[c.id] ?? '').trim();
    if (!/^\d+(\.\d{1,2})?$/.test(amt)) {
      claimErrors[c.id] = 'Type the amount to split off, with up to two decimals.';
      return;
    }
    changing = c.id;
    try {
      const res = await postJson<{ original: Claim; created: Claim }>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/claims/${c.id}/split`, { amount: amt });
      const list = people.list.find((p) => p.id === person.id)?.claims;
      if (list) {
        const i = list.findIndex((x) => x.id === c.id);
        if (i >= 0) list[i] = res.original;
        list.unshift(res.created);
      }
      delete splitAmounts[c.id];
    } catch (e) {
      claimErrors[c.id] = e instanceof HttpError && e.status === 403
        ? 'Your role may not open a claim, so it may not split one.'
        : e instanceof HttpError && e.status === 409
        ? `This claim cannot be split (it must be OPEN, not deferred, outside a closed period, and the amount more than 0.00 and less than its own).`
        : e instanceof HttpError && e.status === 400
        ? 'Type the amount to split off, with up to two decimals.'
        : 'The claim could not be split.';
    } finally {
      changing = null;
    }
  }

  /** The amount typed to part-settle off each claim, by claim id. */
  let settlePartAmounts = $state<Record<number, string>>({});

  /**
   * Part-settles an open claim: the amount typed is split off and the new claim settled at once
   * (PENDING above the clerk limit). Any refusal refuses the whole action.
   */
  async function settlePart(c: Claim): Promise<void> {
    if (changing !== null) return; // a second press before the first has answered
    patronError = '';
    personError = '';
    delete claimErrors[c.id];
    const amt = (settlePartAmounts[c.id] ?? '').trim();
    if (!/^\d+(\.\d{1,2})?$/.test(amt)) {
      claimErrors[c.id] = 'Type the amount to settle, with up to two decimals.';
      return;
    }
    changing = c.id;
    try {
      const res = await postJson<{ original: Claim; created: Claim }>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/claims/${c.id}/settle-part`, { amount: amt });
      const list = people.list.find((p) => p.id === person.id)?.claims;
      if (list) {
        const i = list.findIndex((x) => x.id === c.id);
        if (i >= 0) list[i] = res.original;
        list.unshift(res.created);
      }
      delete settlePartAmounts[c.id];
    } catch (e) {
      claimErrors[c.id] = e instanceof HttpError && e.status === 403
        ? c.openedBy === session.user
          ? 'You opened this claim, so someone else must settle part of it.'
          : 'You may not settle part of this claim (your role, or you last edited it).'
        : e instanceof HttpError && e.status === 409
        ? (lacksProof(c)
          ? 'This claim needs a proof of each kind required before part of it is settled.'
          : 'Part of this claim cannot be settled (it must be OPEN, not deferred, outside a closed period, and the amount more than 0.00 and less than its own).')
        : e instanceof HttpError && e.status === 400
        ? 'Type the amount to settle, with up to two decimals.'
        : 'Part of the claim could not be settled.';
    } finally {
      changing = null;
    }
  }

  /** The kind of proof chosen to add to each claim, by claim id; blank (none chosen) adds a receipt. */
  let proofKinds = $state<Record<number, string>>({});

  /** Whether a claim lacks a proof, or one of each of the sheet's proof kinds. */
  function lacksProof(c: Claim): boolean {
    if (c.proofs === 0) return true;
    const kinds = people.settings.proofKinds ? people.settings.proofKinds.split(',') : [];
    return kinds.some((k) => (k === 'photo' ? c.photos : c.proofs - c.photos) === 0);
  }

  /** Adds a proof of the chosen kind (a receipt when none is chosen) to a claim. */
  async function addProof(c: Claim): Promise<void> {
    if (changing !== null) return; // a second press before the first has answered
    patronError = '';
    personError = '';
    delete claimErrors[c.id];
    changing = c.id;
    try {
      const saved = await postJson<Claim>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/claims/${c.id}/proof`,
        proofKinds[c.id] ? { kind: proofKinds[c.id] } : {});
      const list = people.list.find((p) => p.id === person.id)?.claims;
      const i = list?.findIndex((x) => x.id === c.id) ?? -1;
      if (list && i >= 0) list[i] = saved;
      delete proofKinds[c.id];
    } catch (e) {
      claimErrors[c.id] = e instanceof HttpError && e.status === 409
        ? `This claim cannot gain a proof now (it is ${c.status}, its period is closed, or it was changed by someone else).`
        : 'The proof could not be added.';
    } finally {
      changing = null;
    }
  }

  /** Re-settles a settled claim at the figure it would have today as an open, unbound claim. */
  async function resettle(c: Claim): Promise<void> {
    if (changing !== null) return; // a second press before the first has answered
    patronError = '';
    personError = '';
    delete claimErrors[c.id];
    changing = c.id;
    try {
      const saved = await postJson<Claim>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/claims/${c.id}/resettle`, {});
      const list = people.list.find((p) => p.id === person.id)?.claims;
      const i = list?.findIndex((x) => x.id === c.id) ?? -1;
      if (list && i >= 0) list[i] = saved;
    } catch (e) {
      claimErrors[c.id] = e instanceof HttpError && e.status === 403
        ? 'Only a steward can re-settle a claim.'
        : e instanceof HttpError && e.status === 409
        ? `This claim cannot be re-settled now (it is ${c.status}, its period is closed, or it was changed by someone else).`
        : 'The claim could not be re-settled.';
    } finally {
      changing = null;
    }
  }

  /** The person chosen to move each claim to (an id, '' for none), by claim id. */
  let reassignTo = $state<Record<number, string>>({});

  /** Moves a claim to the person chosen for it; it becomes their newest claim. */
  async function reassign(c: Claim): Promise<void> {
    if (changing !== null) return; // a second press before the first has answered
    patronError = '';
    personError = '';
    delete claimErrors[c.id];
    const to = reassignTo[c.id] ?? '';
    if (to === '') {
      claimErrors[c.id] = 'Choose the person to move this claim to.';
      return;
    }
    changing = c.id;
    try {
      const saved = await postJson<Claim>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/claims/${c.id}/reassign`, { personId: Number(to) });
      const from = people.list.find((p) => p.id === person.id);
      if (from) from.claims = from.claims.filter((x) => x.id !== c.id);
      people.list.find((p) => p.id === saved.personId)?.claims.unshift(saved);
      delete reassignTo[c.id];
    } catch (e) {
      claimErrors[c.id] = e instanceof HttpError && e.status === 403
        ? 'Your role may not move a claim to another person on this sheet.'
        : e instanceof HttpError && e.status === 409
        ? `This claim cannot be moved now (it is ${c.status}, its period is closed, the person is retired by its date, or it was changed by someone else).`
        : 'The claim could not be moved.';
    } finally {
      changing = null;
    }
  }

  /** The error of the last person action refused (a statement or its cancel). */
  let personError = $state('');
  let stating = $state(false);
  /** The date the statement is taken as of (blank: now, the sheet's today). */
  let statementAsOf = $state('');

  async function takeStatement(): Promise<void> {
    if (stating) return; // a second press before the first has answered
    patronError = '';
    personError = '';
    stating = true;
    const asOf = statementAsOf.trim() || null;
    // The date goes with this submission only: the next statement is now unless one is typed again.
    statementAsOf = '';
    try {
      onSaved(await postJson<Person>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/people/${person.id}/statement`,
        { asOf }));
    } catch (e) {
      personError = e instanceof HttpError && e.status === 409
        ? 'A statement cannot be taken as of that date (after the sheet\'s today, or before the person was on the sheet).'
        : 'The statement could not be taken.';
    } finally {
      stating = false;
    }
  }

  /** A CSV value, quoted when it holds a comma, a quote or a line break (quotes inside doubled). */
  function csvValue(v: string): string {
    return /[",\r\n]/.test(v) ? `"${v.replaceAll('"', '""')}"` : v;
  }

  /**
   * Downloads the person's statement as CSV: one line per claim their last statement bound,
   * oldest first, with the bound figure as the claim shows it.
   */
  function exportStatement(): void {
    const lines = ['number,date,amount,figure,status'];
    for (const c of [...person.claims].reverse()) {
      if (!c.stated) continue;
      lines.push([c.number ?? '', c.date, c.amount, moneyOrNa(dueCents(c, person)), c.status]
        .map(csvValue).join(','));
    }
    download(lines, `statement-${session.sheet}-${person.id}.csv`);
  }

  /** Downloads the person's row as CSV: one `cell,value` line per cell, as the row shows it. */
  function exportRow(): void {
    const cells: [string, string][] = [
      ['person-name', shownName(person)],
      ['person-grade', gradeOn(person, session.today) ?? ''],
      ['person-claimed', fig(claimed)],
      ['person-due-total', fig(dueTotal)],
      ['person-statement-count', String(person.statementCount)],
      ['person-overdue-total', fig(overdueTotal)],
      ['person-hold', person.held ? 'yes' : 'no'],
      ['person-retired', retired(person) ? 'yes' : 'no'],
      ['person-aliases', aliasNames],
      ['person-score', String(score)],
    ];
    download(['cell,value', ...cells.map((c) => c.map(csvValue).join(','))],
      `person-${session.sheet}-${person.id}.csv`);
  }

  /** Starts a download of CSV lines (each ended by a line break) as the named file. */
  function download(lines: string[], file: string): void {
    const url = URL.createObjectURL(new Blob([lines.join('\n') + '\n'], { type: 'text/csv' }));
    const a = document.createElement('a');
    a.href = url;
    a.download = file;
    a.click();
    setTimeout(() => URL.revokeObjectURL(url), 0);
  }

  let unstating = $state(false);

  /** Cancels the person's last statement (a steward only). */
  async function cancelStatement(): Promise<void> {
    if (unstating) return; // a second press before the first has answered
    patronError = '';
    personError = '';
    unstating = true;
    try {
      onSaved(await postJson<Person>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/people/${person.id}/unstate`, {}));
    } catch (e) {
      personError = e instanceof HttpError && e.status === 403
        ? 'Only a steward may cancel a statement.'
        : e instanceof HttpError && e.status === 409
        ? 'This person has no statement to cancel.'
        : 'The statement could not be cancelled.';
    } finally {
      unstating = false;
    }
  }

  let moving = $state(false);

  /** Swaps this person with the one above or below them in the list; the top cannot go up nor the bottom down. */
  async function move(direction: 'up' | 'down'): Promise<void> {
    if (moving) return; // a second press before the first has answered
    patronError = '';
    personError = '';
    moving = true;
    try {
      people.list = await postJson<Person[]>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/people/${person.id}/move`, { direction });
    } catch (e) {
      personError = e instanceof HttpError && e.status === 409
        ? direction === 'up' ? 'The top person cannot move up.' : 'The bottom person cannot move down.'
        : 'The person could not be moved.';
    } finally {
      moving = false;
    }
  }

  /** The alias typed to add to the person. */
  let aliasInput = $state('');
  let addingAlias = $state(false);

  /** Gives the person the typed alias; a blank one, or one already in use as a name or alias, is refused. */
  async function addAlias(): Promise<void> {
    if (addingAlias) return; // a second press before the first has answered
    patronError = '';
    personError = '';
    const alias = aliasInput.trim();
    if (alias === '') {
      personError = 'Type an alias to add.';
      return;
    }
    addingAlias = true;
    try {
      onSaved(await postJson<Person>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/people/${person.id}/aliases`, { alias }));
      aliasInput = '';
    } catch (e) {
      personError = e instanceof HttpError && e.status === 409
        ? 'That alias is already in use as a name or an alias on this sheet.'
        : 'The alias could not be added.';
    } finally {
      addingAlias = false;
    }
  }

  /** The person chosen to merge this one into (an id, '' for none). */
  let mergeInto = $state('');
  let merging = $state(false);

  /** Merges this person into the chosen one (a steward only); on success this row leaves the list. */
  async function merge(): Promise<void> {
    if (merging) return; // a second press before the first has answered
    patronError = '';
    personError = '';
    if (mergeInto === '') {
      personError = 'Choose the person to merge this one into.';
      return;
    }
    merging = true;
    try {
      const r = await postJson<{ people: Person[]; pools: Pool[]; crews: Crew[] }>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/people/${person.id}/merge`, { intoId: Number(mergeInto) });
      const gone = person.id;
      people.watched = people.watched.filter((id) => id !== gone);
      selection.people = selection.people.filter((id) => id !== gone);
      selection.claims = [];
      people.pools = r.pools;
      people.crews = r.crews;
      people.list = r.people;
    } catch (e) {
      personError = e instanceof HttpError && e.status === 403
        ? 'Only a steward may merge people.'
        : e instanceof HttpError && e.status === 409
        ? 'These people cannot be merged: a person cannot be merged into themselves, nor a retired person, nor into one.'
        : 'The people could not be merged.';
    } finally {
      merging = false;
    }
  }

  let undoingMerge = $state(false);

  /** Undoes the last merge into this person (the steward who made it, on its day); the merged person is back. */
  async function mergeUndo(): Promise<void> {
    if (undoingMerge) return; // a second press before the first has answered
    patronError = '';
    personError = '';
    undoingMerge = true;
    try {
      const r = await postJson<{ people: Person[]; pools: Pool[]; crews: Crew[] }>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/people/${person.id}/merge-undo`, {});
      selection.claims = [];
      people.pools = r.pools;
      people.crews = r.crews;
      people.list = r.people;
    } catch (e) {
      personError = e instanceof HttpError && e.status === 403
        ? 'Only the steward who made the merge may undo it.'
        : e instanceof HttpError && e.status === 409
        ? 'There is no merge to undo: none was made into this person, it was made on an earlier day, or a name it gives back is in use.'
        : 'The merge could not be undone.';
    } finally {
      undoingMerge = false;
    }
  }

  /** The id of the sheet to transfer this person to. */
  let transferTo = $state('');
  let transferring = $state(false);

  /** Transfers this person to another sheet by id (a steward only); on success this row leaves the list. */
  async function transfer(): Promise<void> {
    if (transferring) return; // a second press before the first has answered
    patronError = '';
    personError = '';
    const to = transferTo.trim();
    if (to === '') {
      personError = 'Type the id of the sheet to transfer this person to.';
      return;
    }
    transferring = true;
    try {
      const r = await postJson<{ people: Person[]; pools: Pool[]; crews: Crew[] }>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/people/${person.id}/transfer`, { toSheet: to });
      const gone = person.id;
      people.watched = people.watched.filter((id) => id !== gone);
      selection.people = selection.people.filter((id) => id !== gone);
      selection.claims = [];
      transferTo = '';
      people.pools = r.pools;
      people.crews = r.crews;
      people.list = r.people;
    } catch (e) {
      personError = e instanceof HttpError && e.status === 403
        ? 'Only a steward may transfer people.'
        : e instanceof HttpError && e.status === 404
        ? 'There is no sheet with that id.'
        : e instanceof HttpError && e.status === 409
        ? 'This person cannot be transferred there: not a retired person (nor into one), not to this sheet, nor when their names match more than one person there, their contact is already there, or a sheet of its tree uses their name or an alias.'
        : 'The person could not be transferred.';
    } finally {
      transferring = false;
    }
  }

  let undoingTransfer = $state(false);

  /** Undoes the transfer that brought this person here (a steward, on the day they arrived): they go back. */
  async function undoTransfer(): Promise<void> {
    if (undoingTransfer) return; // a second press before the first has answered
    patronError = '';
    personError = '';
    undoingTransfer = true;
    try {
      const r = await postJson<{ people: Person[]; pools: Pool[]; crews: Crew[] }>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/people/${person.id}/transfer-undo`, {});
      const gone = person.id;
      people.watched = people.watched.filter((id) => id !== gone);
      selection.people = selection.people.filter((id) => id !== gone);
      selection.claims = [];
      people.pools = r.pools;
      people.crews = r.crews;
      people.list = r.people;
    } catch (e) {
      personError = e instanceof HttpError && e.status === 403
        ? 'Only a steward may undo a transfer.'
        : e instanceof HttpError && e.status === 409
        ? 'This transfer cannot be undone: only for a person who arrived by transfer, on the day they arrived, and as a transfer back is allowed.'
        : 'The transfer could not be undone.';
    } finally {
      undoingTransfer = false;
    }
  }

  /** Whether the claim's row shows it deferred: deferred now, or voided while its deferral still ran
   *  (a void keeps the deferral it had; a settled claim was never deferred past the sheet's today). */
  function deferralShown(c: Claim): boolean {
    return deferred(c) || (c.status === 'VOID' && c.deferredUntil != null && session.today < c.deferredUntil);
  }

  const aliasNames = $derived(person.aliases.join(', '));

  let watching = $state(false);
  const watched = $derived(people.watched.includes(person.id));

  /** Starts or stops the signed-in user watching the person. */
  async function toggleWatch(): Promise<void> {
    if (watching) return; // a second press before the first has answered
    patronError = '';
    personError = '';
    watching = true;
    try {
      const r = await postJson<{ personId: number; watched: boolean }>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/people/${person.id}/watch`, { watch: !watched });
      const rest = people.watched.filter((id) => id !== person.id);
      people.watched = r.watched ? [...rest, person.id] : rest;
    } catch {
      personError = 'The watch could not be changed.';
    } finally {
      watching = false;
    }
  }

  let inlineGrade = $state('A');
  let grading = $state(false);

  // the select follows the grade in force on the sheet's today until one is chosen
  $effect.pre(() => {
    inlineGrade = gradeOn(person, session.today) ?? 'A';
  });

  /** Records the chosen grade from the sheet's today, as the person form's save would. */
  async function saveInlineGrade(): Promise<void> {
    if (grading) return; // a second press before the first has answered
    patronError = '';
    personError = '';
    grading = true;
    try {
      onSaved(await postJson<Person>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/people/${person.id}/grade`, { grade: inlineGrade }));
    } catch {
      personError = 'The grade could not be saved.';
    } finally {
      grading = false;
    }
  }

  let retireDate = $state('');
  let retiring = $state(false);

  /** Retires the person from the date typed (the sheet's today when blank). */
  async function retire(): Promise<void> {
    if (retiring) return; // a second press before the first has answered
    patronError = '';
    personError = '';
    const d = retireDate.trim();
    if (d !== '' && !/^\d{4}-\d{2}-\d{2}$/.test(d)) {
      personError = 'Type a date as yyyy-mm-dd.';
      return;
    }
    retiring = true;
    try {
      onSaved(await postJson<Person>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/people/${person.id}/retire`, { date: d }));
      retireDate = '';
    } catch (e) {
      personError = e instanceof HttpError && e.status === 409
        ? 'This person is retired already.'
        : 'The person could not be retired.';
    } finally {
      retiring = false;
    }
  }

  let unretiring = $state(false);

  /** Unretires the person: their retirement is kept as a past one, up to the sheet's today. */
  async function unretire(): Promise<void> {
    if (unretiring) return; // a second press before the first has answered
    patronError = '';
    personError = '';
    unretiring = true;
    try {
      onSaved(await postJson<Person>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/people/${person.id}/unretire`, {}));
    } catch (e) {
      personError = e instanceof HttpError && e.status === 409
        ? 'This person is not retired.'
        : 'The person could not be unretired.';
    } finally {
      unretiring = false;
    }
  }

  let holdFrom = $state('');
  let holdTo = $state('');
  let holding = $state(false);

  /** Adds a hold from the from-date typed (the sheet's today when blank) to the to-date (none when blank). */
  async function addHold(): Promise<void> {
    if (holding) return; // a second press before the first has answered
    patronError = '';
    personError = '';
    const from = holdFrom.trim();
    const to = holdTo.trim();
    if ((from !== '' && !/^\d{4}-\d{2}-\d{2}$/.test(from)) || (to !== '' && !/^\d{4}-\d{2}-\d{2}$/.test(to))) {
      personError = 'Type a date as yyyy-mm-dd.';
      return;
    }
    if (to !== '' && to < (from === '' ? session.realToday : from)) {
      personError = 'A hold cannot end before it starts.';
      return;
    }
    holding = true;
    try {
      onSaved(await postJson<Person>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/people/${person.id}/hold`, { from, to }));
      holdFrom = '';
      holdTo = '';
    } catch {
      personError = 'The hold could not be added.';
    } finally {
      holding = false;
    }
  }

  let flagReason = $state('');
  let flagUntil = $state('');
  let flagging = $state(false);

  /** Flags the person (a steward only) with the reason typed until the date typed (the sheet's today when blank). */
  async function addFlag(): Promise<void> {
    if (flagging) return; // a second press before the first has answered
    patronError = '';
    personError = '';
    const reason = flagReason.trim();
    const until = flagUntil.trim();
    if (reason === '') {
      personError = 'Give a reason for the flag.';
      return;
    }
    if (until !== '' && !/^\d{4}-\d{2}-\d{2}$/.test(until)) {
      personError = 'Type a date as yyyy-mm-dd.';
      return;
    }
    flagging = true;
    try {
      onSaved(await postJson<Person>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/people/${person.id}/flag`, { reason, until }));
      flagReason = '';
      flagUntil = '';
    } catch {
      personError = 'The flag could not be set (only a steward may flag a person).';
    } finally {
      flagging = false;
    }
  }

  let approverInput = $state('');
  let settingApprover = $state(false);

  /** Names the person's approver (blank: none), who may approve or reject their PENDING claims. */
  async function saveApprover(): Promise<void> {
    if (settingApprover) return; // a second press before the first has answered
    patronError = '';
    personError = '';
    settingApprover = true;
    try {
      onSaved(await postJson<Person>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/people/${person.id}/approver`, { user: approverInput.trim() }));
      approverInput = '';
    } catch {
      personError = 'The approver could not be set.';
    } finally {
      settingApprover = false;
    }
  }

  /** The person chosen to add as a patron (an id, '' for none) and the last refused add's error. */
  let patronChoice = $state('');
  let patronError = $state('');
  let addingPatron = $state(false);
  const patronCandidates = $derived(people.list.filter((p) => p.id !== person.id));

  /** Names the chosen person as a patron of this one. */
  async function addPatron(): Promise<void> {
    if (addingPatron) return; // a second press before the first has answered
    patronError = '';
    personError = '';
    if (patronChoice === '') {
      patronError = 'Choose a person to add as a patron.';
      return;
    }
    addingPatron = true;
    try {
      onSaved(await postJson<Person>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/people/${person.id}/patrons`,
        { patronId: Number(patronChoice) }));
      patronChoice = '';
    } catch (e) {
      patronError = e instanceof HttpError && e.status === 409
        ? 'That person cannot be added: a person cannot be their own patron, nor have the same patron twice.'
        : 'The patron could not be added.';
    } finally {
      addingPatron = false;
    }
  }

  /** This person's plans, in the order added. */
  const plans = $derived(people.plans.filter((pl) => pl.personId === person.id));
  let planAmount = $state('');
  let planStart = $state('');
  let planEvery = $state('');
  let planDay = $state('');
  let planEnd = $state('');
  /** A descendant sheet the plan's claims are generated on (blank: this sheet). */
  let planSheet = $state('');
  let planError = $state('');
  let addingPlan = $state(false);

  /** Each plan's action error, by plan id: removed when the next action on the plan is taken. */
  let planActionErrors = $state<Record<number, string>>({});
  let planActing = $state<number | null>(null);

  /** Pauses (true) or resumes (false) the plan from the sheet's today. */
  async function setPlanPaused(pl: Plan, pause: boolean): Promise<void> {
    if (planActing !== null) return;
    planActionErrors[pl.id] = '';
    planActing = pl.id;
    try {
      people.plans = await postJson<Plan[]>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/plans/${pl.id}/${pause ? 'pause' : 'resume'}`, {});
    } catch {
      planActionErrors[pl.id] = pause ? 'The plan could not be paused: it is already paused.' : 'The plan could not be resumed: it is not paused.';
    } finally {
      planActing = null;
    }
  }

  /** Each plan's typed new amount, by plan id. */
  let planNewAmounts = $state<Record<number, string>>({});

  /** Changes the plan's amount from the sheet's today; the claims it made still DRAFT take it, the others keep theirs. */
  async function changePlanAmount(pl: Plan): Promise<void> {
    if (planActing !== null) return;
    planActionErrors[pl.id] = '';
    const a = (planNewAmounts[pl.id] ?? '').trim();
    if (!SIGNED_AMOUNT.test(a) || (a.startsWith('-') && Number(a) !== 0)) {
      planActionErrors[pl.id] = 'Type an amount 0.00 or more with up to two decimals.';
      return;
    }
    planActing = pl.id;
    try {
      const res = await postJson<{ plans: Plan[]; people: Person[] }>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/plans/${pl.id}/amount`, { amount: a });
      people.plans = res.plans;
      for (const saved of res.people) {
        const p = people.list.find((x) => x.id === saved.id);
        if (p) p.claims = saved.claims;
      }
      planNewAmounts[pl.id] = '';
    } catch {
      planActionErrors[pl.id] = 'The plan amount could not be changed.';
    } finally {
      planActing = null;
    }
  }

  /** Adds a plan for this person: an amount, a start, every N days or a day of the month, and an end. */
  async function addPlan(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (addingPlan) return; // a second submit before the first has answered
    planError = '';
    planActionErrors = {};
    const a = planAmount.trim();
    const start = planStart.trim() || session.realToday;
    const every = planEvery.trim();
    const day = planDay.trim();
    const end = planEnd.trim();
    const target = planSheet.trim();
    // The amounts the claim form takes without a claim it corrects: none negative.
    if (!SIGNED_AMOUNT.test(a) || (a.startsWith('-') && Number(a) !== 0)) {
      planError = 'Type an amount 0.00 or more with up to two decimals.';
      return;
    }
    if (day !== '' && every !== '') {
      planError = 'Type either every how many days or a day of the month, not both.';
      return;
    }
    if (day !== '' && (!/^\d+$/.test(day) || Number(day) < 1 || Number(day) > 31)) {
      planError = 'Type the day of the month, a whole number from 1 to 31.';
      return;
    }
    if (day === '' && (!/^\d+$/.test(every) || Number(every) < 1)) {
      planError = 'Type every how many days, a whole number of at least 1.';
      return;
    }
    if (!/^\d{4}-\d{2}-\d{2}$/.test(start) || !/^\d{4}-\d{2}-\d{2}$/.test(end)) {
      planError = 'Type the start and end as yyyy-mm-dd.';
      return;
    }
    if (end < start) {
      planError = 'A plan cannot end before it starts.';
      return;
    }
    addingPlan = true;
    try {
      people.plans = await postJson<Plan[]>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/people/${person.id}/plans`,
        day === '' ? { amount: a, start, every, end, sheet: target } : { amount: a, start, day, end, sheet: target });
      planAmount = '';
      planStart = '';
      planEvery = '';
      planDay = '';
      planEnd = '';
      planSheet = '';
    } catch {
      planError = 'The plan could not be added.';
    } finally {
      addingPlan = false;
    }
  }

  const patronNames = $derived(patronsOf(person).map((x) => `${shownName(x.patron)} ${money(x.share)}`).join(', '));
  const backing = $derived(money(backingCents(person)));
  const claimed = $derived(money(claimedCents(person)));
  const dueTotal = $derived(moneyOrNa(personDueCents(person)));
  const excess = $derived(money(excessCents(person)));
  const cutTotal = $derived(money(personCutCents(person)));
  const settledTotal = $derived(money(settledTotalCents(person)));
  const openTotal = $derived(money(openTotalCents(person)));
  const overdueCount = $derived(overdueClaims(person).length);
  const openCount = $derived(personStatusCount(person, 'OPEN'));
  const settledCount = $derived(personStatusCount(person, 'SETTLED'));
  const score = $derived(personScore(person));
  const band = $derived(personBand(person));
  const overdueTotal = $derived(money(overdueCents(person)));
  const aged = $derived(agedCents(person));
  // One line per dated thing about them, in date order; on one date their grade changes come
  // first, then claims (by their line's text), holds, retirements and unretirements.
  const timeline = $derived.by(() => {
    const items: { date: string; rank: number; seq: number; text: string }[] = [];
    for (const g of person.grades) if (g.from) items.push({ date: g.from, rank: 0, seq: 0, text: `grade ${g.grade}` });
    for (const c of person.claims) items.push({ date: c.date, rank: 1, seq: 0, text: `claim ${c.amount} ${c.status}` });
    for (const h of person.holds) items.push({ date: h.from, rank: 2, seq: 0, text: h.to ? `hold to ${h.to}` : 'hold' });
    for (const r of person.retirements) {
      items.push({ date: r.from, rank: 3, seq: 0, text: 'retired' });
      items.push({ date: r.to, rank: 4, seq: 0, text: 'unretired' });
    }
    if (person.retiredFrom) items.push({ date: person.retiredFrom, rank: 3, seq: 1, text: 'retired' });
    return items
      .map((it, i) => ({ ...it, i }))
      .sort((a, b) => a.date.localeCompare(b.date) || a.rank - b.rank || a.seq - b.seq
        || (a.rank === 1 ? (a.text < b.text ? -1 : a.text > b.text ? 1 : 0) : 0) || a.i - b.i)
      .map((it) => `${it.date} ${it.text}`);
  });

  function reset(): void {
    amount = '';
    date = '';
    note = '';
    corrects = '';
    ref = '';
    tags = '';
    editingId = null;
  }

  /** Fills the form with a claim's values, for the editor. */
  function fill(c: Claim): void {
    editingId = c.id;
    amount = c.amount;
    date = c.date;
    note = c.note;
    corrects = c.corrects ?? '';
    ref = c.ref ?? '';
    tags = showTags(c);
  }

  // Each load (and each today change) says which claims the signed-in user's editors still lock:
  // the editor shows again for one of this person's, and closes when its lock is gone.
  $effect(() => {
    const locked = people.editing;
    untrack(() => {
      const mine = person.claims.find((c) => locked.includes(c.id));
      if (mine) fill(mine);
      else if (editingId !== null) reset();
    });
  });

  let locking = $state(false);
  /** The answer to the editor's lock request: true once the claim is locked for this user. */
  let lockPending: Promise<boolean> = Promise.resolve(true);

  /** The edit button: locks the claim for this user's editor, then fills the form with it. */
  async function openEditor(c: Claim): Promise<void> {
    if (locking) return; // a second press before the first has answered
    formError = '';
    delete claimErrors[c.id];
    if (c.status !== 'DRAFT') {
      claimErrors[c.id] = c.status === 'OPEN' || c.status === 'PENDING'
        ? 'An open claim cannot be edited: void it and add a new one.'
        : `A ${c.status} claim cannot be edited.`;
      return;
    }
    const sheet = encodeURIComponent(session.sheet);
    locking = true;
    // The editor fills with the claim once the lock has answered, so it never shows as open on a
    // claim someone else is editing; a save waits for the lock's answer (see `submit`). A refused
    // lock shows its error and leaves the editor on the claim, saving nothing (and adding nothing)
    // until it is cancelled.
    const previous = editingId;
    // One editor per person: the claim it was editing before is let go.
    if (previous !== null && previous !== c.id) release(previous);
    let resolve: (ok: boolean) => void = () => undefined;
    lockPending = new Promise<boolean>((r) => (resolve = r));
    try {
      await postJson(`/api/sheets/${sheet}/claims/${c.id}/lock`, {});
      fill(c);
      resolve(true);
    } catch (e) {
      fill(c);
      resolve(false);
      claimErrors[c.id] = e instanceof HttpError && e.status === 423
        ? 'Someone else is editing this claim: try again once they save or cancel.'
        : e instanceof HttpError && e.status === 403
        ? 'Your role may not edit a claim on this sheet.'
        : e instanceof HttpError && e.status === 409
        ? 'This claim cannot be edited (it is no longer a draft, or its period is closed).'
        : 'The claim could not be edited.';
    } finally {
      locking = false;
    }
  }

  /** Lets go of this user's lock on a claim. */
  function release(id: number): void {
    postJson(`/api/sheets/${encodeURIComponent(session.sheet)}/claims/${id}/unlock`, {}).catch(() => undefined);
  }

  function cancel(): void {
    formError = '';
    const id = editingId;
    reset();
    if (id !== null) release(id);
  }

  /** The amount typed in each claim's own entry, by claim id. */
  let inlineAmounts = $state<Record<number, string>>({});

  /** Saves the amount typed in a draft's row, keeping its date, note and corrects: an edit by the claim form's rules. */
  async function saveInline(c: Claim): Promise<void> {
    if (changing !== null) return; // a second press before the first has answered
    patronError = '';
    personError = '';
    delete claimErrors[c.id];
    if (c.status !== 'DRAFT') {
      claimErrors[c.id] = c.status === 'OPEN' || c.status === 'PENDING'
        ? 'An open claim cannot be edited: void it and add a new one.'
        : `A ${c.status} claim cannot be edited.`;
      return;
    }
    const amt = (inlineAmounts[c.id] ?? '').trim();
    if (!SIGNED_AMOUNT.test(amt)) {
      claimErrors[c.id] = 'Type an amount with up to two decimals (negative for a correction).';
      return;
    }
    const negative = amt.startsWith('-') && Number(amt) !== 0;
    const corr = (c.corrects ?? '').trim();
    if (negative && corr === '') {
      claimErrors[c.id] = 'A negative amount is a correction: name the settled claim it corrects.';
      return;
    }
    if (!negative && corr !== '') {
      claimErrors[c.id] = 'Only a negative amount corrects a claim.';
      return;
    }
    changing = c.id;
    try {
      const saved = await postJson<Claim>(`/api/sheets/${encodeURIComponent(session.sheet)}/claims/${c.id}`,
        { amount: amt, date: c.date, note: c.note, corrects: corr, ref: c.ref ?? '', tags: c.tags ?? '' });
      const list = people.list.find((p) => p.id === person.id)?.claims;
      const i = list?.findIndex((x) => x.id === c.id) ?? -1;
      if (list && i >= 0) list[i] = saved;
      delete inlineAmounts[c.id];
      // The save let go of this user's lock: an editor open on the claim closes with it.
      if (editingId === c.id) reset();
    } catch (e) {
      claimErrors[c.id] = e instanceof HttpError && e.status === 423
        ? 'Someone else is editing this claim: try again once they save or cancel.'
        : e instanceof HttpError && e.status === 403
        ? 'Your role may not edit a claim on this sheet.'
        : e instanceof HttpError && e.status === 409
        ? "The claim's due-by is inside a closed period, its date is after the person retired, corrects no settled claim of this person, exceeds what remains of the claim it corrects, its reference is already used on the sheet, or is no longer a draft."
        : e instanceof HttpError && e.status === 400
        ? 'Type an amount with up to two decimals (negative for a correction).'
        : 'The claim could not be saved.';
    } finally {
      changing = null;
    }
  }

  /** Adds a DRAFT claim with the chosen template's amount and note as the store holds them now. */
  async function addFromTemplate(): Promise<void> {
    if (saving) return;
    patronError = '';
    personError = '';
    formError = '';
    if (templateName === '') {
      formError = 'Choose a template to add a claim from.';
      return;
    }
    saving = true;
    try {
      const added = await postJson<Claim>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/people/${person.id}/claims/from-template`, { name: templateName });
      people.list.find((p) => p.id === person.id)?.claims.unshift(added);
      useTags(added);
    } catch (e) {
      formError = e instanceof HttpError && e.status === 404
        ? 'That template is no longer on the sheet.'
        : e instanceof HttpError && e.status === 409
        ? "The claim's due-by is inside a closed period, or its date is after the person retired."
        : 'The claim could not be added from the template.';
    } finally {
      saving = false;
    }
  }

  /** Whether the store refused an edit because the claim's amount is its lines' total. */
  function hasLinesRefusal(e: HttpError): boolean {
    const title = (e.body as { title?: unknown } | undefined)?.title;
    return typeof title === 'string' && title.includes('lines');
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second submit before the first has answered
    patronError = '';
    personError = '';
    formError = '';
    if (!SIGNED_AMOUNT.test(amount.trim())) {
      formError = 'Type an amount with up to two decimals (negative for a correction).';
      return;
    }
    const negative = amount.trim().startsWith('-') && Number(amount.trim()) !== 0;
    if (corrects.trim() !== '' && !/^(\d+|\S+-\d+)$/.test(corrects.trim())) {
      formError = 'Type the number of the claim it corrects.';
      return;
    }
    if (negative && corrects.trim() === '') {
      formError = 'A negative amount is a correction: name the settled claim it corrects.';
      return;
    }
    if (!negative && corrects.trim() !== '') {
      formError = 'Only a negative amount corrects a claim.';
      return;
    }
    if (date.trim() !== '' && !/^\d{4}-\d{2}-\d{2}$/.test(date.trim())) {
      formError = 'Type a date as yyyy-mm-dd.';
      return;
    }
    const sheet = encodeURIComponent(session.sheet);
    const body = { amount: amount.trim(), date: date.trim(), note, corrects: corrects.trim(), ref: ref.trim(), tags };
    const id = editingId;
    saving = true;
    // An edit is saved only once its claim is locked for this user (a refused lock has shown its error).
    if (id !== null && !(await lockPending)) {
      saving = false;
      formError = 'This claim could not be locked for editing: cancel the editor first.';
      return;
    }
    try {
      const claims = () => people.list.find((p) => p.id === person.id)?.claims;
      if (id === null) {
        const added = await postJson<Claim>(`/api/sheets/${sheet}/people/${person.id}/claims`, body);
        claims()?.unshift(added);
        useTags(added);
      } else {
        const saved = await postJson<Claim>(`/api/sheets/${sheet}/claims/${id}`, body);
        const list = claims();
        const i = list?.findIndex((c) => c.id === id) ?? -1;
        if (list && i >= 0) list[i] = saved;
        useTags(saved);
      }
      reset();
    } catch (e) {
      formError = e instanceof HttpError && e.status === 423
        ? 'Someone else is editing this claim: try again once they save or cancel.'
        : e instanceof HttpError && e.status === 409
        ? id === null ? "The claim's due-by is inside a closed period, its date is after the person retired, corrects no settled claim of this person, exceeds what remains of the claim it corrects, or its reference is already used on the sheet."
          : "The claim's due-by is inside a closed period, its date is after the person retired, corrects no settled claim of this person, exceeds what remains of the claim it corrects, its reference is already used on the sheet, or is no longer a draft."
        : id === null ? 'The claim could not be added.' : 'The claim could not be saved.';
      // A claim with lines has their total as its amount: no amount typed in its editor can be
      // saved, so the editor closes (letting go of its lock) and the form is back to adding.
      if (id !== null && e instanceof HttpError && e.status === 409 && hasLinesRefusal(e)) {
        reset();
        release(id);
      }
    } finally {
      saving = false;
    }
  }
</script>

<tbody data-testid="person-row-{person.id}">
  <tr>
    <td>
      <input
        type="checkbox"
        data-testid="person-select"
        aria-label="Select {person.name}"
        checked={selection.people.includes(person.id)}
        onchange={(e) => togglePersonSelected(e.currentTarget.checked)}
      />
    </td>
    <td data-testid="person-name">{shownName(person)}</td>
    <td>
      <button type="button" data-testid="person-move-up" disabled={moving} onclick={() => move('up')} aria-label="Move up">↑</button>
      <button type="button" data-testid="person-move-down" disabled={moving} onclick={() => move('down')} aria-label="Move down">↓</button>
    </td>
    <td data-testid="person-grade">{gradeOn(person, session.today) ?? ''}</td>
    <td>
      <select data-testid="person-inline-grade" bind:value={inlineGrade} onchange={() => (personError = '')}>
        {#each people.grades as g (g)}<option value={g}>{g}</option>{/each}
      </select>
      <button type="button" data-testid="person-inline-grade-save" disabled={grading} onclick={saveInlineGrade}>Save grade</button>
    </td>
    {#if shows('terms')}<td data-testid="person-terms">{person.terms ?? ''}</td>{/if}
    {#if shows('contact')}<td data-testid="person-contact">{person.contact ?? ''}</td>{/if}
    <td data-testid="person-tags">{showTags(person)}</td>
    {#if shows('aliases')}<td data-testid="person-aliases">{aliasNames}</td>{/if}
    <td data-testid="person-origin">{person.origin ?? ''}</td>
    <td data-testid="person-clashing">{person.clashing ? 'yes' : 'no'}</td>
    <td>
      <input data-testid="person-alias-input" placeholder="alias" bind:value={aliasInput} oninput={() => (personError = '')} />
      <button type="button" data-testid="person-alias-add" disabled={addingAlias} onclick={addAlias}>Add alias</button>
    </td>
    {#if shows('claimed')}<td data-testid="person-claimed">{fig(claimed)}</td>{/if}
    {#if shows('due-total')}<td data-testid="person-due-total">{fig(dueTotal)}</td>{/if}
    <td data-testid="person-periods">
      {#each people.periods as period (period.name)}
        <span>{period.name}: <span data-testid="person-period-{period.name}-due-total">{fig(money(personPeriodDueCents(person, period)))}</span>
          carried <span data-testid="person-period-{period.name}-carried">{fig(money(personPeriodCarriedCents(person, period)))}</span></span>
      {/each}
    </td>
    {#if shows('excess')}<td data-testid="person-excess">{fig(excess)}</td>{/if}
    <td data-testid="person-cut-total">{fig(cutTotal)}</td>
    <td data-testid="person-settled-total">{fig(settledTotal)}</td>
    <td data-testid="person-open-total">{fig(openTotal)}</td>
    <td data-testid="person-claims-OPEN-count">{openCount}</td>
    <td data-testid="person-claims-SETTLED-count">{settledCount}</td>
    {#if shows('overdue-count')}<td data-testid="person-overdue-count">{overdueCount}</td>{/if}
    <td data-testid="person-score">{score}</td>
    <td data-testid="person-band">{band}</td>
    {#if shows('overdue-total')}<td data-testid="person-overdue-total">{fig(overdueTotal)}</td>{/if}
    <td data-testid="person-aged-0-30" title="Open dues aged 0 to 30 days">{fig(money(aged.d0to30))}</td>
    <td data-testid="person-aged-31-60" title="Open dues aged 31 to 60 days">{fig(money(aged.d31to60))}</td>
    <td data-testid="person-aged-61" title="Open dues aged 61 days or more">{fig(money(aged.d61))}</td>
    {#if shows('statement-count')}<td data-testid="person-statement-count">{person.statementCount}</td>{/if}
    {#if shows('stated-total')}<td data-testid="person-stated-total">{fig(person.statedTotal ?? '')}</td>{/if}
    {#if shows('statement-date')}<td data-testid="person-statement-date">{person.statementDate ?? ''}</td>{/if}
    {#if shows('retired')}<td data-testid="person-retired">{retired(person) ? 'yes' : 'no'}</td>{/if}
    <td data-testid="person-retired-from">{person.retiredFrom ?? ''}</td>
    <td>
      <ul>
        {#each person.retirements as r, i (i)}
          <li data-testid="person-retirement-line">{r.from} to {r.to}</li>
        {/each}
      </ul>
    </td>
    <td>
      <ul>
        {#each person.snapshots as line, i (i)}
          <li data-testid="person-snapshot-line">{line}</li>
        {/each}
      </ul>
    </td>
    <td>
      <ul>
        {#each person.statements as line, i (i)}
          <li data-testid="person-statement-line-line">{line}</li>
        {/each}
      </ul>
    </td>
    <td>
      <ul>
        {#each timeline as line, i (i)}
          <li data-testid="person-timeline-line">{line}</li>
        {/each}
      </ul>
    </td>
    <td data-testid="person-active">{active(person) ? 'yes' : 'no'}</td>
    <td>
      {#if shows('hold')}
        <span data-testid="person-hold">{person.held ? 'yes' : 'no'}</span>
        <ul>
          {#each person.holds as h, i (i)}
            <li data-testid="person-hold-line">{h.from} – {h.to ?? 'no end'}</li>
          {/each}
        </ul>
      {/if}
      <input data-testid="person-hold-from" placeholder={session.realToday} bind:value={holdFrom} oninput={() => (personError = '')} />
      <input data-testid="person-hold-to" placeholder="no end" bind:value={holdTo} oninput={() => (personError = '')} />
      <button type="button" data-testid="person-hold-toggle" disabled={holding} onclick={addHold}>Hold</button>
    </td>
    <td>
      <span data-testid="person-flag-shown">{person.flag ?? ''}</span>
      <input data-testid="person-flag-reason" placeholder="reason" bind:value={flagReason} oninput={() => (personError = '')} />
      <input data-testid="person-flag-until" placeholder={session.realToday} bind:value={flagUntil} oninput={() => (personError = '')} />
      <button type="button" data-testid="person-flag" disabled={flagging} onclick={addFlag}>Flag</button>
    </td>
    <td>
      <span data-testid="person-approver">{person.approver ?? ''}</span>
      <input data-testid="person-approver-input" placeholder="user" bind:value={approverInput} oninput={() => (personError = '')} />
      <button type="button" data-testid="person-approver-save" disabled={settingApprover} onclick={saveApprover}>Set approver</button>
    </td>
    <td>
      <span data-testid="person-watched">{watched ? 'yes' : 'no'}</span>
      <button type="button" data-testid="person-watch" disabled={watching} onclick={toggleWatch}>{watched ? 'Unwatch' : 'Watch'}</button>
    </td>
    {#if shows('patrons')}<td data-testid="person-patrons">{patronNames}</td>{/if}
    {#if shows('backing')}<td data-testid="person-backing">{fig(backing)}</td>{/if}
    <td>
      <select data-testid="person-patron-select" bind:value={patronChoice} onchange={() => (patronError = '')}>
        <option value="">Patron…</option>
        {#each patronCandidates as p (p.id)}<option value={String(p.id)}>{p.name}</option>{/each}
      </select>
      <button type="button" data-testid="person-patron-add" disabled={addingPatron} onclick={addPatron}>Add patron</button>
      {#if patronError}<span data-testid="person-patron-error">{patronError}</span>{/if}
    </td>
    <td>
      <table data-testid="plans-list">
        <tbody>
          {#each plans as pl (pl.id)}
            <tr data-testid="plan-row-{pl.id}">
              <td data-testid="plan-amount-shown">{fig(pl.amount)}</td>
              <td data-testid="plan-start">{pl.start}</td>
              {#if pl.day != null}
                <td>monthly on day <span data-testid="plan-day">{pl.day}</span></td>
              {:else}
                <td>every <span data-testid="plan-every">{pl.every}</span> days</td>
              {/if}
              <td data-testid="plan-end">{pl.end}</td>
              <td>{#if pl.sheet}on <span data-testid="plan-sheet">{pl.sheet}</span>{/if}</td>
              <td>made <span data-testid="plan-generated">{pl.generated}</span></td>
              <td>next <span data-testid="plan-next-dates">{planNextDates(pl, session.today).join(', ')}</span></td>
              <td>paused <span data-testid="plan-paused">{pl.paused ? 'yes' : 'no'}</span></td>
              <td data-testid="plan-changes">
                {#each pl.changes as ch, i (i)}
                  <div data-testid="plan-change-line">{ch.date} amount={ch.amount}</div>
                {/each}
              </td>
              <td>
                <button type="button" data-testid="plan-pause" disabled={planActing !== null} onclick={() => setPlanPaused(pl, true)}>Pause</button>
                <button type="button" data-testid="plan-resume" disabled={planActing !== null} onclick={() => setPlanPaused(pl, false)}>Resume</button>
                <input data-testid="plan-amount" placeholder="New amount" aria-label="New plan amount" bind:value={planNewAmounts[pl.id]} oninput={() => (planActionErrors[pl.id] = '')} />
                <button type="button" data-testid="plan-amount-save" disabled={planActing !== null} onclick={() => changePlanAmount(pl)}>Save amount</button>
                {#if planActionErrors[pl.id]}<span data-testid="plan-error">{planActionErrors[pl.id]}</span>{/if}
              </td>
            </tr>
          {/each}
        </tbody>
      </table>
      <form data-testid="plan-form" onsubmit={addPlan}>
        <input data-testid="plan-form-amount" placeholder="Amount" aria-label="Plan amount" bind:value={planAmount} oninput={() => (planError = '')} />
        <input data-testid="plan-form-start" placeholder={session.realToday} aria-label="Plan start" bind:value={planStart} oninput={() => (planError = '')} />
        <input data-testid="plan-form-every" placeholder="Every N days" aria-label="Plan every N days" bind:value={planEvery} oninput={() => (planError = '')} />
        <input data-testid="plan-form-day" placeholder="Or day of month" aria-label="Plan day of the month" bind:value={planDay} oninput={() => (planError = '')} />
        <input data-testid="plan-form-end" placeholder="End yyyy-mm-dd" aria-label="Plan end" bind:value={planEnd} oninput={() => (planError = '')} />
        <input data-testid="plan-form-sheet" placeholder="Descendant sheet (optional)" aria-label="Plan sheet" bind:value={planSheet} oninput={() => (planError = '')} />
        <button type="submit" data-testid="plan-form-submit" disabled={addingPlan}>Add plan</button>
        {#if planError}<span data-testid="plan-error">{planError}</span>{/if}
      </form>
    </td>
    <td>
      <select data-testid="person-merge-into" bind:value={mergeInto} onchange={() => (personError = '')}>
        <option value="">Merge into…</option>
        {#each people.list as p (p.id)}<option value={String(p.id)}>{p.name}</option>{/each}
      </select>
      <button type="button" data-testid="person-merge" disabled={merging} onclick={merge}>Merge</button>
      <button type="button" data-testid="person-merge-undo" disabled={undoingMerge} onclick={mergeUndo}>Undo merge</button>
    </td>
    <td>
      <input
        data-testid="person-transfer-to"
        placeholder="Sheet id"
        bind:value={transferTo}
        oninput={() => (personError = '')}
      />
      <button type="button" data-testid="person-transfer" disabled={transferring} onclick={transfer}>Transfer</button>
      <button type="button" data-testid="person-transfer-undo" disabled={undoingTransfer} onclick={undoTransfer}>Undo transfer</button>
    </td>
    <td><button type="button" data-testid="person-edit-{person.id}" onclick={() => onEdit(person)}>Edit</button></td>
    <td>
      <input
        data-testid="person-statement-asof"
        placeholder={session.realToday}
        bind:value={statementAsOf}
        oninput={() => (personError = '')}
      />
      <button type="button" data-testid="person-statement" disabled={stating} onclick={takeStatement}>Statement</button>
      <button type="button" data-testid="person-unstate" disabled={unstating} onclick={cancelStatement}>Cancel statement</button>
      <button type="button" data-testid="person-export-statement" onclick={exportStatement}>Export statement (CSV)</button>
    </td>
    <td>
      <input
        data-testid="person-retire-date"
        placeholder={session.realToday}
        bind:value={retireDate}
        oninput={() => (personError = '')}
      />
      <button type="button" data-testid="person-retire" disabled={retiring} onclick={retire}>Retire</button>
      <button type="button" data-testid="person-export" onclick={exportRow}>Export row</button>
      <button type="button" data-testid="person-unretire" disabled={unretiring} onclick={unretire}>Unretire</button>
      {#if personError}<span data-testid="person-error">{personError}</span>{/if}
    </td>
  </tr>
  <tr>
    <td colspan="25">
      <form data-testid="claim-form" onsubmit={submit}>
        <label>
          Amount
          <input data-testid="claim-form-amount" bind:value={amount} oninput={() => (formError = '')} />
        </label>
        <label>
          Date
          <input
            data-testid="claim-form-date"
            placeholder={session.realToday}
            bind:value={date}
            oninput={() => (formError = '')}
          />
        </label>
        <label>
          Note
          <input data-testid="claim-form-note" bind:value={note} oninput={() => (formError = '')} />
        </label>
        <label>
          Corrects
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
        {#if formError}<p data-testid="claim-form-error">{formError}</p>{/if}
      </form>
      <label>
        Template
        <select data-testid="claim-template-select" bind:value={templateName} onchange={() => (formError = '')}>
          <option value="">(choose)</option>
          {#each people.templates as t (t.name)}
            <option value={t.name}>{t.name}</option>
          {/each}
        </select>
      </label>
      <button type="button" data-testid="claim-template-add" disabled={saving || editingId !== null} onclick={addFromTemplate}>
        Add from template
      </button>
    </td>
  </tr>
  {#each person.claims as c (c.id)}
    <tr data-testid="claim-row-{c.id}">
      <td>
        <input
          type="checkbox"
          data-testid="claim-select"
          checked={selection.claims.includes(c.id)}
          onchange={(e) => toggleSelected(c.id, e.currentTarget.checked)}
        />
      </td>
      <td data-testid="claim-number">{c.number ?? ''}</td>
      <td data-testid="claim-amount">{fig(c.amount)}</td>
      <td data-testid="claim-date">{c.date}</td>
      <td data-testid="claim-note">{c.note}</td>
      <td data-testid="claim-period">{periodOf(c.dueBy)?.name ?? ''}</td>
      <td data-testid="claim-due">{fig(moneyOrNa(dueCents(c, person)))}</td>
      <td data-testid="claim-policy" title="Policy version in force on the claim's date">{policyVersionOn(c.date)}</td>
      <td data-testid="claim-due-by">{dueBy(c)}</td>
      <td data-testid="claim-overdue">{fig(overdue(c) ? 'yes' : 'no')}</td>
      <td data-testid="claim-status">{c.status}</td>
      <td data-testid="claim-review-late">{reviewLate(c) ? 'yes' : 'no'}</td>
      <td data-testid="claim-pending-late">{pendingLate(c) ? 'yes' : 'no'}</td>
      <td data-testid="claim-corrects">{c.corrects ?? ''}</td>
      <td data-testid="claim-ref">{c.ref ?? ''}</td>
      <td data-testid="claim-tags">{showTags(c)}</td>
      <td data-testid="claim-opened-by">{c.openedBy ?? ''}</td>
      <td data-testid="claim-stated">{c.stated ? 'yes' : 'no'}</td>
      <td data-testid="claim-deferred">{deferralShown(c) ? 'yes' : 'no'}</td>
      <td data-testid="claim-deferred-until">{c.deferredUntil ?? ''}</td>
      <td data-testid="claim-proofs">{c.proofs}</td>
      <td>receipts <span data-testid="claim-proofs-receipt">{c.proofs - c.photos}</span></td>
      <td>photos <span data-testid="claim-proofs-photo">{c.photos}</span></td>
      <td data-testid="claim-split-from">{c.splitFrom ?? ''}</td>
      <td data-testid="claim-batch">{c.batch ?? ''}</td>
      <td data-testid="claim-late-entry">{c.lateEntry ? 'yes' : 'no'}</td>
      <td data-testid="claim-reminded">{c.reminded ?? ''}</td>
      <td data-testid="claim-waived">{c.waived ? 'yes' : 'no'}</td>
      <td data-testid="claim-held">{c.held ? 'yes' : 'no'}</td>
      <td data-testid="claim-review-assigned">{c.reviewAssignee ?? ''}</td>
      <td>
        <button type="button" data-testid="claim-timeline" onclick={() => showTimeline(c)}>Timeline</button>
        {#if timelineErrors[c.id]}<p data-testid="claim-timeline-error">{timelineErrors[c.id]}</p>{/if}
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
        <span data-testid="claim-shares">{sharesShown(c)}</span>
        <select
          data-testid="claim-share-select"
          value={shareInput(c.id).personId}
          onchange={(e) => typeShare(c.id, 'personId', e.currentTarget.value)}
        >
          <option value="">Share with</option>
          {#each people.list as q (q.id)}<option value={String(q.id)}>{q.name}</option>{/each}
        </select>
        <input
          data-testid="claim-share-pct"
          placeholder="Share %"
          inputmode="decimal"
          size="6"
          value={shareInput(c.id).share}
          oninput={(e) => typeShare(c.id, 'share', e.currentTarget.value)}
        />
        <button type="button" data-testid="claim-share-add" disabled={changing === c.id} onclick={() => addShare(c)}>Share</button>
      </td>
      <td>
        <ol class="claim-lines">
          {#each people.lines[c.id] ?? [] as line, i (i)}<li data-testid="claim-lines-line">{line}</li>{/each}
        </ol>
        <input
          data-testid="claim-line-label"
          placeholder="Line"
          value={lineInput(c.id).label}
          oninput={(e) => typeLine(c.id, 'label', e.currentTarget.value)}
        />
        <input
          data-testid="claim-line-qty"
          placeholder="Qty"
          inputmode="numeric"
          size="4"
          value={lineInput(c.id).qty}
          oninput={(e) => typeLine(c.id, 'qty', e.currentTarget.value)}
        />
        <input
          data-testid="claim-line-unit"
          placeholder="Unit"
          inputmode="decimal"
          size="6"
          value={lineInput(c.id).unit}
          oninput={(e) => typeLine(c.id, 'unit', e.currentTarget.value)}
        />
        <button type="button" data-testid="claim-line-add" disabled={changing === c.id} onclick={() => addLine(c)}>Add line</button>
      </td>
      <td>
        <ol class="claim-comments">
          {#each people.comments[c.id] ?? [] as line, i (i)}<li data-testid="claim-comments-line">{line}</li>{/each}
        </ol>
        <input
          data-testid="claim-comment-text"
          placeholder="Comment"
          value={commentTexts[c.id] ?? ''}
          oninput={(e) => { commentTexts[c.id] = e.currentTarget.value; delete claimErrors[c.id]; }}
        />
        <button type="button" data-testid="claim-comment-add" disabled={changing === c.id} onclick={() => addComment(c)}>Comment</button>
      </td>
      <td>
        <button type="button" data-testid="claim-open" disabled={changing === c.id} onclick={() => changeStatus(c, 'open')}>Open</button>
        <input
          data-testid="claim-settle-date"
          placeholder="Settle as of"
          value={settleDates[c.id] ?? ''}
          oninput={(e) => { settleDates[c.id] = e.currentTarget.value; delete claimErrors[c.id]; }}
        />
        <button type="button" data-testid="claim-settle" disabled={changing === c.id} onclick={() => changeStatus(c, 'settle')}>Settle</button>
        <button type="button" data-testid="claim-resettle" disabled={changing === c.id} onclick={() => resettle(c)}>Re-settle</button>
        <button type="button" data-testid="claim-approve" disabled={changing === c.id} onclick={() => changeStatus(c, 'approve')}>Approve</button>
        <input
          data-testid="claim-reject-reason"
          placeholder="Reason"
          value={rejectReasons[c.id] ?? ''}
          oninput={(e) => { rejectReasons[c.id] = e.currentTarget.value; delete claimErrors[c.id]; }}
        />
        <button type="button" data-testid="claim-reject" disabled={changing === c.id} onclick={() => changeStatus(c, 'reject')}>Reject</button>
        <button type="button" data-testid="claim-review" disabled={changing === c.id} onclick={() => changeStatus(c, 'review')}>Review</button>
        <input
          data-testid="claim-defer-date"
          placeholder="Defer until"
          value={deferDates[c.id] ?? ''}
          oninput={(e) => { deferDates[c.id] = e.currentTarget.value; delete claimErrors[c.id]; }}
        />
        <button type="button" data-testid="claim-defer" disabled={changing === c.id} onclick={() => defer(c)}>Defer</button>
        <input
          data-testid="claim-date-new"
          placeholder="New date"
          value={redateDates[c.id] ?? ''}
          oninput={(e) => { redateDates[c.id] = e.currentTarget.value; delete claimErrors[c.id]; }}
        />
        <button type="button" data-testid="claim-redate" disabled={changing === c.id} onclick={() => redate(c)}>Re-date</button>
        <input
          type="date"
          data-testid="claim-due-by-new"
          value={dueByDates[c.id] ?? ''}
          oninput={(e) => { dueByDates[c.id] = e.currentTarget.value; delete claimErrors[c.id]; }}
        />
        <button type="button" data-testid="claim-set-due-by" disabled={changing === c.id} onclick={() => setDueBy(c)}>Set due-by</button>
        <button type="button" data-testid="claim-remind" disabled={changing === c.id} onclick={() => remind(c)}>Remind</button>
        <button type="button" data-testid="claim-waive" disabled={changing === c.id} onclick={() => waive(c)}>Waive late charge</button>
        <input
          data-testid="claim-review-user"
          placeholder="Reviewer"
          value={reviewUsers[c.id] ?? ''}
          oninput={(e) => { reviewUsers[c.id] = e.currentTarget.value; delete claimErrors[c.id]; }}
        />
        <button type="button" data-testid="claim-review-assign" disabled={changing === c.id} onclick={() => assignReview(c)}>Assign review</button>
        <button type="button" data-testid="claim-hold" disabled={changing === c.id} onclick={() => toggleHold(c)}>{c.held ? 'Release' : 'Hold'}</button>
        <select data-testid="claim-proof-kind" aria-label="Kind of proof" value={proofKinds[c.id] ?? ''}
          onchange={(e) => { proofKinds[c.id] = e.currentTarget.value; delete claimErrors[c.id]; }}>
          <option value="">kind (receipt)</option>
          <option value="receipt">receipt</option>
          <option value="photo">photo</option>
        </select>
        <button type="button" data-testid="claim-proof" disabled={changing === c.id} onclick={() => addProof(c)}>Add proof</button>
        <input
          data-testid="claim-split-amount"
          placeholder="Split off"
          value={splitAmounts[c.id] ?? ''}
          oninput={(e) => { splitAmounts[c.id] = e.currentTarget.value; delete claimErrors[c.id]; }}
        />
        <button type="button" data-testid="claim-split" disabled={changing === c.id} onclick={() => split(c)}>Split</button>
        <input
          data-testid="claim-settle-part-amount"
          placeholder="Settle part"
          value={settlePartAmounts[c.id] ?? ''}
          oninput={(e) => { settlePartAmounts[c.id] = e.currentTarget.value; delete claimErrors[c.id]; }}
        />
        <button type="button" data-testid="claim-settle-part" disabled={changing === c.id} onclick={() => settlePart(c)}>Settle part</button>
        {#if people.voidReasons.length > 0}
          <select
            data-testid="claim-void-reason"
            value={voidReasons[c.id] ?? ''}
            onchange={(e) => { voidReasons[c.id] = e.currentTarget.value; delete claimErrors[c.id]; }}
          >
            <option value="">Void reason…</option>
            {#each people.voidReasons as r (r.reason)}<option value={r.reason}>{r.reason}</option>{/each}
          </select>
        {/if}
        <button type="button" data-testid="claim-void" disabled={changing === c.id} onclick={() => changeStatus(c, 'void')}>Void</button>
        <button type="button" data-testid="claim-delete" disabled={changing === c.id} onclick={() => changeStatus(c, 'delete')}>Delete</button>
        <button type="button" data-testid="claim-restore" disabled={changing === c.id} onclick={() => changeStatus(c, 'restore')}>Restore</button>
        <select
          data-testid="claim-reassign-to"
          value={reassignTo[c.id] ?? ''}
          onchange={(e) => { reassignTo[c.id] = e.currentTarget.value; delete claimErrors[c.id]; }}
        >
          <option value="">Move to…</option>
          {#each patronCandidates as p (p.id)}<option value={String(p.id)}>{p.name}</option>{/each}
        </select>
        <button type="button" data-testid="claim-reassign" disabled={changing === c.id} onclick={() => reassign(c)}>Move</button>
        {#if claimErrors[c.id]}<span data-testid="claim-error">{claimErrors[c.id]}</span>{/if}
      </td>
      <td>
        {#if editingId === c.id}
          <button type="button" data-testid="claim-cancel" onclick={cancel}>Cancel</button>
        {:else}
          <button type="button" data-testid="claim-edit" disabled={locking} onclick={() => openEditor(c)}>Edit</button>
        {/if}
        <input
          data-testid="claim-inline-amount"
          placeholder="Amount"
          aria-label="New amount"
          value={inlineAmounts[c.id] ?? ''}
          oninput={(e) => { inlineAmounts[c.id] = e.currentTarget.value; delete claimErrors[c.id]; }}
        />
        <button type="button" data-testid="claim-inline-save" disabled={changing === c.id} onclick={() => saveInline(c)}>Save amount</button>
      </td>
    </tr>
  {/each}
</tbody>
