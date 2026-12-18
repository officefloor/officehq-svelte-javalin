<script lang="ts">
  import { fig, showCents } from '../locale.svelte';
  import { getJson, postJson, HttpError, settled } from '../api/http';
  import { AMOUNT, cents, formatCents } from '../money';
  import Claims, { valueOn, byListOrder, claimDueCents, counts, holderPart, tagsOf, daysBetween, deferred, isOpen, overdue, roundOn, statusAt, type Claim, type Dated } from './Claims.svelte';
  import Rates, { grades, gradeOn, rateOn, sameKey, type DatedGrade, type Grade, type Rate } from './Rates.svelte';
  import Periods, { periodOf, type Period } from './Periods.svelte';
  import Settings from './Settings.svelte';
  import Delegations from './Delegations.svelte';
  import Holidays from './Holidays.svelte';
  import GradeRetire from './GradeRetire.svelte';
  import VoidReasons from './VoidReasons.svelte';
  import Notes from './Notes.svelte';
  import Templates, { type Template } from './Templates.svelte';
  import Pools from './Pools.svelte';
  import Crews, { crewDueTotal, type Crew } from './Crews.svelte';
  import Plans, { type Plan } from './Plans.svelte';
  import { crewPools, heldPeople, personCutTotals, poolCuts, splitShares, type Pool } from '../pools';
  import Summary from './Summary.svelte';
  import Header from './Header.svelte';
  import Consolidated from './Consolidated.svelte';
  import Dashboard from './Dashboard.svelte';
  import TreeSearch from './TreeSearch.svelte';
  import { session, viewToday } from '../session.svelte';
  import { csvValue, downloadCsv } from '../csv';
  import { COLUMNS, columnShown, setColumnShown } from '../columns.svelte';

  // The people on the active sheet. `loaded` changes on every sheet load, so loading the same id
  // again re-reads the list from the store.
  // `showRetired` belongs to the screen: retired people get a row only while it is on.
  // `onloaded` is told the sheet id once its people are on screen (or could not be loaded).
  let { sheetId, loaded, showRetired, onloaded }: { sheetId: string; loaded: number; showRetired: boolean; onloaded?: (sheetId: string) => void } = $props();

  type Person = { id: number; name: string; version: number;
    grades: DatedGrade[]; // every grade recorded, each with its from-date (the first from the start)
    statementCount: number; // how many statements have been taken
    statedTotal: string | null; // the last statement's due-total; null before the first
    statementDate: string | null; // the sheet's today when the last statement was taken
    retiredFrom: string | null; // set, the person counts as retired at once, whatever the date
    terms: number | null; // their own terms in force on the sheet's today; null for none
    contact: string | null; // their contact, trimmed and lower-cased; null for none
    tags: string | null; // their tags, lower-cased, sorted and comma separated ("a,b"); null when none
    clashing: boolean; // their name or an alias is in use on another sheet of the sheet's tree
    origin: string | null; // the sheet they were transferred from; null for anyone else
    retirements: Retirement[]; // past retirements, oldest first: from the retired-from date to the day unretired
    snapshots: Snapshot[]; // a line per SNAPSHOT written for them, oldest first
    statements: StatementLine[]; // a line per statement still standing, in the order taken
    holds: Hold[]; // by from-date: their open (OPEN, PENDING) claims dated within one, unless bound by a
    // statement, count in no live total; their other claims still do
    flag: string | null; // a steward's flag reason while in force on the sheet's today; null otherwise
    approver: string | null; // the user who may approve or reject their PENDING claims; null for none
  };
  // A hold from a date to a date (inclusive; null: open-ended).
  type Hold = { from: string; to: string | null };
  // A past retirement: from its retired-from date to the day the person was unretired.
  type Retirement = { from: string; to: string };
  // A snapshot: the day being left when the sheet's today changed, and their due-total then ('n/a' when none).
  type Snapshot = { day: string; dueTotal: string };
  // A statement still standing: its date and its due-total ('n/a' when none).
  type StatementLine = { date: string; dueTotal: string };

  let people = $state<Person[]>([]);
  let claims = $state<Claim[]>([]); // every claim on the sheet, newest first
  let templates = $state<Template[]>([]); // the sheet's claim templates, by name
  let voidReasons = $state<string[]>([]); // the sheet's void reasons, in the order they were added
  let knownTags = $state<string[]>([]); // every tag ever used on the sheet, as the store held them when loaded
  let ownRates = $state<Rate[]>([]); // the rates set on this sheet
  let inheritedRates = $state<Rate[]>([]); // the rates set on its ancestors, each with its level
  let parent = $state(''); // the sheet's parent ('' for none), read and saved by the settings
  // Every rate the sheet goes by: its own, else its ancestors' (see rateOn).
  const rateList = $derived([...ownRates, ...inheritedRates]);
  let periods = $state<Period[]>([]); // by from-date
  let cap = $state(''); // the sheet's cap ('' for none), read and saved by the settings
  let caps = $state<Dated>([]); // the sheet's dated caps: a person's is the one in force on the date of their latest claim that counts
  let policyFroms = $state<string[]>([]); // each policy version's from-date, in order ('' for none: counts always)
  let floors = $state<Dated>([]); // the sheet's dated floors, read and saved by the settings
  let latePcts = $state<Dated>([]); // the sheet's dated late percents, read and saved by the settings
  let policyDate = $state(''); // the sheet's policy date as set ('' for none), read and saved by the settings
  let roundings = $state<Dated>([]); // the sheet's dated rounding modes, read and saved by the settings
  let fiscalStartMonth = $state(1); // the sheet's fiscal year start month (1 to 12), read and saved by the settings
  let scoreMid = $state(''); // the sheet's score thresholds ('' when blank), read and saved by the settings
  let scoreHigh = $state('');
  let pot = $state(''); // the sheet's pot ('' for none), read and saved by the settings; shared out in the pools
  let pools = $state<Pool[]>([]); // the sheet's pools, loaded by the pools list
  let crews = $state<Crew[]>([]); // the sheet's crews, loaded by the crews list
  let graces = $state<Record<string, Dated>>({}); // each grade's dated grace days, read and saved by the settings
  const late = $derived({ pct: latePcts, today: viewToday(), policyDate: policyDate || viewToday(), grace: graces, rounding: roundings });
  let listError = $state('');
  let editingId = $state<number | null>(null);
  let editingVersion = 0; // the version of the person the editor loaded
  let formName = $state('');
  let formGrade = $state<Grade>('A');
  let formGradeFrom = $state(''); // the date the grade applies from (blank: the sheet's today)
  let formTerms = $state(''); // the person's own terms in days (blank: none)
  let formTermsFrom = $state(''); // the date the terms apply from (blank: the beginning of time)
  let formContact = $state(''); // the person's contact (blank: none)
  let formTags = $state(''); // the person's tags, comma separated (blank: none)
  let formError = $state('');
  let saving = $state(false);
  // The quick-add bar: a name and an amount make a draft claim, adding the person when new.
  let quickName = $state('');
  let quickAmount = $state('');
  let quickError = $state('');
  let quickSaving = $state(false);
  // The paste box: lines of name,amount,date,note each add (or update a matching draft) and open a
  // claim; the count of lines that went through is cleared while the next paste runs.
  let pasteText = $state('');
  let pasteError = $state('');
  let pasteAdded = $state<number | null>(null);
  let pasting = $state(false);
  // The import box: lines of name,grade,terms,contact each add a person; the last import's count
  // is cleared while the next one runs.
  let importText = $state('');
  let importError = $state('');
  let importAdded = $state<number | null>(null);
  let importUpdated = $state<number | null>(null);
  let importing = $state(false);
  // The error of the last statement taken on a person, by person id.
  let personErrors = $state<Record<number, string>>({});
  // People with a statement still waiting for its answer; a second press meanwhile is ignored.
  const stating = new Set<number>();
  // The as-of date typed beside each person's statement button (blank: the statement now), by person id.
  let statementDates = $state<Record<number, string>>({});
  // The retire-from date typed on each person's row (blank: the sheet's today), by person id.
  let retireDates = $state<Record<number, string>>({});
  const retiring = new Set<number>();
  // People with a move up or down under way, by person id.
  const moving = new Set<number>();
  // The people the signed-in user watches, by id (re-read on every load).
  let watched = $state<Set<number>>(new Set());
  const watchToggling = new Set<number>();
  const holding = new Set<number>();
  // The person chosen on each person's row to merge them into, by person id.
  let mergeInto = $state<Record<number, string>>({});
  const merging = new Set<number>();
  // The sheet id typed on each person's row to transfer them to, by person id.
  let transferTo = $state<Record<number, string>>({});
  const transferring = new Set<number>();
  // The hold from- and to-dates typed on each person's row (blank from: the sheet's today; blank to: open-ended).
  let holdFrom = $state<Record<number, string>>({});
  let holdTo = $state<Record<number, string>>({});
  // The flag reason and until-date typed on each person's row (blank until: the sheet's today).
  let flagReason = $state<Record<number, string>>({});
  let flagUntil = $state<Record<number, string>>({});
  const flagging = new Set<number>();
  // The approver typed on each person's row.
  let approverInput = $state<Record<number, string>>({});
  const approving = new Set<number>();
  // Who backs whom: each link names a person and one of their patrons.
  type Patron = { personId: number; patronId: number };
  let patronLinks = $state<Patron[]>([]);
  // The patron chosen in each person's row, and the error of their last patron added, by person id.
  let patronChoice = $state<Record<number, string>>({});
  let patronErrors = $state<Record<number, string>>({});
  const patronAdding = new Set<number>();
  // Each person's aliases (other names they go by), and the alias typed on each person's row, by person id.
  type Alias = { personId: number; alias: string };
  let aliasList = $state<Alias[]>([]);
  let aliasInput = $state<Record<number, string>>({});
  const aliasAdding = new Set<number>();
  // Every plan on the sheet, in the order they were added; the last generate's count, cleared while
  // the next one runs.
  let plans = $state<Plan[]>([]);
  let planGenerated = $state<number | null>(null);
  let planGenerateError = $state('');
  let planGenerating = $state(false);
  const plansByPerson = $derived.by(() => {
    const out = new Map<number, Plan[]>();
    for (const p of plans) {
      const list = out.get(p.personId);
      if (list) list.push(p);
      else out.set(p.personId, [p]);
    }
    return out;
  });
  // The claims ticked for a bulk action, by claim id.
  let selectedClaims = $state<Record<number, boolean>>({});
  // The last bulk open's result; cleared while the next one runs.
  let bulkResult = $state<{ opened: number; refused: number } | null>(null);
  let bulkError = $state('');
  let bulkOpening = $state(false);
  // The last bulk settle's result; cleared while the next one runs.
  let settleResult = $state<{ settled: number; refused: number } | null>(null);
  let settleError = $state('');
  let bulkSettling = $state(false);
  // The number of the sheet's last settle batch (0: none yet), re-read on every load.
  let lastBatch = $state(0);
  // The person to move the ticked claims to; the last bulk move's result, cleared while the next one runs.
  let reassignTo = $state('');
  let reassignResult = $state<{ reassigned: number; refused: number } | null>(null);
  let reassignError = $state('');
  let bulkReassigning = $state(false);
  // The date to re-date the ticked claims to; the last bulk re-date's result, cleared while the next one runs.
  let redateDate = $state('');
  let redateResult = $state<{ redated: number; refused: number } | null>(null);
  let redateError = $state('');
  let bulkRedating = $state(false);
  // The reason to void the ticked claims with (blank: none); the last bulk void's result, cleared while the next one runs.
  let bulkVoidReason = $state('');
  let voidResult = $state<{ voided: number; refused: number } | null>(null);
  let voidError = $state('');
  let bulkVoiding = $state(false);
  // The people ticked for a bulk grade, by person id; the grade and from-date (blank: the sheet's
  // today) to give them; the last bulk grade's count, cleared while the next one runs.
  let selectedPeople = $state<Record<number, boolean>>({});
  let bulkGradeValue = $state<Grade>('A');
  let bulkGradeFrom = $state('');
  let bulkGraded = $state<number | null>(null);
  let bulkGradeError = $state('');
  let bulkGrading = $state(false);
  // Each row's grade select (by person id; unset: the grade in force on the sheet's today) and
  // the rows whose grade is being saved.
  let inlineGrades = $state<Record<number, Grade>>({});
  const inlineGrading = new Set<number>();
  let bulkRetireFrom = $state('');
  let bulkRetired = $state<number | null>(null);
  let bulkRetireError = $state('');
  let bulkRetiring = $state(false);
  // The from- and to-dates (blank from: the sheet's today; blank to: open-ended) to hold the ticked
  // people with; the last bulk hold's count, cleared while the next one runs.
  let bulkHoldFrom = $state('');
  let bulkHoldTo = $state('');
  let bulkHeld = $state<number | null>(null);
  let bulkHoldError = $state('');
  let bulkHolding = $state(false);
  // Retired people are kept (their settled and statement-bound claims count in every total; their other open
  // ones too until their retirement date is reached) but listed only when asked for.
  const shownPeople = $derived(showRetired ? people : people.filter((p) => p.retiredFrom === null));
  // How this screen orders the rows (this user's screen only; never saved). It changes only what is
  // shown: positions, rollups and every action keep going by list order (`shownPeople`).
  type SortKey = 'added' | 'name' | 'grade' | 'due-total';
  let sortKey = $state<SortKey>('added');

  const base = $derived(`/api/sheets/${encodeURIComponent(sheetId)}/people`);
  const claimsBase = $derived(`/api/sheets/${encodeURIComponent(sheetId)}/claims`);

  const retiredFromOf = $derived(new Map(people.map((p) => [p.id, p.retiredFrom])));
  // Whether the claim's person has reached their retirement date (the sheet's today on or after it).
  function retiredReached(c: Claim): boolean {
    const from = retiredFromOf.get(c.personId) ?? null;
    return from !== null && from <= viewToday();
  }
  // Whether a claim counts in the live totals: counting, and not an open (OPEN or PENDING) claim of a
  // person whose retirement date is reached, unless a statement binds it; nor a deferred one. A hold
  // takes nothing out of any total (it only leaves the held person out of the pool cuts).
  function live(c: Claim): boolean {
    if (!counts(c) || deferred(c, viewToday())) return false;
    if (!isOpen(c) || c.stated) return true;
    return !retiredReached(c);
  }

  // Whether a claim's amount counts in claimed: as `live`.
  function liveClaimed(c: Claim): boolean {
    if (!counts(c) || deferred(c, viewToday())) return false;
    if (!isOpen(c) || c.stated) return true;
    return !retiredReached(c);
  }

  // Whether a claim counts in a period's live figures: by the status it had at the end of the period's
  // last day (`end`), as its log records it (none when added after): counting then, and not an open claim
  // of a person whose retirement date is reached, unless a statement binds it; nor one deferred now.
  function countedAtEnd(c: Claim, end: string): boolean {
    const status = statusAt(c, end);
    if (status === undefined || deferred(c, viewToday())) return false;
    if (status === 'SETTLED') return true;
    if (status !== 'OPEN' && status !== 'PENDING') return false;
    // A retirement leaves out only a claim that is still open now.
    return c.stated || !isOpen(c) || !retiredReached(c);
  }

  // Whether a person is active: an open (OPEN or PENDING) claim that counts in the live totals, dated
  // within the 30 days up to and including the sheet's today.
  const activePeople = $derived.by(() => {
    const active = new Set<number>();
    for (const c of claims) {
      if (!isOpen(c) || !live(c)) continue;
      const age = daysBetween(c.date, viewToday());
      if (age >= 0 && age < 30) active.add(c.personId);
    }
    return active;
  });

  const claimsByPerson = $derived.by(() => {
    const by = new Map<number, Claim[]>();
    for (const c of claims) {
      const list = by.get(c.personId);
      if (list) list.push(c);
      else by.set(c.personId, [c]);
    }
    return by;
  });
  // A person's timeline: a line per dated thing about them, by date; on one date their grade changes,
  // then claims (by their line), then holds, then retirements, then unretirements.
  function timeline(person: Person): string[] {
    const items: { date: string; kind: number; order: number; text: string }[] = [];
    for (const g of person.grades) if (g.from) items.push({ date: g.from, kind: 0, order: 0, text: `grade ${g.grade}` });
    for (const c of claimsByPerson.get(person.id) ?? [])
      items.push({ date: c.date, kind: 1, order: 0, text: `claim ${c.amount} ${c.status}` });
    person.holds.forEach((h, i) =>
      items.push({ date: h.from, kind: 2, order: i, text: h.to ? `hold to ${h.to}` : 'hold' }));
    const retirements = [...person.retirements, ...(person.retiredFrom ? [{ from: person.retiredFrom, to: null }] : [])];
    retirements.forEach((r, i) => {
      items.push({ date: r.from, kind: 3, order: i, text: 'retired' });
      if (r.to) items.push({ date: r.to, kind: 4, order: i, text: 'unretired' });
    });
    items.sort((a, b) => (a.date < b.date ? -1 : a.date > b.date ? 1 : a.kind - b.kind || a.order - b.order || (a.text < b.text ? -1 : a.text > b.text ? 1 : 0)));
    return items.map((t) => `${t.date} ${t.text}`);
  }
  // The shares each person holds in other people's claims, by holder id.
  const sharesByHolder = $derived.by(() => {
    const by = new Map<number, { claim: Claim; share: string }[]>();
    for (const c of claims) {
      for (const s of c.shares ?? []) {
        const list = by.get(s.personId);
        if (list) list.push({ claim: c, share: s.share });
        else by.set(s.personId, [{ claim: c, share: s.share }]);
      }
    }
    return by;
  });
  // A holder's part (in cents) of a shared claim whose figure is `due`: see holderPart; null when the
  // holder's grade has no rate on the claim's date (the part is then 0.00).
  function partOf(c: Claim, due: number, holderId: number, share: string): number | null {
    return holderPart(c, due, share, rateList, gradesOf.get(holderId) ?? [], late, roundingOf(c));
  }
  // What the claim's own person counts of its figure (in cents): all of it less its holders' parts.
  function ownPart(c: Claim, due: number): number {
    return (c.shares ?? []).reduce((rest, s) => rest - (partOf(c, due, s.personId, s.share) ?? 0), due);
  }
  // Each person's figures (in cents) of the claims that count for them: their own claims at their own
  // part, and the claims they hold a share of at that part; null for a claim with no figure.
  function figuresOf(p: Person): { claim: Claim; due: number | null }[] {
    const out: { claim: Claim; due: number | null }[] = [];
    for (const c of claimsByPerson.get(p.id) ?? []) {
      if (!live(c)) continue;
      const due = claimDueCents(c, rateList, p.grades, floors, late, roundingOf(c));
      out.push({ claim: c, due: due === null ? null : ownPart(c, due) });
    }
    for (const { claim: c, share } of sharesByHolder.get(p.id) ?? []) {
      if (!live(c)) continue;
      const due = claimDueCents(c, rateList, gradesOf.get(c.personId) ?? [], floors, late, roundingOf(c));
      out.push({ claim: c, due: due === null ? null : partOf(c, due, p.id, share) });
    }
    return out;
  }
  // The date a claim rounds by (a correction: the date of the claim it corrects).
  function roundingOf(c: Claim): string {
    return roundOn(c, claimsByPerson.get(c.personId) ?? []);
  }
  // Claimed leaves out corrections (claims that correct another); due still counts them.
  const claimedByPerson = $derived.by(() => {
    const by = new Map<number, number>();
    for (const c of claims) if (liveClaimed(c) && c.corrects === null) by.set(c.personId, (by.get(c.personId) ?? 0) + cents(c.amount));
    return by;
  });
  const claimedTotal = $derived(claims.reduce((sum, c) => sum + (liveClaimed(c) && c.corrects === null ? cents(c.amount) : 0), 0));
  // The rate in force on the sheet's today for each grade.
  const rates = $derived(new Map(grades.map((g) => [g, rateOn(rateList, g, viewToday())])));
  // A person's grade in force on the sheet's today.
  function gradeNow(p: Person): Grade | undefined {
    return gradeOn(p.grades, viewToday());
  }
  // A person's name as the screen shows it: "<name> (<grade in force today>)".
  function shownName(p: Person): string {
    const grade = gradeNow(p);
    return grade === undefined ? p.name : `${p.name} (${grade})`;
  }
  const shownNames = $derived(new Map(people.map((p) => [p.id, shownName(p)])));
  const gradesOf = $derived(new Map(people.map((p) => [p.id, p.grades])));
  // A person's due-total: the sum of their counting claims' already-rounded figures (a settled claim's
  // frozen figure, otherwise its live one); 0.00 with nothing that counts. When their grade has no rate
  // today it is null (n/a) unless a counting claim has a figure (frozen, bound, or live at the rate
  // of an earlier grade): then the figures there are.
  // This is the sum before the cap; `dueByPerson` holds it to the cap.
  const uncappedByPerson = $derived.by(() => {
    const by = new Map<number, number | null>();
    for (const p of people) {
      let sum = 0;
      let frozen = false;
      for (const { due } of figuresOf(p)) {
        if (due !== null) frozen = true;
        sum += due ?? 0;
      }
      const grade = gradeNow(p);
      by.set(p.id, (grade === undefined || rates.get(grade) === undefined) && !frozen ? null : sum);
    }
    return by;
  });
  // Each person's due-total before the cap split by status: settled (their SETTLED claims that count, at
  // their frozen figures, corrections included) and open (their OPEN and PENDING claims that count, so
  // held, deferred and retired-and-excluded ones are left out); a claim with no figure adds nothing.
  const splitByPerson = $derived.by(() => {
    const by = new Map<number, { settled: number; open: number; scored: number }>();
    for (const p of people) {
      const acc = { settled: 0, open: 0, scored: 0 }; // scored: the settled figures less corrections
      for (const { claim: c, due: figure } of figuresOf(p)) {
        const due = figure ?? 0;
        if (c.status === 'SETTLED') {
          acc.settled += due;
          if (c.corrects === null) acc.scored += due;
        } else acc.open += due;
      }
      by.set(p.id, acc);
    }
    return by;
  });
  // The sheet's settled- and open-totals: everyone has a figure (0.00 with nothing), trimmed.
  const settledTotal = $derived(trimmedSum(people.map((p) => splitByPerson.get(p.id)?.settled ?? 0)));
  // Each person's cuts across every pool they are a member of, added up, and everyone's added up. A
  // person with a hold in force on the screen's day cuts nothing; the others share out their cut.
  // The sheet's pools and its crews, each crew a pool too.
  const allPools = $derived([...pools, ...crewPools(crews)]);
  const cutByPerson = $derived(
    personCutTotals(
      allPools,
      poolCuts(allPools, new Set(people.filter((p) => p.retiredFrom !== null).map((p) => p.id)), pot, heldPeople(people, viewToday()), viewToday()),
    ),
  );
  // The sheet's cut total: everyone has a figure (0.00 when they cut nothing), trimmed.
  const cutTotal = $derived(trimmedSum(people.map((p) => cutByPerson.get(p.id) ?? 0)));
  const openTotal = $derived(trimmedSum(people.map((p) => splitByPerson.get(p.id)?.open ?? 0)));
  // The room a person's due-total has under the cap: the cap covers their due-total plus their cut
  // total, so it is the cap less their cut total, not below 0.00 (null when there is no cap).
  // A person's cap is the one in force on the date of their latest claim that counts (the screen's day with none).
  const capByPerson = $derived.by(() => {
    const by = new Map<number, number | null>();
    for (const p of people) {
      let latest = '';
      for (const { claim: c } of figuresOf(p)) if (c.date > latest) latest = c.date;
      const v = valueOn(caps, latest === '' ? viewToday() : latest, '');
      by.set(p.id, v === '' ? null : cents(v));
    }
    return by;
  });
  function capRoom(personId: number): number | null {
    const capCents = capByPerson.get(personId) ?? null;
    return capCents === null ? null : Math.max(capCents - (cutByPerson.get(personId) ?? 0), 0);
  }
  // A person's due-total as shown and added up: at most the cap less their cut total (n/a is not capped).
  const dueByPerson = $derived.by(() => {
    const by = new Map<number, number | null>();
    for (const [id, due] of uncappedByPerson) {
      const room = capRoom(id);
      by.set(id, due === null || room === null ? due : Math.min(due, room));
    }
    return by;
  });
  // A person's excess: how far the sum of their figures is above the cap less their cut total (0 otherwise).
  function excess(personId: number): number {
    const due = uncappedByPerson.get(personId) ?? null;
    const room = capRoom(personId);
    return due === null || room === null ? 0 : Math.max(due - room, 0);
  }
  // Each person's due-total for each period, in cents, by period id then person id: the figures (their
  // dues as shown now) of their claims whose date falls in it and that counted at its end (none as 0.00);
  // with their opening figure pasted for it added; a closed period's are the ones fixed when it was
  // closed (0.00 for a person added since).
  const dueByPersonPeriod = $derived.by(() => {
    const by = new Map<number, Map<number, number>>();
    for (const p of periods) {
      const row = new Map<number, number>();
      for (const person of people) row.set(person.id, p.closed ? cents(p.personTotals?.[person.id] ?? '0.00') : 0);
      by.set(p.id, row);
    }
    for (const c of claims) {
      const period = periodOf(periods, c.dueBy);
      if (!period || period.closed || !countedAtEnd(c, period.to)) continue;
      const row = by.get(period.id)!;
      if (!row.has(c.personId)) continue;
      const due = claimDueCents(c, rateList, gradesOf.get(c.personId) ?? [], floors, late, roundingOf(c)) ?? 0;
      row.set(c.personId, (row.get(c.personId) ?? 0) + due);
    }
    return by;
  });
  // Each person's carried figure for each period, in cents, by period id then person id: the figures
  // (their dues as shown now) of their claims that count which belong to a period ending before this
  // one starts and were still OPEN or PENDING at the end of this one, by the status log (none as 0.00);
  // with their opening figure pasted for it added; a closed period's are the ones fixed when it was
  // closed (0.00 for a person added since).
  const carriedByPersonPeriod = $derived.by(() => {
    const by = new Map<number, Map<number, number>>();
    for (const p of periods) {
      const row = new Map<number, number>();
      if (p.closed) for (const person of people) row.set(person.id, cents(p.personCarried?.[person.id] ?? '0.00'));
      else for (const person of people) row.set(person.id, cents(p.personOpening?.[person.id] ?? '0.00'));
      by.set(p.id, row);
    }
    for (const c of claims) {
      const own = periodOf(periods, c.dueBy);
      if (!own) continue;
      for (const p of periods) {
        if (p.closed || own.to >= p.from) continue;
        const status = statusAt(c, p.to);
        if ((status !== 'OPEN' && status !== 'PENDING') || !countedAtEnd(c, p.to)) continue;
        const row = by.get(p.id)!;
        const due = claimDueCents(c, rateList, gradesOf.get(c.personId) ?? [], floors, late, roundingOf(c)) ?? 0;
        row.set(c.personId, (row.get(c.personId) ?? 0) + due);
      }
    }
    return by;
  });
  // How many claims belong to each period (that of their due-by), VOID and DELETED claims left out.
  const claimsByPeriod = $derived.by(() => {
    const by = new Map<number, number>();
    for (const c of claims) {
      if (c.status === 'VOID' || c.status === 'DELETED') continue;
      const period = periodOf(periods, c.dueBy);
      if (period) by.set(period.id, (by.get(period.id) ?? 0) + 1);
    }
    return by;
  });
  // A period's due-total: the sum of the people's figures for it.
  const dueByPeriod = $derived.by(() => {
    const by = new Map<number, number>();
    for (const [id, row] of dueByPersonPeriod) by.set(id, [...row.values()].reduce((sum, d) => sum + d, 0));
    return by;
  });
  // The classic summary's period due-totals, in cents, by period id: the figures (their dues as shown
  // now) of the claims whose date falls in it, each counted by its status now (as in the live totals);
  // a closed period's is the figure fixed when it was closed.
  const classicDueByPeriod = $derived.by(() => {
    const by = new Map<number, number>();
    for (const p of periods) by.set(p.id, p.closed ? cents(p.closedTotal ?? '0.00') : 0);
    const onSheet = new Set(people.map((p) => p.id));
    for (const c of claims) {
      const period = periodOf(periods, c.dueBy);
      if (!period || period.closed || !onSheet.has(c.personId) || !live(c)) continue;
      const due = claimDueCents(c, rateList, gradesOf.get(c.personId) ?? [], floors, late, roundingOf(c)) ?? 0;
      by.set(period.id, (by.get(period.id) ?? 0) + due);
    }
    return by;
  });
  // Each person's overdue claims that count in the live totals: how many, and the sum of their dues.
  const overdueByPerson = $derived.by(() => {
    const by = new Map<number, { count: number; total: number }>();
    for (const c of claims) {
      if (!live(c) || !overdue(c, gradesOf.get(c.personId) ?? [], late)) continue;
      const due = claimDueCents(c, rateList, gradesOf.get(c.personId) ?? [], floors, late, roundingOf(c)) ?? 0;
      const acc = by.get(c.personId) ?? { count: 0, total: 0 };
      by.set(c.personId, { count: acc.count + 1, total: acc.total + due });
    }
    return by;
  });
  // Each person's open (OPEN or PENDING) claims that count in the live totals, their dues summed by the
  // claim's age on the sheet's today (days from its date): 0 to 30 (a claim dated after today too),
  // 31 to 60, and 61 or more.
  const agedByPerson = $derived.by(() => {
    const by = new Map<number, [number, number, number]>();
    for (const c of claims) {
      if (!isOpen(c) || !live(c)) continue;
      const due = claimDueCents(c, rateList, gradesOf.get(c.personId) ?? [], floors, late, roundingOf(c)) ?? 0;
      const age = daysBetween(c.date, viewToday());
      const acc = by.get(c.personId) ?? [0, 0, 0];
      acc[age <= 30 ? 0 : age <= 60 ? 1 : 2] += due;
      by.set(c.personId, acc);
    }
    return by;
  });
  // Each person's score: their settled figures (the due of their SETTLED claims that count and correct nothing) divided
  // by 100, minus 5 for every overdue claim of theirs that counts, rounded half to even to a whole
  // number. Done in whole cents: (settled - 50000 x overdue) / 10000.
  function score(personId: number): number {
    const n = (splitByPerson.get(personId)?.scored ?? 0) - 50000 * (overdueByPerson.get(personId)?.count ?? 0);
    const size = Math.abs(n);
    let whole = Math.floor(size / 10000);
    const rest = size % 10000;
    if (rest > 5000 || (rest === 5000 && whole % 2 === 1)) whole += 1;
    return n < 0 ? -whole : whole;
  }
  // A person's band by their score: HIGH at or above the high threshold, MID at or above the mid one,
  // else LOW; '' while either threshold is blank.
  function band(personId: number): string {
    if (scoreMid === '' || scoreHigh === '') return '';
    const s = score(personId);
    return s >= Number(scoreHigh) ? 'HIGH' : s >= Number(scoreMid) ? 'MID' : 'LOW';
  }
  const overdueCount = $derived([...overdueByPerson.values()].reduce((sum, o) => sum + o.count, 0));
  // The sheet's age buckets: the people's buckets added up, not trimmed.
  const agedTotals = $derived(
    people.reduce<[number, number, number]>((acc, p) => {
      const b = agedByPerson.get(p.id);
      return b ? [acc[0] + b[0], acc[1] + b[1], acc[2] + b[2]] : acc;
    }, [0, 0, 0]),
  );
  // A sheet total over the people's figures: their sum, leaving out the single highest and the single
  // lowest when three or more people have a figure.
  function trimmedSum(figures: number[]): number {
    const sum = figures.reduce((acc, f) => acc + f, 0);
    return figures.length >= 3 ? sum - Math.max(...figures) - Math.min(...figures) : sum;
  }
  // The sheet's overdue-total: everyone has a figure (0.00 with nothing overdue), trimmed.
  const overdueTotal = $derived(trimmedSum(people.map((p) => overdueByPerson.get(p.id)?.total ?? 0)));
  // Each person's aliases, sorted as names are compared (without regard to case).
  const aliasesByPerson = $derived.by(() => {
    const by = new Map<number, string[]>();
    for (const a of aliasList) {
      const list = by.get(a.personId);
      if (list) list.push(a.alias);
      else by.set(a.personId, [a.alias]);
    }
    for (const list of by.values()) list.sort((x, y) => {
      const a = x.toLowerCase(), b = y.toLowerCase();
      return a < b ? -1 : a > b ? 1 : 0;
    });
    return by;
  });

  // Each person's patrons with their shares (in hundredths): 100.00 split equally in the order they
  // were named, each rounded half to even, the remainder to the first-named; listed sorted by name.
  // Their backing: each patron's settled figure (their SETTLED claims dated within the 90 days up to
  // and including the sheet's today, each at its frozen figure) times their share divided by 100,
  // added up and rounded half to even to whole cents (0.00 with none).
  type ShareOf = { patron: Person; share: number };
  const patronsByPerson = $derived.by(() => {
    const byId = new Map(people.map((p) => [p.id, p]));
    const named = new Map<number, Person[]>();
    for (const l of patronLinks) {
      const patron = byId.get(l.patronId);
      if (!patron) continue;
      const list = named.get(l.personId);
      if (list) list.push(patron);
      else named.set(l.personId, [patron]);
    }
    const by = new Map<number, ShareOf[]>();
    for (const [personId, list] of named) {
      const shares = splitShares(list.length);
      const withShares = list.map((patron, i) => ({ patron, share: shares[i] }));
      withShares.sort((a, b) => (a.patron.name < b.patron.name ? -1 : a.patron.name > b.patron.name ? 1 : 0));
      by.set(personId, withShares);
    }
    return by;
  });
  function backing(personId: number): number {
    // Each term is in 1/10000 of a cent; the sum is rounded half to even to whole cents.
    const total = (patronsByPerson.get(personId) ?? []).reduce((sum, s) => sum + BigInt(recentSettled(s.patron)) * BigInt(s.share), 0n);
    const negative = total < 0n;
    const size = negative ? -total : total;
    const whole = size / 10000n;
    const rest = size % 10000n;
    const rounded = rest > 5000n || (rest === 5000n && whole % 2n === 1n) ? whole + 1n : whole;
    return Number(negative ? -rounded : rounded);
  }
  function recentSettled(p: Person): number {
    let sum = 0;
    for (const c of claimsByPerson.get(p.id) ?? []) {
      if (c.status !== 'SETTLED') continue;
      const age = daysBetween(c.date, viewToday());
      if (age < 0 || age >= 90) continue;
      sum += c.due !== null ? cents(c.due) : (claimDueCents(c, rateList, p.grades, floors, late, roundingOf(c)) ?? 0);
    }
    return sum;
  }

  // The sheet's due-total: the people's due-totals, n/a being no figure, trimmed.
  const dueTotal = $derived(trimmedSum([...dueByPerson.values()].filter((d): d is number => d !== null)));
  // The classic summary's sheet due-total: everyone's due-total added up, with no trimming.
  const classicDueTotal = $derived([...dueByPerson.values()].reduce<number>((sum, d) => sum + (d ?? 0), 0));

  // The signed-in user's own person: the one whose name or an alias is the user's name, compared
  // without regard to case; null when there is none.
  const myPerson = $derived.by(() => {
    const me = session.user.trim().toLowerCase();
    if (!me) return null;
    return (
      people.find((p) => p.name.toLowerCase() === me) ??
      people.find((p) => (aliasesByPerson.get(p.id) ?? []).some((a) => a.toLowerCase() === me)) ??
      null
    );
  });
  const myDue = $derived(myPerson ? showDue(dueByPerson.get(myPerson.id)) : '');
  const myOverdue = $derived(myPerson ? formatCents(overdueByPerson.get(myPerson.id)?.total ?? 0) : '');
  // The signed-in user's crew total: the due-totals of the crews their person leads, added up; ''
  // when they lead none.
  const myCrewDue = $derived.by(() => {
    if (!myPerson) return '';
    const led = crews.filter((k) => k.leadId === myPerson.id);
    return led.length ? formatCents(led.reduce((sum, k) => sum + crewDueTotal(k, dueByPerson), 0)) : '';
  });

  // The signed-in user's watched total: the due-totals of the people they watch, added up (an n/a
  // due-total counting as nothing); 0 when they watch no one.
  const watchedDue = $derived([...watched].reduce((sum, id) => sum + (dueByPerson.get(id) ?? 0), 0));

  // The summary's figures: each person not retired with their grade today and due-total, and the
  // sheet's claims counted by status.
  // The rows as shown: list order, or sorted by the chosen key (names as names are compared, without
  // regard to case; a missing grade and an n/a due-total last); equal keys keep list order.
  const sortedPeople = $derived.by(() => {
    if (sortKey === 'added') return shownPeople;
    const keyed = shownPeople.map((p, i) => {
      const key: string | number | null =
        sortKey === 'name' ? p.name.toLowerCase() : sortKey === 'grade' ? (gradeNow(p) ?? null) : (dueByPerson.get(p.id) ?? null);
      return { p, i, key };
    });
    keyed.sort((x, y) => {
      if (x.key === null || y.key === null) return x.key === y.key ? x.i - y.i : x.key === null ? 1 : -1;
      return x.key < y.key ? -1 : x.key > y.key ? 1 : x.i - y.i;
    });
    return keyed.map((k) => k.p);
  });

  // The people this user added since the sheet was last loaded: their rows stay listed for them until
  // the next load, so a restricted user sees the person they just added.
  let addedHere = $state<number[]>([]);
  // The people whose rows this user may see: everyone, but for a restricted user (or while the role
  // is not yet known) only their own person and the leads and members of the crews it leads or is in,
  // and the people they added since the last load.
  // Only the rows are limited: every total, figure and action still goes over everyone.
  const visibleIds = $derived.by((): Set<number> | null => {
    if (myRole !== '' && myRole !== 'restricted') return null;
    const ids = new Set<number>(addedHere);
    if (myRole === '' || !myPerson) return ids;
    const me = myPerson.id;
    ids.add(me);
    for (const k of crews) {
      if (k.leadId === me || k.members.some((m) => m.personId === me)) {
        if (k.leadId !== null) ids.add(k.leadId);
        for (const m of k.members) ids.add(m.personId);
      }
    }
    return ids;
  });
  const listedPeople = $derived(visibleIds === null ? sortedPeople : sortedPeople.filter((p) => visibleIds.has(p.id)));

  const summaryGrades = $derived(
    people.filter((p) => p.retiredFrom === null).map((p) => ({ grade: gradeNow(p), due: dueByPerson.get(p.id) ?? null, active: activePeople.has(p.id) })),
  );
  // A person's tags, sorted; none when they have none.
  function personTags(person: Person): string[] {
    return person.tags ? person.tags.split(',') : [];
  }
  // Every tag ever used on the sheet (those loaded, and any a claim or person carries since), sorted,
  // each with its due-total: the figures of the claims that count in the live totals carrying it, a
  // claim carrying it when the claim or its person does (counted once).
  const tagDues = $derived.by(() => {
    const by = new Map<string, number>(knownTags.map((t) => [t, 0]));
    const tagsByPerson = new Map<number, string[]>(people.map((p) => [p.id, personTags(p)]));
    for (const ts of tagsByPerson.values()) for (const t of ts) if (!by.has(t)) by.set(t, 0);
    for (const c of claims) for (const t of tagsOf(c)) if (!by.has(t)) by.set(t, 0);
    for (const c of claims) {
      const tags = new Set([...tagsOf(c), ...(tagsByPerson.get(c.personId) ?? [])]);
      if (tags.size === 0 || !live(c)) continue;
      const due = claimDueCents(c, rateList, gradesOf.get(c.personId) ?? [], floors, late, roundingOf(c)) ?? 0;
      for (const t of tags) by.set(t, (by.get(t) ?? 0) + due);
    }
    return [...by.entries()].sort(([a], [b]) => (a < b ? -1 : a > b ? 1 : 0));
  });
  // Every calendar month (yyyy-mm) any claim on the sheet is dated in, sorted, each with its due-total:
  // the figures of the claims dated in it that count in the live totals.
  const monthDues = $derived.by(() => {
    const by = new Map<string, number>();
    for (const c of claims) {
      const month = c.date.slice(0, 7);
      const due = live(c) ? (claimDueCents(c, rateList, gradesOf.get(c.personId) ?? [], floors, late, roundingOf(c)) ?? 0) : 0;
      by.set(month, (by.get(month) ?? 0) + due);
    }
    return [...by.entries()].sort(([a], [b]) => (a < b ? -1 : a > b ? 1 : 0));
  });
  // Per reason on the sheet's list, the count of VOID claims voided with it.
  const voidCounts = $derived.by(() => {
    const by = new Map<string, number>(voidReasons.map((r) => [r, 0]));
    for (const c of claims) if (c.status === 'VOID' && c.voidReason != null && by.has(c.voidReason)) by.set(c.voidReason, by.get(c.voidReason)! + 1);
    return by;
  });
  const statusCounts = $derived.by(() => {
    const by = new Map<string, number>();
    for (const c of claims) by.set(c.status, (by.get(c.status) ?? 0) + 1);
    return by;
  });

  // Per person, the count of their claims in each status.
  const statusCountsByPerson = $derived.by(() => {
    const by = new Map<number, Map<string, number>>();
    for (const c of claims) {
      const own = by.get(c.personId) ?? new Map<string, number>();
      own.set(c.status, (own.get(c.status) ?? 0) + 1);
      by.set(c.personId, own);
    }
    return by;
  });
  function personStatusCount(personId: number, status: string): number {
    return statusCountsByPerson.get(personId)?.get(status) ?? 0;
  }

  const myReviews = $derived(claims.filter((c) => c.status === 'REVIEW' && c.reviewUser === session.user).length);
  const reviewLateCount = $derived(claims.filter((c) => c.status === 'REVIEW' && c.reviewLate).length);
  const pendingLateCount = $derived(claims.filter((c) => c.status === 'PENDING' && c.pendingLate).length);

  function showDue(due: number | null | undefined): string {
    return due == null ? 'n/a' : formatCents(due);
  }

  // Snapshot comparison: per person in list order, the due-total of the SNAPSHOT written when the
  // sheet's today was changed away from the from-date (empty when none), against the one for the
  // to-date, or their due-total now when the to-date is blank. A later snapshot of a day wins.
  let snapshotFrom = $state('');
  let snapshotTo = $state('');
  let snapshotLines = $state<string[]>([]);

  function snapshotOn(person: Person, day: string): string {
    const found = (person.snapshots ?? []).filter((s) => s.day === day);
    return found.length ? found[found.length - 1].dueTotal : '';
  }

  // The snapshots are re-read from the store: a change of today writes them for every person.
  async function compareSnapshots(): Promise<void> {
    const from = snapshotFrom.trim();
    const to = snapshotTo.trim();
    const path = base;
    snapshotLines = [];
    let stored: Person[];
    try {
      stored = await getJson<Person[]>(path);
    } catch {
      stored = people;
    }
    if (path !== base) return;
    const byId = new Map(stored.map((p) => [p.id, p]));
    snapshotLines = people.map((p) => {
      const fresh = byId.get(p.id) ?? p;
      const then = from ? snapshotOn(fresh, from) : '';
      const now = to ? snapshotOn(fresh, to) : showDue(dueByPerson.get(p.id));
      return `${p.name} ${then} ${now}`.trim();
    });
  }

  // Downloads every person, retired included, in list order with their grade today, retired-from
  // date and due-total as shown.
  async function exportPeople(): Promise<void> {
    await settled(); // the figures as the screen shows them once a reload (an as-of date set) is done
    const lines = ['name,grade,retired-from,due-total'];
    for (const p of people) {
      const fields = [p.name, gradeNow(p) ?? '', p.retiredFrom ?? '', showDue(dueByPerson.get(p.id))];
      lines.push(fields.map(csvValue).join(','));
    }
    downloadCsv(lines, `people-${sheetId}.csv`);
  }

  // Downloads every claim, one line each: people in list order (retired included, shown or not),
  // each person's claims oldest first, with the figures as their row shows them.
  async function exportClaims(): Promise<void> {
    await settled();
    const lines = ['person,number,date,amount,due,status,period'];
    for (const p of people) {
      const own = [...(claimsByPerson.get(p.id) ?? [])].sort(byListOrder).reverse();
      for (const c of own) {
        const due = claimDueCents(c, rateList, p.grades, floors, late, roundingOf(c));
        const fields = [p.name, c.number == null ? '' : String(c.number), c.date, c.amount,
          showDue(due), c.status, periodOf(periods, c.dueBy)?.name ?? ''];
        lines.push(fields.map(csvValue).join(','));
      }
    }
    downloadCsv(lines, `claims-${sheetId}.csv`);
  }

  // Downloads the period figures: one line per person (list order) and period (order added), with
  // the figure and carried figure as the person's row shows them.
  async function exportPeriods(): Promise<void> {
    await settled();
    const lines = ['person,period,figure,carried'];
    const added = [...periods].sort((a, b) => a.id - b.id);
    for (const person of people) {
      for (const p of added) {
        const fields = [person.name, p.name,
          showCents(dueByPersonPeriod.get(p.id)?.get(person.id) ?? 0),
          showCents(carriedByPersonPeriod.get(p.id)?.get(person.id) ?? 0)];
        lines.push(fields.map(csvValue).join(','));
      }
    }
    downloadCsv(lines, `periods-${sheetId}.csv`);
  }

  // Downloads the person's statement: each claim of theirs their last statement bound, oldest
  // first, with the bound figure as the claim shows it.
  async function exportStatement(person: Person): Promise<void> {
    delete personErrors[person.id];
    await settled();
    const lines = ['number,date,amount,figure,status'];
    const own = [...(claimsByPerson.get(person.id) ?? [])].filter((c) => c.stated).sort(byListOrder).reverse();
    for (const c of own) {
      const due = claimDueCents(c, rateList, person.grades, floors, late, roundingOf(c));
      const fields = [c.number == null ? '' : String(c.number), c.date, c.amount, showDue(due), c.status];
      lines.push(fields.map(csvValue).join(','));
    }
    downloadCsv(lines, `statement-${sheetId}-${person.id}.csv`);
  }

  // Downloads the person's row: one line per cell, with the value as the row shows it.
  async function exportPerson(person: Person): Promise<void> {
    delete personErrors[person.id];
    await settled();
    const cells: [string, string][] = [
      ['person-name', shownName(person)],
      ['person-grade', gradeNow(person) ?? ''],
      ['person-claimed', showCents(claimedByPerson.get(person.id) ?? 0)],
      ['person-due-total', String(fig(showDue(dueByPerson.get(person.id))))],
      ['person-statement-count', String(person.statementCount)],
      ['person-overdue-total', showCents(overdueByPerson.get(person.id)?.total ?? 0)],
      ['person-hold', person.holds.length > 0 ? 'yes' : 'no'],
      ['person-retired', person.retiredFrom === null ? 'no' : 'yes'],
      ['person-aliases', (aliasesByPerson.get(person.id) ?? []).join(', ')],
      ['person-score', String(score(person.id))],
    ];
    downloadCsv(['cell,value', ...cells.map((c) => c.map(csvValue).join(','))], `person-${sheetId}-${person.id}.csv`);
  }

  function rateSet(saved: Rate): void {
    ownRates = [...ownRates.filter((r) => !sameKey(r, saved)), saved];
  }

  function rateWithdrawn(grade: Grade, from: string | null, restored: Rate | null): void {
    ownRates = [...ownRates.filter((r) => !(r.grade === grade && r.from === from)), ...(restored ? [restored] : [])];
  }

  function planAdded(added: Plan): void {
    plans = [...plans.filter((p) => p.id !== added.id), added];
  }

  function planChanged(changed: Plan): void {
    plans = plans.map((p) => (p.id === changed.id ? changed : p));
  }

  // A plan's amount changed, and with it its DRAFT claims: re-read the claims.
  async function planAmountChanged(changed: Plan): Promise<void> {
    planChanged(changed);
    const path = base;
    try {
      const claimList = await getJson<Claim[]>(`/api/sheets/${encodeURIComponent(sheetId)}/claims`);
      if (path === base) claims = claimList;
    } catch {
      // The plan's change went through; the claims show as re-read on the next load.
    }
  }

  // Make the plans' due claims, then re-read the claims and the plans.
  async function generatePlans(): Promise<void> {
    if (planGenerating) return;
    planGenerateError = '';
    planGenerated = null;
    const sheetPath = `/api/sheets/${encodeURIComponent(sheetId)}`;
    const path = base;
    planGenerating = true;
    try {
      const result = await postJson<{ made: number }>(`${sheetPath}/plans/generate`, {});
      if (path !== base) return;
      const [claimList, planRows] = await Promise.all([getJson<Claim[]>(`${sheetPath}/claims`), getJson<Plan[]>(`${sheetPath}/plans`)]);
      if (path !== base) return;
      claims = claimList;
      plans = planRows;
      planGenerated = result.made;
    } catch {
      if (path !== base) return;
      planGenerateError = 'The plans could not be generated.';
    } finally {
      planGenerating = false;
    }
  }

  function periodSaved(added: Period): void {
    periods = [...periods.filter((p) => p.id !== added.id), added].sort((a, b) => a.from.localeCompare(b.from));
  }

  function claimSaved(saved: Claim): void {
    if (claims.some((c) => c.id === saved.id)) claims = claims.map((c) => (c.id === saved.id ? saved : c)).sort(byListOrder);
    else claims = [saved, ...claims].sort(byListOrder);
  }

  // Opens every ticked claim; the server numbers them in list order and refuses those it cannot open.
  async function bulkOpen(): Promise<void> {
    if (bulkOpening) return;
    bulkResult = null;
    bulkError = '';
    const ids = Object.entries(selectedClaims).filter(([, on]) => on).map(([id]) => Number(id));
    const path = `/api/sheets/${encodeURIComponent(sheetId)}/bulk-open`;
    const sheetPath = base;
    bulkOpening = true;
    try {
      const result = await postJson<{ opened: number; refused: number; claims: Claim[] }>(path, { ids });
      if (sheetPath !== base) return;
      for (const c of result.claims) claimSaved(c);
      selectedClaims = {};
      bulkResult = { opened: result.opened, refused: result.refused };
    } catch {
      if (sheetPath === base) bulkError = 'The claims could not be opened.';
    } finally {
      bulkOpening = false;
    }
  }

  // Settles every ticked claim; the server settles them in list order, each by the rules of one
  // settle, and refuses those it cannot settle (a claim sent to PENDING counts as settled).
  async function bulkSettle(): Promise<void> {
    if (bulkSettling) return;
    settleResult = null;
    settleError = '';
    const ids = Object.entries(selectedClaims).filter(([, on]) => on).map(([id]) => Number(id));
    const path = `/api/sheets/${encodeURIComponent(sheetId)}/bulk-settle`;
    const sheetPath = base;
    bulkSettling = true;
    try {
      const result = await postJson<{ settled: number; refused: number; claims: Claim[]; lastBatch: number }>(path, { ids });
      if (sheetPath !== base) return;
      for (const c of result.claims) claimSaved(c);
      lastBatch = result.lastBatch;
      selectedClaims = {};
      settleResult = { settled: result.settled, refused: result.refused };
    } catch {
      if (sheetPath === base) settleError = 'The claims could not be settled.';
    } finally {
      bulkSettling = false;
    }
  }

  // Moves every ticked claim to the chosen person; the server moves them in list order, each by the
  // rules of moving one claim, and refuses those it cannot move.
  async function bulkReassign(): Promise<void> {
    if (bulkReassigning) return;
    reassignResult = null;
    reassignError = '';
    const personId = Number(reassignTo);
    if (!personId) {
      reassignError = 'Choose the person to move the claims to.';
      return;
    }
    const ids = Object.entries(selectedClaims).filter(([, on]) => on).map(([id]) => Number(id));
    const path = `/api/sheets/${encodeURIComponent(sheetId)}/bulk-reassign`;
    const sheetPath = base;
    bulkReassigning = true;
    try {
      const result = await postJson<{ reassigned: number; refused: number; claims: Claim[] }>(path, { ids, personId });
      if (sheetPath !== base) return;
      for (const c of result.claims) claimSaved(c);
      selectedClaims = {};
      reassignResult = { reassigned: result.reassigned, refused: result.refused };
    } catch {
      if (sheetPath === base) reassignError = 'The claims could not be moved.';
    } finally {
      bulkReassigning = false;
    }
  }

  // Re-dates every ticked claim to the chosen date; the server re-dates them in list order, each by
  // the rules of re-dating one claim, and refuses those it cannot re-date.
  async function bulkRedate(): Promise<void> {
    if (bulkRedating) return;
    redateResult = null;
    redateError = '';
    const date = redateDate.trim();
    if (!/^\d{4}-\d{2}-\d{2}$/.test(date)) {
      redateError = 'Type a date as yyyy-mm-dd.';
      return;
    }
    const ids = Object.entries(selectedClaims).filter(([, on]) => on).map(([id]) => Number(id));
    const path = `/api/sheets/${encodeURIComponent(sheetId)}/bulk-redate`;
    const sheetPath = base;
    bulkRedating = true;
    try {
      const result = await postJson<{ redated: number; refused: number; claims: Claim[] }>(path, { ids, date });
      if (sheetPath !== base) return;
      for (const c of result.claims) claimSaved(c);
      selectedClaims = {};
      redateResult = { redated: result.redated, refused: result.refused };
    } catch {
      if (sheetPath === base) redateError = 'The claims could not be re-dated.';
    } finally {
      bulkRedating = false;
    }
  }

  // Voids every ticked claim; the server voids them in list order, each by the rules of voiding one
  // claim (with the chosen reason), and refuses those it cannot void.
  async function bulkVoid(): Promise<void> {
    if (bulkVoiding) return;
    voidResult = null;
    voidError = '';
    const ids = Object.entries(selectedClaims).filter(([, on]) => on).map(([id]) => Number(id));
    const path = `/api/sheets/${encodeURIComponent(sheetId)}/bulk-void`;
    const sheetPath = base;
    bulkVoiding = true;
    try {
      const reason = voidReasons.includes(bulkVoidReason) ? bulkVoidReason : '';
      const result = await postJson<{ voided: number; refused: number; claims: Claim[] }>(path, { ids, reason });
      if (sheetPath !== base) return;
      for (const c of result.claims) claimSaved(c);
      selectedClaims = {};
      voidResult = { voided: result.voided, refused: result.refused };
    } catch {
      if (sheetPath === base) voidError = 'The claims could not be voided.';
    } finally {
      bulkVoiding = false;
    }
  }

  // Gives every ticked person the chosen grade from the chosen date; the server grades them in list
  // order, each as the person form would, and refuses the whole change if it cannot.
  async function bulkGrade(): Promise<void> {
    if (bulkGrading) return;
    bulkGraded = null;
    bulkGradeError = '';
    const ids = shownPeople.filter((p) => selectedPeople[p.id]).map((p) => p.id);
    // Grading a person is the next action on their row: an error left there is gone.
    for (const id of ids) delete personErrors[id];
    const path = `/api/sheets/${encodeURIComponent(sheetId)}/bulk-grade`;
    const sheetPath = base;
    bulkGrading = true;
    try {
      const result = await postJson<{ graded: number; people: Person[] }>(path, {
        ids,
        grade: bulkGradeValue,
        from: bulkGradeFrom,
      });
      if (sheetPath !== base) return;
      const byId = new Map(result.people.map((p) => [p.id, p]));
      people = people.map((p) => byId.get(p.id) ?? p);
      selectedPeople = {};
      bulkGradeFrom = '';
      bulkGraded = result.graded;
    } catch {
      if (sheetPath === base) bulkGradeError = 'The people could not be graded.';
    } finally {
      bulkGrading = false;
    }
  }

  // A grade merged into another: the people it regraded, as they now are, replace their rows.
  function gradeMerged(list: unknown[]): void {
    const byId = new Map((list as Person[]).map((p) => [p.id, p]));
    for (const id of byId.keys()) delete personErrors[id];
    people = people.map((p) => byId.get(p.id) ?? p);
  }

  // Retires every ticked person from the chosen date; the server retires them in list order, each
  // as the row's retire would, and refuses the whole change if it cannot.
  async function bulkRetire(): Promise<void> {
    if (bulkRetiring) return;
    bulkRetired = null;
    bulkRetireError = '';
    const from = bulkRetireFrom.trim();
    if (from && !/^\d{4}-\d{2}-\d{2}$/.test(from)) {
      bulkRetireError = 'Type a date as yyyy-mm-dd.';
      return;
    }
    const ids = shownPeople.filter((p) => selectedPeople[p.id]).map((p) => p.id);
    // Retiring a person is the next action on their row: an error left there is gone.
    for (const id of ids) delete personErrors[id];
    const path = `/api/sheets/${encodeURIComponent(sheetId)}/bulk-retire`;
    const sheetPath = base;
    bulkRetiring = true;
    try {
      const result = await postJson<{ retired: number; people: Person[] }>(path, { ids, from });
      if (sheetPath !== base) return;
      const byId = new Map(result.people.map((p) => [p.id, p]));
      people = people.map((p) => byId.get(p.id) ?? p);
      selectedPeople = {};
      bulkRetireFrom = '';
      bulkRetired = result.retired;
    } catch {
      if (sheetPath === base) bulkRetireError = 'The people could not be retired.';
    } finally {
      bulkRetiring = false;
    }
  }

  // Holds every ticked person from the chosen date to the chosen one; the server holds them in list
  // order, each as the row's hold would, and refuses the whole change if it cannot.
  async function bulkHold(): Promise<void> {
    if (bulkHolding) return;
    bulkHeld = null;
    bulkHoldError = '';
    const from = bulkHoldFrom.trim();
    const to = bulkHoldTo.trim();
    if ((from && !/^\d{4}-\d{2}-\d{2}$/.test(from)) || (to && !/^\d{4}-\d{2}-\d{2}$/.test(to))) {
      bulkHoldError = 'Type a date as yyyy-mm-dd.';
      return;
    }
    const ids = shownPeople.filter((p) => selectedPeople[p.id]).map((p) => p.id);
    // Holding a person is the next action on their row: an error left there is gone.
    for (const id of ids) delete personErrors[id];
    const path = `/api/sheets/${encodeURIComponent(sheetId)}/bulk-hold`;
    const sheetPath = base;
    bulkHolding = true;
    try {
      const result = await postJson<{ held: number; people: Person[] }>(path, { ids, from, to });
      if (sheetPath !== base) return;
      const byId = new Map(result.people.map((p) => [p.id, p]));
      people = people.map((p) => byId.get(p.id) ?? p);
      selectedPeople = {};
      bulkHoldFrom = '';
      bulkHoldTo = '';
      bulkHeld = result.held;
    } catch {
      if (sheetPath === base) bulkHoldError = 'The people could not be held.';
    } finally {
      bulkHolding = false;
    }
  }

  async function quickAdd(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (quickSaving) return; // a second submit before the first has answered
    quickError = '';
    const name = quickName.trim();
    if (!name) {
      quickError = 'Type a name.';
      return;
    }
    const amount = quickAmount.trim();
    if (!AMOUNT.test(amount)) {
      quickError = 'Type an amount of 0.00 or more, with up to two decimals.';
      return;
    }
    const path = `/api/sheets/${encodeURIComponent(sheetId)}/quick-add`;
    const sheetPath = base;
    quickSaving = true;
    try {
      const result = await postJson<{ person: Person; personAdded: boolean; claim: Claim }>(path, { name, amount });
      if (sheetPath !== base) return;
      if (!people.some((p) => p.id === result.person.id)) people.push(result.person);
      if (result.personAdded) addedHere.push(result.person.id);
      claimSaved(result.claim);
      quickName = '';
      quickAmount = '';
    } catch (e) {
      if (sheetPath !== base) return;
      if (e instanceof HttpError && e.status === 423) quickError = "Today is inside a closed period.";
      else if (e instanceof HttpError && e.status === 409 && e.detail.includes('retired')) quickError = 'That grade is retired and cannot be chosen.';
      else if (e instanceof HttpError && e.status === 409) quickError = 'That name is already in use on this sheet.';
      else quickError = 'The claim could not be added.';
    } finally {
      quickSaving = false;
    }
  }

  async function pasteClaims(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (pasting) return; // a second submit before the first has answered
    pasteError = '';
    pasteAdded = null;
    if (!pasteText.trim()) {
      pasteError = 'Paste at least one line of name,amount,date,note.';
      return;
    }
    const path = `/api/sheets/${encodeURIComponent(sheetId)}/paste-claims`;
    const sheetPath = base;
    pasting = true;
    try {
      const result = await postJson<{ added: number; claims: Claim[] }>(path, { text: pasteText });
      if (sheetPath !== base) return;
      for (const c of result.claims) claimSaved(c);
      pasteText = '';
      pasteAdded = result.added;
    } catch (e) {
      if (sheetPath !== base) return;
      if (e instanceof HttpError && e.status === 404) pasteError = 'A line names someone who is not on this sheet.';
      else if (e instanceof HttpError && e.status === 423) pasteError = 'A line is dated inside a closed period.';
      else if (e instanceof HttpError && e.status === 409 && e.detail.includes('reference'))
        pasteError = 'A line gives a reference already used on this sheet or in the paste.';
      else if (e instanceof HttpError && e.status === 409 && e.detail.includes('DRAFT'))
        pasteError = 'A line matches a claim that is no longer a draft.';
      else if (e instanceof HttpError && e.status === 403)
        pasteError = 'You may not open claims on this sheet, so nothing was pasted.';
      else if (e instanceof HttpError && e.status === 422)
        pasteError = `Nothing was pasted: a claim could not be opened (${e.detail}).`;
      else pasteError = 'The claims could not be added: every line must be a valid claim.';
    } finally {
      pasting = false;
    }
  }

  async function importPeople(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (importing) return; // a second submit before the first has answered
    importError = '';
    importAdded = null;
    importUpdated = null;
    if (!importText.trim()) {
      importError = 'Paste at least one line of name,grade,terms,contact.';
      return;
    }
    const path = `/api/sheets/${encodeURIComponent(sheetId)}/import-people`;
    const sheetPath = base;
    importing = true;
    try {
      const result = await postJson<{ added: number; updated: number; people: Person[] }>(path, { text: importText });
      if (sheetPath !== base) return;
      for (const p of result.people) {
        const i = people.findIndex((q) => q.id === p.id);
        if (i >= 0) people[i] = p;
        else people.push(p);
      }
      importText = '';
      importAdded = result.added;
      importUpdated = result.updated;
    } catch (e) {
      if (sheetPath !== base) return;
      if (e instanceof HttpError && e.status === 409 && e.detail.includes('retired'))
        importError = 'Nothing was imported: a line gives a retired grade.';
      else if (e instanceof HttpError && e.status === 409)
        importError = 'Nothing was imported: a line gives a name or contact already in use, or given twice in the paste.';
      else importError = 'Nothing was imported: every line must be a valid person (name,grade,terms,contact).';
    } finally {
      importing = false;
    }
  }

  function takeStatement(person: Person): Promise<void> {
    return statementAction(person, 'statement', 'The statement could not be taken.');
  }

  // Cancel the person's last statement (a steward only; refused when they have none).
  function cancelStatement(person: Person): Promise<void> {
    return statementAction(person, 'unstate', 'The statement could not be cancelled.');
  }

  async function statementAction(person: Person, action: 'statement' | 'unstate', refused: string): Promise<void> {
    if (stating.has(person.id)) return;
    stating.add(person.id);
    const path = base;
    delete personErrors[person.id];
    delete patronErrors[person.id];
    try {
      const asof = action === 'statement' ? (statementDates[person.id] ?? '').trim() : '';
      // The typed date is used up by the press, taken or refused: the next press is the statement now.
      if (action === 'statement') statementDates[person.id] = '';
      const result = await postJson<{ person: Person; claims: Claim[] }>(
        `${path}/${person.id}/${action}`,
        asof ? { asof } : {},
      );
      if (path !== base) return;
      // The statement does not change the person's version, so an open editor stays valid.
      people = people.map((p) => (p.id === result.person.id ? result.person : p));
      const fresh = new Map(result.claims.map((c) => [c.id, c]));
      claims = [
        ...result.claims.filter((c) => !claims.some((k) => k.id === c.id)),
        ...claims.map((c) => fresh.get(c.id) ?? c),
      ].sort(byListOrder);
    } catch {
      if (path === base) personErrors[person.id] = refused;
    } finally {
      stating.delete(person.id);
    }
  }

  async function addPatron(person: Person): Promise<void> {
    if (patronAdding.has(person.id)) return;
    delete personErrors[person.id];
    delete patronErrors[person.id];
    const patronId = Number(patronChoice[person.id] ?? '');
    if (!patronId) {
      patronErrors[person.id] = 'Choose a patron.';
      return;
    }
    if (patronId === person.id) {
      patronErrors[person.id] = 'A person cannot be their own patron.';
      return;
    }
    if (patronLinks.some((l) => l.personId === person.id && l.patronId === patronId)) {
      patronErrors[person.id] = 'That patron is already named.';
      return;
    }
    patronAdding.add(person.id);
    const path = base;
    try {
      const added = await postJson<Patron>(`${path}/${person.id}/patrons`, { patronId });
      if (path !== base) return;
      patronLinks = [...patronLinks, added];
      delete patronChoice[person.id];
    } catch (e) {
      if (path !== base) return;
      if (e instanceof HttpError && e.status === 409) patronErrors[person.id] = 'That patron is already named.';
      else if (e instanceof HttpError && e.status === 422) patronErrors[person.id] = 'A person cannot be their own patron.';
      else patronErrors[person.id] = 'The patron could not be added.';
    } finally {
      patronAdding.delete(person.id);
    }
  }

  async function addAlias(person: Person): Promise<void> {
    if (aliasAdding.has(person.id)) return;
    delete personErrors[person.id];
    delete patronErrors[person.id];
    const alias = (aliasInput[person.id] ?? '').trim();
    if (!alias) {
      personErrors[person.id] = 'Type an alias.';
      return;
    }
    aliasAdding.add(person.id);
    const path = base;
    try {
      const added = await postJson<Alias>(`${path}/${person.id}/aliases`, { alias });
      if (path !== base) return;
      aliasList = [...aliasList, added];
      delete aliasInput[person.id];
    } catch (e) {
      if (path !== base) return;
      if (e instanceof HttpError && e.status === 409) personErrors[person.id] = 'That name is already in use on this sheet.';
      else personErrors[person.id] = 'The alias could not be added.';
    } finally {
      aliasAdding.delete(person.id);
    }
  }

  // Records the row's chosen grade from the sheet's today, as saving the person form would.
  async function saveInlineGrade(person: Person): Promise<void> {
    if (inlineGrading.has(person.id)) return;
    delete personErrors[person.id];
    delete patronErrors[person.id];
    const grade = inlineGrades[person.id] ?? gradeNow(person) ?? 'A';
    inlineGrading.add(person.id);
    const path = base;
    try {
      const saved = await postJson<Person>(`${path}/${person.id}/grade`, { grade });
      if (path !== base) return;
      people = people.map((p) => (p.id === saved.id ? saved : p));
      delete inlineGrades[person.id];
    } catch (e) {
      if (path === base)
        personErrors[person.id] =
          e instanceof HttpError && e.status === 409 ? 'That grade is retired and cannot be chosen.' : 'The grade could not be saved.';
    } finally {
      inlineGrading.delete(person.id);
    }
  }

  async function retire(person: Person): Promise<void> {
    if (retiring.has(person.id)) return;
    const from = (retireDates[person.id] ?? '').trim();
    delete personErrors[person.id];
    delete patronErrors[person.id];
    if (from && !/^\d{4}-\d{2}-\d{2}$/.test(from)) {
      personErrors[person.id] = 'Type a date as yyyy-mm-dd.';
      return;
    }
    retiring.add(person.id);
    const path = base;
    try {
      const saved = await postJson<Person>(`${path}/${person.id}/retire`, { from });
      if (path !== base) return;
      people = people.map((p) => (p.id === saved.id ? saved : p));
      delete retireDates[person.id];
    } catch {
      if (path === base) personErrors[person.id] = 'The person could not be retired.';
    } finally {
      retiring.delete(person.id);
    }
  }

  // Unretire a retired person: no longer retired, the retirement kept as a past one up to the
  // sheet's today. Anyone not retired is refused with an error on the row.
  async function unretire(person: Person): Promise<void> {
    if (retiring.has(person.id)) return;
    delete personErrors[person.id];
    delete patronErrors[person.id];
    retiring.add(person.id);
    const path = base;
    try {
      const saved = await postJson<Person>(`${path}/${person.id}/unretire`, {});
      if (path !== base) return;
      people = people.map((p) => (p.id === saved.id ? saved : p));
    } catch {
      if (path === base) personErrors[person.id] = 'The person could not be unretired.';
    } finally {
      retiring.delete(person.id);
    }
  }

  // Swap the person with the one above or below; the store answers the list in its new order.
  // The top person cannot move up nor the bottom one down: refused with an error on the row.
  async function move(person: Person, direction: 'up' | 'down'): Promise<void> {
    if (moving.has(person.id)) return;
    delete personErrors[person.id];
    delete patronErrors[person.id];
    moving.add(person.id);
    const path = base;
    try {
      const list = await postJson<Person[]>(`${path}/${person.id}/move`, { direction });
      if (path !== base) return;
      people = list;
    } catch (e) {
      if (path !== base) return;
      if (e instanceof HttpError && e.status === 422)
        personErrors[person.id] = direction === 'up' ? 'The top person cannot move up.' : 'The bottom person cannot move down.';
      else personErrors[person.id] = 'The person could not be moved.';
    } finally {
      moving.delete(person.id);
    }
  }

  async function toggleWatch(person: Person): Promise<void> {
    if (watchToggling.has(person.id)) return;
    watchToggling.add(person.id);
    const path = base;
    delete personErrors[person.id];
    delete patronErrors[person.id];
    try {
      const result = await postJson<{ personId: number; watched: boolean }>(`${path}/${person.id}/watch`, {});
      if (path !== base) return;
      const next = new Set(watched);
      if (result.watched) next.add(person.id);
      else next.delete(person.id);
      watched = next;
    } catch {
      if (path === base) personErrors[person.id] = 'The watch could not be changed.';
    } finally {
      watchToggling.delete(person.id);
    }
  }

  async function addHold(person: Person): Promise<void> {
    if (holding.has(person.id)) return;
    holding.add(person.id);
    const path = base;
    delete personErrors[person.id];
    delete patronErrors[person.id];
    try {
      const saved = await postJson<Person>(`${path}/${person.id}/hold`, {
        from: holdFrom[person.id] ?? '',
        to: holdTo[person.id] ?? '',
      });
      if (path !== base) return;
      people = people.map((p) => (p.id === saved.id ? saved : p));
      delete holdFrom[person.id];
      delete holdTo[person.id];
    } catch {
      if (path === base) personErrors[person.id] = 'The person could not be held.';
    } finally {
      holding.delete(person.id);
    }
  }

  // Flag the person with a reason until a date (a steward only; a reason is needed).
  async function flagPerson(person: Person): Promise<void> {
    if (flagging.has(person.id)) return;
    flagging.add(person.id);
    const path = base;
    delete personErrors[person.id];
    delete patronErrors[person.id];
    try {
      const saved = await postJson<Person>(`${path}/${person.id}/flag`, {
        reason: flagReason[person.id] ?? '',
        until: flagUntil[person.id] ?? '',
      });
      if (path !== base) return;
      people = people.map((p) => (p.id === saved.id ? saved : p));
      delete flagReason[person.id];
      delete flagUntil[person.id];
    } catch {
      if (path === base) personErrors[person.id] = 'The person could not be flagged.';
    } finally {
      flagging.delete(person.id);
    }
  }

  // Set the person's approver: a user who may approve or reject their PENDING claims.
  async function setApprover(person: Person): Promise<void> {
    if (approving.has(person.id)) return;
    approving.add(person.id);
    const path = base;
    delete personErrors[person.id];
    delete patronErrors[person.id];
    try {
      const saved = await postJson<Person>(`${path}/${person.id}/approver`, {
        user: approverInput[person.id] ?? '',
      });
      if (path !== base) return;
      people = people.map((p) => (p.id === saved.id ? saved : p));
      delete approverInput[person.id];
    } catch {
      if (path === base) personErrors[person.id] = 'The approver could not be set.';
    } finally {
      approving.delete(person.id);
    }
  }

  // Merge the person into the one chosen on their row (a steward only; not into themselves, nor
  // when either is retired). Their row goes, and the people, claims, patrons and aliases are re-read.
  async function merge(person: Person): Promise<void> {
    if (merging.has(person.id)) return;
    delete personErrors[person.id];
    delete patronErrors[person.id];
    const intoId = Number(mergeInto[person.id] ?? '');
    if (!intoId) {
      personErrors[person.id] = 'Choose the person to merge into.';
      return;
    }
    if (intoId === person.id) {
      personErrors[person.id] = 'A person cannot be merged into themselves.';
      return;
    }
    merging.add(person.id);
    const path = base;
    const sheetPath = `/api/sheets/${encodeURIComponent(sheetId)}`;
    try {
      await postJson(`${path}/${person.id}/merge`, { intoId });
      if (path !== base) return;
      const [list, claimList, patronRows, aliasRows] = await Promise.all([
        getJson<Person[]>(path),
        getJson<Claim[]>(`${sheetPath}/claims`),
        getJson<Patron[]>(`${sheetPath}/patrons`),
        getJson<Alias[]>(`${sheetPath}/aliases`),
      ]);
      if (path !== base) return;
      people = list;
      claims = claimList;
      patronLinks = patronRows;
      aliasList = aliasRows;
      plans = await getJson<Plan[]>(`${sheetPath}/plans`).catch(() => plans);
      delete mergeInto[person.id];
      delete selectedPeople[person.id];
    } catch (e) {
      if (path !== base) return;
      if (e instanceof HttpError && e.status === 403) personErrors[person.id] = 'Only a steward may merge people.';
      else if (e instanceof HttpError && e.status === 422) personErrors[person.id] = 'These people cannot be merged.';
      else personErrors[person.id] = 'The person could not be merged.';
    } finally {
      merging.delete(person.id);
    }
  }

  // Undo the last merge into the person (only by the steward who made it, on the same sheet-today):
  // the merged person is back at the end of the list, and the people, claims, patrons and aliases are re-read.
  async function undoMerge(person: Person): Promise<void> {
    if (merging.has(person.id)) return;
    delete personErrors[person.id];
    delete patronErrors[person.id];
    merging.add(person.id);
    const path = base;
    const sheetPath = `/api/sheets/${encodeURIComponent(sheetId)}`;
    try {
      await postJson(`${path}/${person.id}/merge-undo`, {});
      if (path !== base) return;
      const [list, claimList, patronRows, aliasRows] = await Promise.all([
        getJson<Person[]>(path),
        getJson<Claim[]>(`${sheetPath}/claims`),
        getJson<Patron[]>(`${sheetPath}/patrons`),
        getJson<Alias[]>(`${sheetPath}/aliases`),
      ]);
      if (path !== base) return;
      people = list;
      claims = claimList;
      patronLinks = patronRows;
      aliasList = aliasRows;
      plans = await getJson<Plan[]>(`${sheetPath}/plans`).catch(() => plans);
    } catch (e) {
      if (path !== base) return;
      if (e instanceof HttpError && e.status === 403) personErrors[person.id] = 'Only the steward who made the merge may undo it.';
      else if (e instanceof HttpError && e.status === 409) personErrors[person.id] = 'This merge can no longer be undone.';
      else if (e instanceof HttpError && e.status === 422) personErrors[person.id] = 'There is no merge into this person to undo.';
      else personErrors[person.id] = 'The merge could not be undone.';
    } finally {
      merging.delete(person.id);
    }
  }

  // Transfer the person to the sheet whose id is typed on their row (a steward only; not a retired
  // person, nor to this sheet). Their row goes, and the people, claims, patrons and aliases are re-read.
  async function transfer(person: Person): Promise<void> {
    if (transferring.has(person.id)) return;
    delete personErrors[person.id];
    delete patronErrors[person.id];
    const toSheet = (transferTo[person.id] ?? '').trim();
    if (!toSheet) {
      personErrors[person.id] = 'Type the id of the sheet to transfer to.';
      return;
    }
    if (toSheet === sheetId) {
      personErrors[person.id] = 'A person cannot be transferred to this sheet.';
      return;
    }
    transferring.add(person.id);
    const path = base;
    const sheetPath = `/api/sheets/${encodeURIComponent(sheetId)}`;
    try {
      await postJson(`${path}/${person.id}/transfer`, { toSheet });
      if (path !== base) return;
      const [list, claimList, patronRows, aliasRows] = await Promise.all([
        getJson<Person[]>(path),
        getJson<Claim[]>(`${sheetPath}/claims`),
        getJson<Patron[]>(`${sheetPath}/patrons`),
        getJson<Alias[]>(`${sheetPath}/aliases`),
      ]);
      if (path !== base) return;
      people = list;
      claims = claimList;
      patronLinks = patronRows;
      aliasList = aliasRows;
      plans = await getJson<Plan[]>(`${sheetPath}/plans`).catch(() => plans);
      delete transferTo[person.id];
      delete selectedPeople[person.id];
    } catch (e) {
      if (path !== base) return;
      if (e instanceof HttpError && e.status === 403) personErrors[person.id] = 'Only a steward may transfer a person.';
      else if (e instanceof HttpError && e.status === 422) personErrors[person.id] = 'This person cannot be transferred there.';
      else if (e instanceof HttpError && e.status === 409) personErrors[person.id] = 'Their contact is already on that sheet, or their names match more than one person there.';
      else if (e instanceof HttpError && e.status === 404) personErrors[person.id] = 'No sheet has that id.';
      else personErrors[person.id] = 'The person could not be transferred.';
    } finally {
      transferring.delete(person.id);
    }
  }

  // Undo the transfer that brought the person here (a steward only, on the sheet-today they arrived):
  // they go back to the sheet they came from, and the people, claims, patrons and aliases are re-read.
  async function undoTransfer(person: Person): Promise<void> {
    if (transferring.has(person.id)) return;
    delete personErrors[person.id];
    delete patronErrors[person.id];
    transferring.add(person.id);
    const path = base;
    const sheetPath = `/api/sheets/${encodeURIComponent(sheetId)}`;
    try {
      await postJson(`${path}/${person.id}/transfer-undo`, {});
      if (path !== base) return;
      const [list, claimList, patronRows, aliasRows] = await Promise.all([
        getJson<Person[]>(path),
        getJson<Claim[]>(`${sheetPath}/claims`),
        getJson<Patron[]>(`${sheetPath}/patrons`),
        getJson<Alias[]>(`${sheetPath}/aliases`),
      ]);
      if (path !== base) return;
      people = list;
      claims = claimList;
      patronLinks = patronRows;
      aliasList = aliasRows;
      plans = await getJson<Plan[]>(`${sheetPath}/plans`).catch(() => plans);
      delete transferTo[person.id];
      delete selectedPeople[person.id];
    } catch (e) {
      if (path !== base) return;
      if (e instanceof HttpError && e.status === 403) personErrors[person.id] = 'Only a steward may undo a transfer.';
      else if (e instanceof HttpError && e.status === 422) personErrors[person.id] = 'This transfer cannot be undone: only on the day the person arrived by transfer.';
      else if (e instanceof HttpError && e.status === 409) personErrors[person.id] = 'Their contact is already on that sheet, or their names match more than one person there.';
      else personErrors[person.id] = 'The transfer could not be undone.';
    } finally {
      transferring.delete(person.id);
    }
  }

  // The signed-in user's role on the sheet, re-read on every load; '' until it is known. A restricted
  // user's list shows only their own person and the people of the crews that person leads or is in.
  let myRole = $state('');
  $effect(() => {
    const path = `/api/sheets/${encodeURIComponent(sheetId)}/my-role`;
    void loaded;
    let current = true;
    myRole = '';
    getJson<{ user: string; role: string }>(path)
      .then((r) => {
        if (current) myRole = r.role;
      })
      .catch(() => {
        if (current) listError = 'Your role could not be loaded.';
      });
    return () => {
      current = false;
    };
  });

  // The ancestors' rates, re-read on every load and whenever the parent changes.
  $effect(() => {
    const path = `/api/sheets/${encodeURIComponent(sheetId)}/rates/inherited`;
    void loaded;
    void parent;
    let current = true;
    inheritedRates = [];
    getJson<Rate[]>(path)
      .then((rows) => {
        if (current) inheritedRates = rows;
      })
      .catch(() => {
        if (current) listError = 'The rates could not be loaded.';
      });
    return () => {
      current = false;
    };
  });

  $effect(() => {
    const path = base;
    const claimsPath = claimsBase;
    const ratesPath = `/api/sheets/${encodeURIComponent(sheetId)}/rates`;
    const periodsPath = `/api/sheets/${encodeURIComponent(sheetId)}/periods`;
    const patronsPath = `/api/sheets/${encodeURIComponent(sheetId)}/patrons`;
    const aliasesPath = `/api/sheets/${encodeURIComponent(sheetId)}/aliases`;
    const watchesPath = `/api/sheets/${encodeURIComponent(sheetId)}/watches`;
    const tagsPath = `/api/sheets/${encodeURIComponent(sheetId)}/tags`;
    const batchPath = `/api/sheets/${encodeURIComponent(sheetId)}/settle-batch`;
    const plansPath = `/api/sheets/${encodeURIComponent(sheetId)}/plans`;
    void loaded;
    let current = true;
    people = [];
    addedHere = [];
    watched = new Set();
    claims = [];
    knownTags = [];
    ownRates = [];
    periods = [];
    patronLinks = [];
    aliasList = [];
    plans = [];
    planGenerated = null;
    planGenerateError = '';
    aliasInput = {};
    listError = '';
    personErrors = {};
    patronChoice = {};
    patronErrors = {};
    retireDates = {};
    mergeInto = {};
    transferTo = {};
    quickError = '';
    pasteError = '';
    pasteAdded = null;
    importError = '';
    importAdded = null;
    importUpdated = null;
    selectedClaims = {};
    bulkResult = null;
    bulkError = '';
    settleResult = null;
    settleError = '';
    lastBatch = 0;
    reassignTo = '';
    reassignResult = null;
    reassignError = '';
    redateDate = '';
    redateResult = null;
    redateError = '';
    selectedPeople = {};
    bulkGraded = null;
    bulkGradeError = '';
    bulkRetireFrom = '';
    bulkRetired = null;
    bulkRetireError = '';
    bulkHoldFrom = '';
    bulkHoldTo = '';
    bulkHeld = null;
    bulkHoldError = '';
    resetForm();
    Promise.all([getJson<Person[]>(path), getJson<Claim[]>(claimsPath), getJson<Rate[]>(ratesPath), getJson<Period[]>(periodsPath), getJson<Patron[]>(patronsPath), getJson<number[]>(watchesPath), getJson<string[]>(tagsPath), getJson<{ lastBatch: number }>(batchPath), getJson<Alias[]>(aliasesPath), getJson<Plan[]>(plansPath)])
      .then(([list, claimList, rateRows, periodRows, patronRows, watchIds, tagList, batch, aliasRows, planRows]) => {
        if (current) {
          people = list;
          claims = claimList;
          ownRates = rateRows;
          periods = periodRows;
          patronLinks = patronRows;
          aliasList = aliasRows;
          plans = planRows;
          watched = new Set(watchIds);
          knownTags = tagList;
          lastBatch = batch.lastBatch;
          onloaded?.(sheetId);
        }
      })
      .catch(() => {
        if (current) {
          listError = 'The people could not be loaded.';
          onloaded?.(sheetId);
        }
      });
    return () => {
      current = false;
    };
  });

  function resetForm(): void {
    editingId = null;
    formName = '';
    formGrade = 'A';
    formGradeFrom = '';
    formTerms = '';
    formTermsFrom = '';
    formContact = '';
    formTags = '';
    formError = '';
  }

  function openEditor(person: Person): void {
    editingId = person.id;
    formName = person.name;
    formGrade = gradeNow(person) ?? 'A';
    formGradeFrom = '';
    formTerms = person.terms === null ? '' : String(person.terms);
    formTermsFrom = '';
    formContact = person.contact ?? '';
    formTags = personTags(person).join(', ');
    editingVersion = person.version;
    formError = '';
  }

  // Someone else saved the person being edited: show what the store holds now in the row and form.
  async function showCurrent(path: string, id: number): Promise<void> {
    try {
      const list = await getJson<Person[]>(path);
      if (path !== base) return;
      people = list;
      const current = list.find((p) => p.id === id);
      if (current && editingId === id) {
        formName = current.name;
        formGrade = gradeNow(current) ?? 'A';
        formTerms = current.terms === null ? '' : String(current.terms);
        formContact = current.contact ?? '';
        formTags = personTags(current).join(', ');
        editingVersion = current.version;
      }
    } catch {
      // the error already shown stands; the values are re-read on the next load
    }
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second submit before the first has answered
    formError = '';
    const name = formName.trim();
    if (!name) {
      formError = 'Type a name.';
      return;
    }
    const taken = people.some((p) => p.id !== editingId && p.name.toLowerCase() === name.toLowerCase());
    if (taken) {
      formError = 'That name is already in use on this sheet.';
      return;
    }
    const gradeFrom = formGradeFrom.trim();
    if (gradeFrom && !/^\d{4}-\d{2}-\d{2}$/.test(gradeFrom)) {
      formError = 'Type the grade from-date as yyyy-mm-dd.';
      return;
    }
    const termsFrom = formTermsFrom.trim();
    if (termsFrom && !/^\d{4}-\d{2}-\d{2}$/.test(termsFrom)) {
      formError = 'Type the terms from-date as yyyy-mm-dd.';
      return;
    }
    const terms = formTerms.trim();
    if (terms && !/^\d{1,5}$/.test(terms)) {
      // refused: nothing is saved, and an open editor closes so the form is ready for the next person
      resetForm();
      formError = 'The terms must be a whole number of days, or blank for none; nothing was saved.';
      return;
    }
    // a contact another person has is refused by the server, which also tells a stale editor apart
    const contact = formContact.trim().toLowerCase();
    const id = editingId;
    const body = id === null
      ? { name, grade: formGrade, gradeFrom, terms, termsFrom, contact, tags: formTags }
      : { name, grade: formGrade, gradeFrom, terms, termsFrom, contact, tags: formTags, version: editingVersion };
    const path = base;
    saving = true;
    try {
      if (id === null) {
        const added = await postJson<Person>(path, body);
        if (path === base) {
          people.push(added);
          addedHere.push(added.id);
        }
      } else {
        const saved = await postJson<Person>(`${path}/${id}`, body);
        if (path === base) people = people.map((p) => (p.id === saved.id ? saved : p));
      }
      if (path === base) resetForm();
    } catch (e) {
      if (path !== base) return;
      if (e instanceof HttpError && e.status === 412) {
        formError = 'Someone else has saved this person since you opened it; these are the current values.';
        await showCurrent(path, id!);
      } else if (e instanceof HttpError && e.status === 409 && e.detail.includes('contact'))
        formError = 'That contact is already in use on this sheet.';
      else if (e instanceof HttpError && e.status === 409 && e.detail.includes('retired'))
        formError = 'That grade is retired and cannot be chosen.';
      else if (e instanceof HttpError && e.status === 409) formError = 'That name is already in use on this sheet.';
      else formError = id === null ? 'The person could not be added.' : 'The person could not be saved.';
    } finally {
      saving = false;
    }
  }
