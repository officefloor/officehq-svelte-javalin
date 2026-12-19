<script lang="ts">
  import { gradeCodes } from '../state/grades.svelte';
  import { SvelteSet } from 'svelte/reactivity';
  import { fig } from '../state/locale.svelte';
  import { shows } from '../state/columns.svelte';
  import { downloadCsv } from '../lib/csv';
  import { session, viewDay } from '../state/session.svelte';
  import { HttpError } from '../api/http';
  import { addAlias, bulkGrade, bulkHold, bulkRetire, gradeOn, nameWithGrade, isActive, addPatron, addPerson, importPeople, cancelStatement, flagPerson, setPersonApprover, flagShown, holdCovers, holdPerson, liveClaims, claimedClaims, listPeople, mergePerson, undoMerge, movePerson, personTags, transferPerson, undoTransfer, patronShares, shareOf, quickAdd, retirePerson, unretirePerson, takeStatement, timeline, updatePerson, watchPerson, type Grade, type Person } from '../api/people';
  import { AMOUNT, counts, reviewLate, pendingLate, bulkOpen, bulkReassign, bulkRedate, bulkSettle, bulkVoid, cents, listTags, pasteClaims, claimedCents, money, statusCounts, reviewsAssignedTo, tagList, type BulkOpened, type BulkReassigned, type BulkRedated, type BulkSettled, type BulkVoided, type Claim } from '../api/claims';
  import { selection } from '../state/selection.svelte';
  import { voidReasons } from '../state/voidReasons.svelte';
  import { agedCents, claimDueCents, DATE, dueText, listRates, overdueCents, personDueCents, scoreOf, scoreSettledCents, settledOpenCents, sharePartsCents, type Rates as GradeRates } from '../api/rates';
  import Claims from './Claims.svelte';
  import Plans from './Plans.svelte';
  import { generatePlans, listPlans, type Plan } from '../api/plans';
  import Rates from './Rates.svelte';
  import Periods from './Periods.svelte';
  import Pools from './Pools.svelte';
  import Crews from './Crews.svelte';
  import { crewDueCents, type Crew } from '../api/crews';
  import { personCutTotals, type Pool, type PoolMember } from '../api/pools';
  import Summary from './Summary.svelte';
  import Duplicates from './Duplicates.svelte';
  import ClassicSummary from './ClassicSummary.svelte';
  import Header from './Header.svelte';
  import Consolidated from './Consolidated.svelte';
  import { distinctPeople, getDescendants, type DescendantFigures } from '../api/sheets';
  import { listPeriods, periodOf, periodDueCents, personPeriodDueCents, personPeriodCarriedCents, classicPeriodDueCents, type Period } from '../api/periods';
  import { bandOf, getMyRole, getSettings, type Role, type Settings } from '../api/settings';
  import Dashboard from './Dashboard.svelte';
  import { floor } from '../state/floor.svelte';
  import { late } from '../state/late.svelte';
  import { policy, capCentsOn } from '../state/policy.svelte';
  import { parentSheet } from '../state/parent.svelte';

  const sheet = session.sheet;

  let people = $state<Person[]>([]);
  /** The signed-in user's role on the sheet (as of the as-of date when one is shown); null until read. */
  let myRole = $state<Role | null>(null);
  let loadError = $state('');
  let rates = $state<GradeRates>([]);
  let periods = $state<Period[]>([]);
  /** The sheet's review SLA in days; null for none. */
  let reviewSla = $state<number | null>(null);
  let pendingSla = $state<number | null>(null);
  /** The sheet's score thresholds; null for none. */
  let scoreMid = $state<number | null>(null);
  let scoreHigh = $state<number | null>(null);
  /** The sheet's plans, in the order they were added. */
  let plans = $state<Plan[]>([]);
  /** Every tag ever given to a claim on the sheet, as the store held them when the sheet was loaded. */
  let tagsUsed = $state<string[]>([]);
  /** The figures of the sheets below this one, added up, as the store held them when the sheet was loaded. */
  let descendants = $state<DescendantFigures>({ sheets: 0, peopleCount: 0, dueTotal: 0, overdueTotal: 0, treeGradeDue: {}, treeStatusCounts: {}, dueFigures: [], overdueFigures: [], personKeys: [] });
  // What a claim's late charge is worked out from.
  let lateTerms = $derived({ today: viewDay(), pct: late.pct, policyDate: late.policyDate, rounding: late.rounding });
  let claimedTotal = $derived(people.reduce((sum, p) => sum + claimedCents(claimedClaims(p, viewDay())), 0));

  /** The grade a person has in force on the sheet's today: the one their row shows. */
  function gradeToday(p: Person): Grade {
    return gradeOn(p.grades, viewDay()) ?? p.grade;
  }

  /** The sum of a person's counting claims' due figures in cents, before the cap; null (n/a) when
   *  their grade has no rate on the sheet's today and no settled claim keeps a figure. */
  function personDueUncapped(p: Person): number | null {
    const own = personDueCents(liveClaims(p, viewDay()), rates, p.grades, floor.dated, lateTerms);
    const part = shareParts.get(p.id);
    if (!part) return own;
    if (own === null) return part.held > 0 ? part.due : null;
    return own + part.due;
  }

  // What the claims shared on the sheet move, per person id: each holder's part of a claim's due,
  // taken off the claim's own person (see sharePartsCents).
  let shareParts = $derived(sharePartsCents(
    people.map((p) => ({ id: p.id, grades: p.grades, claims: liveClaims(p, viewDay()) })),
    rates, floor.dated, lateTerms));

  /** A person's cap in cents: the one in force on the date of their latest claim that counts (the
   *  sheet's today when none counts); null for none. */
  function personCap(p: Person): number | null {
    const dates = liveClaims(p, viewDay()).filter(counts).map((c) => c.date);
    const latest = dates.reduce((a, b) => (b > a ? b : a), '');
    return capCentsOn(latest === '' ? viewDay() : latest);
  }

  /** A person's due-total in cents: their figures' sum, at most their cap less their cut
   *  total (not below 0); null for n/a. */
  function personDue(p: Person): number | null {
    const sum = personDueUncapped(p);
    const capCents = personCap(p);
    if (sum === null || capCents === null) return sum;
    return Math.min(sum, Math.max(0, capCents - (cutTotals.get(p.id) ?? 0)));
  }

  /** How much the cap takes off a person's figures' sum, in cents: the sum less their due-total (held
   *  to the cap less their cut total, not below 0); 0 when it is not above it (or n/a). */
  function personExcess(p: Person): number {
    const sum = personDueUncapped(p);
    const due = personDue(p);
    return sum === null || due === null ? 0 : Math.max(0, sum - due);
  }

  /** A person's overdue claims among those that count: how many, and their due-total in cents. */
  function personOverdue(p: Person): { count: number; total: number } {
    return overdueCents(liveClaims(p, viewDay()), rates, p.grades, floor.dated, lateTerms);
  }

  /** The sum of figures, leaving out the single highest and single lowest when there are three or more. */
  function trimmedSum(figures: number[]): number {
    const sum = figures.reduce((a, b) => a + b, 0);
    return figures.length >= 3 ? sum - Math.max(...figures) - Math.min(...figures) : sum;
  }

  let overdueAll = $derived.by(() => {
    const each = people.map(personOverdue);
    return { count: each.reduce((sum, o) => sum + o.count, 0), total: trimmedSum(each.map((o) => o.total)) };
  });

  /** A person's settled figures toward their score, in cents (see scoreSettledCents). */
  function personScoreSettled(p: Person): number {
    return scoreSettledCents(liveClaims(p, viewDay()), rates, p.grades, floor.dated, lateTerms);
  }

  /** A person's settled-total and open-total in cents (see settledOpenCents). */
  function personSettledOpen(p: Person): { settled: number; open: number } {
    const own = settledOpenCents(liveClaims(p, viewDay()), rates, p.grades, floor.dated, lateTerms);
    const part = shareParts.get(p.id);
    return part ? { settled: own.settled + part.settled, open: own.open + part.open } : own;
  }

  // The sheet's settled-total and open-total: everyone's figure added up, each trimmed.
  let settledOpenAll = $derived.by(() => {
    const each = people.map(personSettledOpen);
    return { settled: trimmedSum(each.map((x) => x.settled)), open: trimmedSum(each.map((x) => x.open)) };
  });

  /** A person's OPEN and PENDING claims' due figures in cents by age (see agedCents). */
  function personAged(p: Person): { upTo30: number; upTo60: number; over60: number } {
    return agedCents(liveClaims(p, viewDay()), rates, p.grades, floor.dated, lateTerms);
  }

  // The sheet's age buckets: everyone's buckets added up, not trimmed.
  let agedAll = $derived.by(() => {
    const out = { upTo30: 0, upTo60: 0, over60: 0 };
    for (const a of people.map(personAged)) {
      out.upTo30 += a.upTo30;
      out.upTo60 += a.upTo60;
      out.over60 += a.over60;
    }
    return out;
  });

  // The sheet's due-total skips anyone whose grade has no rate, and is trimmed.
  let dueTotal = $derived(trimmedSum(people.map(personDue).filter((d): d is number => d !== null)));

  // The consolidated figures (screen not as of a date): the sheet's own people, as shown now, with
  // every descendant's; the due- and overdue-totals trimmed once over all of them, and people sharing
  // a name or alias (as names are compared) counted once.
  let consolidated = $derived.by(() => {
    const key = (n: string) => n.trim().toLowerCase();
    const due = [...people.map(personDue).filter((d): d is number => d !== null), ...(descendants.dueFigures ?? [])];
    const overdue = [...people.map((p) => personOverdue(p).total), ...(descendants.overdueFigures ?? [])];
    const keys = [...people.map((p) => [key(p.name), ...p.aliases.map(key)]), ...(descendants.personKeys ?? [])];
    const so = people.map(personSettledOpen);
    const settled = [...so.map((x) => x.settled), ...(descendants.settledFigures ?? [])];
    const open = [...so.map((x) => x.open), ...(descendants.openFigures ?? [])];
    const cut = [...people.map((p) => cutTotals.get(p.id) ?? 0), ...(descendants.cutFigures ?? [])];
    return { peopleCount: distinctPeople(keys), dueTotal: trimmedSum(due), overdueTotal: trimmedSum(overdue),
      settledTotal: trimmedSum(settled), openTotal: trimmedSum(open), cutTotal: trimmedSum(cut) };
  });

  // The classic due-total: everyone's due-total added up, with no trimming (n/a counts as none).
  let classicDueTotal = $derived(people.reduce((sum, p) => sum + (personDue(p) ?? 0), 0));

  // Per tag ever used on the sheet (those stored, and any a claim or person shown carries), sorted:
  // the due figures of the claims that count which carry it, or whose person carries it (once),
  // everyone's added up (a claim with two tags counts in both).
  let tagDue = $derived.by(() => {
    const all = new Set(tagsUsed);
    for (const p of people) {
      for (const t of personTags(p)) all.add(t);
      for (const c of p.claims) for (const t of tagList(c)) all.add(t);
    }
    return [...all].sort().map((tag) => ({
      tag,
      due: people.reduce((sum, p) => {
        const own = personTags(p).includes(tag);
        const s = settledOpenCents(liveClaims(p, viewDay()).filter((c) => own || tagList(c).includes(tag)),
          rates, p.grades, floor.dated, lateTerms);
        return sum + s.settled + s.open;
      }, 0),
    }));
  });

  // Per calendar month (YYYY-MM) any claim on the sheet is dated in, sorted: the due figures of the
  // claims that count dated in it, everyone's added up.
  let monthDue = $derived.by(() => {
    const all = new Set<string>();
    for (const p of people) for (const c of p.claims) all.add(c.date.slice(0, 7));
    return [...all].sort().map((month) => ({
      month,
      due: people.reduce((sum, p) => {
        const s = settledOpenCents(liveClaims(p, viewDay()).filter((c) => c.date.slice(0, 7) === month),
          rates, p.grades, floor.dated, lateTerms);
        return sum + s.settled + s.open;
      }, 0),
    }));
  });

  // The person on the sheet who has the signed-in user's name, or an alias equal to it, as names are
  // compared (trimmed, ignoring case); with their due-total and overdue-total. null for no such person.
  let minePerson = $derived.by(() => {
    const key = session.user.trim().toLowerCase();
    if (key === '') return null;
    return people.find((x) => x.name.trim().toLowerCase() === key)
      ?? people.find((x) => x.aliases.some((a) => a.trim().toLowerCase() === key))
      ?? null;
  });
  let mine = $derived(minePerson ? { due: personDue(minePerson), overdue: personOverdue(minePerson).total } : null);

  // The sheet's crews, as the crews section last read them.
  let crews = $state<Crew[]>([]);

  // The due-totals of the crews the signed-in user's person leads, added up; null when they lead none.
  let myCrewDue = $derived.by(() => {
    const p = minePerson;
    if (!p) return null;
    const led = crews.filter((c) => c.leadId === p.id);
    if (led.length === 0) return null;
    const due = (id: number) => {
      const x = people.find((q) => q.id === id);
      return x ? personDue(x) : null;
    };
    return led.reduce((sum, c) => sum + crewDueCents(c, due), 0);
  });

  // The due-totals of the people the signed-in user watches, added up (n/a counts as none; 0 when
  // watching no one).
  let watchedDue = $derived(people.filter(watched).reduce((sum, p) => sum + (personDue(p) ?? 0), 0));

  // The REVIEW claims on the sheet assigned to the signed-in user.
  let myReviews = $derived(reviewsAssignedTo(people.flatMap((p) => p.claims), session.user));

  // Every claim on the sheet, retired people's included, counted per status.
  let statuses = $derived(statusCounts(people.flatMap((p) => p.claims)));

  // The sheet's pools, as the pools list last read them; with them each person's cut total and
  // the sheet's (a member counts retired, and on hold today, as the people list now shows them).
  let pools = $state<Pool[]>([]);
  function poolMemberRetired(m: PoolMember): boolean {
    if (m.personId === null) return false;
    const p = people.find((x) => x.id === m.personId);
    return p ? p.retiredFrom !== null : m.retired;
  }
  function poolMemberHeld(m: PoolMember): boolean {
    if (m.personId === null) return false;
    const p = people.find((x) => x.id === m.personId);
    return p ? p.holds.some((h) => holdCovers(h, viewDay())) : m.held;
  }
  let cutTotals = $derived(personCutTotals(pools, { retired: poolMemberRetired, held: poolMemberHeld, today: viewDay() }));
  // The sheet's cut total: everyone's cut total added up, trimmed.
  let cutTotal = $derived(trimmedSum(people.map((p) => cutTotals.get(p.id) ?? 0)));

  /** A person's patrons as <name> <share>, sorted by name, comma and space separated. */
  function patronNames(p: Person): string {
    return patronShares(p.patrons)
      .map(({ id, share }) => {
        const patron = people.find((x) => x.id === id);
        return patron === undefined ? undefined
          : { name: patron.name, text: `${nameWithGrade(patron, viewDay())} ${money(share)}` };
      })
      .filter((n): n is { name: string; text: string } => n !== undefined)
      .sort((a, b) => a.name.localeCompare(b.name))
      .map((n) => n.text)
      .join(', ');
  }

  /** The first day of the 90 days up to and including the sheet's today (YYYY-MM-DD). */
  let backingFrom = $derived.by(() => {
    const d = new Date(viewDay() + 'T00:00:00Z');
    d.setUTCDate(d.getUTCDate() - 89);
    return d.toISOString().slice(0, 10);
  });

  /** A person's backing in cents: over their patrons, the patron's frozen settled figures over
   *  their SETTLED claims dated within the 90 days up to and including the sheet's today, times
   *  the patron's share over 100, rounded half to even; 0 with none. */
  function backing(p: Person): number {
    return patronShares(p.patrons).reduce((sum, { id, share }) => {
      const patron = people.find((x) => x.id === id);
      if (!patron) return sum;
      const figure = patron.claims
        .filter((c) => c.status === 'SETTLED' && c.settledDue !== null
          && c.date >= backingFrom && c.date <= viewDay())
        .reduce((s, c) => s + cents(c.settledDue as string), 0);
      return sum + shareOf(figure, share);
    }, 0);
  }

  /** The patron chosen on each person's row (a person id, as text; blank for none). */
  let patronChoices = $state<Record<number, string>>({});
  /** The person whose last patron add was refused, and why. */
  let patronError = $state<{ id: number; message: string } | null>(null);

  async function submitPatron(p: Person): Promise<void> {
    rowError = null;
    patronError = null;
    const patronId = Number(patronChoices[p.id] ?? '');
    if (!patronId) {
      patronError = { id: p.id, message: 'Choose a patron.' };
      return;
    }
    if (patronId === p.id) {
      patronError = { id: p.id, message: 'A person cannot be their own patron.' };
      return;
    }
    if (p.patrons.includes(patronId)) {
      patronError = { id: p.id, message: 'That person is already a patron.' };
      return;
    }
    try {
      const saved = await addPatron(sheet, p.id, patronId);
      people = people.map((x) => (x.id === saved.id ? saved : x));
      patronChoices[p.id] = '';
    } catch (e) {
      patronError = {
        id: p.id,
        message: e instanceof HttpError && e.status === 409
          ? 'That person is already a patron.'
          : e instanceof HttpError && e.status === 422
            ? 'A person cannot be their own patron.'
            : 'Could not add this patron.',
      };
    }
  }

  /** Puts people as the server now has them in place of the ones shown. */
  function replacePeople(saved: Person[]): void {
    people = people.map((p) => saved.find((s) => s.id === p.id) ?? p);
  }

  function setClaims(personId: number, claims: Claim[]): void {
    if (rowError?.id === personId) rowError = null;
    people = people.map((p) => (p.id === personId ? { ...p, claims } : p));
  }

  // Retired people are listed only while "show retired" is on; their claims count in every total.
  // A restricted user lists only its own person (by its name) and the people of the crews that
  // person leads or belongs to; every total is still over everyone on the sheet.
  // A person added on this screen stays listed until the sheet is re-read.
  const addedHere = new SvelteSet<number>();
  let visibleIds = $derived.by((): Set<number> | null => {
    if (myRole !== 'restricted') return null;
    const ids = new Set<number>(addedHere);
    const p = minePerson;
    if (!p) return ids;
    ids.add(p.id);
    for (const c of crews) {
      if (c.leadId !== p.id && !c.members.some((m) => m.personId === p.id)) continue;
      if (c.leadId !== null) ids.add(c.leadId);
      for (const m of c.members) ids.add(m.personId);
    }
    return ids;
  });
  let listedPeople = $derived(people.filter((p) =>
    (session.showRetired || p.retiredFrom === null) && (visibleIds === null || visibleIds.has(p.id))));

  /** The listed people in the order the screen's sort asks for; equal keys keep list order
   *  (the sort is stable). Names compare trimmed, ignoring case; a due-total of n/a goes last. */
  let shownPeople = $derived.by(() => {
    const by = session.sortBy;
    if (by === 'added') return listedPeople;
    const keyed = listedPeople.map((p) => ({ p, name: p.name.trim().toLowerCase(), grade: gradeToday(p), due: personDue(p) }));
    keyed.sort((a, b) => {
      if (by === 'name') return a.name < b.name ? -1 : a.name > b.name ? 1 : 0;
      if (by === 'grade') return a.grade < b.grade ? -1 : a.grade > b.grade ? 1 : 0;
      if (a.due === null || b.due === null) return (a.due === null ? 1 : 0) - (b.due === null ? 1 : 0);
      return a.due - b.due;
    });
    return keyed.map((k) => k.p);
  });

  /** The retire date typed on each person's row (blank for the sheet's today). */
  let retireDates = $state<Record<number, string>>({});

  async function retire(p: Person): Promise<void> {
    rowError = null;
    patronError = null;
    const from = (retireDates[p.id] ?? '').trim();
    if (from && !/^\d{4}-\d{2}-\d{2}$/.test(from)) {
      rowError = { id: p.id, message: 'Type a date (YYYY-MM-DD).' };
      return;
    }
    try {
      const saved = await retirePerson(sheet, p.id, from);
      people = people.map((x) => (x.id === saved.id ? saved : x));
      retireDates[p.id] = '';
    } catch {
      rowError = { id: p.id, message: 'Could not retire this person.' };
    }
  }

  async function unretire(p: Person): Promise<void> {
    rowError = null;
    patronError = null;
    try {
      const saved = await unretirePerson(sheet, p.id);
      people = people.map((x) => (x.id === saved.id ? saved : x));
    } catch (e) {
      rowError = { id: p.id, message: e instanceof HttpError && e.status === 422
        ? 'This person is not retired.' : 'Could not unretire this person.' };
    }
  }

  /** Whether the signed-in user watches a person. */
  function watched(p: Person): boolean {
    return p.watchers.includes(session.user);
  }

  async function toggleWatch(p: Person): Promise<void> {
    rowError = null;
    patronError = null;
    try {
      const saved = await watchPerson(sheet, p.id, !watched(p));
      people = people.map((x) => (x.id === saved.id ? saved : x));
    } catch {
      rowError = { id: p.id, message: 'Could not change watching this person.' };
    }
  }

  /** The grade chosen in each person's row select; unset shows the grade in force today. */
  let inlineGrades = $state<Record<number, Grade>>({});

  /** Saves the row's chosen grade from the sheet's today, as the person form would with only the
   *  grade changed and a blank from-date. */
  async function saveInlineGrade(p: Person): Promise<void> {
    rowError = null;
    patronError = null;
    const chosen = inlineGrades[p.id] ?? gradeToday(p);
    try {
      const saved = await updatePerson(sheet, p.id, p.version, {
        name: p.name, grade: chosen, terms: p.terms === null ? '' : String(p.terms),
        contact: p.contact ?? '', tags: personTags(p).join(', '), gradeFrom: '', termsFrom: '',
      });
      people = people.map((x) => (x.id === saved.id ? saved : x));
      delete inlineGrades[p.id];
    } catch (e) {
      if (e instanceof HttpError && e.status === 412 && e.body) {
        const current = e.body as Person;
        people = people.map((x) => (x.id === current.id ? current : x));
        rowError = { id: p.id, message: 'Someone else has saved this person since; these are the values now.' };
        return;
      }
      rowError = { id: p.id, message: 'Could not save this person\'s grade.' };
    }
  }

  /** The alias typed on each person's row. */
  let aliasInputs = $state<Record<number, string>>({});

  async function submitAlias(p: Person): Promise<void> {
    rowError = null;
    patronError = null;
    const alias = (aliasInputs[p.id] ?? '').trim();
    if (alias === '') {
      rowError = { id: p.id, message: 'Type an alias.' };
      return;
    }
    try {
      const saved = await addAlias(sheet, p.id, alias);
      people = people.map((x) => (x.id === saved.id ? saved : x));
      aliasInputs[p.id] = '';
    } catch (e) {
      rowError = { id: p.id, message: e instanceof HttpError && e.status === 409
        ? 'That alias is already in use on this sheet.' : 'Could not add this alias.' };
    }
  }

  /** The hold dates typed on each person's row (blank from: the sheet's today; blank to: no end). */
  let holdFroms = $state<Record<number, string>>({});
  let holdTos = $state<Record<number, string>>({});

  async function hold(p: Person): Promise<void> {
    rowError = null;
    patronError = null;
    const from = (holdFroms[p.id] ?? '').trim();
    const to = (holdTos[p.id] ?? '').trim();
    if (to !== '' && to < (from === '' ? session.today : from)) {
      rowError = { id: p.id, message: 'A hold cannot end before it starts.' };
      return;
    }
    try {
      const saved = await holdPerson(sheet, p.id, from, to);
      people = people.map((x) => (x.id === saved.id ? saved : x));
      holdFroms[p.id] = '';
      holdTos[p.id] = '';
    } catch {
      rowError = { id: p.id, message: 'Could not put this person on hold.' };
    }
  }

  /** The flag reason and until date typed on each person's row (blank until: the sheet's today). */
  let flagReasons = $state<Record<number, string>>({});
  let flagUntils = $state<Record<number, string>>({});

  async function flag(p: Person): Promise<void> {
    rowError = null;
    patronError = null;
    const reason = (flagReasons[p.id] ?? '').trim();
    if (reason === '') {
      rowError = { id: p.id, message: 'Type a reason for the flag.' };
      return;
    }
    try {
      const saved = await flagPerson(sheet, p.id, reason, (flagUntils[p.id] ?? '').trim());
      people = people.map((x) => (x.id === saved.id ? saved : x));
      flagReasons[p.id] = '';
      flagUntils[p.id] = '';
    } catch (e) {
      rowError = { id: p.id, message: e instanceof HttpError && e.status === 403
        ? 'Only a steward can flag a person.' : 'Could not flag this person.' };
    }
  }

  /** The approver typed on each person's row. */
  let approverInputs = $state<Record<number, string>>({});

  async function saveApprover(p: Person): Promise<void> {
    rowError = null;
    patronError = null;
    try {
      const saved = await setPersonApprover(sheet, p.id, (approverInputs[p.id] ?? '').trim());
      people = people.map((x) => (x.id === saved.id ? saved : x));
      approverInputs[p.id] = '';
    } catch {
      rowError = { id: p.id, message: 'Could not set the approver.' };
    }
  }

  /** The person chosen on each person's row to merge them into (a person id, as text; blank for none). */
  let mergeChoices = $state<Record<number, string>>({});

  async function merge(p: Person): Promise<void> {
    rowError = null;
    patronError = null;
    const intoId = Number(mergeChoices[p.id] ?? '');
    if (!intoId) {
      rowError = { id: p.id, message: 'Choose the person to merge into.' };
      return;
    }
    if (intoId === p.id) {
      rowError = { id: p.id, message: 'A person cannot be merged into themselves.' };
      return;
    }
    try {
      people = await mergePerson(sheet, p.id, intoId);
      delete mergeChoices[p.id];
    } catch (e) {
      rowError = { id: p.id, message: e instanceof HttpError && e.status === 403
        ? 'Only a steward may merge people.'
        : e instanceof HttpError && e.status === 422
          ? 'A retired person cannot be merged.'
          : 'Could not merge this person.' };
    }
  }

  async function mergeUndo(p: Person): Promise<void> {
    rowError = null;
    patronError = null;
    try {
      people = await undoMerge(sheet, p.id);
    } catch (e) {
      rowError = { id: p.id, message: e instanceof HttpError && e.status === 403
        ? 'Only the steward who made the merge may undo it.'
        : e instanceof HttpError && e.status === 422
          ? 'Only the last merge into this person, made today, can be undone.'
          : e instanceof HttpError && e.status === 409
            ? 'The merged person\'s name is already in use on this sheet.'
            : 'Could not undo this merge.' };
    }
  }

  async function move(p: Person, direction: 'up' | 'down'): Promise<void> {
    rowError = null;
    patronError = null;
    try {
      people = await movePerson(sheet, p.id, direction);
    } catch (e) {
      rowError = { id: p.id, message: e instanceof HttpError && e.status === 422
        ? (direction === 'up' ? 'The first person cannot move up.' : 'The last person cannot move down.')
        : 'Could not move this person.' };
    }
  }

  /** The sheet id typed on each person's row to transfer them to, by person id. */
  let transferTos = $state<Record<number, string>>({});

  async function transfer(p: Person): Promise<void> {
    rowError = null;
    patronError = null;
    const to = (transferTos[p.id] ?? '').trim();
    if (!to) {
      rowError = { id: p.id, message: 'Type the id of the sheet to transfer to.' };
      return;
    }
    if (to === sheet) {
      rowError = { id: p.id, message: 'A person cannot be transferred to this sheet.' };
      return;
    }
    try {
      people = await transferPerson(sheet, p.id, to);
      delete transferTos[p.id];
    } catch (e) {
      rowError = { id: p.id, message: e instanceof HttpError && e.status === 403
        ? 'Only a steward may transfer people.'
        : e instanceof HttpError && e.status === 422
          ? 'A retired person cannot be transferred.'
          : e instanceof HttpError && e.status === 409
            ? 'The name, an alias or the contact is already on that sheet.'
            : 'Could not transfer this person.' };
    }
  }

  async function transferUndo(p: Person): Promise<void> {
    rowError = null;
    patronError = null;
    try {
      people = await undoTransfer(sheet, p.id);
    } catch (e) {
      rowError = { id: p.id, message: e instanceof HttpError && e.status === 403
        ? 'Only a steward may undo a transfer.'
        : e instanceof HttpError && e.status === 422
          ? 'Only a transfer made today, of a person brought here by it, can be undone.'
          : e instanceof HttpError && e.status === 409
            ? 'The name, an alias or the contact is already on the sheet they came from.'
            : 'Could not undo this transfer.' };
    }
  }

  /** The person whose last row action (a statement) was refused, and why. */
  let rowError = $state<{ id: number; message: string } | null>(null);

  /** Each person's statement date being typed (blank: the statement is taken now), by person id. */
  let statementAsOfs = $state<Record<number, string>>({});

  async function statement(p: Person): Promise<void> {
    rowError = null;
    patronError = null;
    const asOf = (statementAsOfs[p.id] ?? '').trim();
    // The typed date belongs to this one attempt: taken or refused, the next statement starts blank.
    statementAsOfs[p.id] = '';
    if (asOf !== '' && asOf > session.today) {
      rowError = { id: p.id, message: 'A statement cannot be taken as of a date after today.' };
      return;
    }
    try {
      const saved = await takeStatement(sheet, p.id, asOf);
      people = people.map((x) => (x.id === saved.id ? saved : x));
    } catch {
      rowError = { id: p.id, message: 'Could not take a statement for this person.' };
    }
  }

  async function unstate(p: Person): Promise<void> {
    rowError = null;
    patronError = null;
    try {
      const saved = await cancelStatement(sheet, p.id);
      people = people.map((x) => (x.id === saved.id ? saved : x));
    } catch {
      rowError = { id: p.id, message: 'Could not cancel the last statement for this person.' };
    }
  }

  /** Download everyone on the sheet, retired people included, in list order, as a CSV file. */
  function exportPeople(): void {
    const lines = [['name', 'grade', 'retired-from', 'due-total'],
      ...people.map((p) => [p.name, gradeToday(p), p.retiredFrom ?? '', dueText(personDue(p))])];
    downloadCsv(lines, `people-${sheet}.csv`);
  }

  /** Download every claim on the sheet as a CSV file: people in list order, retired people
   *  included, each person's claims oldest first, with the figures their rows show. */
  function exportClaims(): void {
    const lines = [['person', 'number', 'date', 'amount', 'due', 'status', 'period'],
      ...people.flatMap((p) => [...p.claims].reverse().map((c) => [
        p.name, c.number ?? '', c.date, c.amount,
        dueText(claimDueCents(c, rates, p.grades, floor.dated, lateTerms)), c.status,
        periodOf(periods, c.dueBy)?.name ?? '',
      ]))];
    downloadCsv(lines, `claims-${sheet}.csv`);
  }

  /** Download the period figures as a CSV file: one line per person and period, people in list
   *  order (retired people included), periods in the order added, with the figures their rows show. */
  function exportPeriods(): void {
    const added = [...periods].sort((a, b) => a.id - b.id);
    const lines = [['person', 'period', 'figure', 'carried'],
      ...people.flatMap((p) => added.map((pd) => [
        p.name, pd.name,
        money(personPeriodDueCents(pd, p, rates, floor.dated, lateTerms)),
        money(personPeriodCarriedCents(pd, periods, p, rates, floor.dated, lateTerms)),
      ]))];
    downloadCsv(lines, `periods-${sheet}.csv`);
  }

  /** Download a person's statement as a CSV file: each claim of theirs their last statement bound,
   *  oldest first, with the bound figure its row shows. */
  function exportStatement(p: Person): void {
    const lines = [['number', 'date', 'amount', 'figure', 'status'],
      ...[...p.claims].reverse().filter((c) => c.stated).map((c) => [
        c.number ?? '', c.date, c.amount,
        dueText(claimDueCents(c, rates, p.grades, floor.dated, lateTerms)), c.status,
      ])];
    downloadCsv(lines, `statement-${sheet}-${p.id}.csv`);
  }

  /** Download a person's row as a CSV file: one line per cell, with the value the row shows. */
  function exportPerson(p: Person): void {
    const od = personOverdue(p);
    const lines = [['cell', 'value'],
      ['person-name', nameWithGrade(p, viewDay())],
      ['person-grade', gradeToday(p)],
      ['person-claimed', fig(money(claimedCents(claimedClaims(p, viewDay()))))],
      ['person-due-total', fig(dueText(personDue(p)))],
      ['person-statement-count', String(p.statementCount)],
      ['person-overdue-total', fig(money(od.total))],
      ['person-hold', p.held ? 'yes' : 'no'],
      ['person-retired', p.retiredFrom !== null ? 'yes' : 'no'],
      ['person-aliases', p.aliases.join(', ')],
      ['person-score', String(scoreOf(personScoreSettled(p), od.count))]];
    downloadCsv(lines, `person-${sheet}-${p.id}.csv`);
  }

  let editingId = $state<number | null>(null);
  /** The version of the person the editor loaded. */
  let editingVersion = 0;
  let name = $state('');
  let grade = $state<Grade>('A');
  /** The date an edit records the grade from; blank for the sheet's today. */
  let gradeFrom = $state('');
  /** The person's own terms in days; blank for none. */
  let terms = $state('');
  /** The date an edit records the terms from; blank for from the beginning of time. */
  let termsFrom = $state('');
  /** The person's contact; blank for none. */
  let contact = $state('');
  /** The person's tags, comma separated; blank for none. */
  let personTagsText = $state('');
  let error = $state('');
  let saving = $state(false);

  let quickName = $state('');
  let quickAmount = $state('');
  let quickError = $state('');
  let quickSaving = $state(false);

  async function submitQuick(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (quickSaving) return;
    quickError = '';
    if (!quickName.trim()) {
      quickError = 'Type a name.';
      return;
    }
    if (!AMOUNT.test(quickAmount.trim())) {
      quickError = 'The amount must be a number of 0.00 or more, with up to two decimals.';
      return;
    }
    quickSaving = true;
    try {
      const saved = await quickAdd(sheet, { name: quickName.trim(), amount: quickAmount.trim() });
      people = people.some((p) => p.id === saved.id)
        ? people.map((p) => (p.id === saved.id ? saved : p))
        : [...people, saved];
      addedHere.add(saved.id);
      quickName = '';
      quickAmount = '';
    } catch (e) {
      quickError = e instanceof HttpError && e.status === 423
        ? "That claim would fall due in a closed period."
        : e instanceof HttpError && e.status === 422
          ? 'That person is retired from before this claim\'s date.'
          : 'Could not quick-add this claim.';
    } finally {
      quickSaving = false;
    }
  }

  let pasteText = $state('');
  /** How many lines the last paste put through; cleared while the next one runs. */
  let pasteAdded = $state<number | null>(null);
  let pasteError = $state('');
  let pasting = $state(false);

  async function submitPaste(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (pasting) return;
    pasteAdded = null;
    pasteError = '';
    if (!pasteText.trim()) {
      pasteError = 'Paste at least one line of name,amount,date,note.';
      return;
    }
    pasting = true;
    try {
      const result = await pasteClaims(sheet, pasteText);
      await load();
      pasteText = '';
      pasteAdded = result.done;
    } catch (e) {
      pasteError = e instanceof HttpError && e.status === 423
        ? 'A line would fall due in a closed period; nothing was added.'
        : e instanceof HttpError && e.status === 422
          ? 'A line names a person retired from before its date, or its claim needs a note to open; nothing was added.'
          : e instanceof HttpError && e.status === 404
            ? 'A line names someone not on the sheet; nothing was added.'
            : e instanceof HttpError && e.status === 403
            ? 'Your role may not open the pasted claims; nothing was added.'
            : e instanceof HttpError && e.status === 409
            ? 'A line matches only claims that are no longer drafts, its claim cannot be opened, or a reference is already used; nothing was added.'
            : 'A line is not a valid claim; nothing was added.';
    } finally {
      pasting = false;
    }
  }

  /** How many claims the last generate made; cleared while the next one runs. */
  let planMade = $state<number | null>(null);
  let planError = $state('');
  let generating = $state(false);

  async function generate(): Promise<void> {
    if (generating) return;
    planMade = null;
    planError = '';
    generating = true;
    try {
      const result = await generatePlans(sheet);
      await load();
      planMade = result.made;
    } catch {
      planError = 'Could not generate the plans\' claims.';
    } finally {
      generating = false;
    }
  }

  let importText = $state('');
  /** How many people the last import added; cleared while the next one runs. */
  let importAdded = $state<number | null>(null);
  let importUpdated = $state<number | null>(null);
  let importError = $state('');
  let importing = $state(false);

  async function submitImport(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (importing) return;
    importAdded = null;
    importUpdated = null;
    importError = '';
    if (!importText.trim()) {
      importError = 'Paste at least one line of name,grade,terms,contact.';
      return;
    }
    importing = true;
    try {
      const result = await importPeople(sheet, importText);
      await load();
      importText = '';
      importAdded = result.added;
      importUpdated = result.updated;
    } catch (e) {
      importError = e instanceof HttpError && e.status === 403
        ? 'You may not change this sheet; nothing was imported.'
        : e instanceof HttpError && e.status === 409
          ? 'A name or contact is already in use, or repeated in the paste; nothing was imported.'
          : 'A line is not a valid person; nothing was imported.';
    } finally {
      importing = false;
    }
  }

  /** How the last bulk open went; cleared while the next one runs. */
  let bulkResult = $state<BulkOpened | null>(null);
  let bulkError = $state('');
  let bulkRunning = $state(false);

  async function openSelected(): Promise<void> {
    if (bulkRunning) return;
    bulkResult = null;
    bulkError = '';
    bulkRunning = true;
    try {
      const result = await bulkOpen(sheet, selection.ids);
      selection.ids = [];
      await load();
      bulkResult = result;
    } catch {
      bulkError = 'Could not open the selected claims.';
    } finally {
      bulkRunning = false;
    }
  }

  /** How the last bulk settle went; cleared while the next one runs. */
  let settleResult = $state<BulkSettled | null>(null);
  let settleError = $state('');

  async function settleSelected(): Promise<void> {
    if (bulkRunning) return;
    settleResult = null;
    settleError = '';
    bulkRunning = true;
    try {
      const result = await bulkSettle(sheet, selection.ids);
      selection.ids = [];
      if (sheet === session.sheet) session.lastSettleBatch = result.lastBatch;
      await load();
      settleResult = result;
    } catch {
      settleError = 'Could not settle the selected claims.';
    } finally {
      bulkRunning = false;
    }
  }

  /** The person the selected claims move to (a person id, or blank); how the last bulk move went. */
  let reassignTo = $state('');
  let reassignResult = $state<BulkReassigned | null>(null);
  let reassignError = $state('');

  async function reassignSelected(): Promise<void> {
    if (bulkRunning) return;
    reassignResult = null;
    reassignError = '';
    const to = Number(reassignTo);
    if (!to) {
      reassignError = 'Choose the person to move the selected claims to.';
      return;
    }
    bulkRunning = true;
    try {
      const result = await bulkReassign(sheet, selection.ids, to);
      selection.ids = [];
      await load();
      reassignResult = result;
    } catch {
      reassignError = 'Could not move the selected claims.';
    } finally {
      bulkRunning = false;
    }
  }

  /** The date the selected claims are re-dated to (blank for the sheet's today); how the last bulk re-date went. */
  let redateDate = $state('');
  let redateResult = $state<BulkRedated | null>(null);
  let redateError = $state('');

  async function redateSelected(): Promise<void> {
    if (bulkRunning) return;
    redateResult = null;
    redateError = '';
    bulkRunning = true;
    try {
      const result = await bulkRedate(sheet, selection.ids, redateDate.trim());
      selection.ids = [];
      await load();
      redateResult = result;
    } catch {
      redateError = 'Could not re-date the selected claims.';
    } finally {
      bulkRunning = false;
    }
  }

  /** The reason the selected claims are voided with (blank for none); how the last bulk void went. */
  let voidReason = $state('');
  let voidResult = $state<BulkVoided | null>(null);
  let voidError = $state('');

  async function voidSelected(): Promise<void> {
    if (bulkRunning) return;
    voidResult = null;
    voidError = '';
    bulkRunning = true;
    try {
      const result = await bulkVoid(sheet, selection.ids, voidReason);
      selection.ids = [];
      await load();
      voidResult = result;
    } catch {
      voidError = 'Could not void the selected claims.';
    } finally {
      bulkRunning = false;
    }
  }

  /** The people selected (by their checkboxes) for a bulk grade, by id. */
  let selectedPeople = $state<number[]>([]);
  let bulkGradeValue = $state<Grade>('A');
  /** The from-date of a bulk grade; blank for the sheet's today. */
  let bulkGradeFrom = $state('');
  /** How many people the last bulk grade changed; cleared while the next one runs. */
  let bulkGraded = $state<number | null>(null);
  let bulkGradeError = $state('');

  function selectPerson(id: number, on: boolean): void {
    const without = selectedPeople.filter((x) => x !== id);
    selectedPeople = on ? [...without, id] : without;
    bulkGradeError = '';
    bulkRetireError = '';
    bulkHoldError = '';
    if (rowError?.id === id) rowError = null;
  }

  async function gradeSelected(): Promise<void> {
    if (bulkRunning) return;
    bulkGraded = null;
    bulkGradeError = '';
    rowError = null;
    const from = bulkGradeFrom.trim();
    if (from && !DATE.test(from)) {
      bulkGradeError = 'The from-date must be a date (YYYY-MM-DD).';
      return;
    }
    bulkRunning = true;
    try {
      const result = await bulkGrade(sheet, selectedPeople, bulkGradeValue, from);
      selectedPeople = [];
      await load();
      bulkGraded = result.changed;
    } catch {
      bulkGradeError = 'Could not grade the selected people.';
    } finally {
      bulkRunning = false;
    }
  }

  /** The from-date of a bulk retire; blank for the sheet's today. */
  let bulkRetireFrom = $state('');
  /** How many people the last bulk retire retired; cleared while the next one runs. */
  let bulkRetired = $state<number | null>(null);
  let bulkRetireError = $state('');

  async function retireSelected(): Promise<void> {
    if (bulkRunning) return;
    bulkRetired = null;
    bulkRetireError = '';
    rowError = null;
    const from = bulkRetireFrom.trim();
    if (from && !DATE.test(from)) {
      bulkRetireError = 'The retire date must be a date (YYYY-MM-DD).';
      return;
    }
    bulkRunning = true;
    try {
      const result = await bulkRetire(sheet, selectedPeople, from);
      selectedPeople = [];
      await load();
      bulkRetired = result.retired;
    } catch {
      bulkRetireError = 'Could not retire the selected people.';
    } finally {
      bulkRunning = false;
    }
  }

  /** The dates of a bulk hold: the from-date (blank for the sheet's today) and an optional to-date. */
  let bulkHoldFrom = $state('');
  let bulkHoldTo = $state('');
  /** How many people the last bulk hold held; cleared while the next one runs. */
  let bulkHeld = $state<number | null>(null);
  let bulkHoldError = $state('');

  async function holdSelected(): Promise<void> {
    if (bulkRunning) return;
    bulkHeld = null;
    bulkHoldError = '';
    rowError = null;
    const from = bulkHoldFrom.trim();
    const to = bulkHoldTo.trim();
    if ((from && !DATE.test(from)) || (to && !DATE.test(to))) {
      bulkHoldError = 'The hold dates must be dates (YYYY-MM-DD).';
      return;
    }
    if (from && to && to < from) {
      bulkHoldError = 'The to-date must not be before the from-date.';
      return;
    }
    bulkRunning = true;
    try {
      const result = await bulkHold(sheet, selectedPeople, from, to);
      selectedPeople = [];
      await load();
      bulkHeld = result.held;
    } catch {
      bulkHoldError = 'Could not hold the selected people.';
    } finally {
      bulkRunning = false;
    }
  }

  /** A plan's change may have edited its DRAFT claims: the people are re-read with the plans. */
  async function plansChanged(ps: Plan[]): Promise<void> {
    plans = ps;
    try {
      people = await listPeople(sheet);
    } catch {
      loadError = 'Could not load the people on this sheet.';
    }
  }

  async function load(): Promise<void> {
    try {
      let settings: Settings;
      addedHere.clear();
      [people, rates, periods, settings, tagsUsed, descendants, plans, myRole] = await Promise.all([listPeople(sheet), listRates(sheet), listPeriods(sheet), getSettings(sheet), listTags(sheet), getDescendants(sheet, session.asOf !== ''), listPlans(sheet), getMyRole(sheet)]);
      floor.dated = settings.floorDated;
      late.pct = settings.latePctDated;
      late.policyDate = settings.policyDate ?? '';
      late.rounding = settings.roundingDated;
      policy.caps = settings.capDated;
      policy.versions = settings.policyVersions;
      ratesParent = settings.parent;
      parentSheet.id = settings.parent;
      reviewSla = settings.reviewSla;
      pendingSla = settings.pendingSla;
      scoreMid = settings.scoreMid;
      scoreHigh = settings.scoreHigh;
      loadError = '';
    } catch {
      loadError = 'Could not load the people on this sheet.';
    } finally {
      // The active sheet's id shows once its people are on screen (a load of a sheet since left is ignored).
      if (session.sheet === sheet) session.shownSheet = sheet;
    }
  }

  // A change of the sheet's parent changes the rates a grade falls back on: re-read them.
  let ratesParent: string | null | undefined = undefined;
  $effect(() => {
    const parent = parentSheet.id;
    if (ratesParent !== undefined && parent !== ratesParent) {
      ratesParent = parent;
      listRates(sheet).then((r) => (rates = r)).catch(() => {});
    }
  });

  // A change of the sheet's today may close periods past their grace days: re-read them.
  let periodsToday = '';
  $effect(() => {
    const today = session.today;
    if (periodsToday !== '' && today !== periodsToday) {
      listPeriods(sheet).then((ps) => (periods = ps)).catch(() => {});
    }
    periodsToday = today;
  });

  $effect(() => {
    selection.ids = []; // a selection never carries from one loaded sheet to the next
    selectedPeople = [];
    load();
  });

  function startEdit(p: Person): void {
    rowError = null;
    patronError = null;
    editingId = p.id;
    editingVersion = p.version;
    name = p.name;
    grade = gradeToday(p);
    gradeFrom = '';
    termsFrom = '';
    terms = p.terms === null ? '' : String(p.terms);
    contact = p.contact ?? '';
    personTagsText = personTags(p).join(', ');
    error = '';
  }

  function reset(): void {
    editingId = null;
    name = '';
    grade = 'A';
    gradeFrom = '';
    termsFrom = '';
    terms = '';
    contact = '';
    personTagsText = '';
    error = '';
  }

  /** A refused save: an edit closes the editor (nothing is saved) and the form shows why. */
  function refuse(message: string): void {
    if (editingId !== null) reset();
    error = message;
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second submit before the first has answered stores nothing more
    error = '';
    if (!name.trim()) {
      refuse('Type a name.');
      return;
    }
    if (editingId !== null && gradeFrom.trim() && !DATE.test(gradeFrom.trim())) {
      refuse('The grade\'s from-date must be a date (YYYY-MM-DD).');
      return;
    }
    if (editingId !== null && termsFrom.trim() && !DATE.test(termsFrom.trim())) {
      refuse('The terms\' from-date must be a date (YYYY-MM-DD).');
      return;
    }
    if (terms.trim() && !/^\d+$/.test(terms.trim())) {
      refuse('The terms must be a whole number of days, 0 or more.');
      return;
    }
    saving = true;
    try {
      if (editingId === null) {
        const added = await addPerson(sheet, { name: name.trim(), grade, terms: terms.trim(), contact: contact.trim(), tags: personTagsText.trim() });
        people = [...people, added];
        addedHere.add(added.id);
      } else {
        const saved = await updatePerson(sheet, editingId, editingVersion, { name: name.trim(), grade, terms: terms.trim(), contact: contact.trim(), tags: personTagsText.trim(), gradeFrom: gradeFrom.trim(), termsFrom: termsFrom.trim() });
        people = people.map((p) => (p.id === saved.id ? saved : p));
      }
      reset();
    } catch (e) {
      if (e instanceof HttpError && e.status === 412 && e.body) {
        // someone else saved this person since the editor loaded it: show what is stored now
        const current = e.body as Person;
        people = people.map((p) => (p.id === current.id ? current : p));
        name = current.name;
        grade = gradeToday(current);
        terms = current.terms === null ? '' : String(current.terms);
        contact = current.contact ?? '';
        personTagsText = personTags(current).join(', ');
        editingVersion = current.version;
        error = 'Someone else has saved this person since you opened it; these are the values now.';
        return;
      }
      refuse(e instanceof HttpError && e.status === 409
        ? (/contact/i.test(String((e.body as { title?: unknown } | undefined)?.title ?? ''))
          ? 'That contact is already in use on this sheet.'
          : /tree/i.test(String((e.body as { title?: unknown } | undefined)?.title ?? ''))
            ? 'That name, or one of this person\'s aliases, is already in use on a sheet of this tree.'
            : 'That name is already in use on this sheet.')
        : editingId === null ? 'Could not add this person.' : 'Could not save this person.');
    } finally {
      saving = false;
    }
  }
