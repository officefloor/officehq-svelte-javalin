<script lang="ts" module>
  import { cents, dueCents, holderPartCents, sharePart } from '../money';
  import { gradeOn, rateFor, type DatedGrade, type Rate } from './Rates.svelte';

  export type ClaimStatus = 'DRAFT' | 'OPEN' | 'PENDING' | 'SETTLED' | 'VOID' | 'DELETED' | 'REVIEW'; // REVIEW: opened above the review threshold, awaiting a steward's review; counted nowhere // DELETED: a deleted draft, counted nowhere
  export type Claim = { id: number; personId: number; amount: string; date: string; note: string; status: ClaimStatus;
    number: string | null; // given when settled or approved ("FY2026-1", or "P2-1"/"X-1" while period numbering is on); none before
    due: string | null; // the due frozen when it was settled; null when none was frozen (it stays live)
    openedBy: string | null; // the user who opened it; none for a draft; a voided claim keeps it
    stated: boolean; // bound to a figure by its person's last statement
    statedDue: string | null; // the figure it was bound to; null when unbound or it had none; 'n/a' when bound to none (its rate had ended)
    corrects: string | null; // a correction (a negative amount): the number of the settled claim it corrects
    listOrder: number; // its place in the list: the highest is listed first (a moved claim takes a new one)
    dueBy: string; // the date it is due by (yyyy-mm-dd), fixed when it was created from its person's own terms, else their grade's, else the sheet's
    log: string[]; // its status log, oldest first: "<STATUS> by <user> on <date> due=<due>"
    deferredUntil: string | null; // the date it is deferred until (yyyy-mm-dd); null when never deferred
    proofs: number; // its proofs count: one with a due above the proof threshold on its date needs one to be settled or approved
    photoProofs: number; // how many of its proofs are photos; the rest are receipts
    splitFrom: string | null; // the number of the claim it was split off; null for any other claim
    lockedBy: string | null; // the user whose open editor locks it for everyone else; null when unlocked
    lateEntry: boolean; // added while its period was soft-closed
    reminded: string | null; // the last sheet-today a reminder was written (yyyy-mm-dd); null when never reminded
    ref: string | null; // its external reference, unique on the sheet regardless of case; null when none
    tags: string | null; // its tags, lower-cased, sorted and comma separated ("a,b"); null when none
    voidReason: string | null; // the reason from the sheet's list it was voided with; null when none
    comments: string[]; // its comments, oldest first: "<user> on <date>: <text>"
    batch: number | null; // the number of the bulk settle batch that settled it; null when none
    lines: string[]; // its lines, in the order they were added: "<label> <qty> x <unit>"; its amount is their total
    pendingLate?: boolean; // PENDING, and its pending day plus the sheet's pending SLA is before the sheet's today
    reviewLate?: boolean; // REVIEW, and its review day plus the sheet's review SLA is before the sheet's today
    added?: number; // the number it took when it was added: a forward-only rate saved with a greater one does not apply to it
    held?: boolean; // held on its own: shown only; it still counts in every total
    waived?: boolean; // its late charge was waived by a steward: it bears none, whatever its overdue state
    shares?: Share[]; // the other people holding a share of it, in the order they were added
    reviewUser?: string | null; // the user a steward assigned its review to; kept once reviewed; null when none
  };
  // A person's share of a claim: the holder and their percent (two decimals).
  export type Share = { personId: number; name: string; share: string };

  /** A claim's tags, sorted; none when it has none. */
  export function tagsOf(claim: Claim): string[] {
    return claim.tags ? claim.tags.split(',') : [];
  }

  /** Claims in list order: newest first, a claim moved to another person counting as its newest. */
  export function byListOrder(a: Claim, b: Claim): number {
    return b.listOrder - a.listOrder;
  }

  /** Only open (OPEN or PENDING) and SETTLED claims count toward claimed and due; drafts and voided claims do not. */
  export function counts(claim: Claim): boolean {
    return isOpen(claim) || claim.status === 'SETTLED';
  }

  /**
   * The status a claim had at the end of `date` (yyyy-mm-dd), as its status log records it: its last
   * entry made on or before that date; undefined when it was added after.
   */
  export function statusAt(claim: Claim, date: string): ClaimStatus | undefined {
    let status: ClaimStatus | undefined;
    for (const line of claim.log) {
      const m = /^(\S+) by .* on (\d{4}-\d{2}-\d{2}) due=/.exec(line);
      if (m && m[2] <= date) status = m[1] as ClaimStatus;
    }
    return status;
  }

  /** A claim is open when OPEN, or PENDING a steward's approval (it is handled like an OPEN one). */
  export function isOpen(claim: Claim): boolean {
    return claim.status === 'OPEN' || claim.status === 'PENDING';
  }

  /** A dated setting's recorded values, each from its from-date (yyyy-mm-dd), oldest first. */
  export type Dated = { from: string; value: string }[];

  /** The value of a dated setting in force on a date: the latest from-date on or before it, else `start`. */
  export function valueOn(dated: Dated, date: string, start: string): string {
    let value = start;
    for (const d of dated) if (d.from <= date) value = d.value;
    return value;
  }

  /** A sheet's starting floor and late percent, in force before every from-date. */
  export const START_FLOOR = '1.00';
  // The kinds a proof may have; one added with none chosen is a receipt.
  export const PROOF_KINDS = ['receipt', 'photo'];
  export const START_LATE_PCT = '0.00';

  /**
   * What the sheet charges on an overdue claim: its late percents (the one in force on a claim's
   * date applies) and its today; and its policy date (the sheet's today when none is set), which
   * decides how a claim rounds unless a rounding mode (`rounding`: half-up or half-even, dated) is in
   * force on the date it rounds by.
   */
  export type Late = { pct: Dated; today: string; policyDate: string; grace: Record<string, Dated>; rounding?: Dated };

  /**
   * The date a claim is overdue after: its due-by plus the grace days of its person's grade in force
   * on the claim's date (`grades`, their dated grades) in force on that date (`late.grace`, each
   * grade's dated grace days; blank for none). The due-by shown on the claim is unchanged.
   */
  export function graceDueBy(claim: Claim, grades: DatedGrade[], late: Late): string {
    const grade = gradeOn(grades, claim.date);
    const days = grade === undefined ? '' : valueOn(late.grace[grade] ?? [], claim.date, '');
    return days === '' ? claim.dueBy : addDays(claim.dueBy, Number(days));
  }

  /**
   * The date a claim rounds by: for a correction, the date of the claim it corrects (found by number
   * among `personClaims`, its person's claims); otherwise its own date.
   */
  export function roundOn(claim: Claim, personClaims: Claim[]): string {
    if (claim.corrects === null) return claim.date;
    return personClaims.find((c) => c.number === claim.corrects)?.date ?? claim.date;
  }

  /**
   * A claim's due in cents: the one frozen when it was settled, otherwise the figure its person's
   * last statement bound it to, otherwise its amount at the rate of the grade the person had on the
   * claim's date (`grades`, their dated grades) in force on that date (`rates`, the sheet's) for the claim
   * (leaving out forward-only rates saved after it was added, see rateFor); null (n/a)
   * when none is there. An overdue OPEN claim gains, for every full 30 days it is overdue, the late
   * percent of its figure plus the earlier charges (compounding), each rounded like a due, added on top; the floor in force on the claim's date
   * (`floor`, its dated floors) is applied first: the charge is worked out on the greater of the floor and the rate figure. A statement binds
   * the due as shown, charge and floor included: a bound claim shows that figure as it is. A correction has neither. Both roundings are half up when the
   * claim rounds by (`rounding`, see {@link roundOn}) a date before the policy date, otherwise half to even.
   */
  /** Whether the claim rounds half up (see {@link claimDueCents}). */
  function roundsHalfUp(late: Late, rounding: string): boolean {
    const mode = valueOn(late.rounding ?? [], rounding, '');
    return mode === 'half-up' ? true : mode === 'half-even' ? false : rounding < late.policyDate;
  }

  /**
   * A holder's part (cents) of a shared claim whose figure is `figure` (cents, see {@link claimDueCents}):
   * a settled claim keeps its parts as frozen, its frozen due times the share divided by 100, rounded half
   * to even; otherwise the claim's amount times the share divided by 100, times the rate of the holder's own
   * grade (`holderGrades`) in force on the claim's date divided by 100, rounded like the claim. Null when
   * the holder's grade has no rate then (the part is 0.00).
   */
  export function holderPart(claim: Claim, figure: number, share: string, rates: Rate[], holderGrades: DatedGrade[], late: Late, rounding: string): number | null {
    if (claim.due !== null) return sharePart(figure, share);
    const grade = gradeOn(holderGrades, claim.date);
    const rate = grade === undefined ? undefined : rateFor(rates, grade, claim.date, claim.added);
    if (rate === undefined) return null;
    return holderPartCents(cents(claim.amount), share, rate, roundsHalfUp(late, rounding));
  }

  export function claimDueCents(claim: Claim, rates: Rate[], grades: DatedGrade[], floor: Dated, late: Late, rounding: string): number | null {
    if (claim.due !== null) return cents(claim.due);
    const halfUp = roundsHalfUp(late, rounding);
    // A claim bound to n/a (its rate had ended) has no figure, nor a late charge to add to.
    if (claim.stated && claim.statedDue === 'n/a') return null;
    // A statement binds the due as shown, late charge and floor included: it shows as it was bound.
    if (claim.stated && claim.statedDue !== null) return cents(claim.statedDue);
    const grade = gradeOn(grades, claim.date);
    const rate = grade === undefined ? undefined : rateFor(rates, grade, claim.date, claim.added);
    if (rate === undefined) return null;
    const figure = dueCents(cents(claim.amount), rate, halfUp);
    // A correction has neither floor nor late charge.
    if (cents(claim.amount) < 0) return figure;
    // The floor is applied first; the late charge is worked out on the floored figure.
    const floored = Math.max(figure, cents(valueOn(floor, claim.date, START_FLOOR)));
    return floored + lateCents(claim, graceDueBy(claim, grades, late), floored, late, halfUp);
  }

  /** The days from one date (yyyy-mm-dd) to another. */
  export function daysBetween(from: string, to: string): number {
    const utc = (d: string) => {
      const [y, m, day] = d.split('-').map(Number);
      return Date.UTC(y, m - 1, day);
    };
    return Math.round((utc(to) - utc(from)) / 86_400_000);
  }

  /** A date (yyyy-mm-dd) some days later. */
  function addDays(date: string, days: number): string {
    const [y, m, d] = date.split('-').map(Number);
    return new Date(Date.UTC(y, m - 1, d + days)).toISOString().slice(0, 10);
  }

  /**
   * The late charge in cents on an OPEN claim's figure, compounding: for every full 30 days overdue, the
   * late percent in force on that boundary date of the figure plus the charges of the boundaries before it.
   */
  function lateCents(claim: Claim, dueBy: string, figure: number, late: Late, halfUp: boolean): number {
    if (!isOpen(claim) || figure < 0) return 0; // a correction gains no late charge
    if (claim.waived) return 0; // a waived claim bears no late charge, whatever its overdue state
    // The 30-day boundaries are counted from the due-by plus the grace (see graceDueBy).
    const periods = Math.floor(daysBetween(dueBy, late.today) / 30);
    if (periods <= 0) return 0;
    // Each full 30 days charges the percent in force on its boundary date (due-by + 30, 60 ... days) of the
    // figure plus the earlier charges, rounded on its own.
    let charge = 0;
    for (let n = 1; n <= periods; n++) {
      const pct = valueOn(late.pct, addDays(dueBy, 30 * n), START_LATE_PCT);
      if (cents(pct) !== 0) charge += dueCents(figure + charge, pct, halfUp);
    }
    return charge;
  }

  /**
   * A claim is deferred while the date it is deferred until is after the sheet's today and no statement
   * binds it: it counts in no total, is not overdue, cannot be settled and is left unbound by a statement.
   * One deferred while bound keeps counting (and can be settled) until the binding ends; the deferral then
   * takes effect, whatever it became meanwhile (open or settled).
   */
  export function deferred(claim: Claim, today: string): boolean {
    return (isOpen(claim) || claim.status === 'SETTLED') && !claim.stated
      && claim.deferredUntil !== null && claim.deferredUntil > today;
  }

  /** A claim is overdue when it is open (OPEN or PENDING), not deferred, and its due-by plus its grace (see graceDueBy) is before the sheet's today. */
  export function overdue(claim: Claim, grades: DatedGrade[], late: Late): boolean {
    return isOpen(claim) && !deferred(claim, late.today) && graceDueBy(claim, grades, late) < late.today;
  }
