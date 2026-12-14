<script lang="ts" module>
  import { cents, dueCents, type Rounding, figure } from '../money';

  /** One holder of a claim's share: the person and their share percent (two decimals). */
  export type ClaimShare = { personId: number; share: string };
  export type ClaimStatus = 'DRAFT' | 'OPEN' | 'REVIEW' | 'PENDING' | 'SETTLED' | 'VOID' | 'DELETED';
  export type Claim = { id: number; personId: number; amount: string; date: string; note: string; status: ClaimStatus;
    /** Its place in the order of changes: a forward-only rate applies to it only when saved before it. */
    seq?: number | null;
    /** Given when the claim is opened; null for a draft or a voided claim. */
    number: string | null;
    /** The due fixed when the claim was settled; null otherwise (and when settled with no rate). */
    settledDue: string | null;
    /** The user who opened the claim; null until it is opened. They may not settle it. */
    openedBy: string | null;
    /** Whether the person's last statement bound this claim; then it shows and totals `statedDue`. */
    stated: boolean;
    /** The due (late charge included) the last statement bound this claim to (null when that was n/a). */
    statedDue: string | null;
    /** The number of the settled claim this one corrects; null unless it is a correction (negative). */
    corrects: string | null;
    /** The due-by (YYYY-MM-DD), fixed when the claim was created from the terms in force on the day it
     *  was created (the sheet's today then): the person's own, else their grade's that day, else the
     *  sheet's; later changes to the terms or its date leave it. */
    dueBy: string;
    /** The claim's status log, oldest first: `<STATUS> by <user> on <date> due=<due>`. */
    log: string[];
    /** The date an OPEN claim was deferred until (YYYY-MM-DD); null when it was never deferred. */
    deferredUntil: string | null;
    /** How many proofs the claim has; one above the proof threshold needs one to be settled or approved. */
    proofs: number;
    /** How many of its proofs are photos; the rest are receipts (a proof added with no kind chosen). */
    proofsPhoto?: number;
    /** The number of the claim this one was split off; null unless it was split off another. */
    splitFrom: string | null;
    /** Whether the claim was added while its period was soft-closed. */
    lateEntry?: boolean;
    /** The last sheet's today a reminder was written for the claim (YYYY-MM-DD); null when never. */
    remindedOn?: string | null;
    /** The claim's external reference (trimmed); null when it has none. Unique on the sheet, ignoring case. */
    ref?: string | null;
    /** The claim's tags: trimmed, lower-cased, without repeats, sorted (none: empty). */
    tags?: string[];
    /** The reason the claim was voided with, from the sheet's list; null (or absent) when none was given. */
    voidReason?: string | null;
    /** Whether a steward waived the claim's late charge: it then bears none, whatever its overdue state. */
    waived?: boolean;
    /** Whether the claim is held (it still counts in every total). */
    held?: boolean;
    /** The user a steward assigned the claim's review to; null (or absent) when none. */
    reviewAssigned?: string | null;
    /** The sheet's today on which the claim last went to REVIEW (YYYY-MM-DD); null (or absent) when never. */
    reviewDay?: string | null;
    /** The user whose open editor locks the claim for everyone else; null (or absent) when not locked. */
    lockedBy?: string | null };

  /**
   * A deferred claim: deferred (when OPEN) until a date the sheet's today has not reached, still counting
   * (it may have been settled while bound since) and not bound by a statement. Until then it counts in
   * no total, is not overdue, cannot be settled and is left unbound by a statement. A claim a statement
   * binds stays in the totals and can be settled: its deferral takes effect only once the binding ends.
   */
  export function deferred(claim: Claim, today: string | null): boolean {
    return counts(claim) && !claim.stated && claim.deferredUntil != null && today !== null
      && today < claim.deferredUntil;
  }

  /**
   * Whether the claim is shown as deferred: it was deferred until a date the sheet's today has not
   * reached, whatever its status has become since, and no statement binds it (while bound the deferral
   * does not take effect).
   */
  export function shownDeferred(claim: Claim, today: string | null): boolean {
    return !claim.stated && claim.deferredUntil != null && today !== null && today < claim.deferredUntil;
  }

  /** An OPEN or PENDING claim: it goes overdue, and bears the late charge. */
  export function isOpen(claim: Claim): boolean {
    return claim.status === 'OPEN' || claim.status === 'PENDING';
  }

  /** Only open (OPEN or PENDING) and settled claims count toward claimed, due-total and every total. */
  export function counts(claim: Claim): boolean {
    return isOpen(claim) || claim.status === 'SETTLED';
  }

  /**
   * The status a claim had at the end of a day, as its status log records it (each line dated with the
   * sheet's today when it was written): the last line dated on or before that day; null when the claim
   * was added after it.
   */
  export function statusAsOf(claim: Claim, day: string): ClaimStatus | null {
    let status: ClaimStatus | null = null;
    for (const line of claim.log) {
      const at = line.lastIndexOf(' on ');
      const date = at < 0 ? '' : line.slice(at + 4, at + 14);
      if (date !== '' && date <= day) status = line.slice(0, line.indexOf(' ')) as ClaimStatus;
    }
    return status;
  }

  /** A claim's due-by (YYYY-MM-DD), as fixed when it was created. */
  export function dueBy(claim: Claim): string {
    return claim.dueBy;
  }

  /** The date a claim's lateness counts from: its due-by plus `grace` days (the grace of its person's
   *  grade in force on its date; 0 when none). */
  export function overdueFrom(claim: Claim, grace: number): string {
    return grace > 0 ? addDays(dueBy(claim), grace) : dueBy(claim);
  }

  /** A claim is overdue when it is OPEN or PENDING, not deferred, and its due-by plus its grace is before the sheet's today. */
  export function overdue(claim: Claim, today: string | null, grace = 0): boolean {
    return isOpen(claim) && today !== null && !deferred(claim, today) && overdueFrom(claim, grace) < today;
  }

  /**
   * A REVIEW claim is review-late when its review day plus the sheet's review SLA (whole days; null:
   * none, never late) is before the sheet's today.
   */
  export function reviewLate(claim: Claim, today: string | null, sla: number | null): boolean {
    return claim.status === 'REVIEW' && sla !== null && today !== null && !!claim.reviewDay
      && addDays(claim.reviewDay, sla) < today;
  }

  /** The sheet's today on which a claim last went to PENDING, by its status log; null if never. */
  export function pendingDay(claim: Claim): string | null {
    let day: string | null = null;
    for (const line of claim.log ?? []) {
      if (!line.startsWith('PENDING ')) continue;
      const at = line.lastIndexOf(' on ');
      const date = at < 0 ? '' : line.slice(at + 4, at + 14);
      if (date !== '' && (day === null || date > day)) day = date;
    }
    return day;
  }

  /**
   * A PENDING claim is pending-late when its pending day plus the sheet's pending SLA (whole days;
   * null: none, never late) is before the sheet's today.
   */
  export function pendingLate(claim: Claim, today: string | null, sla: number | null): boolean {
    if (claim.status !== 'PENDING' || sla === null || today === null) return false;
    const day = pendingDay(claim);
    return day !== null && addDays(day, sla) < today;
  }

  /**
   * A claim's figure in cents: the figure fixed at settling, else the figure its statement bound it
   * to (a pending claim too), else its amount at the rate in
   * force on its date (null with no rate). The floor is not applied here: it is applied last, to the
   * figure plus its late charge ({@link claimDueNowCents}).
   */
  export function claimDueCents(claim: Claim, rate: string | null, rounding: Rounding): number | null {
    if (claim.settledDue !== null) return cents(claim.settledDue);
    if (claim.stated) return claim.statedDue === null ? null : cents(claim.statedDue);
    if (rate === null) return null;
    return dueCents(cents(claim.amount), rate, rounding);
  }

  /** What an overdue claim's late charge follows: the sheet's today, the late percent in force on a
   *  date and the claim's grace in days (absent: none). */
  export type Late = { today: string | null; latePctOn: (date: string) => string; grace?: number };

  /**
   * How a claim's live figures round: by the rounding mode in force on its date (`roundingOn`, ''
   * when none); with none, half up when dated before the policy date (blank: the sheet's today), half
   * to even on or after it. A correction rounds by the date of the claim it corrects
   * (`correctedDate`), not its own.
   */
  export function roundingOf(claim: Claim, policyDate: string, today: string | null,
      correctedDate: (number: string) => string | null, roundingOn: (date: string) => string): Rounding {
    const policy = policyDate !== '' ? policyDate : today;
    const date = claim.corrects !== null ? (correctedDate(claim.corrects) ?? claim.date) : claim.date;
    const mode = roundingOn(date);
    if (mode === 'half-up' || mode === 'half-even') return mode;
    return policy !== null && date < policy ? 'half-up' : 'half-even';
  }

  /** Whole days from one date (YYYY-MM-DD) to a later one. */
  function daysBetween(from: string, to: string): number {
    return Math.round((Date.parse(`${to}T00:00:00Z`) - Date.parse(`${from}T00:00:00Z`)) / 86_400_000);
  }

  /** A date (YYYY-MM-DD) a number of days on. */
  export function addDays(date: string, days: number): string {
    return new Date(Date.parse(`${date}T00:00:00Z`) + days * 86_400_000).toISOString().slice(0, 10);
  }

  /**
   * An overdue claim's late charge in cents: for every full 30 days past its due-by plus its grace, the late percent
   * in force on that boundary date (the due-by plus the grace plus 30, 60, 90 ... days) of its figure plus the charges
   * of the boundaries before it (compounding), rounded like a due, added up; a boundary at 0.00 adds nothing. It follows the sheet's today until a statement binds the claim's due.
   */
  export function lateChargeCents(claim: Claim, figure: number, late: Late, rounding: Rounding): number {
    // a correction never gains a late charge
    const grace = late.grace ?? 0;
    if (claim.corrects !== null || !overdue(claim, late.today, grace) || late.today === null) return 0;
    // nor does a claim whose late charge a steward waived
    if (claim.waived) return 0;
    const from = overdueFrom(claim, grace);
    const periods = Math.floor(daysBetween(from, late.today) / 30);
    let total = 0;
    for (let k = 1; k <= periods; k++) {
      // compounding: each boundary charges on the figure plus the charges of the boundaries before it
      total += dueCents(figure + total, late.latePctOn(addDays(from, 30 * k)), rounding);
    }
    return total;
  }

  /**
   * The due a claim shows now, in cents: the greater of the floor in force on its date and its figure
   * ({@link claimDueCents}), plus the late charge worked out on that floored figure. A settled claim's fixed due stands as it is; a
   * correction has no floor and no charge. Null when the figure is n/a.
   */
  export function claimDueNowCents(claim: Claim, rate: string | null, floor: string, late: Late,
      rounding: Rounding): number | null {
    const figure = claimDueCents(claim, rate, rounding);
    // a settled claim's frozen due stands, as does the due a statement bound it to (late charge included)
    if (figure === null || claim.settledDue !== null || claim.stated) return figure;
    // a correction's due has no floor and no late charge
    if (claim.corrects !== null) return figure;
    // the floor applies to the figure first; the late charge is worked out on that floored figure
    const floored = Math.max(cents(floor), figure);
    return floored + lateChargeCents(claim, floored, late, rounding);
  }