</script>

<Header peopleCount={people.length} {statuses} {dueTotal} overdueTotal={overdueAll.total} {mine} {myCrewDue} {myReviews} {watchedDue} />
<Dashboard steward={myRole === 'steward'}
  pending={(statuses.find((s) => s.status === 'PENDING')?.count ?? 0) + (descendants.descendantStatusCounts?.PENDING ?? 0)}
  review={(statuses.find((s) => s.status === 'REVIEW')?.count ?? 0) + (descendants.descendantStatusCounts?.REVIEW ?? 0)}
  overdue={overdueAll.count + (descendants.descendantOverdueCount ?? 0)} />
<!-- As of a date, the consolidated figures are the sheet's own and its descendants', each as it stood at the end of that date. -->
{#if session.asOf}
  <Consolidated peopleCount={descendants.peopleCount} dueTotal={descendants.dueTotal} overdueTotal={descendants.overdueTotal}
    settledTotal={descendants.settledTotal ?? 0} openTotal={descendants.openTotal ?? 0} cutTotal={descendants.cutTotal ?? 0}
    gradeDue={descendants.treeGradeDue} statusCounts={descendants.treeStatusCounts} />
{:else}
  <Consolidated peopleCount={consolidated.peopleCount} dueTotal={consolidated.dueTotal}
    overdueTotal={consolidated.overdueTotal} settledTotal={consolidated.settledTotal}
    openTotal={consolidated.openTotal} cutTotal={consolidated.cutTotal}
    gradeDue={descendants.treeGradeDue} statusCounts={descendants.treeStatusCounts} />
{/if}
<Rates {rates} {people} late={lateTerms} onchange={(r) => (rates = r)} />
<Periods {periods} {people} {rates} onchange={(ps) => (periods = ps)} />
<Pools {people} {crews} bind:pools />
<Crews {people} {personDue} bind:crews />
<Summary {people} {periods} {statuses} {tagDue} {monthDue} {gradeToday} {personDue}
  personActive={(p) => isActive(p, viewDay())}
  reviewLateCount={people.reduce((n, p) => n + p.claims.filter((c) => reviewLate(c, viewDay(), reviewSla)).length, 0)}
  pendingLateCount={people.reduce((n, p) => n + p.claims.filter((c) => pendingLate(c, viewDay(), pendingSla)).length, 0)}
  periodDue={(pd) => periodDueCents(pd, people, rates, floor.dated, lateTerms)} />
<Duplicates {people} />
<ClassicSummary {periods} dueTotal={classicDueTotal}
  periodDue={(pd) => classicPeriodDueCents(pd, people, rates, floor.dated, lateTerms)} />

<section data-testid="people">
  <h2>People</h2>
  <p>Claimed in total: <span data-testid="rollup-claimed-total">{fig(money(claimedTotal))}</span></p>
  <p>Due in total: <span data-testid="rollup-due-total">{fig(money(dueTotal))}</span></p>
  <p>Settled in total: <span data-testid="rollup-settled-total">{fig(money(settledOpenAll.settled))}</span>,
    open in total: <span data-testid="rollup-open-total">{fig(money(settledOpenAll.open))}</span></p>
  <p>Overdue: <span data-testid="rollup-overdue-count">{overdueAll.count}</span>
    claims, due <span data-testid="rollup-overdue-total">{fig(money(overdueAll.total))}</span></p>
  <p>Aged 0-30: <span data-testid="rollup-aged-0-30">{fig(money(agedAll.upTo30))}</span>,
    31-60: <span data-testid="rollup-aged-31-60">{fig(money(agedAll.upTo60))}</span>,
    61+: <span data-testid="rollup-aged-61">{fig(money(agedAll.over60))}</span></p>
  <p>Cuts in total: <span data-testid="rollup-cut-total">{fig(money(cutTotal))}</span></p>
  {#if loadError}<p data-testid="people-error" role="alert">{loadError}</p>{/if}

  <div data-testid="bulk-actions">
    <button type="button" data-testid="bulk-open" disabled={bulkRunning} onclick={openSelected}>
      Open selected ({selection.ids.length})
    </button>
    {#if bulkResult}
      <p>Opened <span data-testid="bulk-opened">{bulkResult.opened}</span>,
        refused <span data-testid="bulk-refused">{bulkResult.refused}</span></p>
    {/if}
    {#if bulkError}<p data-testid="bulk-error" role="alert">{bulkError}</p>{/if}
    <button type="button" data-testid="bulk-settle" disabled={bulkRunning} onclick={settleSelected}>
      Settle selected ({selection.ids.length})
    </button>
    <span>Last batch: <span data-testid="bulk-settle-batch">{session.lastSettleBatch || ''}</span></span>
    {#if settleResult}
      <p>Settled <span data-testid="bulk-settled">{settleResult.settled}</span>,
        refused <span data-testid="bulk-settle-refused">{settleResult.refused}</span></p>
    {/if}
    {#if settleError}<p data-testid="bulk-settle-error" role="alert">{settleError}</p>{/if}
    <label>
      Move selected to
      <select data-testid="bulk-reassign-to" bind:value={reassignTo} onchange={() => (reassignError = '')}>
        <option value="">—</option>
        {#each people as p (p.id)}<option value={String(p.id)}>{p.name}</option>{/each}
      </select>
    </label>
    <button type="button" data-testid="bulk-reassign" disabled={bulkRunning} onclick={reassignSelected}>
      Move selected ({selection.ids.length})
    </button>
    {#if reassignResult}
      <p>Moved <span data-testid="bulk-reassigned">{reassignResult.reassigned}</span>,
        refused <span data-testid="bulk-reassign-refused">{reassignResult.refused}</span></p>
    {/if}
    {#if reassignError}<p data-testid="bulk-reassign-error" role="alert">{reassignError}</p>{/if}
    <label>
      Re-date selected to
      <input type="date" data-testid="bulk-redate-date" bind:value={redateDate} oninput={() => (redateError = '')} />
    </label>
    <button type="button" data-testid="bulk-redate" disabled={bulkRunning} onclick={redateSelected}>
      Re-date selected ({selection.ids.length})
    </button>
    {#if redateResult}
      <p>Re-dated <span data-testid="bulk-redated">{redateResult.redated}</span>,
        refused <span data-testid="bulk-redate-refused">{redateResult.refused}</span></p>
    {/if}
    {#if redateError}<p data-testid="bulk-redate-error" role="alert">{redateError}</p>{/if}
    {#if voidReasons.list.length > 0}
      <label>
        Void reason
        <select data-testid="bulk-void-reason" bind:value={voidReason} onchange={() => (voidError = '')}>
          <option value="">(choose)</option>
          {#each voidReasons.list as r (r)}<option value={r}>{r}</option>{/each}
        </select>
      </label>
    {/if}
    <button type="button" data-testid="bulk-void" disabled={bulkRunning} onclick={voidSelected}>
      Void selected ({selection.ids.length})
    </button>
    {#if voidResult}
      <p>Voided <span data-testid="bulk-voided">{voidResult.voided}</span>,
        refused <span data-testid="bulk-void-refused">{voidResult.refused}</span></p>
    {/if}
    {#if voidError}<p data-testid="bulk-void-error" role="alert">{voidError}</p>{/if}
    <div data-testid="bulk-grade-form" oninput={() => (bulkGradeError = '')}>
      <label>
        Grade selected people
        <select data-testid="bulk-grade" bind:value={bulkGradeValue} onchange={() => (bulkGradeError = '')}>
          {#each gradeCodes() as g (g)}<option value={g}>{g}</option>{/each}
        </select>
      </label>
      <label>
        from
        <input type="date" data-testid="bulk-grade-from" bind:value={bulkGradeFrom} />
      </label>
      <button type="button" data-testid="bulk-grade-apply" disabled={bulkRunning} onclick={gradeSelected}>
        Grade selected ({selectedPeople.length})
      </button>
      {#if bulkGraded !== null}<p>Changed <span data-testid="bulk-graded">{bulkGraded}</span></p>{/if}
      {#if bulkGradeError}<p data-testid="person-error" role="alert">{bulkGradeError}</p>{/if}
    </div>
    <div data-testid="bulk-retire-form" oninput={() => (bulkRetireError = '')}>
      <label>
        Retire selected people from
        <input type="date" data-testid="bulk-retire-date" bind:value={bulkRetireFrom} />
      </label>
      <button type="button" data-testid="bulk-retire" disabled={bulkRunning} onclick={retireSelected}>
        Retire selected ({selectedPeople.length})
      </button>
      {#if bulkRetired !== null}<p>Retired <span data-testid="bulk-retired">{bulkRetired}</span></p>{/if}
      {#if bulkRetireError}<p data-testid="person-error" role="alert">{bulkRetireError}</p>{/if}
    </div>
    <div data-testid="bulk-hold-form" oninput={() => (bulkHoldError = '')}>
      <label>
        Hold selected people from
        <input type="date" data-testid="bulk-hold-from" bind:value={bulkHoldFrom} />
      </label>
      <label>
        to
        <input type="date" data-testid="bulk-hold-to" bind:value={bulkHoldTo} />
      </label>
      <button type="button" data-testid="bulk-hold" disabled={bulkRunning} onclick={holdSelected}>
        Hold selected ({selectedPeople.length})
      </button>
      {#if bulkHeld !== null}<p>Held <span data-testid="bulk-held">{bulkHeld}</span></p>{/if}
      {#if bulkHoldError}<p data-testid="person-error" role="alert">{bulkHoldError}</p>{/if}
    </div>
  </div>

  <form data-testid="person-form" onsubmit={submit} oninput={() => (error = '')}>
    <label>
      Name
      <input data-testid="person-form-name" bind:value={name} />
    </label>
    <label>
      Grade
      <select data-testid="person-form-grade" bind:value={grade} onchange={() => (error = '')}>
        {#each gradeCodes() as g (g)}<option value={g}>{g}</option>{/each}
      </select>
    </label>
    <label>
      Terms (days)
      <input data-testid="person-form-terms" bind:value={terms} inputmode="numeric" placeholder="none" />
    </label>
    <label>
      Contact
      <input data-testid="person-form-contact" bind:value={contact} placeholder="none" />
    </label>
    <label>
      Tags
      <input data-testid="person-form-tags" bind:value={personTagsText} placeholder="comma separated" />
    </label>
    {#if editingId !== null}
      <label>
        Grade from
        <input type="date" data-testid="person-form-grade-from" bind:value={gradeFrom} />
      </label>
      <label>
        Terms from
        <input type="date" data-testid="person-form-terms-from" bind:value={termsFrom} />
      </label>
    {/if}
    <button type="submit" data-testid="person-form-submit" disabled={saving}>
      {editingId === null ? 'Add' : 'Save'}
    </button>
    {#if editingId !== null}
      <button type="button" data-testid="person-form-cancel" onclick={reset}>Cancel</button>
    {/if}
    {#if error}<p data-testid="person-form-error" role="alert">{error}</p>{/if}
  </form>

  <form data-testid="quick-add" onsubmit={submitQuick} oninput={() => (quickError = '')}>
    <label>
      Name
      <input data-testid="quick-name" bind:value={quickName} />
    </label>
    <label>
      Amount
      <input data-testid="quick-amount" bind:value={quickAmount} inputmode="decimal" />
    </label>
    <button type="submit" data-testid="quick-submit" disabled={quickSaving}>Quick add</button>
    {#if quickError}<p data-testid="quick-error" role="alert">{quickError}</p>{/if}
  </form>

  <form data-testid="paste-box" onsubmit={submitPaste} oninput={() => (pasteError = '')}>
    <label>
      Paste claims (name,amount,date,note per line; end a note with #reference to give one)
      <textarea data-testid="paste-claims" bind:value={pasteText} rows="4"></textarea>
    </label>
    <button type="submit" data-testid="paste-submit" disabled={pasting}>Add and open pasted claims</button>
    {#if pasteAdded !== null}<p>Went through <span data-testid="paste-added">{pasteAdded}</span></p>{/if}
    {#if pasteError}<p data-testid="paste-error" role="alert">{pasteError}</p>{/if}
  </form>

  <div data-testid="plan-generate-box">
    <button type="button" data-testid="plan-generate" disabled={generating} onclick={generate}>Generate plan claims</button>
    {#if planMade !== null}<p>Made <span data-testid="plan-generated-count">{planMade}</span></p>{/if}
    {#if planError}<p data-testid="plan-generate-error" role="alert">{planError}</p>{/if}
  </div>

  <form data-testid="import-box" onsubmit={submitImport} oninput={() => (importError = '')}>
    <label>
      Import people (name,grade,terms,contact per line; terms and contact may be left out)
      <textarea data-testid="import-people" bind:value={importText} rows="4"></textarea>
    </label>
    <button type="submit" data-testid="import-submit" disabled={importing}>Import people</button>
    {#if importAdded !== null}<p>Added <span data-testid="import-added">{importAdded}</span>, updated <span data-testid="import-updated">{importUpdated}</span></p>{/if}
    {#if importError}<p data-testid="import-error" role="alert">{importError}</p>{/if}
  </form>

  <button type="button" data-testid="export-people" onclick={exportPeople}>Export CSV</button>
  <button type="button" data-testid="export-claims" onclick={exportClaims}>Export claims CSV</button>
  <button type="button" data-testid="export-periods" onclick={exportPeriods}>Export periods CSV</button>

  <label>
    <input type="checkbox" data-testid="show-retired" bind:checked={session.showRetired} />
    Show retired
  </label>

  <label>
    Sort by
    <select data-testid="sort-by" bind:value={session.sortBy}>
      <option value="added">added</option>
      <option value="name">name</option>
      <option value="grade">grade</option>
      <option value="due-total">due-total</option>
    </select>
  </label>

  {#if people.length === 0}
    <p data-testid="home-empty">Nothing here yet.</p>
  {:else if shownPeople.length > 0}
    <ul data-testid="people-list">
      {#each shownPeople as p (p.id)}
        {@const od = personOverdue(p)}
        {@const so = personSettledOpen(p)}
        {@const aged = personAged(p)}
        <li data-testid="person-row-{p.id}">
          <input type="checkbox" data-testid="person-select" aria-label="Select {p.name}"
            checked={selectedPeople.includes(p.id)} onchange={(e) => selectPerson(p.id, e.currentTarget.checked)} />
          <span data-testid="person-name" style="white-space: pre">{nameWithGrade(p, viewDay())}</span>
          <span data-testid="person-grade">{gradeToday(p)}</span>
          <select data-testid="person-inline-grade" aria-label="Grade of {p.name}"
            value={inlineGrades[p.id] ?? gradeToday(p)}
            onchange={(e) => { inlineGrades[p.id] = e.currentTarget.value as Grade; if (rowError?.id === p.id) rowError = null; }}>
            {#each gradeCodes() as g (g)}<option value={g}>{g}</option>{/each}
          </select>
          <button type="button" data-testid="person-inline-grade-save" onclick={() => saveInlineGrade(p)}>Save grade</button>
          <button type="button" data-testid="person-move-up" aria-label="Move {p.name} up" onclick={() => move(p, 'up')}>↑</button>
          <button type="button" data-testid="person-move-down" aria-label="Move {p.name} down" onclick={() => move(p, 'down')}>↓</button>
          <span>clashing <span data-testid="person-clashing">{p.clashing ? 'yes' : 'no'}</span></span>
          {#if shows('aliases')}<span>aliases <span data-testid="person-aliases">{p.aliases.join(', ')}</span></span>{/if}
          <span>from <span data-testid="person-origin">{p.origin ?? ''}</span></span>
          <label>
            Alias
            <input data-testid="person-alias-input" bind:value={aliasInputs[p.id]}
              oninput={() => { if (rowError?.id === p.id) rowError = null; }} />
          </label>
          <button type="button" data-testid="person-alias-add" onclick={() => submitAlias(p)}>Add alias</button>
          {#if shows('terms')}<span>terms <span data-testid="person-terms">{p.terms ?? ''}</span></span>{/if}
          {#if shows('contact')}<span>contact <span data-testid="person-contact">{p.contact ?? ''}</span></span>{/if}
          <span>tags <span data-testid="person-tags">{personTags(p).join(', ')}</span></span>
          {#if shows('claimed')}<span>claimed <span data-testid="person-claimed">{fig(money(claimedCents(claimedClaims(p, viewDay()))))}</span></span>{/if}
          {#if shows('due-total')}<span>due <span data-testid="person-due-total">{fig(dueText(personDue(p)))}</span></span>{/if}
          <span>cuts <span data-testid="person-cut-total">{fig(money(cutTotals.get(p.id) ?? 0))}</span></span>
          {#each periods as pd (pd.id)}
            <span>{pd.name} due <span data-testid="person-period-{pd.name}-due-total">{fig(money(personPeriodDueCents(pd, p, rates, floor.dated, lateTerms)))}</span></span>
            <span>{pd.name} carried <span data-testid="person-period-{pd.name}-carried">{fig(money(personPeriodCarriedCents(pd, periods, p, rates, floor.dated, lateTerms)))}</span></span>
          {/each}
          <span>settled <span data-testid="person-settled-total">{fig(money(so.settled))}</span></span>
          <span>open <span data-testid="person-open-total">{fig(money(so.open))}</span></span>
          <span>open claims <span data-testid="person-claims-OPEN-count">{p.claims.filter((c) => c.status === 'OPEN').length}</span></span>
          <span>settled claims <span data-testid="person-claims-SETTLED-count">{p.claims.filter((c) => c.status === 'SETTLED').length}</span></span>
          <span>score <span data-testid="person-score">{scoreOf(personScoreSettled(p), od.count)}</span></span>
          <span>band <span data-testid="person-band">{bandOf(scoreOf(personScoreSettled(p), od.count), scoreMid, scoreHigh)}</span></span>
          {#if shows('overdue-count')}<span>overdue <span data-testid="person-overdue-count">{od.count}</span></span>{/if}
          {#if shows('overdue-total')}<span>overdue due <span data-testid="person-overdue-total">{fig(money(od.total))}</span></span>{/if}
          <span>aged 0-30 <span data-testid="person-aged-0-30">{fig(money(aged.upTo30))}</span></span>
          <span>31-60 <span data-testid="person-aged-31-60">{fig(money(aged.upTo60))}</span></span>
          <span>61+ <span data-testid="person-aged-61">{fig(money(aged.over60))}</span></span>
          {#if shows('statement-count')}<span>statements <span data-testid="person-statement-count">{p.statementCount}</span></span>{/if}
          {#if shows('stated-total')}<span>last stated <span data-testid="person-stated-total">{fig(p.statedTotal ?? '')}</span></span>{/if}
          {#if shows('statement-date')}<span>on <span data-testid="person-statement-date">{p.statementDate ?? ''}</span></span>{/if}
          {#if shows('retired')}<span>retired <span data-testid="person-retired">{p.retiredFrom !== null ? 'yes' : 'no'}</span></span>{/if}
          <span>from <span data-testid="person-retired-from">{p.retiredFrom ?? ''}</span></span>
          <ul data-testid="person-statement-lines">
            {#each p.statementLines ?? [] as l, i (i)}<li data-testid="person-statement-line-line">{l.date} {fig(l.dueTotal)}</li>{/each}
          </ul>
          <ul data-testid="person-retirements">
            {#each p.retirements as r, i (i)}<li data-testid="person-retirement-line">{r.from} to {r.to}</li>{/each}
          </ul>
          <ul data-testid="person-timeline">
            {#each timeline(p) as line, i (i)}<li data-testid="person-timeline-line">{line}</li>{/each}
          </ul>
          <ul data-testid="person-snapshots">
            {#each p.snapshots ?? [] as line, i (i)}<li data-testid="person-snapshot-line">{line}</li>{/each}
          </ul>
          <span>active <span data-testid="person-active">{isActive(p, viewDay()) ? 'yes' : 'no'}</span></span>
          {#if shows('hold')}<span>on hold <span data-testid="person-hold">{p.held ? 'yes' : 'no'}</span></span>{/if}
          {#if shows('patrons')}<span>patrons <span data-testid="person-patrons">{patronNames(p)}</span></span>{/if}
          {#if shows('backing')}<span>backing <span data-testid="person-backing">{fig(money(backing(p)))}</span></span>{/if}
          {#if shows('excess')}<span>excess <span data-testid="person-excess">{fig(money(personExcess(p)))}</span></span>{/if}
          <label>
            Patron
            <select data-testid="person-patron-select" bind:value={patronChoices[p.id]}
              onchange={() => { if (patronError?.id === p.id) patronError = null; }}>
              <option value="">—</option>
              {#each people as other (other.id)}<option value={String(other.id)}>{other.name}</option>{/each}
            </select>
          </label>
          <button type="button" data-testid="person-patron-add" onclick={() => submitPatron(p)}>Add patron</button>
          {#if patronError?.id === p.id}<p data-testid="person-patron-error" role="alert">{patronError.message}</p>{/if}
          <ul data-testid="person-holds">
            {#each p.holds as h, i (i)}<li data-testid="person-hold-line">held {h.from} to {h.to ?? 'no end'}</li>{/each}
          </ul>
          <label>
            Hold from
            <input type="date" data-testid="person-hold-from" bind:value={holdFroms[p.id]}
              oninput={() => { if (rowError?.id === p.id) rowError = null; }} />
          </label>
          <label>
            to
            <input type="date" data-testid="person-hold-to" bind:value={holdTos[p.id]}
              oninput={() => { if (rowError?.id === p.id) rowError = null; }} />
          </label>
          <span>approver <span data-testid="person-approver">{p.approver ?? ''}</span></span>
          <label>
            Approver
            <input data-testid="person-approver-input" bind:value={approverInputs[p.id]}
              oninput={() => { if (rowError?.id === p.id) rowError = null; }} />
          </label>
          <button type="button" data-testid="person-approver-save" onclick={() => saveApprover(p)}>Set approver</button>
          <span>flag <span data-testid="person-flag-shown">{flagShown(p, viewDay())}</span></span>
          <label>
            Flag reason
            <input data-testid="person-flag-reason" bind:value={flagReasons[p.id]}
              oninput={() => { if (rowError?.id === p.id) rowError = null; }} />
          </label>
          <label>
            until
            <input type="date" data-testid="person-flag-until" bind:value={flagUntils[p.id]}
              oninput={() => { if (rowError?.id === p.id) rowError = null; }} />
          </label>
          <button type="button" data-testid="person-flag" onclick={() => flag(p)}>Flag</button>
 <span>watched <span data-testid="person-watched">{watched(p) ? 'yes' : 'no'}</span></span>
          <button type="button" data-testid="person-watch" onclick={() => toggleWatch(p)}>{watched(p) ? 'Unwatch' : 'Watch'}</button>
          <button type="button" data-testid="person-hold-toggle" onclick={() => hold(p)}>Hold</button>
          <button type="button" data-testid="person-edit-{p.id}" onclick={() => startEdit(p)}>Edit</button>
          <label>
            Statement as of
            <input type="date" data-testid="person-statement-asof" bind:value={statementAsOfs[p.id]}
              oninput={() => { if (rowError?.id === p.id) rowError = null; }} />
          </label>
          <button type="button" data-testid="person-statement" onclick={() => statement(p)}>Statement</button>
          <button type="button" data-testid="person-unstate" onclick={() => unstate(p)}>Cancel statement</button>
          <button type="button" data-testid="person-export-statement" onclick={() => exportStatement(p)}>Export statement</button>
          <button type="button" data-testid="person-export" onclick={() => exportPerson(p)}>Export row</button>
          <label>
            Retire from
            <input type="date" data-testid="person-retire-date" bind:value={retireDates[p.id]}
              oninput={() => { if (rowError?.id === p.id) rowError = null; }} />
          </label>
          <button type="button" data-testid="person-retire" onclick={() => retire(p)}>Retire</button>
          <button type="button" data-testid="person-unretire" onclick={() => unretire(p)}>Unretire</button>
          <label>
            Merge into
            <select data-testid="person-merge-into" bind:value={mergeChoices[p.id]}
              onchange={() => { if (rowError?.id === p.id) rowError = null; }}>
              <option value="">—</option>
              {#each people as other (other.id)}<option value={String(other.id)}>{other.name}</option>{/each}
            </select>
          </label>
          <button type="button" data-testid="person-merge" onclick={() => merge(p)}>Merge</button>
          <button type="button" data-testid="person-merge-undo" onclick={() => mergeUndo(p)}>Undo merge</button>
          <label>
            Transfer to sheet
            <input data-testid="person-transfer-to" bind:value={transferTos[p.id]}
              oninput={() => { if (rowError?.id === p.id) rowError = null; }} />
          </label>
          <button type="button" data-testid="person-transfer" onclick={() => transfer(p)}>Transfer</button>
          <button type="button" data-testid="person-transfer-undo" onclick={() => transferUndo(p)}>Undo transfer</button>
          {#if rowError?.id === p.id}<p data-testid="person-error" role="alert">{rowError.message}</p>{/if}
          <Plans personId={p.id} plans={plans.filter((pl) => pl.personId === p.id)} onchange={plansChanged} />
          <Claims personId={p.id} claims={p.claims} rates={rates} {periods} grades={p.grades} {people} {reviewSla} {pendingSla}
            onchange={(claims) => setClaims(p.id, claims)} onreassign={replacePeople} />
        </li>
      {/each}
    </ul>
  {/if}
</section>