</script>

<Header peopleCount={people.length} {statusCounts} {dueTotal} {overdueTotal} {myDue} {myOverdue} {myCrewDue} {myReviews} {watchedDue} />
<Consolidated {sheetId} {loaded} peopleCount={people.length} {dueTotal} {overdueTotal} {settledTotal} {openTotal} {cutTotal} gradeRows={summaryGrades} {statusCounts} />
<Dashboard {sheetId} {loaded} {statusCounts} {overdueCount} />
<TreeSearch {sheetId} {loaded} />

<Rates {sheetId} rates={rateList} today={viewToday()} onset={rateSet} onwithdrawn={rateWithdrawn} />

<Settings {sheetId} {loaded} bind:parent bind:cap bind:caps bind:policyFroms bind:floors bind:latePcts bind:graces bind:policyDate bind:roundings bind:pot bind:fiscalStartMonth bind:scoreMid bind:scoreHigh />
<Delegations {sheetId} {loaded} />
<Holidays {sheetId} {loaded} />
<GradeRetire {sheetId} {loaded} onmerged={gradeMerged} />
<VoidReasons {sheetId} {loaded} bind:reasons={voidReasons} />
<Notes {sheetId} {loaded} />
<Templates {sheetId} {loaded} bind:templates />
<Pools {sheetId} {loaded} {people} {pot} {crews} {periods} bind:pools />
<Crews {sheetId} {loaded} {people} {shownNames} {dueByPerson} {pools} bind:crews />