</script>

<script lang="ts">
  import { getJson, HttpError, postJson, putJson } from '../api/http';
  import { formatCents, validClaimAmount } from '../money';
  import { session } from '../session.svelte';
  import { untrack } from 'svelte';
  import type { ClaimTemplate } from './ClaimTemplates.svelte';

  let {
    sheet,
    personId,
    claims,
    rateFor,
    floorOn,
    latePctOn,
    policyOn,
    graceFor,
    reviewSla,
    pendingSla = null,
    today,
    policyDate,
    roundingOn,
    periodFor,
    onsaved,
    isSelected,
    onselect,
    people,
    onreassigned,
    voidReasons,
    templates,
    comments,
    settleBatches,
    oncommented,
    lines,
    onlined,
    shares,
    onshared,
  }: {
    sheet: string;
    personId: number;
    claims: Claim[];
    /** The person's grade rate in force on a date, or null when none applies (due shows n/a). */
    rateFor: (date: string, seq?: number | null) => string | null;
    /** The floor in force on a date: no live due of a claim of that date is below it. */
    floorOn: (date: string) => string;
    /** The late percent in force on a date: an overdue claim of that date gains it of its figure every full 30 days. */
    latePctOn: (date: string) => string;
    /** The policy version in force on a date: how many policy versions hold from on or before it. */
    policyOn?: (date: string) => number;
    /** A claim's grace in days: that of its person's grade in force on its date, in force on that date (0: none). */
    graceFor: (claim: Claim) => number;
    /** The sheet's review SLA in days (null: none): a REVIEW claim past it shows review-late. */
    reviewSla: number | null;
    /** The sheet's pending SLA in days (null: none): a PENDING claim past it shows pending-late. */
    pendingSla?: number | null;
    /** The sheet's today (YYYY-MM-DD). */
    today: string | null;
    /** The sheet's policy date ('' when blank: the sheet's today); it decides how a claim rounds. */
    policyDate: string;
    /** The rounding mode in force on a date ('' when none: the policy date decides). */
    roundingOn: (date: string) => string;
    /** The name of the period whose dates contain a date (a claim's due-by), or '' when none does. */
    periodFor: (date: string) => string;
    onsaved: (claim: Claim) => void;
    /** Whether a claim is selected for a bulk action. */
    isSelected: (id: number) => boolean;
    onselect: (id: number, selected: boolean) => void;
    /** Everyone on the sheet a claim may be moved to (the claim's own person is left out). */
    people: { id: number; name: string }[];
    /** A claim moved to another person: it now belongs to `claim.personId`. */
    onreassigned: (claim: Claim) => void;
    /** The sheet's void reasons: while there are any, a void needs one chosen from them. */
    voidReasons: string[];
    /** The sheet's claim templates: the row adds a DRAFT claim from one. */
    templates: ClaimTemplate[];
    /** Each claim's comment lines (`<user> on <date>: <text>`), in the order written, by claim id. */
    comments: Record<number, string[]>;
    /** The batch number of each claim a bulk settle settled, by claim id (one settled alone is left out). */
    settleBatches: Record<number, number>;
    /** A claim was commented: its comment lines now. */
    oncommented: (claimId: number, lines: string[]) => void;
    /** Each claim's lines (`<label> <qty> x <unit>`), in the order added, by claim id. */
    lines: Record<number, string[]>;
    /** A line was added to a claim: its lines now. */
    onlined: (claimId: number, lines: string[]) => void;
    /** Each claim's shares (holder and share percent), in the order added, by claim id. */
    shares: Record<number, ClaimShare[]>;
    /** A claim was shared with a person: its shares now. */
    onshared: (claimId: number, shares: ClaimShare[]) => void;
  } = $props();

  /** The share typed for each claim (the holder's id, '' none chosen, and the percent), by claim id. */
  let shareForms = $state<Record<number, { personId: string; pct: string }>>({});

  function shareForm(id: number): { personId: string; pct: string } {
    return shareForms[id] ?? { personId: '', pct: '' };
  }

  function typeShare(id: number, field: 'personId' | 'pct', value: string): void {
    shareForms[id] = { ...shareForm(id), [field]: value };
    delete rowErrors[id];
  }

  /** A claim's holders as shown: `<name> <share>`, comma and space separated. */
  function sharesShown(claim: Claim): string {
    return (shares[claim.id] ?? [])
      .map((s) => `${people.find((p) => p.id === s.personId)?.name ?? ''} ${s.share}`)
      .join(', ');
  }

  /**
   * Share a claim with another person at a share percent (two decimals, more than 0.00). Refused for
   * the claim's own person, a person already holding a share, shares totalling more than 100.00, or a
   * SETTLED, VOID or DELETED claim.
   */
  async function addShare(claim: Claim): Promise<void> {
    if (changing === claim.id) return;
    delete rowErrors[claim.id];
    const f = shareForm(claim.id);
    const pct = f.pct.trim();
    if (f.personId === '') {
      rowErrors[claim.id] = 'Choose the person to share the claim with.';
      return;
    }
    if (!/^\d{1,3}(\.\d{1,2})?$/.test(pct) || Number(pct) <= 0) {
      rowErrors[claim.id] = 'A share is a percent with up to two decimals, more than 0.00.';
      return;
    }
    changing = claim.id;
    try {
      const added = await postJson<{ shares: ClaimShare[] }>(`${sheetBase}/claims/${claim.id}/shares`,
        { personId: Number(f.personId), share: pct });
      delete shareForms[claim.id];
      onshared(claim.id, added.shares);
    } catch (err) {
      error = '';
      rowErrors[claim.id] =
        err instanceof HttpError && err.status === 403
          ? 'Your role may not share a claim.'
          : err instanceof HttpError && err.status === 409
          ? 'The claim cannot be shared with that person at that share.'
          : err instanceof HttpError && err.status === 400
          ? 'A share is a percent with up to two decimals, more than 0.00.'
          : 'The claim could not be shared.';
    } finally {
      changing = null;
    }
  }

  /** The line typed for each claim (label, quantity, unit amount), by claim id. */
  let lineForms = $state<Record<number, { label: string; qty: string; unit: string }>>({});

  function lineForm(id: number): { label: string; qty: string; unit: string } {
    return lineForms[id] ?? { label: '', qty: '', unit: '' };
  }

  function typeLine(id: number, field: 'label' | 'qty' | 'unit', value: string): void {
    lineForms[id] = { ...lineForm(id), [field]: value };
    delete rowErrors[id];
  }

  /**
   * Add a line to a DRAFT claim: its amount becomes its lines' total. Refused for a blank label, a
   * quantity that is not a whole number of at least 1, a unit amount with more than two decimals, a
   * claim that is not a DRAFT, due in a closed period or locked by another user.
   */
  async function addLine(claim: Claim): Promise<void> {
    if (changing === claim.id) return;
    delete rowErrors[claim.id];
    const f = lineForm(claim.id);
    const label = f.label.trim();
    const qty = f.qty.trim();
    const unit = f.unit.trim();
    if (label === '') {
      rowErrors[claim.id] = 'A line needs a label.';
      return;
    }
    if (!/^\d+$/.test(qty) || Number(qty) < 1) {
      rowErrors[claim.id] = 'A quantity is a whole number of at least 1.';
      return;
    }
    if (!/^\d+(\.\d{1,2})?$/.test(unit)) {
      rowErrors[claim.id] = 'A unit amount is a number with up to two decimals.';
      return;
    }
    changing = claim.id;
    try {
      const added = await postJson<{ claim: Claim; lines: string[] }>(`${sheetBase}/claims/${claim.id}/lines`, { label, qty, unit });
      delete lineForms[claim.id];
      onlined(claim.id, added.lines);
      onsaved(added.claim);
    } catch (err) {
      // the refusal is shown on the row; an earlier refusal of the form does not stay showing
      error = '';
      rowErrors[claim.id] =
        err instanceof HttpError && err.status === 403
          ? 'Your role may not edit a claim.'
          : err instanceof HttpError && err.status === 423 && err.body !== null
          ? 'Another user is editing this claim: it is locked until they save or cancel.'
          : err instanceof HttpError && err.status === 423
          ? 'A claim due in a closed period cannot be changed.'
          : err instanceof HttpError && err.status === 409
          ? 'Only a DRAFT claim takes lines.'
          : err instanceof HttpError && err.status === 400
          ? 'Check the line: a label, a quantity of at least 1 and a unit amount with two decimals.'
          : 'The line could not be added.';
    } finally {
      changing = null;
    }
  }

  /** The comment typed for each claim, by claim id. */
  let commentTexts = $state<Record<number, string>>({});

  /** Comment a claim; a blank comment is refused. */
  async function addComment(claim: Claim): Promise<void> {
    if (changing === claim.id) return;
    delete rowErrors[claim.id];
    const text = (commentTexts[claim.id] ?? '').trim();
    if (text === '') {
      rowErrors[claim.id] = 'A comment cannot be empty.';
      return;
    }
    changing = claim.id;
    try {
      oncommented(claim.id, await postJson<string[]>(`${sheetBase}/claims/${claim.id}/comments`, { text }));
      delete commentTexts[claim.id];
    } catch (err) {
      // the refusal is shown on the row; an earlier refusal of the form does not stay showing
      error = '';
      rowErrors[claim.id] =
        err instanceof HttpError && err.status === 403
          ? 'Your role may not comment a claim.'
          : err instanceof HttpError && err.status === 423
          ? 'The sheet is archived.'
          : err instanceof HttpError && err.status === 409
          ? 'The sheet is shown as of a date; nothing can be changed.'
          : 'The comment could not be added.';
    } finally {
      changing = null;
    }
  }

  /** The void reason chosen for each claim, by claim id. */
  let voidChoices = $state<Record<number, string>>({});

  /** The person chosen to move each claim to, by claim id. */
  let reassignTo = $state<Record<number, string>>({});

  const others = $derived(people.filter((p) => p.id !== personId));

  /** Move a claim to the chosen person; only a steward may, and only a DRAFT, OPEN or PENDING claim. */
  async function reassign(claim: Claim): Promise<void> {
    if (changing === claim.id) return;
    delete rowErrors[claim.id];
    const to = reassignTo[claim.id] ?? '';
    if (to === '') {
      rowErrors[claim.id] = 'Choose the person to move the claim to.';
      return;
    }
    changing = claim.id;
    try {
      const moved = await postJson<Claim>(`${sheetBase}/claims/${claim.id}/reassign`, { personId: Number(to) });
      delete reassignTo[claim.id];
      onreassigned(moved);
    } catch (err) {
      // the refusal is shown on the row; an earlier refusal of the form does not stay showing
      error = '';
      rowErrors[claim.id] =
        err instanceof HttpError && err.status === 403
          ? 'Your role may not move a claim to another person.'
          : err instanceof HttpError && err.status === 409
          ? `A ${claim.status} claim cannot be moved to another person.`
          : err instanceof HttpError && err.status === 423
          ? 'The claim is due in a closed period.'
          : err instanceof HttpError && err.status === 422
          ? 'That person is retired before the claim\'s date.'
          : 'The claim could not be moved.';
    } finally {
      changing = null;
    }
  }

  function due(claim: Claim): string {
    const rounding = roundingOf(claim, policyDate, today, correctedDate, roundingOn);
    const due = claimDueNowCents(claim, rateFor(claim.date, claim.seq), floorOn(claim.date), { today, latePctOn, grace: graceFor(claim) }, rounding);
    return due === null ? 'n/a' : formatCents(due);
  }

  /** The date of the person's claim with a number, or null when there is none. */
  function correctedDate(number: string): string | null {
    return claims.find((c) => c.number === number)?.date ?? null;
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

  /** The error shown on a claim's row after a refused status change, by claim id. */
  let rowErrors = $state<Record<number, string>>({});
  let changing = $state<number | null>(null);

  /** The reason typed for rejecting a pending claim, by claim id. */
  let rejectReasons = $state<Record<number, string>>({});

  async function changeStatus(claim: Claim, action: 'open' | 'settle' | 'void' | 'approve' | 'reject' | 'review' | 'delete' | 'restore'): Promise<void> {
    if (changing === claim.id) return;
    delete rowErrors[claim.id];
    const reason = (rejectReasons[claim.id] ?? '').trim();
    if (action === 'reject' && reason === '') {
      rowErrors[claim.id] = 'Give a reason to reject the claim.';
      return;
    }
    const voidReason = voidChoices[claim.id] ?? '';
    if (action === 'void' && voidReasons.length > 0 && !voidReasons.includes(voidReason)) {
      rowErrors[claim.id] = 'Choose a reason from the list to void the claim.';
      return;
    }
    const settleOn = action === 'settle' ? (settleDates[claim.id] ?? '').trim() : '';
    if (settleOn !== '' && !/^\d{4}-\d{2}-\d{2}$/.test(settleOn)) {
      rowErrors[claim.id] = 'Give the date to settle the claim as of (YYYY-MM-DD).';
      return;
    }
    changing = claim.id;
    try {
      const body = action === 'reject' ? { reason } : action === 'void' && voidReason !== '' ? { reason: voidReason }
        : settleOn !== '' ? { on: settleOn } : {};
      onsaved(await postJson<Claim>(`${sheetBase}/claims/${claim.id}/${action}`, body));
      if (action === 'settle') delete settleDates[claim.id];
      if (action === 'reject') delete rejectReasons[claim.id];
      if (action === 'void') delete voidChoices[claim.id];
    } catch (err) {
      // the refusal is shown on the row; an earlier refusal of the form does not stay showing
      error = '';
      rowErrors[claim.id] =
        err instanceof HttpError && err.status === 403 && action === 'review'
          ? 'Only a steward may review a claim.'
          : err instanceof HttpError && err.status === 403 && (action === 'approve' || action === 'reject')
          ? 'Only a steward or the person\'s approver may approve or reject a pending claim, and its opener may not approve it.'
          : err instanceof HttpError && err.status === 400 && action === 'reject'
          ? 'Give a reason to reject the claim.'
          : err instanceof HttpError && err.status === 400 && action === 'void'
          ? 'Choose a reason from the list to void the claim.'
          : err instanceof HttpError && err.status === 423
          ? 'The claim is due in a closed period.'
          : err instanceof HttpError && err.status === 422
          ? 'The claim\'s due is above the proof threshold: add a proof (one of each kind the sheet lists) first.'
          : err instanceof HttpError && err.status === 409 && action === 'restore' && claim.status === 'DELETED'
          ? 'A deleted claim can be restored only on the day it was deleted.'
          : err instanceof HttpError && err.status === 409 && action === 'open' && claim.status === 'DRAFT'
          ? 'The person already has as many open claims in this claim\'s period as it allows.'
          : err instanceof HttpError && err.status === 409 && action === 'delete'
          ? 'Only a DRAFT claim can be deleted.'
          : err instanceof HttpError && err.status === 409 && action === 'settle' && deferred(claim, today)
          ? `The claim is deferred until ${claim.deferredUntil}: it cannot be settled before then.`
          : err instanceof HttpError && err.status === 400 && action === 'settle' && settleOn !== ''
          ? 'A claim cannot be settled as of a date after today.'
          : err instanceof HttpError && err.status === 409 && action === 'settle' && settleOn !== '' && claim.status === 'OPEN'
          ? `The claim did not exist on ${settleOn}.`
          : err instanceof HttpError && err.status === 409
          ? `A ${claim.status} claim cannot be changed that way.`
          : err instanceof HttpError && err.status === 403
            ? action === 'settle'
              ? 'You may not settle this claim: your role may not, or you opened it.'
              : `Your role may not ${action} a claim.`
            : 'The claim could not be changed.';
    } finally {
      changing = null;
    }
  }

  /** Re-settle a SETTLED claim at today's figure; only a steward may, and not in a closed period. */
  /** The date typed to settle each claim as of, by claim id ('' or absent: the sheet's today). */
  let settleDates = $state<Record<number, string>>({});
  /** The date typed to defer each claim until, by claim id. */
  let deferDates = $state<Record<number, string>>({});
  /** The kind chosen for each claim's next proof ('' or absent: none chosen, a receipt). */
  let proofKinds = $state<Record<number, string>>({});

  /** Defer an OPEN claim until a date after the sheet's today; not in a closed period. */
  async function defer(claim: Claim): Promise<void> {
    if (changing === claim.id) return;
    delete rowErrors[claim.id];
    const until = (deferDates[claim.id] ?? '').trim();
    if (!/^\d{4}-\d{2}-\d{2}$/.test(until)) {
      rowErrors[claim.id] = 'Give the date to defer the claim until (YYYY-MM-DD).';
      return;
    }
    changing = claim.id;
    try {
      onsaved(await postJson<Claim>(`${sheetBase}/claims/${claim.id}/defer`, { until }));
      delete deferDates[claim.id];
    } catch (err) {
      rowErrors[claim.id] =
        err instanceof HttpError && err.status === 423
          ? 'The claim is due in a closed period.'
          : err instanceof HttpError && err.status === 409
          ? 'Only an OPEN claim can be deferred.'
          : err instanceof HttpError && err.status === 400
          ? 'A claim is deferred to a date after today.'
          : 'The claim could not be deferred.';
    } finally {
      changing = null;
    }
  }

  /** Each claim's timeline as last shown: its audit lines, newest first (absent: not shown). */
  let timelines = $state<Record<number, string[]>>({});

  /** Show the claim's timeline, re-read from the audit file each time it is asked for. */
  async function showTimeline(claim: Claim): Promise<void> {
    delete timelines[claim.id];
    delete rowErrors[claim.id];
    try {
      timelines[claim.id] = await getJson<string[]>(`${sheetBase}/claims/${claim.id}/timeline`);
    } catch {
      rowErrors[claim.id] = 'The claim\'s timeline could not be read.';
    }
  }

  /** Remind an OPEN or PENDING claim; once per sheet's today. */
  async function remind(claim: Claim): Promise<void> {
    if (changing === claim.id) return;
    delete rowErrors[claim.id];
    changing = claim.id;
    try {
      onsaved(await postJson<Claim>(`${sheetBase}/claims/${claim.id}/remind`, {}));
    } catch (err) {
      rowErrors[claim.id] =
        err instanceof HttpError && err.status === 409
          ? claim.status === 'OPEN' || claim.status === 'PENDING'
            ? 'The claim was already reminded today.'
            : 'Only an OPEN or PENDING claim can be reminded.'
          : err instanceof HttpError && err.status === 403
          ? 'Your role may not remind a claim.'
          : 'The claim could not be reminded.';
    } finally {
      changing = null;
    }
  }

  /** Waive an OPEN or PENDING claim's late charge; only a steward may, and only once. */
  async function waive(claim: Claim): Promise<void> {
    if (changing === claim.id) return;
    delete rowErrors[claim.id];
    changing = claim.id;
    try {
      onsaved(await postJson<Claim>(`${sheetBase}/claims/${claim.id}/waive`, {}));
    } catch (err) {
      rowErrors[claim.id] =
        err instanceof HttpError && err.status === 403
          ? 'Only a steward may waive a claim\'s late charge.'
          : err instanceof HttpError && err.status === 409
          ? claim.waived
            ? 'The claim\'s late charge was already waived.'
            : 'Only an OPEN or PENDING claim\'s late charge can be waived.'
          : 'The claim\'s late charge could not be waived.';
    } finally {
      changing = null;
    }
  }

  /** Hold an OPEN or PENDING claim, or release it when held. */
  async function hold(claim: Claim): Promise<void> {
    if (changing === claim.id) return;
    delete rowErrors[claim.id];
    changing = claim.id;
    try {
      onsaved(await postJson<Claim>(`${sheetBase}/claims/${claim.id}/hold`, {}));
    } catch (err) {
      rowErrors[claim.id] =
        err instanceof HttpError && err.status === 409
          ? 'Only an OPEN or PENDING claim can be held or released.'
          : 'The claim could not be held or released.';
    } finally {
      changing = null;
    }
  }

  /** The user typed to assign each claim's review to, by claim id. */
  let reviewUsers = $state<Record<number, string>>({});

  /** Assign a REVIEW claim's review to a user; only a steward may. */
  async function assignReview(claim: Claim): Promise<void> {
    if (changing === claim.id) return;
    delete rowErrors[claim.id];
    const user = (reviewUsers[claim.id] ?? '').trim();
    if (user === '') {
      rowErrors[claim.id] = 'Give the user to assign the review to.';
      return;
    }
    changing = claim.id;
    try {
      onsaved(await postJson<Claim>(`${sheetBase}/claims/${claim.id}/review-assign`, { user }));
    } catch (err) {
      rowErrors[claim.id] =
        err instanceof HttpError && err.status === 403
          ? 'Only a steward can assign a claim\'s review.'
          : err instanceof HttpError && err.status === 409
            ? 'Only a REVIEW claim\'s review can be assigned.'
            : 'The claim\'s review could not be assigned.';
    } finally {
      changing = null;
    }
  }

  /** The new date typed to re-date each claim, by claim id. */
  let redateDates = $state<Record<number, string>>({});

  /** Re-date an OPEN or PENDING claim; only a steward may, not after retirement nor in a closed period. */
  async function redate(claim: Claim): Promise<void> {
    if (changing === claim.id) return;
    delete rowErrors[claim.id];
    const date = (redateDates[claim.id] ?? '').trim();
    if (!/^\d{4}-\d{2}-\d{2}$/.test(date)) {
      rowErrors[claim.id] = 'Give the new date of the claim (YYYY-MM-DD).';
      return;
    }
    changing = claim.id;
    try {
      onsaved(await postJson<Claim>(`${sheetBase}/claims/${claim.id}/redate`, { date }));
      delete redateDates[claim.id];
    } catch (err) {
      // the refusal is shown on the row; an earlier refusal of the form does not stay showing
      error = '';
      rowErrors[claim.id] =
        err instanceof HttpError && err.status === 403
          ? 'Only a steward can re-date a claim.'
          : err instanceof HttpError && err.status === 423
          ? 'The claim is due in a closed period.'
          : err instanceof HttpError && err.status === 422
          ? 'The new date is after the person\'s retirement.'
          : err instanceof HttpError && err.status === 409
          ? 'Only an OPEN or PENDING claim can be re-dated.'
          : 'The claim could not be re-dated.';
    } finally {
      changing = null;
    }
  }

  /** The new due-by typed for each claim, by claim id. */
  let dueByDates = $state<Record<number, string>>({});

  /** Set a DRAFT, OPEN or PENDING claim's due-by directly; only a steward may. It stays as set. */
  async function setDueBy(claim: Claim): Promise<void> {
    if (changing === claim.id) return;
    delete rowErrors[claim.id];
    const date = (dueByDates[claim.id] ?? '').trim();
    if (!/^\d{4}-\d{2}-\d{2}$/.test(date)) {
      rowErrors[claim.id] = 'Give the new due-by of the claim (YYYY-MM-DD).';
      return;
    }
    changing = claim.id;
    try {
      onsaved(await postJson<Claim>(`${sheetBase}/claims/${claim.id}/due-by`, { date }));
      delete dueByDates[claim.id];
    } catch (err) {
      error = '';
      rowErrors[claim.id] =
        err instanceof HttpError && err.status === 403
          ? 'Only a steward can set a claim\'s due-by.'
          : err instanceof HttpError && err.status === 423
          ? 'The due-by is in a closed period.'
          : err instanceof HttpError && err.status === 409
          ? 'Only a DRAFT, OPEN or PENDING claim can have its due-by set.'
          : 'The due-by could not be set.';
    } finally {
      changing = null;
    }
  }

  /** The amount typed to split off each claim, by claim id. */
  let splitAmounts = $state<Record<number, string>>({});

  /**
   * Split an amount off an OPEN claim: it keeps the rest, and a new OPEN claim with the amount split
   * off is listed first under the person.
   */
  async function split(claim: Claim): Promise<void> {
    if (changing === claim.id) return;
    delete rowErrors[claim.id];
    const amount = (splitAmounts[claim.id] ?? '').trim();
    if (!/^\d+(\.\d{1,2})?$/.test(amount) || cents(amount) <= 0 || cents(amount) >= cents(claim.amount)) {
      rowErrors[claim.id] = 'Split off an amount more than 0.00 and less than the claim\'s amount.';
      return;
    }
    changing = claim.id;
    try {
      const result = await postJson<{ original: Claim; created: Claim }>(`${sheetBase}/claims/${claim.id}/split`, { amount });
      delete splitAmounts[claim.id];
      onsaved(result.original);
      onsaved(result.created);
    } catch (err) {
      rowErrors[claim.id] =
        err instanceof HttpError && err.status === 423
          ? 'The claim is due in a closed period.'
          : err instanceof HttpError && err.status === 409
          ? 'Only an OPEN claim that is not deferred can be split.'
          : err instanceof HttpError && err.status === 403
          ? 'Your role may not open a claim, so it may not split one.'
          : err instanceof HttpError && err.status === 400
          ? 'Split off an amount more than 0.00 and less than the claim\'s amount.'
          : 'The claim could not be split.';
    } finally {
      changing = null;
    }
  }

  /** The amount typed to settle part of each claim, by claim id. */
  let settlePartAmounts = $state<Record<number, string>>({});

  /**
   * Settle part of an OPEN claim: the amount is split off as a split does and the new claim is settled
   * at once by the signed-in user (PENDING when the clerk limit says so), all or nothing.
   */
  async function settlePart(claim: Claim): Promise<void> {
    if (changing === claim.id) return;
    delete rowErrors[claim.id];
    const amount = (settlePartAmounts[claim.id] ?? '').trim();
    if (!/^\d+(\.\d{1,2})?$/.test(amount) || cents(amount) <= 0 || cents(amount) >= cents(claim.amount)) {
      rowErrors[claim.id] = 'Settle an amount more than 0.00 and less than the claim\'s amount.';
      return;
    }
    changing = claim.id;
    try {
      const result = await postJson<{ original: Claim; created: Claim }>(`${sheetBase}/claims/${claim.id}/settle-part`, { amount });
      delete settlePartAmounts[claim.id];
      onsaved(result.original);
      onsaved(result.created);
    } catch (err) {
      rowErrors[claim.id] =
        err instanceof HttpError && err.status === 423
          ? 'The claim is due in a closed period.'
          : err instanceof HttpError && err.status === 409
          ? 'Only an OPEN claim that is not deferred can be part-settled.'
          : err instanceof HttpError && err.status === 422
          ? 'The claim\'s due is above the proof threshold: add a proof (one of each kind the sheet lists) first.'
          : err instanceof HttpError && err.status === 403
          ? 'You may not settle part of this claim: your role may not open or settle, or you opened or last edited it.'
          : err instanceof HttpError && err.status === 400
          ? 'Settle an amount more than 0.00 and less than the claim\'s amount.'
          : 'Part of the claim could not be settled.';
    } finally {
      changing = null;
    }
  }

  /** Raise a claim's proofs count by one; not on a SETTLED or VOID claim, nor in a closed period. */
  async function addProof(claim: Claim): Promise<void> {
    if (changing === claim.id) return;
    delete rowErrors[claim.id];
    changing = claim.id;
    try {
      const kind = proofKinds[claim.id] ?? '';
      onsaved(await postJson<Claim>(`${sheetBase}/claims/${claim.id}/proof`, kind === '' ? {} : { kind }));
      delete proofKinds[claim.id];
    } catch (err) {
      rowErrors[claim.id] =
        err instanceof HttpError && err.status === 423
          ? 'The claim is due in a closed period.'
          : err instanceof HttpError && err.status === 409
          ? `A ${claim.status} claim takes no more proofs.`
          : 'The proof could not be added.';
    } finally {
      changing = null;
    }
  }

  async function resettle(claim: Claim): Promise<void> {
    if (changing === claim.id) return;
    delete rowErrors[claim.id];
    changing = claim.id;
    try {
      onsaved(await postJson<Claim>(`${sheetBase}/claims/${claim.id}/resettle`, {}));
    } catch (err) {
      // the refusal is shown on the row; an earlier refusal of the form does not stay showing
      error = '';
      rowErrors[claim.id] =
        err instanceof HttpError && err.status === 403
          ? 'Only a steward may re-settle a claim.'
          : err instanceof HttpError && err.status === 423
          ? 'The claim is due in a closed period.'
          : err instanceof HttpError && err.status === 409
          ? 'Only a SETTLED claim can be re-settled.'
          : 'The claim could not be re-settled.';
    } finally {
      changing = null;
    }
  }

  const sheetBase = $derived(`/api/sheets/${encodeURIComponent(sheet)}`);

  /** The amount typed in each claim's row, by claim id. */
  let inlineAmounts = $state<Record<number, string>>({});

  /**
   * Save a new amount for a DRAFT claim from its row: the claim form's edit, keeping the claim's date,
   * note and correction, so it is refused for the same reasons; a refusal shows on the claim.
   */
  async function saveInline(claim: Claim): Promise<void> {
    if (changing === claim.id) return;
    delete rowErrors[claim.id];
    const typed = (inlineAmounts[claim.id] ?? '').trim();
    if (!validClaimAmount(typed)) {
      rowErrors[claim.id] = 'An amount is a number with up to two decimals (negative for a correction).';
      return;
    }
    const corrects = claim.corrects === null ? '' : String(claim.corrects).trim();
    const negative = typed.startsWith('-') && cents(typed) < 0;
    if (negative && corrects === '') {
      rowErrors[claim.id] = 'A negative amount is a correction: edit the claim to give the settled claim it corrects.';
      return;
    }
    if (!negative && corrects !== '') {
      rowErrors[claim.id] = 'Only a claim with a negative amount corrects another.';
      return;
    }
    if (claim.status !== 'DRAFT') {
      rowErrors[claim.id] = `A ${claim.status} claim cannot be edited; void it and add a new one.`;
      return;
    }
    changing = claim.id;
    try {
      const saved = await putJson<Claim>(`${sheetBase}/claims/${claim.id}`, {
        amount: typed, date: claim.date, note: claim.note, corrects, ref: claim.ref ?? '', tags: (claim.tags ?? []).join(','),
      });
      delete inlineAmounts[claim.id];
      if (editingId === claim.id) resetForm();
      onsaved(saved);
    } catch (err) {
      // the refusal is shown on the row; an earlier refusal of the form does not stay showing
      error = '';
      rowErrors[claim.id] =
        err instanceof HttpError && err.status === 403
          ? 'Your role may not edit a claim.'
          : err instanceof HttpError && err.status === 423 && err.body !== null
          ? 'Another user is editing this claim: it is locked until they save or cancel.'
          : err instanceof HttpError && err.status === 423
          ? 'A claim due in a closed period cannot be changed.'
          : err instanceof HttpError && err.status === 409 && refUsed(err)
          ? 'The claim\'s reference is already used on the sheet.'
          : err instanceof HttpError && err.status === 409
          ? 'Only a DRAFT claim can be edited; void it and add a new one.'
          : err instanceof HttpError && err.status === 422
          ? 'The person is retired: a claim dated after their retirement date is refused.'
          : err instanceof HttpError && err.status === 400
          ? 'Check the amount.'
          : 'The claim could not be saved.';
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
  }

  function fillEditor(claim: Claim): void {
    editingId = claim.id;
    amount = claim.amount;
    date = claim.date;
    note = claim.note;
    corrects = claim.corrects === null ? '' : claim.corrects;
    ref = claim.ref ?? '';
    tags = (claim.tags ?? []).join(', ');
  }

  // the editor this user left open (their lock on a draft) opens again when the sheet is loaded
  untrack(() => {
    const mine = claims.find((c) => c.status === 'DRAFT' && session.user !== null && c.lockedBy === session.user);
    if (mine) fillEditor(mine);
  });

  /**
   * Open a claim's editor: the server locks the claim for every other user. Refused on the claim when
   * it cannot be edited (not a draft, in a closed period), is locked by another user, or the user's
   * role may change nothing; a refusal takes no lock and leaves any open editor as it is.
   */
  async function openEditor(claim: Claim): Promise<void> {
    if (changing === claim.id) return;
    delete rowErrors[claim.id];
    if (claim.status !== 'DRAFT') {
      // only a draft can be edited: an open claim is voided and added again instead
      if (editingId === claim.id) resetForm();
      error = '';
      rowErrors[claim.id] = `A ${claim.status} claim cannot be edited; void it and add a new one.`;
      return;
    }
    changing = claim.id;
    try {
      await postJson<void>(`${sheetBase}/claims/${claim.id}/lock`, {});
      fillEditor(claim);
      error = '';
    } catch (err) {
      // the refusal is shown on the row; an earlier refusal of the form does not stay showing
      error = '';
      rowErrors[claim.id] =
        err instanceof HttpError && err.status === 403
          ? 'Your role may not edit a claim.'
          : err instanceof HttpError && err.status === 423 && err.body !== null
          ? 'Another user is editing this claim: it is locked until they save or cancel.'
          : err instanceof HttpError && err.status === 423
          ? 'The claim is due in a closed period: it cannot be edited.'
          : err instanceof HttpError && err.status === 409
          ? 'Only a DRAFT claim can be edited; void it and add a new one.'
          : 'The claim\'s editor could not be opened.';
    } finally {
      changing = null;
    }
  }

  function cancel(): void {
    const id = editingId;
    if (id !== null) {
      delete rowErrors[id];
      // let go of the lock; the editor closes whatever the answer
      postJson<void>(`${sheetBase}/claims/${id}/unlock`, {}).catch(() => undefined);
    }
    resetForm();
    error = '';
  }

  /** Whether a refusal is for a reference already used on the sheet. */
  function refUsed(err: HttpError): boolean {
    return (err.body as { error?: string } | null)?.error === 'ref';
  }

  /** The template chosen on this row ('' when none). */
  let templateChoice = $state('');

  /** Add a DRAFT claim from the chosen template, as the claim form adds one with no date. */
  async function addFromTemplate(): Promise<void> {
    if (saving) return;
    error = '';
    if (templateChoice === '') {
      error = 'Choose a template.';
      return;
    }
    saving = true;
    try {
      onsaved(await postJson<Claim>(`${sheetBase}/people/${personId}/claims/from-template`, { name: templateChoice }));
    } catch (err) {
      error =
        err instanceof HttpError && err.status === 423
          ? 'A claim due in a closed period cannot be added or changed.'
          : err instanceof HttpError && err.status === 422
          ? 'The person is retired: a claim dated after their retirement date is refused.'
          : err instanceof HttpError && err.status === 404
          ? 'That template is no longer on the sheet.'
          : 'The claim could not be added from the template.';
    } finally {
      saving = false;
    }
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    // a second submit before the first has answered is dropped, so it stores one claim, not two
    if (saving) return;
    error = '';
    // submitting the form is the next action: no earlier refusal on a claim row stays showing
    for (const id of Object.keys(rowErrors)) delete rowErrors[Number(id)];
    if (!validClaimAmount(amount)) {
      error = 'An amount is a number with up to two decimals (negative for a correction).';
      return;
    }
    const negative = amount.trim().startsWith('-') && cents(amount) < 0;
    if (negative && !/^\S+$/.test(corrects.trim())) {
      error = 'A negative amount is a correction: give the number of the settled claim it corrects.';
      return;
    }
    if (!negative && corrects.trim() !== '') {
      error = 'Only a claim with a negative amount corrects another; leave "Corrects" blank.';
      return;
    }
    saving = true;
    try {
      const body = { amount: amount.trim(), date: date.trim(), note, corrects: corrects.trim(), ref: ref.trim(), tags };
      const saved =
        editingId === null
          ? await postJson<Claim>(`${sheetBase}/people/${personId}/claims`, body)
          : await putJson<Claim>(`${sheetBase}/claims/${editingId}`, body);
      onsaved(saved);
      resetForm();
    } catch (err) {
      if (editingId !== null && err instanceof HttpError && err.status === 423 && err.body !== null) {
        rowErrors[editingId] = 'Another user is editing this claim: it is locked until they save or cancel.';
        return;
      }
      if (err instanceof HttpError && err.status === 409 && refUsed(err)) {
        error = 'That reference is already used on the sheet (case does not matter); nothing was saved.';
        return;
      }
      if (editingId !== null && err instanceof HttpError && err.status === 409) {
        // the claim is no longer a draft (another user opened it): refused on the claim
        rowErrors[editingId] = 'Only a DRAFT claim can be edited; void it and add a new one.';
        return;
      }
      error =
        err instanceof HttpError && err.status === 423
          ? 'A claim due in a closed period cannot be added or changed.'
          : err instanceof HttpError && err.status === 422
          ? 'The person is retired: a claim dated after their retirement date is refused.'
          : err instanceof HttpError && err.status === 400 && cents(amount) < 0
          ? 'A correction must name, by number, a SETTLED claim of this person.'
          : err instanceof HttpError && err.status === 400
          ? 'Check the amount and the date (YYYY-MM-DD).'
          : 'The claim could not be saved.';
      // a refused save closes the editor and lets go of its lock (the refusal still shows), so the
      // form is back to adding and a reload does not reopen the refused edit
      if (editingId !== null) {
        const refusal = error;
        cancel();
        error = refusal;
      }
    } finally {
      saving = false;
    }
  }
</script>

<p>
  <select data-testid="claim-template-select" aria-label="Claim template" bind:value={templateChoice}
    onchange={() => (error = '')}>
    <option value="">Template…</option>
    {#each templates as t (t.name)}<option value={t.name}>{t.name}</option>{/each}
  </select>
  <button type="button" data-testid="claim-template-add" disabled={saving} onclick={addFromTemplate}>Add from template</button>
</p>

<form data-testid="claim-form" onsubmit={submit}>
  <label>Amount <input data-testid="claim-form-amount" bind:value={amount} oninput={() => (error = '')} /></label>
  <label>
    Date
    <input data-testid="claim-form-date" placeholder="YYYY-MM-DD" bind:value={date} oninput={() => (error = '')} />
  </label>
  <label>Note <input data-testid="claim-form-note" bind:value={note} oninput={() => (error = '')} /></label>
  <label>
    Corrects #
    <input data-testid="claim-form-corrects" placeholder="for a negative amount" bind:value={corrects} oninput={() => (error = '')} />
  </label>
  <label>Reference <input data-testid="claim-form-ref" bind:value={ref} oninput={() => (error = '')} /></label>
  <label>Tags <input data-testid="claim-form-tags" placeholder="comma separated" bind:value={tags} oninput={() => (error = '')} /></label>
  <button type="submit" data-testid="claim-form-submit" disabled={saving}>
    {editingId === null ? 'Add claim' : 'Save claim'}
  </button>
  {#if error}<p data-testid="claim-form-error" role="alert">{error}</p>{/if}
</form>

<ul data-testid="claims-list">
  {#each claims as claim (claim.id)}
    <li data-testid="claim-row-{claim.id}">
      <input type="checkbox" data-testid="claim-select" aria-label="Select claim" checked={isSelected(claim.id)}
        onchange={(e) => onselect(claim.id, e.currentTarget.checked)} />
      <span>#<span data-testid="claim-number">{claim.number ?? ''}</span></span>
      <span data-testid="claim-amount">{figure(claim.amount)}</span>
      <span data-testid="claim-date">{claim.date}</span>
      <span>Period <span data-testid="claim-period">{periodFor(claim.dueBy)}</span></span>
      <span>Policy <span data-testid="claim-policy">{policyOn?.(claim.date) ?? 0}</span></span>
      <span data-testid="claim-note">{claim.note}</span>
      <ol data-testid="claim-lines">
        {#each lines[claim.id] ?? [] as line, i (i)}<li data-testid="claim-lines-line">{line}</li>{/each}
      </ol>
      <input data-testid="claim-line-label" aria-label="Line label" placeholder="label"
        value={lineForm(claim.id).label} oninput={(e) => typeLine(claim.id, 'label', e.currentTarget.value)} />
      <input data-testid="claim-line-qty" aria-label="Line quantity" placeholder="qty"
        value={lineForm(claim.id).qty} oninput={(e) => typeLine(claim.id, 'qty', e.currentTarget.value)} />
      <input data-testid="claim-line-unit" aria-label="Line unit amount" placeholder="unit"
        value={lineForm(claim.id).unit} oninput={(e) => typeLine(claim.id, 'unit', e.currentTarget.value)} />
      <button type="button" data-testid="claim-line-add" disabled={changing === claim.id} onclick={() => addLine(claim)}>Add line</button>
      <span>Shared with <span data-testid="claim-shares">{sharesShown(claim)}</span></span>
      <select data-testid="claim-share-select" aria-label="Share with"
        value={shareForm(claim.id).personId}
        onchange={(e) => typeShare(claim.id, 'personId', e.currentTarget.value)}>
        <option value="">Share with…</option>
        {#each people as other (other.id)}<option value={String(other.id)}>{other.name}</option>{/each}
      </select>
      <input data-testid="claim-share-pct" aria-label="Share percent" placeholder="share %"
        value={shareForm(claim.id).pct} oninput={(e) => typeShare(claim.id, 'pct', e.currentTarget.value)} />
      <button type="button" data-testid="claim-share-add" disabled={changing === claim.id} onclick={() => addShare(claim)}>Share</button>
      <span>Ref <span data-testid="claim-ref">{claim.ref ?? ''}</span></span>
      <span>Tags <span data-testid="claim-tags">{(claim.tags ?? []).join(', ')}</span></span>
      <span>Corrects #<span data-testid="claim-corrects">{claim.corrects ?? ''}</span></span>
      <span data-testid="claim-status">{claim.status}</span>
      <span>Reviewer <span data-testid="claim-review-assigned">{claim.reviewAssigned ?? ''}</span></span>
      <input data-testid="claim-review-user" aria-label="Reviewer" placeholder="user"
        value={reviewUsers[claim.id] ?? ''}
        oninput={(e) => { reviewUsers[claim.id] = e.currentTarget.value; delete rowErrors[claim.id]; }} />
      <button type="button" data-testid="claim-review-assign" disabled={changing === claim.id} onclick={() => assignReview(claim)}>Assign review</button>
      <span>Review late <span data-testid="claim-review-late">{reviewLate(claim, today, reviewSla) ? 'yes' : 'no'}</span></span>
      <span>Pending late <span data-testid="claim-pending-late">{pendingLate(claim, today, pendingSla) ? 'yes' : 'no'}</span></span>
      <span>Due <span data-testid="claim-due">{figure(due(claim))}</span></span>
      <span>Due by <span data-testid="claim-due-by">{dueBy(claim)}</span></span>
      <input data-testid="claim-due-by-new" aria-label="New due-by" placeholder="YYYY-MM-DD"
        value={dueByDates[claim.id] ?? ''}
        oninput={(e) => { dueByDates[claim.id] = e.currentTarget.value; delete rowErrors[claim.id]; }} />
      <button type="button" data-testid="claim-set-due-by" disabled={changing === claim.id} onclick={() => setDueBy(claim)}>Set due-by</button>
      <span>Overdue <span data-testid="claim-overdue">{overdue(claim, today, graceFor(claim)) ? 'yes' : 'no'}</span></span>
      <span>Waived <span data-testid="claim-waived">{claim.waived ? 'yes' : 'no'}</span></span>
      <button type="button" data-testid="claim-waive" disabled={changing === claim.id} onclick={() => waive(claim)}>Waive late charge</button>
      <span>Held <span data-testid="claim-held">{claim.held ? 'yes' : 'no'}</span></span>
      <button type="button" data-testid="claim-hold" disabled={changing === claim.id} onclick={() => hold(claim)}>{claim.held ? 'Release' : 'Hold'}</button>
      <span>Stated <span data-testid="claim-stated">{claim.stated ? 'yes' : 'no'}</span></span>
      <span>Opened by <span data-testid="claim-opened-by">{claim.openedBy ?? ''}</span></span>
      <span>Deferred <span data-testid="claim-deferred">{shownDeferred(claim, today) ? 'yes' : 'no'}</span></span>
      <span>until <span data-testid="claim-deferred-until">{claim.deferredUntil ?? ''}</span></span>
      <span>Split from #<span data-testid="claim-split-from">{claim.splitFrom ?? ''}</span></span>
      <span>Late entry <span data-testid="claim-late-entry">{claim.lateEntry ? 'yes' : 'no'}</span></span>
      <span>Proofs <span data-testid="claim-proofs">{claim.proofs ?? 0}</span>
        (receipts <span data-testid="claim-proofs-receipt">{(claim.proofs ?? 0) - (claim.proofsPhoto ?? 0)}</span>,
        photos <span data-testid="claim-proofs-photo">{claim.proofsPhoto ?? 0}</span>)</span>
      <select data-testid="claim-proof-kind" aria-label="Proof kind"
        value={proofKinds[claim.id] ?? ''}
        onchange={(e) => { proofKinds[claim.id] = e.currentTarget.value; delete rowErrors[claim.id]; }}>
        <option value="">kind: receipt</option>
        <option value="receipt">receipt</option>
        <option value="photo">photo</option>
      </select>
      <button type="button" data-testid="claim-proof" disabled={changing === claim.id} onclick={() => addProof(claim)}>Add proof</button>
      <input data-testid="claim-defer-date" aria-label="Defer until" placeholder="YYYY-MM-DD"
        value={deferDates[claim.id] ?? ''}
        oninput={(e) => { deferDates[claim.id] = e.currentTarget.value; delete rowErrors[claim.id]; }} />
      <span>Reminded <span data-testid="claim-reminded">{claim.remindedOn ?? ''}</span></span>
      <button type="button" data-testid="claim-remind" disabled={changing === claim.id} onclick={() => remind(claim)}>Remind</button>
      <button type="button" data-testid="claim-defer" disabled={changing === claim.id} onclick={() => defer(claim)}>Defer</button>
      <input data-testid="claim-date-new" aria-label="New date" placeholder="YYYY-MM-DD"
        value={redateDates[claim.id] ?? ''}
        oninput={(e) => { redateDates[claim.id] = e.currentTarget.value; delete rowErrors[claim.id]; }} />
      <button type="button" data-testid="claim-redate" disabled={changing === claim.id} onclick={() => redate(claim)}>Re-date</button>
      <input data-testid="claim-split-amount" aria-label="Amount to split off" placeholder="amount"
        value={splitAmounts[claim.id] ?? ''}
        oninput={(e) => { splitAmounts[claim.id] = e.currentTarget.value; delete rowErrors[claim.id]; }} />
      <button type="button" data-testid="claim-split" disabled={changing === claim.id} onclick={() => split(claim)}>Split</button>
      <input data-testid="claim-settle-part-amount" aria-label="Amount to settle" placeholder="amount"
        value={settlePartAmounts[claim.id] ?? ''}
        oninput={(e) => { settlePartAmounts[claim.id] = e.currentTarget.value; delete rowErrors[claim.id]; }} />
      <button type="button" data-testid="claim-settle-part" disabled={changing === claim.id} onclick={() => settlePart(claim)}>Settle part</button>
      <button type="button" data-testid="claim-open" disabled={changing === claim.id} onclick={() => changeStatus(claim, 'open')}>Open</button>
      <input data-testid="claim-settle-date" aria-label="Settle as of" placeholder="YYYY-MM-DD"
        value={settleDates[claim.id] ?? ''}
        oninput={(e) => { settleDates[claim.id] = e.currentTarget.value; delete rowErrors[claim.id]; }} />
      <button type="button" data-testid="claim-settle" disabled={changing === claim.id} onclick={() => changeStatus(claim, 'settle')}>Settle</button>
      <button type="button" data-testid="claim-resettle" disabled={changing === claim.id} onclick={() => resettle(claim)}>Re-settle</button>
      <button type="button" data-testid="claim-review" disabled={changing === claim.id} onclick={() => changeStatus(claim, 'review')}>Review</button>
      <button type="button" data-testid="claim-approve" disabled={changing === claim.id} onclick={() => changeStatus(claim, 'approve')}>Approve</button>
      <input data-testid="claim-reject-reason" aria-label="Reason to reject" placeholder="reason"
        value={rejectReasons[claim.id] ?? ''}
        oninput={(e) => { rejectReasons[claim.id] = e.currentTarget.value; delete rowErrors[claim.id]; }} />
      <button type="button" data-testid="claim-reject" disabled={changing === claim.id} onclick={() => changeStatus(claim, 'reject')}>Reject</button>
      {#if voidReasons.length > 0}
        <select data-testid="claim-void-reason" aria-label="Reason to void"
          value={voidChoices[claim.id] ?? ''}
          onchange={(e) => { voidChoices[claim.id] = e.currentTarget.value; delete rowErrors[claim.id]; }}>
          <option value="">Void reason…</option>
          {#each voidReasons as r (r)}<option value={r}>{r}</option>{/each}
        </select>
      {/if}
      <button type="button" data-testid="claim-void" disabled={changing === claim.id} onclick={() => changeStatus(claim, 'void')}>Void</button>
      <button type="button" data-testid="claim-delete" disabled={changing === claim.id} onclick={() => changeStatus(claim, 'delete')}>Delete</button>
      <button type="button" data-testid="claim-restore" disabled={changing === claim.id} onclick={() => changeStatus(claim, 'restore')}>Restore</button>
      <select data-testid="claim-reassign-to" aria-label="Move to"
        value={reassignTo[claim.id] ?? ''}
        onchange={(e) => { reassignTo[claim.id] = e.currentTarget.value; delete rowErrors[claim.id]; }}>
        <option value="">Move to…</option>
        {#each others as other (other.id)}<option value={String(other.id)}>{other.name}</option>{/each}
      </select>
      <button type="button" data-testid="claim-reassign" disabled={changing === claim.id} onclick={() => reassign(claim)}>Move</button>
      <input data-testid="claim-inline-amount" aria-label="New amount" placeholder="amount"
        value={inlineAmounts[claim.id] ?? ''}
        oninput={(e) => { inlineAmounts[claim.id] = e.currentTarget.value; delete rowErrors[claim.id]; }} />
      <button type="button" data-testid="claim-inline-save" disabled={changing === claim.id} onclick={() => saveInline(claim)}>Save amount</button>
      <button type="button" data-testid="claim-edit" onclick={() => openEditor(claim)}>Edit</button>
      {#if editingId === claim.id}
        <button type="button" data-testid="claim-cancel" onclick={cancel}>Cancel</button>
      {/if}
      <ol data-testid="claim-log">
        {#each claim.log ?? [] as line, i (i)}<li data-testid="claim-log-line">{line}</li>{/each}
      </ol>
      <button type="button" data-testid="claim-timeline" onclick={() => showTimeline(claim)}>Timeline</button>
      {#if timelines[claim.id]}
        <ol data-testid="claim-timeline-lines">
          {#each timelines[claim.id] as line, i (i)}<li data-testid="claim-timeline-line">{line}</li>{/each}
        </ol>
      {/if}
      <span>Batch <span data-testid="claim-batch">{settleBatches[claim.id] ?? ''}</span></span>
      <ol data-testid="claim-comments">
        {#each comments[claim.id] ?? [] as line, i (i)}<li data-testid="claim-comments-line">{line}</li>{/each}
      </ol>
      <input data-testid="claim-comment-text" aria-label="Comment" placeholder="comment"
        value={commentTexts[claim.id] ?? ''}
        oninput={(e) => { commentTexts[claim.id] = e.currentTarget.value; delete rowErrors[claim.id]; }} />
      <button type="button" data-testid="claim-comment-add" disabled={changing === claim.id} onclick={() => addComment(claim)}>Comment</button>
      {#if rowErrors[claim.id]}<p data-testid="claim-error" role="alert">{rowErrors[claim.id]}</p>{/if}
    </li>
  {/each}
</ul>