</script>

<script lang="ts">
  import { fig, showCents } from '../locale.svelte';
  import { untrack } from 'svelte';
  import { HttpError, getJson, postJson } from '../api/http';
  import { AMOUNT, PERCENT, SIGNED_AMOUNT, formatCents } from '../money';
  import { periodOf, type Period } from './Periods.svelte';
  import { session } from '../session.svelte';
  import type { Template } from './Templates.svelte';

  // One person's claims (newest first) and the form that adds or edits them. `onsaved` hands a
  // claim the server stored back to the owner of the list.
  let {
    sheetId,
    personId,
    claims,
    rates,
    grades,
    floor,
    today,
    latePct,
    grace,
    policyDate,
    roundingModes = [],
    policyFroms = [],
    periods,
    people,
    voidReasons,
    templates,
    selected = $bindable(),
    onsaved,
  }: {
    sheetId: string;
    personId: number;
    claims: Claim[];
    rates: Rate[]; // the sheet's rates, each with its grade and from-date
    grades: DatedGrade[]; // the person's grades, each with its from-date
    floor: Dated; // the sheet's floors: the one in force on a claim's date is the least its live due may be
    today: string; // the sheet's today
    latePct: Dated; // the sheet's late percents: the one in force on a claim's date is charged on it, overdue, for every full 30 days
    grace: Record<string, Dated>; // each grade's dated grace days: a claim is overdue only past its due-by plus these
    policyDate: string; // the sheet's policy date in force (its today when none is set)
    roundingModes?: Dated; // the sheet's dated rounding modes (half-up, half-even; blank for none): the one in force on a claim's date decides its rounding
    policyFroms?: string[]; // each policy version's from-date, in version order ('' for none: it counts always)
    periods: Period[]; // the sheet's periods; a claim belongs to the one containing its due-by
    people: { id: number; name: string }[]; // the people on the sheet a claim can be moved to
    voidReasons: string[]; // the sheet's void reasons: while there are any, a void needs one of them
    templates: Template[]; // the sheet's claim templates a claim can be added from
    selected: Record<number, boolean>; // the claims ticked for a bulk action, by claim id
    onsaved: (claim: Claim) => void;
  } = $props();

  let editingId = $state<number | null>(null);
  let formAmount = $state('');
  let formDate = $state('');
  let formNote = $state('');
  let formCorrects = $state('');
  let formRef = $state('');
  let formTags = $state('');
  let formError = $state('');
  let saving = $state(false);
  // The error of the last status action taken on a claim, by claim id.
  let actionErrors = $state<Record<number, string>>({});
  // The reason typed for rejecting a pending claim, by claim id.
  let rejectReasons = $state<Record<number, string>>({});
  // The void reason chosen for each claim, by claim id.
  let voidChoices = $state<Record<number, string>>({});
  // The date typed to defer each claim until, by claim id.
  let deferDates = $state<Record<number, string>>({});
  // The date typed to settle each claim as of (blank: as of the sheet's today), by claim id.
  let settleDates = $state<Record<number, string>>({});
  // The new date typed to re-date each claim to, by claim id.
  let redateDates = $state<Record<number, string>>({});
  let dueByDates = $state<Record<number, string>>({});
  // The user typed, per claim, to assign its review to.
  let reviewUsers = $state<Record<number, string>>({});
  // The person chosen and the percent typed to share each claim with, by claim id.
  let shareWith = $state<Record<number, string>>({});
  let sharePcts = $state<Record<number, string>>({});
  // The comment typed for each claim, by claim id.
  let commentTexts = $state<Record<number, string>>({});
  // The proof kind chosen on each claim's row ('' for none: a receipt, written without a kind).
  let proofKinds = $state<Record<number, string>>({});
  // The line typed for each claim (label, quantity, unit amount), by claim id.
  let lineLabels = $state<Record<number, string>>({});
  let lineQtys = $state<Record<number, string>>({});
  let lineUnits = $state<Record<number, string>>({});
  // The amount typed to split off each claim, by claim id.
  let splitAmounts = $state<Record<number, string>>({});
  // The amount typed to part-settle each claim, by claim id.
  let settlePartAmounts = $state<Record<number, string>>({});
  // The amount typed in each claim's row to change it to, by claim id.
  let inlineAmounts = $state<Record<number, string>>({});
  // The person chosen to move each claim to, by claim id.
  let reassignTo = $state<Record<number, string>>({});
  const others = $derived(people.filter((p) => p.id !== personId));
  // Claims with a status action still waiting for its answer; a second press meanwhile is ignored.
  const changing = new Set<number>();

  const base = $derived(`/api/sheets/${encodeURIComponent(sheetId)}`);

  // The policy version in force on a claim's date: the number of versions whose from-date is on or before it.
  function policyOn(date: string): number {
    return policyFroms.filter((from) => from === '' || from <= date).length;
  }
  const lateOf: Late = $derived({ pct: latePct, today, policyDate, grace, rounding: roundingModes });

  function dueOf(claim: Claim): string {
    const due = claimDueCents(claim, rates, grades, floor, lateOf, roundOn(claim, claims));
    return due === null ? 'n/a' : formatCents(due);
  }

  // The claims whose lock this list has already brought back into the editor, or released: a
  // lock is restored into the editor once, when the list first shows it held by the user.
  const restored = new Set<number>();

  // The user's own lock, held from before the sheet was (re-)loaded, opens its editor again.
  $effect(() => {
    const mine = claims.find((c) => c.lockedBy !== null && c.lockedBy === session.user && c.status === 'DRAFT' && !restored.has(c.id));
    if (!mine) return;
    untrack(() => {
      restored.add(mine.id);
      if (editingId === null) fill(mine);
    });
  });

  // A change of the sheet's today releases every lock: the open editor closes.
  let todayWas = untrack(() => today);
  $effect(() => {
    if (today === todayWas) return;
    todayWas = today;
    untrack(() => {
      if (editingId !== null) {
        restored.add(editingId);
        resetForm();
      }
    });
  });

  function fill(claim: Claim): void {
    editingId = claim.id;
    formAmount = claim.amount;
    formDate = claim.date;
    formNote = claim.note;
    formCorrects = claim.corrects === null ? '' : String(claim.corrects);
    formRef = claim.ref ?? '';
    formTags = tagsOf(claim).join(', ');
    formError = '';
  }

  // The cancel button: close the editor and release the claim's lock.
  async function cancelEditor(): Promise<void> {
    const id = editingId;
    resetForm();
    if (id === null) return;
    restored.add(id);
    delete actionErrors[id];
    const path = base;
    try {
      const saved = await postJson<Claim>(`${path}/claims/${id}/unlock`, {});
      if (path === base) onsaved(saved);
    } catch {
      // The lock lapses with the next change of today; nothing else to do.
    }
  }

  function resetForm(): void {
    editingId = null;
    formAmount = '';
    formDate = '';
    formNote = '';
    formCorrects = '';
    formRef = '';
    formTags = '';
    formError = '';
  }

  // The edit button: lock the claim for everyone else and fill the form with it. The server
  // refuses a claim that cannot be edited (not a draft, in a closed period), one another user has
  // locked, and a viewer; a refusal takes no lock and leaves the editor as it was.
  async function openEditor(claim: Claim): Promise<void> {
    if (changing.has(claim.id)) return;
    delete actionErrors[claim.id];
    if (claim.status !== 'DRAFT') {
      // Only a draft can be edited; an open claim is changed by voiding it and adding a new one.
      actionErrors[claim.id] = `A ${claim.status} claim cannot be edited; void it and add a new one.`;
      return;
    }
    changing.add(claim.id);
    const path = base;
    const previous = editingId;
    try {
      const locked = await postJson<Claim>(`${path}/claims/${claim.id}/lock`, {});
      if (path !== base) return;
      restored.add(locked.id);
      // Opening this claim released the user's lock on the one in the editor before.
      if (previous !== null && previous !== locked.id) {
        const before = claims.find((c) => c.id === previous);
        if (before) onsaved({ ...before, lockedBy: null });
      }
      onsaved(locked);
      fill(locked);
    } catch (e) {
      if (path === base)
        actionErrors[claim.id] =
          e instanceof HttpError && e.status === 403
            ? 'Your role may not edit a claim on this sheet.'
            : e instanceof HttpError && e.status === 423
            ? "The claim's period is closed."
            : e instanceof HttpError && e.status === 409 && claim.status === 'DRAFT'
            ? 'Another user is editing this claim.'
            : e instanceof HttpError && e.status === 409
            ? `A ${claim.status} claim cannot be edited; void it and add a new one.`
            : 'The claim could not be opened for editing.';
    } finally {
      changing.delete(claim.id);
    }
  }

  type Action = 'open' | 'review' | 'settle' | 'approve' | 'reject' | 'void' | 'resettle' | 'delete' | 'restore';
  const DONE: Record<Action, string> = {
    open: 'opened', review: 'reviewed', settle: 'settled', approve: 'approved', reject: 'rejected', void: 'voided', resettle: 're-settled', delete: 'deleted', restore: 'restored',
  };

  async function changeStatus(claim: Claim, action: Action): Promise<void> {
    if (changing.has(claim.id)) return;
    delete actionErrors[claim.id];
    const reason = (rejectReasons[claim.id] ?? '').trim();
    if (action === 'reject' && !reason) {
      actionErrors[claim.id] = 'Type the reason for rejecting it.';
      return;
    }
    const voidReason = voidChoices[claim.id] ?? '';
    if (action === 'void' && voidReasons.length > 0 && !voidReasons.includes(voidReason)) {
      actionErrors[claim.id] = 'Choose the reason for voiding it.';
      return;
    }
    const settleOn = action === 'settle' ? (settleDates[claim.id] ?? '').trim() : '';
    changing.add(claim.id);
    const path = base;
    try {
      const saved = await postJson<Claim>(`${path}/claims/${claim.id}/${action}`, action === 'reject' ? { reason } : action === 'void' && voidReason ? { reason: voidReason } : settleOn ? { on: settleOn } : {});
      if (path === base) {
        if (action === 'reject') delete rejectReasons[claim.id];
        if (action === 'settle') delete settleDates[claim.id];
        if (action === 'void') delete voidChoices[claim.id];
        onsaved(saved);
      }
    } catch (e) {
      if (path === base)
        actionErrors[claim.id] =
          e instanceof HttpError && e.status === 400 && action === 'settle' && settleOn
            ? 'Type the date to settle it as of as yyyy-mm-dd.'
            : e instanceof HttpError && e.status === 422 && action === 'settle' && e.detail.includes('after the sheet')
            ? "A claim cannot be settled as of a date after the sheet's today."
            : e instanceof HttpError && e.status === 422 && action === 'settle' && e.detail.includes('did not exist')
            ? 'The claim did not exist yet on that date.'
            : e instanceof HttpError && e.status === 403 && (action === 'settle' || action === 'approve') && e.detail.includes('last edited')
            ? `You last edited this claim, so someone else must ${action} it.`
            : e instanceof HttpError && e.status === 403 && action === 'settle'
            ? 'You opened this claim, so someone else must settle it.'
            : e instanceof HttpError && e.status === 403 && claim.openedBy === session.user && action === 'approve'
            ? 'You opened this claim, so another steward must approve it.'
            : e instanceof HttpError && e.status === 403 && action === 'review'
            ? 'Only a steward can review a claim.'
            : e instanceof HttpError && e.status === 403 && action === 'resettle'
            ? 'Only a steward can re-settle a claim.'
            : e instanceof HttpError && e.status === 403 && action === 'void' && claim.status === 'SETTLED'
            ? 'Only a steward can void a settled claim.'
            : e instanceof HttpError && e.status === 422 && action === 'void' && claim.status !== 'SETTLED'
            ? 'Choose a reason from the sheet\'s list for voiding it.'
            : e instanceof HttpError && e.status === 422 && action === 'void'
            ? 'A settled claim can be voided only within 7 days of its settlement.'
            : e instanceof HttpError && e.status === 403 && action === 'void'
            ? 'Your role may not void a claim on this sheet.'
            : e instanceof HttpError && e.status === 403
            ? `Only a steward can ${action} a pending claim.`
            : e instanceof HttpError && e.status === 422 && action === 'open' && e.detail.includes('open claims per person')
            ? 'The person already has as many open claims in its period as the period allows.'
            : e instanceof HttpError && e.status === 422 && action === 'restore'
            ? 'A deleted claim can be restored only on the day it was deleted.'
            : e instanceof HttpError && e.status === 423
            ? "The claim's period is closed."
            : e instanceof HttpError && e.status === 422 && (action === 'settle' || action === 'approve')
            ? `The claim's due is above the proof threshold; add a proof before it can be ${DONE[action]}.`
            : e instanceof HttpError && e.status === 409 && action === 'settle' && deferred(claim, today)
            ? `The claim is deferred until ${claim.deferredUntil}; it cannot be settled before then.`
            : e instanceof HttpError && e.status === 409
            ? `A ${claim.status} claim cannot be ${DONE[action]}.`
            : 'The claim could not be changed.';
    } finally {
      changing.delete(claim.id);
    }
  }

  // Defer an OPEN claim until a date after the sheet's today; the server refuses any other.
  async function defer(claim: Claim): Promise<void> {
    if (changing.has(claim.id)) return;
    delete actionErrors[claim.id];
    const until = (deferDates[claim.id] ?? '').trim();
    if (!until) {
      actionErrors[claim.id] = 'Type the date to defer it until.';
      return;
    }
    changing.add(claim.id);
    const path = base;
    try {
      const saved = await postJson<Claim>(`${path}/claims/${claim.id}/defer`, { until });
      if (path === base) {
        delete deferDates[claim.id];
        onsaved(saved);
      }
    } catch (e) {
      if (path === base)
        actionErrors[claim.id] =
          e instanceof HttpError && e.status === 423
            ? "The claim's period is closed."
            : e instanceof HttpError && e.status === 409
            ? `A ${claim.status} claim cannot be deferred.`
            : e instanceof HttpError && (e.status === 422 || e.status === 400)
            ? 'A claim can only be deferred to a date after today.'
            : 'The claim could not be deferred.';
    } finally {
      changing.delete(claim.id);
    }
  }

  // An OPEN or PENDING claim is held, or released when held; the server refuses any other status.
  async function toggleHold(claim: Claim): Promise<void> {
    if (changing.has(claim.id)) return;
    delete actionErrors[claim.id];
    changing.add(claim.id);
    const path = base;
    try {
      const saved = await postJson<Claim>(`${path}/claims/${claim.id}/hold`, {});
      if (path === base) onsaved(saved);
    } catch (e) {
      if (path === base)
        actionErrors[claim.id] =
          e instanceof HttpError && e.status === 409
            ? `A ${claim.status} claim cannot be ${claim.held ? 'released' : 'held'}.`
            : `The claim could not be ${claim.held ? 'released' : 'held'}.`;
    } finally {
      changing.delete(claim.id);
    }
  }

  // A steward waives an OPEN or PENDING claim's late charge; the server refuses anyone else, any
  // other status, a claim already waived and one in a closed period.
  async function waive(claim: Claim): Promise<void> {
    if (changing.has(claim.id)) return;
    delete actionErrors[claim.id];
    changing.add(claim.id);
    const path = base;
    try {
      const saved = await postJson<Claim>(`${path}/claims/${claim.id}/waive`, {});
      if (path === base) onsaved(saved);
    } catch (e) {
      if (path === base)
        actionErrors[claim.id] =
          e instanceof HttpError && e.status === 403
            ? "Only a steward can waive a claim's late charge."
            : e instanceof HttpError && e.status === 423
            ? "The claim's period is closed."
            : e instanceof HttpError && e.status === 409
            ? claim.waived
              ? "The claim's late charge is already waived."
              : `A ${claim.status} claim's late charge cannot be waived.`
            : "The claim's late charge could not be waived.";
    } finally {
      changing.delete(claim.id);
    }
  }

  // A steward assigns a REVIEW claim's review to a user; the server refuses a blank user, anyone
  // else and any other status.
  async function assignReview(claim: Claim): Promise<void> {
    if (changing.has(claim.id)) return;
    delete actionErrors[claim.id];
    const user = (reviewUsers[claim.id] ?? '').trim();
    if (!user) {
      actionErrors[claim.id] = 'Type the user to assign the review to.';
      return;
    }
    changing.add(claim.id);
    const path = base;
    try {
      const saved = await postJson<Claim>(`${path}/claims/${claim.id}/review-assign`, { user });
      if (path === base) {
        delete reviewUsers[claim.id];
        onsaved(saved);
      }
    } catch (e) {
      if (path === base)
        actionErrors[claim.id] =
          e instanceof HttpError && e.status === 403
            ? "Only a steward can assign a claim's review."
            : e instanceof HttpError && e.status === 409
            ? `A ${claim.status} claim's review cannot be assigned.`
            : "The claim's review could not be assigned.";
    } finally {
      changing.delete(claim.id);
    }
  }

  // A steward sets a DRAFT, OPEN or PENDING claim's due-by directly; the server refuses anyone else,
  // any other status, and a claim whose due-by or new due-by is inside a closed period.
  async function setDueBy(claim: Claim): Promise<void> {
    if (changing.has(claim.id)) return;
    delete actionErrors[claim.id];
    const date = (dueByDates[claim.id] ?? '').trim();
    if (!/^\d{4}-\d{2}-\d{2}$/.test(date)) {
      actionErrors[claim.id] = 'Type the new due-by as yyyy-mm-dd.';
      return;
    }
    changing.add(claim.id);
    const path = base;
    try {
      const saved = await postJson<Claim>(`${path}/claims/${claim.id}/due-by`, { date });
      if (path === base) {
        delete dueByDates[claim.id];
        onsaved(saved);
      }
    } catch (e) {
      if (path === base)
        actionErrors[claim.id] =
          e instanceof HttpError && e.status === 403
            ? "Only a steward can set a claim's due-by."
            : e instanceof HttpError && e.status === 423
            ? "The claim's due-by or the new one is inside a closed period."
            : e instanceof HttpError && e.status === 409
            ? `A ${claim.status} claim's due-by cannot be set.`
            : "The claim's due-by could not be set.";
    } finally {
      changing.delete(claim.id);
    }
  }

  // A steward re-dates an OPEN or PENDING claim; the server refuses anyone else, a date after the
  // person retired, and a claim in a closed period or a new date inside one.
  async function redate(claim: Claim): Promise<void> {
    if (changing.has(claim.id)) return;
    delete actionErrors[claim.id];
    const date = (redateDates[claim.id] ?? '').trim();
    if (!/^\d{4}-\d{2}-\d{2}$/.test(date)) {
      actionErrors[claim.id] = 'Type the new date as yyyy-mm-dd.';
      return;
    }
    changing.add(claim.id);
    const path = base;
    try {
      const saved = await postJson<Claim>(`${path}/claims/${claim.id}/redate`, { date });
      if (path === base) {
        delete redateDates[claim.id];
        onsaved(saved);
      }
    } catch (e) {
      if (path === base)
        actionErrors[claim.id] =
          e instanceof HttpError && e.status === 403
            ? 'Only a steward can re-date a claim.'
            : e instanceof HttpError && e.status === 423
            ? 'The claim or its new date is inside a closed period.'
            : e instanceof HttpError && e.status === 409
            ? `A ${claim.status} claim cannot be re-dated.`
            : e instanceof HttpError && e.status === 422
            ? 'That date is after the person retired.'
            : 'The claim could not be re-dated.';
    } finally {
      changing.delete(claim.id);
    }
  }

  // Raise the claim's proofs count by one; the server refuses a SETTLED or VOID claim, and one in a closed period.
  async function addProof(claim: Claim): Promise<void> {
    if (changing.has(claim.id)) return;
    delete actionErrors[claim.id];
    changing.add(claim.id);
    const path = base;
    try {
      const kind = proofKinds[claim.id] ?? '';
      const saved = await postJson<Claim>(`${path}/claims/${claim.id}/proof`, kind === '' ? {} : { kind });
      if (path === base) {
        proofKinds[claim.id] = '';
        onsaved(saved);
      }
    } catch (e) {
      if (path === base)
        actionErrors[claim.id] =
          e instanceof HttpError && e.status === 423
            ? "The claim's period is closed."
            : e instanceof HttpError && e.status === 409
            ? `A ${claim.status} claim cannot gain a proof.`
            : e instanceof HttpError && e.status === 400
            ? 'Choose receipt or photo as the proof kind.'
            : 'The proof could not be added.';
    } finally {
      changing.delete(claim.id);
    }
  }

  // Add the typed comment to the claim; an empty one is refused, here and by the server.
  async function addComment(claim: Claim): Promise<void> {
    if (changing.has(claim.id)) return;
    delete actionErrors[claim.id];
    const text = (commentTexts[claim.id] ?? '').trim();
    if (text === '') {
      actionErrors[claim.id] = 'Type the comment to add.';
      return;
    }
    changing.add(claim.id);
    const path = base;
    try {
      const saved = await postJson<Claim>(`${path}/claims/${claim.id}/comment`, { text });
      if (path === base) {
        delete commentTexts[claim.id];
        onsaved(saved);
      }
    } catch (e) {
      if (path === base)
        actionErrors[claim.id] =
          e instanceof HttpError && e.status === 403
            ? 'You cannot comment on this claim.'
            : e instanceof HttpError && e.status === 409
            ? 'The sheet is archived; nothing on it can be changed.'
            : 'The comment could not be added.';
    } finally {
      changing.delete(claim.id);
    }
  }

  // Add the typed line to a DRAFT claim; its amount becomes its lines' total. A blank label, a
  // quantity that is not a whole number of at least 1 or a unit amount that is not a number with up
  // to two decimals is refused, here and by the server.
  async function addLine(claim: Claim): Promise<void> {
    if (changing.has(claim.id)) return;
    delete actionErrors[claim.id];
    const label = (lineLabels[claim.id] ?? '').trim();
    const qty = (lineQtys[claim.id] ?? '').trim();
    const unit = (lineUnits[claim.id] ?? '').trim();
    if (label === '') {
      actionErrors[claim.id] = 'Type the label of the line.';
      return;
    }
    if (!/^\d{1,9}$/.test(qty) || Number(qty) < 1) {
      actionErrors[claim.id] = 'Type a quantity that is a whole number, at least 1.';
      return;
    }
    if (!AMOUNT.test(unit)) {
      actionErrors[claim.id] = 'Type a unit amount with up to two decimals.';
      return;
    }
    changing.add(claim.id);
    const path = base;
    try {
      const saved = await postJson<Claim>(`${path}/claims/${claim.id}/lines`, { label, qty, unit });
      if (path === base) {
        delete lineLabels[claim.id];
        delete lineQtys[claim.id];
        delete lineUnits[claim.id];
        onsaved(saved);
      }
    } catch (e) {
      if (path === base)
        actionErrors[claim.id] =
          e instanceof HttpError && e.status === 423
            ? "The claim's period is closed."
            : e instanceof HttpError && e.status === 409 && claim.status === 'DRAFT'
            ? 'Another user is editing this claim.'
            : e instanceof HttpError && e.status === 409
            ? 'Only a DRAFT claim can have lines added.'
            : e instanceof HttpError && e.status === 403
            ? 'Your role may not edit a claim on this sheet.'
            : 'The line could not be added.';
    } finally {
      changing.delete(claim.id);
    }
  }

  // Remind an OPEN or PENDING claim, once per sheet-today; the server refuses any other.
  // Each claim's timeline as last shown: the audit lines about it, newest first.
  let timelines = $state<Record<number, string[]>>({});

  async function showTimeline(claim: Claim): Promise<void> {
    delete actionErrors[claim.id];
    delete timelines[claim.id];
    const path = base;
    try {
      const lines = await getJson<string[]>(`${path}/claims/${claim.id}/timeline`);
      if (path === base) timelines[claim.id] = lines;
    } catch {
      if (path === base) actionErrors[claim.id] = 'The timeline could not be read.';
    }
  }

  async function remind(claim: Claim): Promise<void> {
    if (changing.has(claim.id)) return;
    delete actionErrors[claim.id];
    changing.add(claim.id);
    const path = base;
    try {
      const saved = await postJson<Claim>(`${path}/claims/${claim.id}/remind`, {});
      if (path === base) onsaved(saved);
    } catch (e) {
      if (path === base)
        actionErrors[claim.id] =
          e instanceof HttpError && e.status === 403
            ? 'You cannot remind this claim.'
            : e instanceof HttpError && e.status === 409
            ? claim.status === 'OPEN' || claim.status === 'PENDING'
              ? 'The claim was already reminded today.'
              : `A ${claim.status} claim cannot be reminded.`
            : 'The reminder could not be written.';
    } finally {
      changing.delete(claim.id);
    }
  }

  // Split an amount off an OPEN claim: the server answers the claim as it now is and the new one.
  async function split(claim: Claim): Promise<void> {
    if (changing.has(claim.id)) return;
    delete actionErrors[claim.id];
    const amount = (splitAmounts[claim.id] ?? '').trim();
    if (!/^\d+(\.\d{1,2})?$/.test(amount)) {
      actionErrors[claim.id] = 'Type the amount to split off, with up to two decimals.';
      return;
    }
    changing.add(claim.id);
    const path = base;
    try {
      const saved = await postJson<{ original: Claim; created: Claim }>(`${path}/claims/${claim.id}/split`, { amount });
      if (path === base) {
        delete splitAmounts[claim.id];
        onsaved(saved.original);
        onsaved(saved.created);
      }
    } catch (e) {
      if (path === base)
        actionErrors[claim.id] =
          e instanceof HttpError && e.status === 403
            ? 'Your role may not open a claim, so you cannot split one.'
            : e instanceof HttpError && e.status === 409
            ? deferred(claim, today)
              ? 'A deferred claim cannot be split.'
              : `A ${claim.status} claim cannot be split.`
            : e instanceof HttpError && e.status === 423
            ? "The claim's period is closed."
            : e instanceof HttpError && (e.status === 422 || e.status === 400)
            ? "The amount split off must be more than 0.00 and less than the claim's."
            : 'The claim could not be split.';
    } finally {
      changing.delete(claim.id);
    }
  }

  // Part-settle an OPEN claim: split the amount off and settle the new claim at once, all or nothing.
  async function settlePart(claim: Claim): Promise<void> {
    if (changing.has(claim.id)) return;
    delete actionErrors[claim.id];
    const amount = (settlePartAmounts[claim.id] ?? '').trim();
    if (!/^\d+(\.\d{1,2})?$/.test(amount)) {
      actionErrors[claim.id] = 'Type the amount to settle, with up to two decimals.';
      return;
    }
    changing.add(claim.id);
    const path = base;
    try {
      const saved = await postJson<{ original: Claim; created: Claim }>(`${path}/claims/${claim.id}/settle-part`, { amount });
      if (path === base) {
        delete settlePartAmounts[claim.id];
        onsaved(saved.original);
        onsaved(saved.created);
      }
    } catch (e) {
      if (path === base)
        actionErrors[claim.id] =
          e instanceof HttpError && e.status === 403
            ? 'You may not part-settle this claim.'
            : e instanceof HttpError && e.status === 409
            ? deferred(claim, today)
              ? 'A deferred claim cannot be part-settled.'
              : `A ${claim.status} claim cannot be part-settled.`
            : e instanceof HttpError && e.status === 423
            ? "The claim's period is closed."
            : e instanceof HttpError && e.status === 400
            ? 'Type the amount to settle, with up to two decimals.'
            : e instanceof HttpError && e.status === 422
            ? "The amount must be more than 0.00 and less than the claim's, and a claim above the proof threshold needs its proofs."
            : 'The claim could not be part-settled.';
    } finally {
      changing.delete(claim.id);
    }
  }

  // A steward moves the claim to the chosen person; the server refuses anyone else, and a SETTLED or VOID claim.
  async function reassign(claim: Claim): Promise<void> {
    if (changing.has(claim.id)) return;
    delete actionErrors[claim.id];
    const to = Number(reassignTo[claim.id] ?? '');
    if (!to) {
      actionErrors[claim.id] = 'Choose the person to move it to.';
      return;
    }
    changing.add(claim.id);
    const path = base;
    try {
      const saved = await postJson<Claim>(`${path}/claims/${claim.id}/reassign`, { personId: to });
      if (path === base) {
        delete reassignTo[claim.id];
        onsaved(saved);
      }
    } catch (e) {
      if (path === base)
        actionErrors[claim.id] =
          e instanceof HttpError && e.status === 403
            ? 'Only a steward can move a claim to another person.'
            : e instanceof HttpError && e.status === 409
            ? `A ${claim.status} claim cannot be moved.`
            : e instanceof HttpError && e.status === 423
            ? "The claim's period is closed."
            : e instanceof HttpError && e.status === 422
            ? claim.corrects !== null
              ? 'A correction cannot be moved.'
              : 'That person retired before the claim\'s date.'
            : 'The claim could not be moved.';
    } finally {
      changing.delete(claim.id);
    }
  }

  // Share the claim with another person at a percent; the server refuses the claim's own person, a
  // person already holding a share, shares totalling more than 100.00, and a SETTLED, VOID or DELETED claim.
  async function share(claim: Claim): Promise<void> {
    if (changing.has(claim.id)) return;
    delete actionErrors[claim.id];
    const to = Number(shareWith[claim.id] ?? '');
    const pct = (sharePcts[claim.id] ?? '').trim();
    if (!to) {
      actionErrors[claim.id] = 'Choose the person to share it with.';
      return;
    }
    if (!PERCENT.test(pct) || cents(pct) <= 0) {
      actionErrors[claim.id] = 'Type a share above 0.00 with up to two decimals.';
      return;
    }
    if (to === claim.personId) {
      actionErrors[claim.id] = "A claim cannot be shared with its own person.";
      return;
    }
    changing.add(claim.id);
    const path = base;
    try {
      const saved = await postJson<Claim>(`${path}/claims/${claim.id}/share`, { personId: to, share: pct });
      if (path === base) {
        delete shareWith[claim.id];
        delete sharePcts[claim.id];
        onsaved(saved);
      }
    } catch (e) {
      if (path === base)
        actionErrors[claim.id] =
          e instanceof HttpError && e.status === 403
            ? 'Your role may not share a claim on this sheet.'
            : e instanceof HttpError && e.status === 409
            ? `A ${claim.status} claim cannot be shared.`
            : e instanceof HttpError && e.status === 422 && e.detail.includes('already')
            ? 'That person already holds a share of the claim.'
            : e instanceof HttpError && e.status === 422 && e.detail.includes('100.00')
            ? 'The shares would total more than 100.00.'
            : e instanceof HttpError && e.status === 422
            ? 'A claim cannot be shared with its own person.'
            : 'The claim could not be shared.';
    } finally {
      changing.delete(claim.id);
    }
  }

  // Change a draft's amount in its row, by the claim form's rules; the server refuses a claim that
  // cannot be edited, one another user has locked, one in a closed period, and a viewer.
  async function saveInlineAmount(claim: Claim): Promise<void> {
    if (changing.has(claim.id)) return;
    delete actionErrors[claim.id];
    const amount = (inlineAmounts[claim.id] ?? '').trim();
    if (!SIGNED_AMOUNT.test(amount)) {
      actionErrors[claim.id] = 'Type an amount with up to two decimals (below zero for a correction).';
      return;
    }
    const negative = amount.startsWith('-') && /[1-9]/.test(amount);
    if (negative && claim.corrects === null) {
      actionErrors[claim.id] = 'A negative amount is a correction: name the settled claim it corrects.';
      return;
    }
    if (!negative && claim.corrects !== null) {
      actionErrors[claim.id] = 'Only a negative amount corrects a claim.';
      return;
    }
    changing.add(claim.id);
    const path = base;
    try {
      const saved = await postJson<Claim>(`${path}/claims/${claim.id}/amount`, { amount });
      if (path === base) {
        delete inlineAmounts[claim.id];
        onsaved(saved);
      }
    } catch (e) {
      if (path === base)
        actionErrors[claim.id] =
          e instanceof HttpError && e.status === 403
            ? 'Your role may not edit a claim on this sheet.'
            : e instanceof HttpError && e.status === 423
            ? "The claim's period is closed."
            : e instanceof HttpError && e.status === 409 && claim.status === 'DRAFT'
            ? 'Another user is editing this claim.'
            : e instanceof HttpError && e.status === 409
            ? `A ${claim.status} claim cannot be edited; void it and add a new one.`
            : e instanceof HttpError && e.status === 422 && e.detail.includes('lines')
            ? "A claim with lines has their total as its amount."
            : e instanceof HttpError && e.status === 422 && claim.corrects !== null
            ? 'That is not a settled claim of this person.'
            : e instanceof HttpError && e.status === 422
            ? 'That date is after the person retired.'
            : e instanceof HttpError && e.status === 400
            ? 'Type an amount with up to two decimals (below zero for a correction).'
            : 'The claim could not be saved.';
    } finally {
      changing.delete(claim.id);
    }
  }

  // The template chosen to add a claim from.
  let templateChoice = $state('');

  // The add-from-template button: a DRAFT claim with the template's amount and note as stored
  // now, dated like a claim with no date; refused by the same rules as the claim form.
  async function addFromTemplate(): Promise<void> {
    if (saving) return;
    formError = '';
    const name = templateChoice;
    if (!name) {
      formError = 'Choose a template.';
      return;
    }
    const path = base;
    saving = true;
    try {
      const saved = await postJson<Claim>(`${path}/people/${personId}/claims/from-template`, { template: name });
      if (path === base) onsaved(saved);
    } catch (e) {
      if (path !== base) return;
      formError =
        e instanceof HttpError && e.status === 404
          ? 'That template is no longer on the sheet.'
          : e instanceof HttpError && e.status === 423
          ? 'That date is inside a closed period.'
          : e instanceof HttpError && e.status === 422
          ? 'That date is after the person retired.'
          : 'The claim could not be added.';
    } finally {
      saving = false;
    }
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second submit before the first has answered
    formError = '';
    const amount = formAmount.trim();
    if (!SIGNED_AMOUNT.test(amount)) {
      formError = 'Type an amount with up to two decimals (below zero for a correction).';
      return;
    }
    const corrects = formCorrects.trim();
    if (corrects.length > 220) {
      formError = 'Type the number of the claim it corrects.';
      return;
    }
    const negative = amount.startsWith('-') && /[1-9]/.test(amount);
    if (negative && !corrects) {
      formError = 'A negative amount is a correction: name the settled claim it corrects.';
      return;
    }
    if (!negative && corrects) {
      formError = 'Only a negative amount corrects a claim.';
      return;
    }
    const date = formDate.trim();
    if (date && !/^\d{4}-\d{2}-\d{2}$/.test(date)) {
      formError = 'Type a date as yyyy-mm-dd.';
      return;
    }
    const ref = formRef.trim();
    if (ref.length > 220) {
      formError = 'The reference is too long.';
      return;
    }
    const body = { amount, date, note: formNote, corrects, ref, tags: formTags };
    const id = editingId;
    const path = base;
    if (id !== null) delete actionErrors[id];
    saving = true;
    try {
      const saved =
        id === null
          ? await postJson<Claim>(`${path}/people/${personId}/claims`, body)
          : await postJson<Claim>(`${path}/claims/${id}`, body);
      if (path === base) {
        onsaved(saved);
        resetForm();
      }
    } catch (e) {
      if (path === base && e instanceof HttpError && e.status === 409 && e.detail.includes('reference'))
        formError = 'That reference is already used on this sheet.';
      else if (path === base && id !== null && e instanceof HttpError && e.status === 409)
        actionErrors[id] = claims.find((c) => c.id === id)?.status === 'DRAFT'
          ? 'Another user is editing this claim.'
          : 'Only a DRAFT claim can be edited; void it and add a new one.';
      else if (path === base && e instanceof HttpError && e.status === 423) formError = 'That date is inside a closed period.';
      else if (path === base && e instanceof HttpError && e.status === 422 && e.detail.includes('lines')) {
        // The amount of a claim with lines can never be saved: the editor closes (releasing the lock),
        // the form is back to adding, and the refusal stays shown until the form is changed.
        if (id !== null) await cancelEditor();
        formError = 'A claim with lines has their total as its amount.';
      }
      else if (path === base && e instanceof HttpError && e.status === 422)
        formError = corrects ? 'That is not a settled claim of this person.' : 'That date is after the person retired.';
      else if (path === base) formError = id === null ? 'The claim could not be added.' : 'The claim could not be saved.';
    } finally {
      saving = false;
    }
  }