<Periods {sheetId} {periods} {fiscalStartMonth} {dueByPeriod} {claimsByPeriod} onadded={periodSaved} onclosed={periodSaved} onreopened={periodSaved} onlocked={periodSaved} onopenings={(rows) => (periods = rows)} />

<Summary {sheetId} gradeRows={summaryGrades} {periods} {dueByPeriod} {statusCounts} {reviewLateCount} {pendingLateCount} {tagDues} {monthDues} {voidCounts} {classicDueByPeriod} {classicDueTotal} />

<section data-testid="people">
  <h2>People</h2>

  <div data-testid="snapshot-compare-panel">
    <label>Snapshot from <input type="date" data-testid="snapshot-from" bind:value={snapshotFrom} /></label>
    <label>to <input type="date" data-testid="snapshot-to" bind:value={snapshotTo} /></label>
    <button type="button" data-testid="snapshot-compare" onclick={compareSnapshots}>Compare snapshots</button>
    <ul data-testid="snapshot-lines">
      {#each snapshotLines as line, i (i)}
        <li data-testid="snapshot-line">{line}</li>
      {/each}
    </ul>
  </div>

  <form data-testid="person-form" onsubmit={submit}>
    <label>
      Name
      <input data-testid="person-form-name" bind:value={formName} oninput={() => (formError = '')} />
    </label>
    <label>
      Grade
      <select data-testid="person-form-grade" bind:value={formGrade} onchange={() => (formError = '')}>
        {#each grades as g (g)}
          <option value={g}>{g}</option>
        {/each}
      </select>
    </label>
    <label>
      Grade from
      <input data-testid="person-form-grade-from" placeholder="yyyy-mm-dd" bind:value={formGradeFrom} oninput={() => (formError = '')} />
    </label>
    <label>
      Terms (days)
      <input data-testid="person-form-terms" inputmode="numeric" bind:value={formTerms} oninput={() => (formError = '')} />
    </label>
    <label>
      Terms from
      <input data-testid="person-form-terms-from" placeholder="yyyy-mm-dd (empty: always)" bind:value={formTermsFrom} oninput={() => (formError = '')} />
    </label>
    <label>
      Contact
      <input data-testid="person-form-contact" bind:value={formContact} oninput={() => (formError = '')} />
    </label>
    <label>
      Tags
      <input data-testid="person-form-tags" placeholder="comma separated" bind:value={formTags} oninput={() => (formError = '')} />
    </label>
    <button type="submit" data-testid="person-form-submit" disabled={saving}>
      {editingId === null ? 'Add person' : 'Save'}
    </button>
    {#if editingId !== null}
      <button type="button" data-testid="person-form-cancel" onclick={resetForm}>Cancel</button>
    {/if}
    {#if formError}<p data-testid="person-form-error">{formError}</p>{/if}
  </form>

  <form data-testid="quick-add" onsubmit={quickAdd}>
    <label>
      Name
      <input data-testid="quick-name" bind:value={quickName} oninput={() => (quickError = '')} />
    </label>
    <label>
      Amount
      <input data-testid="quick-amount" inputmode="decimal" bind:value={quickAmount} oninput={() => (quickError = '')} />
    </label>
    <button type="submit" data-testid="quick-submit" disabled={quickSaving}>Quick add</button>
    {#if quickError}<p data-testid="quick-error">{quickError}</p>{/if}
  </form>

  <form data-testid="paste-box" onsubmit={pasteClaims}>
    <label>
      Paste claims (name,amount,date,note per line)
      <textarea data-testid="paste-claims" rows="4" bind:value={pasteText} oninput={() => (pasteError = '')}></textarea>
    </label>
    <button type="submit" data-testid="paste-submit" disabled={pasting}>Add and open pasted claims</button>
    {#if pasteAdded !== null}<span>Lines through <strong data-testid="paste-added">{pasteAdded}</strong></span>{/if}
    {#if pasteError}<p data-testid="paste-error">{pasteError}</p>{/if}
  </form>

  <form data-testid="import-box" onsubmit={importPeople}>
    <label>
      Import people (name,grade,terms,contact per line)
      <textarea data-testid="import-people" rows="4" bind:value={importText} oninput={() => (importError = '')}></textarea>
    </label>
    <button type="submit" data-testid="import-submit" disabled={importing}>Import people</button>
    {#if importAdded !== null}<span>Added <strong data-testid="import-added">{importAdded}</strong></span>{/if}
    {#if importUpdated !== null}<span>Updated <strong data-testid="import-updated">{importUpdated}</strong></span>{/if}
    {#if importError}<p data-testid="import-error">{importError}</p>{/if}
  </form>

  {#if listError}<p data-testid="people-error">{listError}</p>{/if}

  <p>Claimed in total: <strong data-testid="rollup-claimed-total">{showCents(claimedTotal)}</strong></p>
  <p>Due in total: <strong data-testid="rollup-due-total">{showCents(dueTotal)}</strong></p>
  <p>Overdue: <strong data-testid="rollup-overdue-count">{overdueCount}</strong> claims,
    <strong data-testid="rollup-overdue-total">{showCents(overdueTotal)}</strong> due</p>
  <p>Settled in total: <strong data-testid="rollup-settled-total">{showCents(settledTotal)}</strong></p>
  <p>Open in total: <strong data-testid="rollup-open-total">{showCents(openTotal)}</strong></p>
  <p>Cuts in total: <strong data-testid="rollup-cut-total">{showCents(cutTotal)}</strong></p>
  <p>Due by age: <strong data-testid="rollup-aged-0-30">{showCents(agedTotals[0])}</strong> (0 to 30 days),
    <strong data-testid="rollup-aged-31-60">{showCents(agedTotals[1])}</strong> (31 to 60 days),
    <strong data-testid="rollup-aged-61">{showCents(agedTotals[2])}</strong> (61 or more days)</p>

  <button type="button" data-testid="export-people" onclick={exportPeople}>Export CSV</button>
  <button type="button" data-testid="export-claims" onclick={exportClaims}>Export claims CSV</button>
  <button type="button" data-testid="export-periods" onclick={exportPeriods}>Export periods CSV</button>

  <div data-testid="bulk-claims">
    <button type="button" data-testid="bulk-open" onclick={bulkOpen} disabled={bulkOpening}>Open selected claims</button>
    {#if bulkResult}
      <span>Opened <strong data-testid="bulk-opened">{bulkResult.opened}</strong>,
        refused <strong data-testid="bulk-refused">{bulkResult.refused}</strong></span>
    {/if}
    {#if bulkError}<p data-testid="bulk-open-error">{bulkError}</p>{/if}
    <button type="button" data-testid="bulk-settle" onclick={bulkSettle} disabled={bulkSettling}>Settle selected claims</button>
    <span>Last batch <strong data-testid="bulk-settle-batch">{lastBatch > 0 ? lastBatch : ''}</strong></span>
    {#if settleResult}
      <span>Settled <strong data-testid="bulk-settled">{settleResult.settled}</strong>,
        refused <strong data-testid="bulk-settle-refused">{settleResult.refused}</strong></span>
    {/if}
    {#if settleError}<p data-testid="bulk-settle-error">{settleError}</p>{/if}
    <select data-testid="bulk-reassign-to" aria-label="Move the selected claims to" bind:value={reassignTo}
      onchange={() => (reassignError = '')}>
      <option value="">Move to…</option>
      {#each people as p (p.id)}<option value={String(p.id)}>{p.name}</option>{/each}
    </select>
    <button type="button" data-testid="bulk-reassign" onclick={bulkReassign} disabled={bulkReassigning}>Move selected claims</button>
    {#if reassignResult}
      <span>Moved <strong data-testid="bulk-reassigned">{reassignResult.reassigned}</strong>,
        refused <strong data-testid="bulk-reassign-refused">{reassignResult.refused}</strong></span>
    {/if}
    {#if reassignError}<p data-testid="bulk-reassign-error">{reassignError}</p>{/if}
    <input data-testid="bulk-redate-date" aria-label="Re-date the selected claims to" placeholder="yyyy-mm-dd"
      bind:value={redateDate} oninput={() => (redateError = '')} />
    <button type="button" data-testid="bulk-redate" onclick={bulkRedate} disabled={bulkRedating}>Re-date selected claims</button>
    {#if redateResult}
      <span>Re-dated <strong data-testid="bulk-redated">{redateResult.redated}</strong>,
        refused <strong data-testid="bulk-redate-refused">{redateResult.refused}</strong></span>
    {/if}
    {#if redateError}<p data-testid="bulk-redate-error">{redateError}</p>{/if}
    {#if voidReasons.length > 0}
      <select data-testid="bulk-void-reason" aria-label="Reason for voiding the selected claims" bind:value={bulkVoidReason}
        onchange={() => (voidError = '')}>
        <option value="">Reason…</option>
        {#each voidReasons as r (r)}<option value={r}>{r}</option>{/each}
      </select>
    {/if}
    <button type="button" data-testid="bulk-void" onclick={bulkVoid} disabled={bulkVoiding}>Void selected claims</button>
    {#if voidResult}
      <span>Voided <strong data-testid="bulk-voided">{voidResult.voided}</strong>,
        refused <strong data-testid="bulk-void-refused">{voidResult.refused}</strong></span>
    {/if}
    {#if voidError}<p data-testid="bulk-void-error">{voidError}</p>{/if}
  </div>

  <div data-testid="plan-generate-box">
    <button type="button" data-testid="plan-generate" onclick={generatePlans} disabled={planGenerating}>Generate plan claims</button>
    {#if planGenerated !== null}<span>Made <strong data-testid="plan-generated-count">{planGenerated}</strong></span>{/if}
    {#if planGenerateError}<p data-testid="plan-generate-error">{planGenerateError}</p>{/if}
  </div>

  <div data-testid="bulk-people">
    <select data-testid="bulk-grade" aria-label="Grade for the selected people" bind:value={bulkGradeValue}
      onchange={() => (bulkGradeError = '')}>
      {#each grades as g (g)}<option value={g}>{g}</option>{/each}
    </select>
    <input data-testid="bulk-grade-from" placeholder="yyyy-mm-dd (empty: today)" aria-label="Grade from"
      bind:value={bulkGradeFrom} oninput={() => (bulkGradeError = '')} />
    <button type="button" data-testid="bulk-grade-apply" onclick={bulkGrade} disabled={bulkGrading}>Grade selected people</button>
    {#if bulkGraded !== null}<span>Graded <strong data-testid="bulk-graded">{bulkGraded}</strong></span>{/if}
    {#if bulkGradeError}<p data-testid="person-error">{bulkGradeError}</p>{/if}
    <input data-testid="bulk-retire-date" placeholder="yyyy-mm-dd (empty: today)" aria-label="Retire from"
      bind:value={bulkRetireFrom} oninput={() => (bulkRetireError = '')} />
    <button type="button" data-testid="bulk-retire" onclick={bulkRetire} disabled={bulkRetiring}>Retire selected people</button>
    {#if bulkRetired !== null}<span>Retired <strong data-testid="bulk-retired">{bulkRetired}</strong></span>{/if}
    {#if bulkRetireError}<p data-testid="person-error">{bulkRetireError}</p>{/if}
    <input data-testid="bulk-hold-from" placeholder="yyyy-mm-dd (empty: today)" aria-label="Hold from"
      bind:value={bulkHoldFrom} oninput={() => (bulkHoldError = '')} />
    <input data-testid="bulk-hold-to" placeholder="yyyy-mm-dd (empty: open-ended)" aria-label="Hold to"
      bind:value={bulkHoldTo} oninput={() => (bulkHoldError = '')} />
    <button type="button" data-testid="bulk-hold" onclick={bulkHold} disabled={bulkHolding}>Hold selected people</button>
    {#if bulkHeld !== null}<span>Held <strong data-testid="bulk-held">{bulkHeld}</strong></span>{/if}
    {#if bulkHoldError}<p data-testid="person-error">{bulkHoldError}</p>{/if}
  </div>

  <label>Sort by
    <select data-testid="sort-by" bind:value={sortKey}>
      <option value="added">added</option>
      <option value="name">name</option>
      <option value="grade">grade</option>
      <option value="due-total">due-total</option>
    </select>
  </label>

  <fieldset>
    <legend>Columns</legend>
    {#each COLUMNS as col (col.id)}
      <label><input type="checkbox" data-testid="column-{col.id}" checked={columnShown(col.id)}
        onchange={(e) => setColumnShown(col.id, e.currentTarget.checked)} /> {col.label}</label>
    {/each}
  </fieldset>

  <table data-testid="people-list">
    <thead>
      <tr><th></th><th>Name</th>{#if columnShown('aliases')}<th>Aliases</th>{/if}<th>Clashing</th><th>Grade</th>{#if columnShown('terms')}<th>Terms</th>{/if}{#if columnShown('contact')}<th>Contact</th>{/if}<th>Tags</th><th>From sheet</th>{#if columnShown('claimed')}<th>Claimed</th>{/if}{#if columnShown('due-total')}<th>Due</th>{/if}<th>Settled</th><th>Score</th><th>Band</th><th>Open</th><th>Open claims</th><th>Settled claims</th>{#if columnShown('excess')}<th>Excess</th>{/if}<th>Cut</th>{#if columnShown('overdue-count')}<th>Overdue</th>{/if}{#if columnShown('overdue-total')}<th>Overdue due</th>{/if}<th>Aged 0–30</th><th>Aged 31–60</th><th>Aged 61+</th>{#if columnShown('statement-count')}<th>Statements</th>{/if}{#if columnShown('stated-total')}<th>Stated</th>{/if}{#if columnShown('statement-date')}<th>Stated on</th>{/if}{#if columnShown('retired')}<th>Retired</th>{/if}<th>Retired from</th><th>Active</th><th>Flag</th><th>Approver</th><th>Watched</th>{#if columnShown('hold')}<th>Hold</th>{/if}{#if columnShown('patrons')}<th>Patrons</th>{/if}{#if columnShown('backing')}<th>Backing</th>{/if}{#each periods as p (p.id)}<th>{p.name}</th><th>{p.name} carried</th>{/each}<th></th><th>Claims</th></tr>
    </thead>
    <tbody>
      {#each listedPeople as person (person.id)}
        <tr data-testid="person-row-{person.id}">
          <td><input type="checkbox" data-testid="person-select" aria-label="Select {person.name}"
            bind:checked={selectedPeople[person.id]} onchange={() => { bulkGradeError = ''; bulkRetireError = ''; bulkHoldError = ''; }} /></td>
          <td data-testid="person-name" style="white-space: pre">{shownName(person)}</td>
          {#if columnShown('aliases')}<td data-testid="person-aliases">{(aliasesByPerson.get(person.id) ?? []).join(', ')}</td>{/if}
          <td data-testid="person-clashing">{person.clashing ? 'yes' : 'no'}</td>
          <td data-testid="person-grade">{gradeNow(person) ?? ''}</td>
          {#if columnShown('terms')}<td data-testid="person-terms">{person.terms ?? ''}</td>{/if}
          {#if columnShown('contact')}<td data-testid="person-contact">{person.contact ?? ''}</td>{/if}
          <td data-testid="person-tags">{personTags(person).join(', ')}</td>
          <td data-testid="person-origin">{person.origin ?? ''}</td>
          {#if columnShown('claimed')}<td data-testid="person-claimed">{showCents(claimedByPerson.get(person.id) ?? 0)}</td>{/if}
          {#if columnShown('due-total')}<td data-testid="person-due-total">{fig(showDue(dueByPerson.get(person.id)))}</td>{/if}
          <td data-testid="person-settled-total">{showCents(splitByPerson.get(person.id)?.settled ?? 0)}</td>
          <td data-testid="person-score">{String(score(person.id))}</td>
          <td data-testid="person-band">{band(person.id)}</td>
          <td data-testid="person-open-total">{showCents(splitByPerson.get(person.id)?.open ?? 0)}</td>
          <td data-testid="person-claims-OPEN-count">{personStatusCount(person.id, 'OPEN')}</td>
          <td data-testid="person-claims-SETTLED-count">{personStatusCount(person.id, 'SETTLED')}</td>
          {#if columnShown('excess')}<td data-testid="person-excess">{showCents(excess(person.id))}</td>{/if}
          <td data-testid="person-cut-total">{showCents(cutByPerson.get(person.id) ?? 0)}</td>
          {#if columnShown('overdue-count')}<td data-testid="person-overdue-count">{overdueByPerson.get(person.id)?.count ?? 0}</td>{/if}
          {#if columnShown('overdue-total')}<td data-testid="person-overdue-total">{showCents(overdueByPerson.get(person.id)?.total ?? 0)}</td>{/if}
          <td data-testid="person-aged-0-30">{showCents(agedByPerson.get(person.id)?.[0] ?? 0)}</td>
          <td data-testid="person-aged-31-60">{showCents(agedByPerson.get(person.id)?.[1] ?? 0)}</td>
          <td data-testid="person-aged-61">{showCents(agedByPerson.get(person.id)?.[2] ?? 0)}</td>
          {#if columnShown('statement-count')}<td data-testid="person-statement-count">{person.statementCount}</td>{/if}
          {#if columnShown('stated-total')}<td data-testid="person-stated-total">{fig(person.statedTotal ?? '')}</td>{/if}
          {#if columnShown('statement-date')}<td data-testid="person-statement-date">{person.statementDate ?? ''}</td>{/if}
          {#if columnShown('retired')}<td data-testid="person-retired">{person.retiredFrom === null ? 'no' : 'yes'}</td>{/if}
          <td data-testid="person-retired-from">{person.retiredFrom ?? ''}</td>
          <td data-testid="person-active">{activePeople.has(person.id) ? 'yes' : 'no'}</td>
          <td data-testid="person-flag-shown">{person.flag ?? ''}</td>
          <td data-testid="person-approver">{person.approver ?? ''}</td>
          <td data-testid="person-watched">{watched.has(person.id) ? 'yes' : 'no'}</td>
          {#if columnShown('hold')}<td data-testid="person-hold">{person.holds.length > 0 ? 'yes' : 'no'}</td>{/if}
          {#if columnShown('patrons')}<td data-testid="person-patrons">{(patronsByPerson.get(person.id) ?? []).map((s) => `${shownName(s.patron)} ${formatCents(s.share)}`).join(', ')}</td>{/if}
          {#if columnShown('backing')}<td data-testid="person-backing">{showCents(backing(person.id))}</td>{/if}
          {#each periods as p (p.id)}
            <td data-testid="person-period-{p.name}-due-total">{showCents(dueByPersonPeriod.get(p.id)?.get(person.id) ?? 0)}</td>
            <td data-testid="person-period-{p.name}-carried">{showCents(carriedByPersonPeriod.get(p.id)?.get(person.id) ?? 0)}</td>
          {/each}
          <td>
            <button type="button" data-testid="person-edit-{person.id}" onclick={() => openEditor(person)}>Edit</button>
            <button type="button" data-testid="person-move-up" aria-label="Move {person.name} up" onclick={() => move(person, 'up')}>↑</button>
            <button type="button" data-testid="person-move-down" aria-label="Move {person.name} down" onclick={() => move(person, 'down')}>↓</button>
            <input
              data-testid="person-statement-asof"
              placeholder="yyyy-mm-dd"
              aria-label="Statement as of"
              bind:value={statementDates[person.id]}
              oninput={() => delete personErrors[person.id]}
            />
            <button type="button" data-testid="person-statement" onclick={() => takeStatement(person)}>Statement</button>
            <button type="button" data-testid="person-unstate" onclick={() => cancelStatement(person)}>Cancel statement</button>
            <button type="button" data-testid="person-export-statement" onclick={() => exportStatement(person)}>Export statement</button>
            <button type="button" data-testid="person-export" onclick={() => exportPerson(person)}>Export row</button>
            <input
              data-testid="person-retire-date"
              placeholder="yyyy-mm-dd"
              aria-label="Retire from"
              bind:value={retireDates[person.id]}
              oninput={() => delete personErrors[person.id]}
            />
            <button type="button" data-testid="person-watch" onclick={() => toggleWatch(person)}>{watched.has(person.id) ? 'Unwatch' : 'Watch'}</button>
            <select
              data-testid="person-inline-grade"
              aria-label="Grade for {person.name}"
              value={inlineGrades[person.id] ?? gradeNow(person) ?? 'A'}
              onchange={(e) => { inlineGrades[person.id] = e.currentTarget.value as Grade; delete personErrors[person.id]; }}
            >
              {#each grades as g (g)}
                <option value={g}>{g}</option>
              {/each}
            </select>
            <button type="button" data-testid="person-inline-grade-save" onclick={() => saveInlineGrade(person)}>Save grade</button>
            <button type="button" data-testid="person-retire" onclick={() => retire(person)}>Retire</button>
            <button type="button" data-testid="person-unretire" onclick={() => unretire(person)}>Unretire</button>
            <ul data-testid="person-retirements">
              {#each person.retirements as r, i (i)}
                <li data-testid="person-retirement-line">{r.from} to {r.to}</li>
              {/each}
            </ul>
            <ul data-testid="person-snapshots">
              {#each person.snapshots ?? [] as snap, i (i)}
                <li data-testid="person-snapshot-line">{snap.day} {snap.dueTotal}</li>
              {/each}
            </ul>
            <ul data-testid="person-statement-lines">
              {#each person.statements ?? [] as st, i (i)}
                <li data-testid="person-statement-line-line">{st.date} {st.dueTotal}</li>
              {/each}
            </ul>
            <ul data-testid="person-timeline">
              {#each timeline(person) as line, i (i)}
                <li data-testid="person-timeline-line">{line}</li>
              {/each}
            </ul>
            <ul data-testid="person-holds">
              {#each person.holds as h, i (i)}
                <li data-testid="person-hold-line">{h.from} – {h.to ?? 'open'}</li>
              {/each}
            </ul>
            <input
              data-testid="person-hold-from"
              placeholder="yyyy-mm-dd (empty: today)"
              aria-label="Hold from"
              bind:value={holdFrom[person.id]}
              oninput={() => delete personErrors[person.id]}
            />
            <input
              data-testid="person-hold-to"
              placeholder="yyyy-mm-dd (empty: open)"
              aria-label="Hold to"
              bind:value={holdTo[person.id]}
              oninput={() => delete personErrors[person.id]}
            />
            <button type="button" data-testid="person-hold-toggle" onclick={() => addHold(person)}>Hold</button>
            <input
              data-testid="person-flag-reason"
              placeholder="Flag reason"
              aria-label="Flag reason"
              bind:value={flagReason[person.id]}
              oninput={() => delete personErrors[person.id]}
            />
            <input
              data-testid="person-flag-until"
              placeholder="yyyy-mm-dd (empty: today)"
              aria-label="Flag until"
              bind:value={flagUntil[person.id]}
              oninput={() => delete personErrors[person.id]}
            />
            <button type="button" data-testid="person-flag" onclick={() => flagPerson(person)}>Flag</button>
            <input
              data-testid="person-approver-input"
              placeholder="Approver"
              aria-label="Approver"
              bind:value={approverInput[person.id]}
              oninput={() => delete personErrors[person.id]}
            />
            <button type="button" data-testid="person-approver-save" onclick={() => setApprover(person)}>Set approver</button>
            <input
              data-testid="person-alias-input"
              placeholder="Alias"
              aria-label="Alias"
              bind:value={aliasInput[person.id]}
              oninput={() => delete personErrors[person.id]}
            />
            <button type="button" data-testid="person-alias-add" onclick={() => addAlias(person)}>Add alias</button>
            <select
              data-testid="person-patron-select"
              aria-label="Patron"
              bind:value={patronChoice[person.id]}
              onchange={() => delete patronErrors[person.id]}
            >
              <option value="">Patron…</option>
              {#each people.filter((p) => p.id !== person.id) as other (other.id)}
                <option value={String(other.id)}>{other.name}</option>
              {/each}
            </select>
            <button type="button" data-testid="person-patron-add" onclick={() => addPatron(person)}>Add patron</button>
            <select
              data-testid="person-merge-into"
              aria-label="Merge into"
              bind:value={mergeInto[person.id]}
              onchange={() => delete personErrors[person.id]}
            >
              <option value="">Merge into…</option>
              {#each people as other (other.id)}
                <option value={String(other.id)}>{other.name}</option>
              {/each}
            </select>
            <button type="button" data-testid="person-merge" onclick={() => merge(person)}>Merge</button>
            <button type="button" data-testid="person-merge-undo" onclick={() => undoMerge(person)}>Undo merge</button>
            <input
              data-testid="person-transfer-to"
              aria-label="Transfer to sheet"
              placeholder="Sheet id"
              bind:value={transferTo[person.id]}
              oninput={() => delete personErrors[person.id]}
            />
            <button type="button" data-testid="person-transfer" onclick={() => transfer(person)}>Transfer</button>
            <button type="button" data-testid="person-transfer-undo" onclick={() => undoTransfer(person)}>Undo transfer</button>
            <Plans {sheetId} personId={person.id} plans={plansByPerson.get(person.id) ?? []} onadded={planAdded} onchanged={planChanged} onamountchanged={planAmountChanged} />
            {#if patronErrors[person.id]}<p data-testid="person-patron-error">{patronErrors[person.id]}</p>{/if}
            {#if personErrors[person.id]}<p data-testid="person-error">{personErrors[person.id]}</p>{/if}
          </td>
          <td>
            <Claims {sheetId} personId={person.id} claims={claimsByPerson.get(person.id) ?? []} rates={rateList} grades={person.grades} floor={floors} today={viewToday()} latePct={latePcts} grace={graces} policyDate={late.policyDate} roundingModes={roundings} {policyFroms} {periods} {people} {voidReasons} {templates} bind:selected={selectedClaims} onsaved={claimSaved} />
          </td>
        </tr>
      {/each}
    </tbody>
  </table>
</section>