</script>

<form data-testid="claim-form" onsubmit={submit}>
  <label>
    Amount
    <input data-testid="claim-form-amount" inputmode="decimal" bind:value={formAmount} oninput={() => (formError = '')} />
  </label>
  <label>
    Date
    <input data-testid="claim-form-date" placeholder="yyyy-mm-dd" bind:value={formDate} oninput={() => (formError = '')} />
  </label>
  <label>
    Note
    <input data-testid="claim-form-note" bind:value={formNote} oninput={() => (formError = '')} />
  </label>
  <label>
    Corrects
    <input data-testid="claim-form-corrects" placeholder="claim no." bind:value={formCorrects} oninput={() => (formError = '')} />
  </label>
  <label>
    Reference
    <input data-testid="claim-form-ref" bind:value={formRef} oninput={() => (formError = '')} />
  </label>
  <label>
    Tags
    <input data-testid="claim-form-tags" placeholder="comma separated" bind:value={formTags} oninput={() => (formError = '')} />
  </label>
  <button type="submit" data-testid="claim-form-submit" disabled={saving}>
    {editingId === null ? 'Add claim' : 'Save claim'}
  </button>
  {#if formError}<p data-testid="claim-form-error">{formError}</p>{/if}
</form>

<div data-testid="claim-template">
  <select data-testid="claim-template-select" aria-label="Template" bind:value={templateChoice} onchange={() => (formError = '')}>
    <option value="">Template…</option>
    {#each templates as t (t.name)}
      <option value={t.name}>{t.name}</option>
    {/each}
  </select>
  <button type="button" data-testid="claim-template-add" disabled={saving} onclick={addFromTemplate}>Add from template</button>
</div>

<ul data-testid="claims-list">
  {#each claims as claim (claim.id)}
    <li data-testid="claim-row-{claim.id}">
      <input type="checkbox" data-testid="claim-select" aria-label="Select claim" bind:checked={selected[claim.id]} />
      <span data-testid="claim-amount">{fig(claim.amount)}</span>
      <span data-testid="claim-date">{claim.date}</span>
      <span data-testid="claim-note">{claim.note}</span>
      <span data-testid="claim-ref">{claim.ref ?? ''}</span>
      <span data-testid="claim-tags">{tagsOf(claim).join(', ')}</span>
      <span data-testid="claim-period">{periodOf(periods, claim.dueBy)?.name ?? ''}</span>
      <span data-testid="claim-late-entry">{claim.lateEntry ? 'yes' : 'no'}</span>
      <span data-testid="claim-due">{fig(dueOf(claim))}</span>
      <span>policy <span data-testid="claim-policy">{policyOn(claim.date)}</span></span>
      <span data-testid="claim-due-by">{claim.dueBy}</span>
      <input data-testid="claim-due-by-new" aria-label="New due-by" placeholder="yyyy-mm-dd"
        bind:value={dueByDates[claim.id]} oninput={() => delete actionErrors[claim.id]} />
      <button type="button" data-testid="claim-set-due-by" onclick={() => setDueBy(claim)}>Set due-by</button>
      <span data-testid="claim-overdue">{overdue(claim, grades, lateOf) ? 'yes' : 'no'}</span>
      <span data-testid="claim-corrects">{claim.corrects ?? ''}</span>
      <span data-testid="claim-number">{claim.number ?? ''}</span>
      <span data-testid="claim-opened-by">{claim.openedBy ?? ''}</span>
      <span data-testid="claim-stated">{claim.stated ? 'yes' : 'no'}</span>
      <span data-testid="claim-status">{claim.status}</span>
      <span data-testid="claim-review-late">{claim.reviewLate ? 'yes' : 'no'}</span>
      <span data-testid="claim-pending-late">{claim.pendingLate ? 'yes' : 'no'}</span>
      Reviewer: <span data-testid="claim-review-assigned">{claim.reviewUser ?? ''}</span>
      <input data-testid="claim-review-user" aria-label="Assign review to" placeholder="user"
        bind:value={reviewUsers[claim.id]} oninput={() => delete actionErrors[claim.id]} />
      <button type="button" data-testid="claim-review-assign" onclick={() => assignReview(claim)}>Assign review</button>
      <span data-testid="claim-batch">{claim.batch ?? ''}</span>
      <!-- Shown while the date it was deferred until is ahead and no statement binds it, whatever became of it since (voided, say). -->
      <span data-testid="claim-deferred">{!claim.stated && claim.deferredUntil !== null && claim.deferredUntil > today ? 'yes' : 'no'}</span>
      <span data-testid="claim-deferred-until">{claim.deferredUntil ?? ''}</span>
      <span data-testid="claim-held">{claim.held ? 'yes' : 'no'}</span>
      <button type="button" data-testid="claim-hold" onclick={() => toggleHold(claim)}>{claim.held ? 'Release' : 'Hold'}</button>
      <span data-testid="claim-waived">{claim.waived ? 'yes' : 'no'}</span>
      <button type="button" data-testid="claim-waive" onclick={() => waive(claim)}>Waive late charge</button>
      <span data-testid="claim-split-from">{claim.splitFrom ?? ''}</span>
      <span data-testid="claim-proofs">{claim.proofs ?? 0}</span>
      (receipts <span data-testid="claim-proofs-receipt">{(claim.proofs ?? 0) - (claim.photoProofs ?? 0)}</span>,
      photos <span data-testid="claim-proofs-photo">{claim.photoProofs ?? 0}</span>)
      <select data-testid="claim-proof-kind" bind:value={() => proofKinds[claim.id] ?? '', (v) => (proofKinds[claim.id] = v)} onchange={() => delete actionErrors[claim.id]}>
        <option value="">kind: receipt</option>
        {#each PROOF_KINDS as kind (kind)}
          <option value={kind}>{kind}</option>
        {/each}
      </select>
      <button type="button" data-testid="claim-proof" onclick={() => addProof(claim)}>Add proof</button>
      <span data-testid="claim-reminded">{claim.reminded ?? ''}</span>
      <button type="button" data-testid="claim-remind" onclick={() => remind(claim)}>Remind</button>
      <button type="button" data-testid="claim-open" onclick={() => changeStatus(claim, 'open')}>Open</button>
      <input data-testid="claim-settle-date" aria-label="Settle as of" placeholder="yyyy-mm-dd"
        bind:value={settleDates[claim.id]} oninput={() => delete actionErrors[claim.id]} />
      <button type="button" data-testid="claim-settle" onclick={() => changeStatus(claim, 'settle')}>Settle</button>
      <button type="button" data-testid="claim-review" onclick={() => changeStatus(claim, 'review')}>Review</button>
      <button type="button" data-testid="claim-approve" onclick={() => changeStatus(claim, 'approve')}>Approve</button>
      <input data-testid="claim-reject-reason" aria-label="Reason for rejecting" placeholder="reason"
        bind:value={rejectReasons[claim.id]} oninput={() => delete actionErrors[claim.id]} />
      <button type="button" data-testid="claim-reject" onclick={() => changeStatus(claim, 'reject')}>Reject</button>
      {#if voidReasons.length > 0}
        <select data-testid="claim-void-reason" aria-label="Reason for voiding" bind:value={voidChoices[claim.id]}
          onchange={() => delete actionErrors[claim.id]}>
          <option value="">Void reason…</option>
          {#each voidReasons as r (r)}<option value={r}>{r}</option>{/each}
        </select>
      {/if}
      <button type="button" data-testid="claim-void" onclick={() => changeStatus(claim, 'void')}>Void</button>
      <button type="button" data-testid="claim-resettle" onclick={() => changeStatus(claim, 'resettle')}>Re-settle</button>
      <button type="button" data-testid="claim-delete" onclick={() => changeStatus(claim, 'delete')}>Delete</button>
      <button type="button" data-testid="claim-restore" onclick={() => changeStatus(claim, 'restore')}>Restore</button>
      <input data-testid="claim-defer-date" aria-label="Defer until" placeholder="yyyy-mm-dd"
        bind:value={deferDates[claim.id]} oninput={() => delete actionErrors[claim.id]} />
      <button type="button" data-testid="claim-defer" onclick={() => defer(claim)}>Defer</button>
      <input data-testid="claim-date-new" aria-label="New date" placeholder="yyyy-mm-dd"
        bind:value={redateDates[claim.id]} oninput={() => delete actionErrors[claim.id]} />
      <button type="button" data-testid="claim-redate" onclick={() => redate(claim)}>Re-date</button>
      <select data-testid="claim-reassign-to" aria-label="Move to" bind:value={reassignTo[claim.id]}
        onchange={() => delete actionErrors[claim.id]}>
        <option value="">Move to…</option>
        {#each others as p (p.id)}<option value={String(p.id)}>{p.name}</option>{/each}
      </select>
      <button type="button" data-testid="claim-reassign" onclick={() => reassign(claim)}>Move</button>
      <span data-testid="claim-shares">{(claim.shares ?? []).map((s) => `${s.name} ${s.share}`).join(', ')}</span>
      <select data-testid="claim-share-select" aria-label="Share with" bind:value={shareWith[claim.id]}
        onchange={() => delete actionErrors[claim.id]}>
        <option value="">Share with…</option>
        {#each people as p (p.id)}<option value={String(p.id)}>{p.name}</option>{/each}
      </select>
      <input data-testid="claim-share-pct" aria-label="Share percent" inputmode="decimal" placeholder="share %"
        bind:value={sharePcts[claim.id]} oninput={() => delete actionErrors[claim.id]} />
      <button type="button" data-testid="claim-share-add" onclick={() => share(claim)}>Share</button>
      <input data-testid="claim-split-amount" aria-label="Amount to split off" inputmode="decimal" placeholder="amount"
        bind:value={splitAmounts[claim.id]} oninput={() => delete actionErrors[claim.id]} />
      <button type="button" data-testid="claim-split" onclick={() => split(claim)}>Split</button>
      <input data-testid="claim-settle-part-amount" aria-label="Amount to settle" inputmode="decimal" placeholder="amount"
        bind:value={settlePartAmounts[claim.id]} oninput={() => delete actionErrors[claim.id]} />
      <button type="button" data-testid="claim-settle-part" onclick={() => settlePart(claim)}>Settle part</button>
      <input data-testid="claim-inline-amount" aria-label="New amount" inputmode="decimal" placeholder="amount"
        bind:value={inlineAmounts[claim.id]} oninput={() => delete actionErrors[claim.id]} />
      <button type="button" data-testid="claim-inline-save" onclick={() => saveInlineAmount(claim)}>Save amount</button>
      {#if editingId === claim.id}
        <button type="button" data-testid="claim-cancel" onclick={cancelEditor}>Cancel</button>
      {:else}
        <button type="button" data-testid="claim-edit" onclick={() => openEditor(claim)}>Edit</button>
      {/if}
      <ol class="claim-log" aria-label="Status log">
        {#each claim.log as line, i (i)}<li data-testid="claim-log-line">{line}</li>{/each}
      </ol>
      <button type="button" data-testid="claim-timeline" onclick={() => showTimeline(claim)}>Timeline</button>
      {#if timelines[claim.id]}
        <ol class="claim-timeline" aria-label="Timeline">
          {#each timelines[claim.id] as line, i (i)}<li data-testid="claim-timeline-line">{line}</li>{/each}
        </ol>
      {/if}
      <ol class="claim-comments" aria-label="Comments">
        {#each claim.comments ?? [] as line, i (i)}<li data-testid="claim-comments-line">{line}</li>{/each}
      </ol>
      <ol class="claim-lines" aria-label="Lines">
        {#each claim.lines ?? [] as line, i (i)}<li data-testid="claim-lines-line">{line}</li>{/each}
      </ol>
      <input data-testid="claim-line-label" aria-label="Line label" placeholder="label"
        bind:value={lineLabels[claim.id]} oninput={() => delete actionErrors[claim.id]} />
      <input data-testid="claim-line-qty" aria-label="Line quantity" inputmode="numeric" placeholder="qty"
        bind:value={lineQtys[claim.id]} oninput={() => delete actionErrors[claim.id]} />
      <input data-testid="claim-line-unit" aria-label="Line unit amount" inputmode="decimal" placeholder="unit"
        bind:value={lineUnits[claim.id]} oninput={() => delete actionErrors[claim.id]} />
      <button type="button" data-testid="claim-line-add" onclick={() => addLine(claim)}>Add line</button>
      <input data-testid="claim-comment-text" aria-label="Comment" placeholder="comment"
        bind:value={commentTexts[claim.id]} oninput={() => delete actionErrors[claim.id]} />
      <button type="button" data-testid="claim-comment-add" onclick={() => addComment(claim)}>Comment</button>
      {#if actionErrors[claim.id]}<p data-testid="claim-error">{actionErrors[claim.id]}</p>{/if}
    </li>
  {/each}
</ul>
