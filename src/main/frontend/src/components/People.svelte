<script lang="ts">
  import SheetCompare from './SheetCompare.svelte';
  import { getJson, HttpError, postJson, putJson } from '../api/http';
  import { cents, dueCents, formatCents, figure } from '../money';
  import { csvValue, downloadCsv } from '../csv';
  import { until } from '../ready.svelte';
  import Claims, { type ClaimShare, addDays, claimDueNowCents, counts, deferred, isOpen, overdue, pendingLate, reviewLate, roundingOf, statusAsOf, type Claim } from './Claims.svelte';
  import Rates, { rateInherited, type Rate } from './Rates.svelte';
  import Periods, { periodOf, personCarriedShownCents, personPeriodShownCents, type Period } from './Periods.svelte';
  import Summary from './Summary.svelte';
  import ClassicSummary from './ClassicSummary.svelte';
  import VoidReasons from './VoidReasons.svelte';
  import Grades from './Grades.svelte';
  import Pools from './Pools.svelte';
  import Crews from './Crews.svelte';
  import ClaimTemplates, { type ClaimTemplate } from './ClaimTemplates.svelte';
  import Header from './Header.svelte';
  import PersonPlans, { type Plan } from './PersonPlans.svelte';
  import Settings, { policyVersionOn, settingOn, type SheetSettings } from './Settings.svelte';
  import { session, COLUMNS, type Column, figureDay } from '../session.svelte';

  /** A hold: its from-date and to-date (YYYY-MM-DD, both inclusive; `to` null: open ended). */
  type Hold = { id: number; from: string; to: string | null };

  /** A grade a person holds from its from-date (YYYY-MM-DD; null: from the beginning of time). */
  type GradeFrom = { grade: string; from: string | null };

  /** `version` goes up with every save; an editor saves against the version it loaded. */
  type Person = { id: number; name: string; grade: string | null; version: number; claims: Claim[];
    /** Every grade recorded for the person, earliest first. */
    grades: GradeFrom[];
    /** How many statements were taken; the last one's due-total (null: n/a or none) and date. */
    statementCount: number; statedTotal: string | null; statementDate: string | null;
    /** The date the person is retired from; set means retired, whatever the date. */
    retiredFrom: string | null;
    /** The person's past retirements, in the order they ended: each from its date to the day unretired. */
    retirements: { from: string; to: string }[];
    /** Whether the person has any hold. */
    held: boolean;
    /** The person's holds, in the order made: each from its from-date to its to-date (null: open ended). */
    holds: Hold[];
    /** The ids of the person's patrons: other people on the sheet. */
    patrons: number[];
    /** The person's own terms in days in force on the sheet's today (null: none); a new claim of theirs is due by the terms in force on its date. */
    terms: number | null;
    /** The person's contact, trimmed and lower-cased (null: none). */
    contact: string | null;
    /** The person's tags: trimmed, lower-cased, without repeats, sorted (none: empty). */
    tags?: string[];
    /** The person's snapshot lines, oldest first: `<the day being left> <due-total>`. */
    snapshots?: string[];
    /** The person's statement lines still standing, oldest first: `<statement date> <due-total>`. */
    statements?: string[];
    /** The person's aliases, sorted as names are compared. */
    aliases: string[];
    /** Whether the name or an alias is used as a name or alias on another sheet of the sheet's tree. */
    clashing: boolean;
    /** The sheet the person was transferred from (null: not transferred). */
    origin: string | null };

  let { sheet }: { sheet: string } = $props();

  /**
   * The person's timeline: one line per dated thing about them, in date order, and on one date
   * grade changes, then claims (as their lines sort), then holds, then retirements, then unretirements.
   */
  function timeline(person: Person): string[] {
    const items: { date: string; kind: number; seq: number; text: string }[] = [];
    (person.grades ?? []).forEach((g, i) => {
      if (g.from !== null) items.push({ date: g.from, kind: 0, seq: i, text: `${g.from} grade ${g.grade}` });
    });
    for (const c of person.claims ?? []) {
      items.push({ date: c.date, kind: 1, seq: c.id, text: `${c.date} claim ${c.amount} ${c.status}` });
    }
    (person.holds ?? []).forEach((h, i) => {
      items.push({ date: h.from, kind: 2, seq: i, text: `${h.from} hold${h.to !== null ? ` to ${h.to}` : ''}` });
    });
    const retirements = person.retirements ?? [];
    retirements.forEach((r, i) => {
      items.push({ date: r.from, kind: 3, seq: i, text: `${r.from} retired` });
      items.push({ date: r.to, kind: 4, seq: i, text: `${r.to} unretired` });
    });
    if (person.retiredFrom !== null) {
      items.push({ date: person.retiredFrom, kind: 3, seq: retirements.length, text: `${person.retiredFrom} retired` });
    }
    const order = (x: string, y: string) => (x < y ? -1 : x > y ? 1 : 0);
    items.sort((a, b) => order(a.date, b.date) || a.kind - b.kind
      || (a.kind === 1 ? order(a.text, b.text) : 0) || a.seq - b.seq);
    return items.map((i) => i.text);
  }


  /** The sheet's grades, with whether each is retired, as the grades section loaded them. */
  let gradeRows = $state<{ grade: string; retired: boolean }[]>([]);
  /** The sheet's grade codes, in order (A, B and C until the sheet's grades are loaded). */
  const gradeCodes = $derived(gradeRows.length > 0 ? gradeRows.map((g) => g.grade) : ['A', 'B', 'C']);
  const STATUSES = ['DRAFT', 'OPEN', 'PENDING', 'SETTLED', 'VOID', 'REVIEW'];

  let people = $state<Person[]>([]);
  let rates = $state<Rate[]>([]);
  /** The rates of the sheet's ancestors (the parent's first, up to three levels up). */
  let inheritedRates = $state<Rate[][]>([]);
  let periods = $state<Period[]>([]);
  /** The sheet's settings as last loaded or saved: its dated figures are read on a date from them. */
  let sheetSettings = $state<SheetSettings | null>(null);
  /** The people (with rates, periods and the rest) and the ancestors' rates are loaded for the sheet as shown. */
  let peopleLoaded = $state(false);
  let inheritedLoaded = $state(false);
  /** Everything the people and claims figures are worked out from has loaded (or failed to). */
  const figuresReady = $derived((peopleLoaded && inheritedLoaded && sheetSettings !== null) || loadError !== '');
  /** The floor in force on a date: no live due of a claim of that date is below it. */
  function floorOn(date: string): string {
    return sheetSettings === null ? '1.00' : settingOn(sheetSettings, 'floor', date, '1.00');
  }
  /** The rounding mode in force on a date ('' when none: the policy date decides). */
  function roundingOn(date: string): string {
    return sheetSettings === null ? '' : settingOn(sheetSettings, 'rounding', date, '');
  }
  /** The late percent in force on a date: an overdue claim gains it of its figure at each 30-day boundary on that date. */
  function latePctOn(date: string): string {
    return sheetSettings === null ? '0.00' : settingOn(sheetSettings, 'late-pct', date, '0.00');
  }
  /** A claim's grace in days: that of the person's grade in force on its date, in force on that date (0: none). */
  function graceOf(person: Person, c: Claim): number {
    const grade = gradeOn(person, c.date);
    if (sheetSettings === null || grade === null) return 0;
    const value = settingOn(sheetSettings, `grace-${grade}`, c.date, '');
    return value === '' ? 0 : Number(value);
  }
  /** The sheet's policy date ('' when blank: the sheet's today): it decides how a claim rounds. */
  let policyDate = $state('');
  /**
   * A person's cap ('' when blank: none): the one in force on the date of their latest claim that
   * counts (the sheet's today when none counts). Their due-total is at most it.
   */
  function capOf(person: Person): string {
    if (sheetSettings === null) return '';
    let latest: string | null = null;
    for (const c of person.claims) {
      if (countsLive(person, c) && (latest === null || c.date > latest)) latest = c.date;
    }
    return settingOn(sheetSettings, 'cap', latest ?? figureDay(), '');
  }
  /** The policy version in force on a date. */
  function policyOn(date: string): number {
    return policyVersionOn(sheetSettings, date);
  }
  /** The sheet's review SLA in days (null when blank: none; not dated). */
  const reviewSla = $derived(sheetSettings === null || (sheetSettings.reviewSla ?? '') === '' ? null : Number(sheetSettings.reviewSla));
  const pendingSla = $derived(sheetSettings === null || (sheetSettings.pendingSla ?? '') === '' ? null : Number(sheetSettings.pendingSla));

  /** The person's grade in force on a date: the one with the latest from-date on or before it, or null. */
  function gradeOn(person: Person, date: string | null): string | null {
    let found: string | null = null;
    for (const g of person.grades) {
      if (g.from === null || (date !== null && g.from <= date)) found = g.grade;
    }
    return found;
  }

  /** A person's name as the screen shows it: "<name> (<grade in force today>)", the plain name with no grade. */
  function shownName(person: Person): string {
    const grade = gradeOn(person, figureDay());
    return grade === null ? person.name : `${person.name} (${grade})`;
  }

  /** The rate for the person's grade in force on a date, at that grade's rate in force on it. */
  function personRateOn(person: Person, date: string | null, claimSeq?: number | null): string | null {
    const grade = gradeOn(person, date);
    return grade === null ? null : rateInherited(rates, inheritedRates, grade, date, claimSeq);
  }

  /** A claim's due now in cents, late charge included (null: n/a). */
  function claimDue(person: Person, c: Claim): number | null {
    const rounding = roundingOf(c, policyDate, figureDay(),
      (number) => person.claims.find((other) => other.number === number)?.date ?? null, roundingOn);
    return claimDueNowCents(c, personRateOn(person, c.date, c.seq), floorOn(c.date), { today: figureDay(), latePctOn, grace: graceOf(person, c) }, rounding);
  }
  let loadError = $state('');
  let editingId = $state<number | null>(null);
  /** The version of the person the editor loaded. */
  let editingVersion = 0;
  let formName = $state('');
  let formGrade = $state('A');
  /** The date the form's grade is recorded from (blank: the sheet's today). */
  let formGradeFrom = $state('');
  /** The date the form's terms are recorded from (blank: from the beginning of time). */
  let formTermsFrom = $state('');
  /** The person's own terms in days (blank: none). */
  let formTerms = $state('');
  /** The person's contact (blank: none). */
  let formContact = $state('');
  /** The person's tags, comma separated (blank: none). */
  let formTags = $state('');
  let formError = $state('');
  let saving = $state(false);

  /**
   * Whether the person's claim counts in a live total: an OPEN or PENDING claim of a person whose
   * retirement date the sheet's today has reached does not, unless a statement binds it (a pending
   * claim too). A hold (the person's or the claim's own) takes nothing out of the totals; it only
   * takes the person out of the pools' cuts.
   */
  function countsLive(person: Person, claim: Claim): boolean {
    const bound = claim.stated;
    const out = retiredOn(person, figureDay());
    // a deferred claim counts in no total until the sheet's today reaches its date
    return counts(claim) && !deferred(claim, figureDay()) && !(isOpen(claim) && !bound && out);
  }

  /** Whether the sheet's today has reached the person's retirement date. */
  function retiredOn(person: Person, today: string): boolean {
    return person.retiredFrom !== null && !!today && today >= person.retiredFrom;
  }

  /**
   * Whether a person is active: they have an OPEN or PENDING claim that counts live, dated within the
   * 30 days up to and including the sheet's today.
   */
  function active(person: Person): boolean {
    const today = figureDay();
    if (!today) return false;
    const since = addDays(today, -29);
    return person.claims.some((c) => isOpen(c) && countsLive(person, c) && c.date >= since && c.date <= today);
  }

  /**
   * Whether the person's claim counts in claimed: as in a live total.
   */
  function countsClaimed(person: Person, claim: Claim): boolean {
    const out = !claim.stated && isOpen(claim) && retiredOn(person, figureDay());
    return counts(claim) && !deferred(claim, figureDay()) && !out;
  }

  /** A person's claimed in cents: the amounts of the claims that count in claimed, leaving out corrections. */
  function claimed(person: Person): number {
    return person.claims.reduce(
      (sum, c) => sum + (countsClaimed(person, c) && c.corrects === null ? cents(c.amount) : 0),
      0,
    );
  }

  const claimedTotal = $derived(people.reduce((sum, p) => sum + claimed(p), 0));

  /**
   * A person's due-total in cents: the sum of the already-rounded due figures of the claims that
   * count (a claim with no figure adds nothing), 0 with none. It is null (n/a) when the grade has
   * no rate in force on the sheet's today, unless a counting claim has a figure (a settled or stated
   * one's fixed figure, or one at the grade in force on its date).
   */
  function figuresTotal(person: Person): number | null {
    const counted = person.claims.filter((c) => countsLive(person, c));
    const hasRateToday = personRateOn(person, figureDay()) !== null;
    const held = shareParts.held[person.id];
    if (!hasRateToday && held === undefined && !counted.some((c) => claimDue(person, c) !== null)) return null;
    return counted.reduce(
      (sum, c) => sum + ownDue(person, c),
      held?.total ?? 0,
    );
  }

  /** A holder's part of a claim's due in cents: the due times the share divided by 100, rounded half to even. */
  function sharePart(due: number, share: string): number {
    const num = due * Math.round(Number(share) * 100);
    const sign = num < 0 ? -1 : 1;
    const abs = Math.abs(num);
    let q = Math.floor(abs / 10000);
    const r = abs - q * 10000;
    if (r * 2 > 10000 || (r * 2 === 10000 && q % 2 !== 0)) q += 1;
    return sign * q;
  }

  /**
   * A holder's part of a live (not settled) claim in cents: the claim's amount times the share divided
   * by 100, times the rate of the holder's own grade in force on the claim's date divided by 100,
   * rounded like the claim; null (0, leaving the holder's due-total as it is) when the holder's grade
   * has no rate. Worked in BigInt.
   */
  function holderPart(owner: Person, c: Claim, holder: Person | undefined, share: string): number | null {
    const rate = holder === undefined ? null : personRateOn(holder, c.date, c.seq);
    if (rate === null) return null;
    const rounding = roundingOf(c, policyDate, figureDay(),
      (number) => owner.claims.find((other) => other.number === number)?.date ?? null, roundingOn);
    const amount = cents(c.amount);
    const sign = amount < 0 ? -1 : 1;
    // cents x hundredths of a percent x hundredths of a percent
    const product = BigInt(Math.abs(amount)) * BigInt(cents(share)) * BigInt(cents(rate));
    const whole = product / 100000000n;
    const rest = product % 100000000n;
    const up = rest > 50000000n || (rest === 50000000n && (rounding === 'half-up' || whole % 2n === 1n));
    return sign * Number(up ? whole + 1n : whole);
  }

  /**
   * The shared claims' parts: each holder's parts of the claims that count (settled, open and in all),
   * by person id, and the parts given away of each claim, by claim id.
   */
  const shareParts = $derived.by(() => {
    const held: Record<number, { settled: number; open: number; total: number }> = {};
    const given: Record<number, number> = {};
    for (const owner of people) {
      for (const c of owner.claims) {
        const holders = claimShares[c.id];
        if (!holders || holders.length === 0 || !countsLive(owner, c)) continue;
        const due = claimDue(owner, c);
        if (due === null) continue;
        for (const h of holders) {
          // a settled claim keeps its parts as frozen: its frozen due times the share
          const part = c.settledDue !== null ? sharePart(due, h.share)
            : holderPart(owner, c, people.find((p) => p.id === h.personId), h.share);
          if (part === null) continue;
          const sum = (held[h.personId] ??= { settled: 0, open: 0, total: 0 });
          sum.total += part;
          if (c.status === 'SETTLED') sum.settled += part;
          if (isOpen(c)) sum.open += part;
          given[c.id] = (given[c.id] ?? 0) + part;
        }
      }
    }
    return { held, given };
  });

  /** A claim's due in cents as its own person counts it: its due less the holders' parts (no figure: 0). */
  function ownDue(person: Person, c: Claim): number {
    const due = claimDue(person, c);
    return due === null ? 0 : due - (shareParts.given[c.id] ?? 0);
  }

  /**
   * The due in cents of a person's claims that count and match a status test (a claim with no
   * figure adds nothing): settled claims at their frozen figures, or open (OPEN and PENDING) ones.
   * Settled-total plus open-total is the untrimmed due-total before the cap.
   */
  function partTotal(person: Person, match: (c: Claim) => boolean): number {
    return person.claims
      .filter((c) => match(c) && countsLive(person, c))
      .reduce((sum, c) => sum + (claimDue(person, c) ?? 0), 0);
  }

  /** As partTotal, with the claims' shares: the person's own claims less the holders' parts, plus the parts they hold. */
  function sharedPartTotal(person: Person, match: (c: Claim) => boolean): number {
    return person.claims
      .filter((c) => match(c) && countsLive(person, c))
      .reduce((sum, c) => sum + ownDue(person, c), 0);
  }

  function settledTotal(person: Person): number {
    return sharedPartTotal(person, (c) => c.status === 'SETTLED') + (shareParts.held[person.id]?.settled ?? 0);
  }

  function openTotal(person: Person): number {
    return sharedPartTotal(person, isOpen) + (shareParts.held[person.id]?.open ?? 0);
  }

  /** The sheet's settled-total and open-total: everyone's figure, trimmed. */
  const settledTotalAll = $derived(trimmedTotal(people.map(settledTotal)));
  const openTotalAll = $derived(trimmedTotal(people.map(openTotal)));

  /**
   * A person's due-total in cents: the sum of their figures, held to the sheet's cap less their cut
   * total (not below 0.00) — the cap covers the due-total and the cut total together (n/a is not capped).
   */
  function dueTotal(person: Person): number | null {
    const sum = figuresTotal(person);
    const cap = capOf(person);
    if (sum === null || cap === '') return sum;
    return Math.min(sum, Math.max(0, cents(cap) - (personCuts[person.id] ?? 0)));
  }

  /** How far a person's figures plus their cut total are above the cap, in cents; 0 when not (or no cap, or n/a). */
  function excess(person: Person): number {
    const sum = figuresTotal(person);
    const cap = capOf(person);
    if (sum === null || cap === '') return 0;
    return Math.max(0, sum + (personCuts[person.id] ?? 0) - cents(cap));
  }

  function showDue(due: number | null): string {
    return due === null ? 'n/a' : formatCents(due);
  }

  /**
   * A sheet total of people's figures: their sum, leaving out the single highest and the single
   * lowest figure when three or more people have one.
   */
  function trimmedTotal(figures: number[]): number {
    const sum = figures.reduce((a, b) => a + b, 0);
    return figures.length >= 3 ? sum - Math.max(...figures) - Math.min(...figures) : sum;
  }

  /** Every tag used on the sheet as last loaded, with those saved since (a tag stays once used). */
  let usedTags = $state<string[]>([]);

  /** Each claim's comment lines (`<user> on <date>: <text>`), in the order written, by claim id. */
  let comments = $state<Record<number, string[]>>({});
  /** Each claim's lines (`<label> <qty> x <unit>`), in the order added, by claim id. */
  let claimLines = $state<Record<number, string[]>>({});
  /** Each claim's shares (holder and share percent), in the order added, by claim id. */
  let claimShares = $state<Record<number, ClaimShare[]>>({});
  /** The sheet's settle batches: the last batch's number (null: none) and each batch-settled claim's, by id. */
  let settleBatches = $state<{ last: number | null; claims: Record<number, number> }>({ last: null, claims: {} });

  function noteTags(tagged: { tags?: string[] }): void {
    const fresh = (tagged.tags ?? []).filter((t) => !usedTags.includes(t));
    if (fresh.length > 0) usedTags = [...usedTags, ...fresh];
  }

  /** Every tag ever used on the sheet, sorted: those loaded or saved, and those its people and claims carry. */
  const sheetTags = $derived(
    [...new Set([...usedTags, ...people.flatMap((p) => [...(p.tags ?? []), ...p.claims.flatMap((c) => c.tags ?? [])])])].sort(),
  );

  /**
   * A tag's due-total in cents: the due of the claims that count which carry it, or whose person
   * carries it, each once (not capped nor trimmed).
   */
  function tagDueTotal(tag: string): number {
    return people.reduce((sum, p) => sum + p.claims
      .filter((c) => ((c.tags ?? []).includes(tag) || (p.tags ?? []).includes(tag)) && countsLive(p, c))
      .reduce((s, c) => s + (claimDue(p, c) ?? 0), 0), 0);
  }

  /** Every calendar month (YYYY-MM) any claim on the sheet is dated in, earliest first. */
  const sheetMonths = $derived(
    [...new Set(people.flatMap((p) => p.claims.map((c) => c.date.slice(0, 7))))].sort(),
  );

  /** A month's due-total in cents: the due of the claims that count dated in it (not capped nor trimmed). */
  function monthDueTotal(month: string): number {
    return people.reduce((sum, p) => sum + p.claims
      .filter((c) => c.date.slice(0, 7) === month && countsLive(p, c))
      .reduce((s, c) => s + (claimDue(p, c) ?? 0), 0), 0);
  }

  /** The sheet's due-total: everyone's due-total (n/a is no figure), trimmed. */
  const dueTotalAll = $derived(
    trimmedTotal(people.map(dueTotal).filter((d): d is number => d !== null)),
  );

  /** A person's overdue claims that count: OPEN, counting live, and due by before today. */
  function overdueClaims(person: Person): Claim[] {
    return person.claims.filter((c) => countsLive(person, c) && overdue(c, figureDay(), graceOf(person, c)));
  }

  /**
   * A person's score: the settled figures (in cents) of their SETTLED claims that correct nothing,
   * divided by 100 as money, so cents / 10000,
   * minus 5 for each overdue claim that counts, rounded half to even to a whole number. Worked in
   * whole numbers so no float error creeps in.
   */
  function score(person: Person): number {
    const settled = partTotal(person, (c) => c.status === 'SETTLED' && c.corrects === null);
    let q = Math.trunc(settled / 10000);
    const r = settled - q * 10000;
    const twice = Math.abs(r) * 2;
    if (twice > 10000 || (twice === 10000 && q % 2 !== 0)) q += Math.sign(r);
    return q - 5 * overdueClaims(person).length;
  }

  /** A person's score band while both score thresholds are set: HIGH at or above the high one,
   *  MID at or above the mid one, else LOW; '' while either is blank. */
  function band(person: Person): string {
    const mid = sheetSettings?.scoreMid ?? '';
    const high = sheetSettings?.scoreHigh ?? '';
    if (mid === '' || high === '') return '';
    const s = score(person);
    if (s >= Number(high)) return 'HIGH';
    if (s >= Number(mid)) return 'MID';
    return 'LOW';
  }

  /** The due in cents of a person's overdue claims that count (a claim with no figure adds nothing). */
  function overdueTotal(person: Person): number {
    return overdueClaims(person).reduce(
      (sum, c) => sum + (claimDue(person, c) ?? 0),
      0,
    );
  }

  /** A claim's age in whole days on the sheet's today, from its date (a claim dated after today is 0). */
  function ageDays(claim: Claim, today: string): number {
    return Math.max(0, Math.round((Date.parse(`${today}T00:00:00Z`) - Date.parse(`${claim.date}T00:00:00Z`)) / 86_400_000));
  }

  /**
   * The due in cents of a person's OPEN and PENDING claims that count, whose age on the sheet's today
   * is from `min` to `max` days (max null: no upper bound). A claim with no figure adds nothing.
   */
  function agedTotal(person: Person, min: number, max: number | null): number {
    const today = figureDay();
    if (!today) return 0;
    return person.claims
      .filter((c) => isOpen(c) && countsLive(person, c))
      .filter((c) => {
        const age = ageDays(c, today);
        return age >= min && (max === null || age <= max);
      })
      .reduce((sum, c) => sum + (claimDue(person, c) ?? 0), 0);
  }

  /** The sheet's age buckets: everyone's age buckets added up (not trimmed). */
  const agedAll = $derived({
    a0: people.reduce((sum, p) => sum + agedTotal(p, 0, 30), 0),
    a31: people.reduce((sum, p) => sum + agedTotal(p, 31, 60), 0),
    a61: people.reduce((sum, p) => sum + agedTotal(p, 61, null), 0),
  });

  const overdueCountAll = $derived(people.reduce((sum, p) => sum + overdueClaims(p).length, 0));
  /** The sheet's overdue-total: everyone's overdue-total, trimmed. */
  const overdueTotalAll = $derived(trimmedTotal(people.map(overdueTotal)));

  /** A name as names are compared: trimmed and case-folded. */
  function nameKey(text: string): string {
    return text.trim().toLowerCase();
  }

  /** The person on the sheet whose name or an alias is the signed-in user's name, as names are compared. */
  const me = $derived.by(() => {
    const user = session.user;
    if (!user) return null;
    const key = nameKey(user);
    return people.find((p) => nameKey(p.name) === key || p.aliases.some((a) => nameKey(a) === key)) ?? null;
  });
  /** The signed-in user's own figures, or blanks when no person on the sheet has the user's name. */
  const myFigures = $derived(
    me ? { dueTotal: showDue(dueTotal(me)), overdueTotal: formatCents(overdueTotal(me)) } : { dueTotal: '', overdueTotal: '' },
  );

  /** Each crew's lead id and due-total in cents, as the crews panel reports them. */
  let crewDues = $state<{ leadId: number; due: number }[]>([]);
  /** The due-totals of the crews the signed-in user's person leads, added up; '' when they lead none. */
  const myCrewDue = $derived.by(() => {
    if (!me) return '';
    const led = crewDues.filter((c) => c.leadId === me.id);
    return led.length === 0 ? '' : formatCents(led.reduce((sum, c) => sum + c.due, 0));
  });

  /** The due-totals of the people the signed-in user watches, added up (0.00 when watching no one). */
  const watchedDue = $derived(
    formatCents(people.filter((p) => watchedIds.includes(p.id)).reduce((sum, p) => sum + (dueTotal(p) ?? 0), 0)),
  );

  /**
   * Whether a person's claim counts in a period's live figure: by the status it had at the end of the
   * period's last day (a claim added after then does not count), with the live rules for deferred and
   * held claims applied to that status.
   */
  function countsAtEnd(person: Person, claim: Claim, period: Period): boolean {
    const status = statusAsOf(claim, period.to);
    if (status === null) return false;
    const asOf: Claim = { ...claim, status };
    return countsLive(person, asOf) && !deferred(claim, figureDay());
  }

  /**
   * A person's live due-total for a period in cents: the due shown now of their claims due by a day in it
   * that counted at the end of its last day.
   */
  function personPeriodLive(p: Person, period: Period): number {
    let sum = 0;
    for (const c of p.claims) {
      if (c.dueBy < period.from || c.dueBy > period.to || !countsAtEnd(p, c, period)) continue;
      sum += claimDue(p, c) ?? 0;
    }
    return sum;
  }

  /** A person's due-total for a period as shown: fixed while the period is closed, live while open. */
  function personPeriodDue(p: Person, period: Period): number {
    return personPeriodShownCents(period, p.id, () => personPeriodLive(p, period));
  }

  /** A person's carried figure for a period as shown: fixed while the period is closed, live while open. */
  function personPeriodCarried(p: Person, period: Period): number {
    return personCarriedShownCents(period, p.id, () => personPeriodCarriedLive(p, period));
  }

  /**
   * A person's live carried figure for a period in cents: the due shown now of their claims that count
   * which belong to a period ending before this one starts and were still OPEN or PENDING at the end of
   * this period's last day, by the status log; plus their opening balances for the period.
   */
  function personPeriodCarriedLive(p: Person, period: Period): number {
    const opening = period.openings?.[String(p.id)];
    let sum = opening === undefined ? 0 : cents(opening);
    for (const c of p.claims) {
      const from = periodOf(periods, c.dueBy);
      if (from === null || from.to >= period.from) continue;
      const status = statusAsOf(c, period.to);
      if (status !== 'OPEN' && status !== 'PENDING') continue;
      if (!countsAtEnd(p, c, period)) continue;
      sum += claimDue(p, c) ?? 0;
    }
    return sum;
  }

  /** How many claims belong to a period (due by a day in it), VOID and DELETED claims left out. */
  function periodClaimsCount(period: Period): number {
    let count = 0;
    for (const p of people) {
      for (const c of p.claims) {
        if (c.status === 'VOID' || c.status === 'DELETED') continue;
        if (c.dueBy >= period.from && c.dueBy <= period.to) count++;
      }
    }
    return count;
  }

  /** A period's due-total in cents: the sum of everyone's figures for it. */
  function periodDueTotal(period: Period): number {
    return people.reduce((sum, p) => sum + personPeriodDue(p, period), 0);
  }

  /** Per grade: the people on it today (retired people left out), how many are active, and their due-totals added up, skipping n/a. */
  const gradeSummary = $derived(
    gradeCodes.map((grade) => {
      const on = people.filter((p) => p.retiredFrom === null && gradeOn(p, figureDay()) === grade);
      return { grade, count: on.length, active: on.filter(active).length, dueTotal: on.reduce((sum, p) => sum + (dueTotal(p) ?? 0), 0) };
    }),
  );

  /** Per period: its due-total as its row shows it. */
  const periodSummary = $derived.by(() => {
    const totals = periods.map((period) => ({ period, dueTotal: periodDueTotal(period) }));
    // Each period's change is from the one before it by start date; the earliest has none.
    const byStart = [...totals].sort(
      (a, b) => a.period.from.localeCompare(b.period.from) || a.period.id - b.period.id,
    );
    const change = new Map<number, number | null>();
    byStart.forEach((t, i) => change.set(t.period.id, i === 0 ? null : t.dueTotal - byStart[i - 1].dueTotal));
    return totals.map((t) => ({
      name: t.period.name,
      dueTotal: t.dueTotal,
      change: change.get(t.period.id) ?? null,
    }));
  });

  /**
   * A person's classic due-total for a period in cents: the due shown now of their claims due by a day
   * in it that count live by their status now; fixed while the period is closed.
   */
  function personPeriodClassic(p: Person, period: Period): number {
    return personPeriodShownCents(period, p.id, () => p.claims
      .filter((c) => c.dueBy >= period.from && c.dueBy <= period.to && countsLive(p, c))
      .reduce((sum, c) => sum + (claimDue(p, c) ?? 0), 0));
  }

  /** Per period: its classic due-total, the sum of everyone's classic figures for it. */
  const classicPeriods = $derived(
    periods.map((period) => ({
      name: period.name,
      dueTotal: people.reduce((sum, p) => sum + personPeriodClassic(p, period), 0),
    })),
  );

  /** The sheet's classic due-total: everyone's due-total (n/a is no figure) added up, not trimmed. */
  const classicDueTotal = $derived(people.reduce((sum, p) => sum + (dueTotal(p) ?? 0), 0));

  /** Per status: how many of the sheet's claims have it. */
  const statusSummary = $derived(
    STATUSES.map((status) => ({
      status,
      count: people.reduce((sum, p) => sum + p.claims.filter((c) => c.status === status).length, 0),
    })),
  );

  /** How many REVIEW claims on the sheet are assigned to the signed-in user. */
  const myReviewsCount = $derived(
    people.reduce(
      (sum, p) => sum + p.claims.filter((c) => c.status === 'REVIEW' && c.reviewAssigned === session.user).length,
      0,
    ),
  );

  /** How many of the sheet's claims are pending-late. */
  const pendingLateCount = $derived(
    people.reduce((sum, p) => sum + p.claims.filter((c) => pendingLate(c, figureDay(), pendingSla)).length, 0),
  );
  /** How many of the sheet's claims are review-late. */
  const reviewLateCount = $derived(
    people.reduce((sum, p) => sum + p.claims.filter((c) => reviewLate(c, figureDay(), reviewSla)).length, 0),
  );

  /** The sheet's void reasons, in the order they were added. */
  let voidReasons = $state<string[]>([]);

  /** The sheet's claim templates, in the order they were first saved. */
  let templates = $state<ClaimTemplate[]>([]);

  /** Per void reason on the list: how many VOID claims were voided with it. */
  const voidSummary = $derived(
    voidReasons.map((reason) => ({
      reason,
      count: people.reduce((sum, p) => sum + p.claims.filter((c) => c.status === 'VOID' && c.voidReason === reason).length, 0),
    })),
  );

  /** Put a saved claim in its person's list: replaced in place, or a new one first (newest first). */
  function claimSaved(claim: Claim): void {
    noteTags(claim);
    // a claim saved on the row is the next action on it: the row's old error goes
    delete rowErrors[claim.personId];
    const person = people.find((p) => p.id === claim.personId);
    if (!person) return;
    const at = person.claims.findIndex((c) => c.id === claim.id);
    if (at >= 0) person.claims[at] = claim;
    else person.claims.unshift(claim);
  }

  /** A claim moved to another person: taken off its old person's list and put first on the new one's. */
  function claimReassigned(claim: Claim): void {
    for (const p of people) {
      const at = p.claims.findIndex((c) => c.id === claim.id);
      if (at >= 0) p.claims.splice(at, 1);
    }
    people.find((p) => p.id === claim.personId)?.claims.unshift(claim);
  }

  /** The error shown on a person's row after a refused statement, by person id. */
  let rowErrors = $state<Record<number, string>>({});
  let stating = $state<number | null>(null);
  /** The date typed beside each row's statement button, by person id (blank: the statement now). */
  let statementAsOfs = $state<Record<number, string>>({});

  /** Take the person's statement; the stored person (with their claims rebound) replaces the row. */
  async function takeStatement(person: Person): Promise<void> {
    if (stating === person.id) return;
    delete rowErrors[person.id];
    delete patronErrors[person.id];
    stating = person.id;
    const asOf = (statementAsOfs[person.id] ?? '').trim();
    // the date is used once: the next statement is taken now unless a date is typed again
    delete statementAsOfs[person.id];
    try {
      const saved = await postJson<Person>(`${base}/${person.id}/statement`, asOf ? { asOf } : {});
      people = people.map((p) => (p.id === saved.id ? saved : p));
    } catch (e) {
      rowErrors[person.id] = e instanceof HttpError && e.message ? e.message : 'The statement could not be taken.';
    } finally {
      stating = null;
    }
  }

  let unstating = $state<number | null>(null);

  /** Cancel the person's last statement; the stored person (with their claims live again) replaces the row. */
  async function cancelStatement(person: Person): Promise<void> {
    if (unstating === person.id) return;
    delete rowErrors[person.id];
    delete patronErrors[person.id];
    unstating = person.id;
    try {
      const saved = await postJson<Person>(`${base}/${person.id}/statement/cancel`, {});
      people = people.map((p) => (p.id === saved.id ? saved : p));
    } catch (e) {
      rowErrors[person.id] = e instanceof HttpError && e.message ? e.message : 'The statement could not be cancelled.';
    } finally {
      unstating = null;
    }
  }

  /** The grade chosen in each row's inline select, by person id (unset: the grade the row shows). */
  let inlineGrades = $state<Record<number, string>>({});
  let inlineGrading = $state<number | null>(null);

  /** Save the grade chosen on the person's row from the sheet's today; the stored person replaces the row. */
  async function saveInlineGrade(person: Person): Promise<void> {
    if (inlineGrading === person.id) return;
    delete rowErrors[person.id];
    delete patronErrors[person.id];
    inlineGrading = person.id;
    const grade = inlineGrades[person.id] ?? gradeOn(person, figureDay()) ?? 'A';
    try {
      const saved = await postJson<Person>(`${base}/${person.id}/grade`, { grade });
      people = people.map((p) => (p.id === saved.id ? saved : p));
      delete inlineGrades[person.id];
    } catch (e) {
      rowErrors[person.id] = e instanceof HttpError && e.message ? e.message : 'The grade could not be saved.';
    } finally {
      inlineGrading = null;
    }
  }

  /** The retire date typed on each row, by person id (blank: the sheet's today). */
  let retireDates = $state<Record<number, string>>({});
  let retiring = $state<number | null>(null);

  /** Retire the person from the typed date; the stored person replaces the row. */
  async function retire(person: Person): Promise<void> {
    if (retiring === person.id) return;
    delete rowErrors[person.id];
    delete patronErrors[person.id];
    retiring = person.id;
    try {
      const saved = await postJson<Person>(`${base}/${person.id}/retire`, {
        date: (retireDates[person.id] ?? '').trim(),
      });
      people = people.map((p) => (p.id === saved.id ? saved : p));
      delete retireDates[person.id];
    } catch (err) {
      rowErrors[person.id] =
        err instanceof HttpError && err.status === 400
          ? 'Type the retirement date as YYYY-MM-DD.'
          : 'The person could not be retired.';
    } finally {
      retiring = null;
    }
  }

  let unretiring = $state<number | null>(null);

  /** Unretire the person on the sheet's today; the stored person replaces the row. */
  async function unretire(person: Person): Promise<void> {
    if (unretiring === person.id) return;
    delete rowErrors[person.id];
    delete patronErrors[person.id];
    unretiring = person.id;
    try {
      const saved = await postJson<Person>(`${base}/${person.id}/unretire`, {});
      people = people.map((p) => (p.id === saved.id ? saved : p));
    } catch (err) {
      rowErrors[person.id] = err instanceof HttpError && err.status === 422
        ? 'Only a retired person can be unretired.'
        : 'The person could not be unretired.';
    } finally {
      unretiring = null;
    }
  }

  let moving = $state<number | null>(null);

  /** Swap the person with the one above or below; the list comes back in its new order. */
  async function movePerson(person: Person, direction: 'up' | 'down'): Promise<void> {
    if (moving === person.id) return;
    delete rowErrors[person.id];
    delete patronErrors[person.id];
    moving = person.id;
    try {
      people = await postJson<Person[]>(`${base}/${person.id}/move`, { direction });
    } catch {
      rowErrors[person.id] = direction === 'up'
        ? 'The person at the top cannot move up.'
        : 'The person at the bottom cannot move down.';
    } finally {
      moving = null;
    }
  }

  /** The ids of the people the signed-in user watches. */
  let watchedIds = $state<number[]>([]);
  let watching = $state<number | null>(null);

  /** Start or stop watching the person as the signed-in user. */
  async function toggleWatch(person: Person): Promise<void> {
    if (watching === person.id) return;
    delete rowErrors[person.id];
    delete patronErrors[person.id];
    watching = person.id;
    try {
      watchedIds = await postJson<number[]>(`${base}/${person.id}/watch`, { watched: !watchedIds.includes(person.id) });
    } catch (e) {
      rowErrors[person.id] = e instanceof HttpError && e.message ? e.message : 'The person could not be watched.';
    } finally {
      watching = null;
    }
  }

  /** The sheet's approvers by person id: the user who may approve or reject the person's pending claims. */
  let approvers = $state<Record<number, string>>({});
  let approving = $state<number | null>(null);
  /** The approver form's user name, per person id. */
  let approverInputs = $state<Record<number, string>>({});

  /** Set (or, blank, clear) the person's approver. */
  async function setApprover(person: Person): Promise<void> {
    if (approving === person.id) return;
    delete rowErrors[person.id];
    delete patronErrors[person.id];
    approving = person.id;
    try {
      approvers = await postJson<typeof approvers>(`${base}/${person.id}/approver`, {
        user: approverInputs[person.id] ?? '',
      });
    } catch (e) {
      rowErrors[person.id] = e instanceof HttpError && e.message ? e.message : 'The approver could not be set.';
    } finally {
      approving = null;
    }
  }

  /** The sheet's flags by person id: a flag is in force while the sheet's today is on or before its until date. */
  let flags = $state<Record<number, { reason: string; until: string }>>({});
  let flagging = $state<number | null>(null);
  /** The flag form's reason and until date, per person id. */
  let flagReasons = $state<Record<number, string>>({});
  let flagUntils = $state<Record<number, string>>({});

  /** The reason of the person's flag while it is in force on the sheet's today, else ''. */
  function flagShown(personId: number): string {
    const f = flags[personId];
    return f && figureDay() != null && figureDay() <= f.until ? f.reason : '';
  }

  /** Flag the person with a reason until a date (a steward only). */
  async function flagPerson(person: Person): Promise<void> {
    if (flagging === person.id) return;
    delete rowErrors[person.id];
    delete patronErrors[person.id];
    flagging = person.id;
    try {
      flags = await postJson<typeof flags>(`${base}/${person.id}/flag`, {
        reason: flagReasons[person.id] ?? '',
        until: flagUntils[person.id] ?? '',
      });
    } catch (e) {
      rowErrors[person.id] = e instanceof HttpError && e.message ? e.message : 'The person could not be flagged.';
    } finally {
      flagging = null;
    }
  }

  let holding = $state<number | null>(null);

  /** The hold form's dates, per person id (blank from: the sheet's today; blank to: open ended). */
  let holdFroms = $state<Record<number, string>>({});
  let holdTos = $state<Record<number, string>>({});

  /** Add a hold for the person over the typed dates; the stored person replaces the row. */
  async function addHold(person: Person): Promise<void> {
    if (holding === person.id) return;
    delete rowErrors[person.id];
    delete patronErrors[person.id];
    holding = person.id;
    try {
      const saved = await postJson<Person>(`${base}/${person.id}/hold`,
        { from: holdFroms[person.id] ?? '', to: holdTos[person.id] ?? '' });
      people = people.map((p) => (p.id === saved.id ? saved : p));
      delete holdFroms[person.id];
      delete holdTos[person.id];
    } catch (e) {
      rowErrors[person.id] = e instanceof HttpError && e.message ? e.message : 'The person could not be held.';
    } finally {
      holding = null;
    }
  }

  /** The person picked to merge each row into, by person id. */
  let mergeInto = $state<Record<number, string>>({});
  let merging = $state<number | null>(null);
  /** Goes up after a merge, so the pools are read again. */
  let poolsReload = $state(0);
  /** Goes up when a crew changes, so the pools (each crew is one) are read again. */
  let crewsChanged = $state(0);
  /** Each person's cut total in cents, by id, as the pools work it out. */
  let personCuts = $state<Record<number, number>>({});
  /** The sheet's cut total: everyone's cut total (none: 0.00), trimmed. */
  const cutTotalAll = $derived(trimmedTotal(people.map((p) => personCuts[p.id] ?? 0)));

  /** Merge the person into the picked one; the sheet's people are read again. */
  async function mergePerson(person: Person): Promise<void> {
    if (merging === person.id) return;
    delete rowErrors[person.id];
    delete patronErrors[person.id];
    const pick = mergeInto[person.id] ?? '';
    if (pick === '') {
      rowErrors[person.id] = 'Choose the person to merge into.';
      return;
    }
    merging = person.id;
    try {
      await postJson(`${base}/${person.id}/merge`, { intoId: Number(pick) });
      delete mergeInto[person.id];
      people = await getJson<Person[]>(base);
      poolsReload++;
    } catch (e) {
      rowErrors[person.id] = e instanceof HttpError && e.message ? e.message : 'The person could not be merged.';
    } finally {
      merging = null;
    }
  }

  /** Undo the last merge into the person; the sheet's people are read again. */
  async function undoMerge(person: Person): Promise<void> {
    if (merging === person.id) return;
    delete rowErrors[person.id];
    delete patronErrors[person.id];
    merging = person.id;
    try {
      await postJson(`${base}/${person.id}/merge-undo`, {});
      people = await getJson<Person[]>(base);
      poolsReload++;
    } catch (e) {
      rowErrors[person.id] = e instanceof HttpError && e.message ? e.message : 'The merge could not be undone.';
    } finally {
      merging = null;
    }
  }

  /** The sheet id typed on each row to transfer the person to, by person id. */
  let transferTo = $state<Record<number, string>>({});
  let transferring = $state<number | null>(null);

  /** Transfer the person to the typed sheet; the sheet's people are read again. */
  async function transferPerson(person: Person): Promise<void> {
    if (transferring === person.id) return;
    delete rowErrors[person.id];
    delete patronErrors[person.id];
    const to = (transferTo[person.id] ?? '').trim();
    if (to === '') {
      rowErrors[person.id] = 'Enter the id of the sheet to transfer to.';
      return;
    }
    transferring = person.id;
    try {
      await postJson(`${base}/${person.id}/transfer`, { to });
      delete transferTo[person.id];
      people = await getJson<Person[]>(base);
      poolsReload++;
    } catch (e) {
      rowErrors[person.id] = e instanceof HttpError && e.message ? e.message : 'The person could not be transferred.';
    } finally {
      transferring = null;
    }
  }

  /** Undo the transfer that brought the person here; the sheet's people are read again. */
  async function undoTransfer(person: Person): Promise<void> {
    if (transferring === person.id) return;
    delete rowErrors[person.id];
    delete patronErrors[person.id];
    transferring = person.id;
    try {
      await postJson(`${base}/${person.id}/transfer-undo`, {});
      people = await getJson<Person[]>(base);
      poolsReload++;
    } catch (e) {
      rowErrors[person.id] = e instanceof HttpError && e.message ? e.message : 'The transfer could not be undone.';
    } finally {
      transferring = null;
    }
  }

  /** The alias typed on each row, by person id. */
  let aliasInputs = $state<Record<number, string>>({});
  let addingAlias = $state<number | null>(null);

  /** Give the person the typed alias; the stored person replaces the row. */
  async function addAlias(person: Person): Promise<void> {
    if (addingAlias === person.id) return;
    delete rowErrors[person.id];
    delete patronErrors[person.id];
    const alias = (aliasInputs[person.id] ?? '').trim();
    if (alias === '') {
      rowErrors[person.id] = 'An alias is required.';
      return;
    }
    addingAlias = person.id;
    try {
      const saved = await postJson<Person>(`${base}/${person.id}/aliases`, { alias });
      people = people.map((p) => (p.id === saved.id ? saved : p));
      delete aliasInputs[person.id];
    } catch (e) {
      rowErrors[person.id] =
        e instanceof HttpError && e.status === 409
          ? 'That name or alias is already in use on this sheet.'
          : e instanceof HttpError && e.message ? e.message : 'The alias could not be added.';
    } finally {
      addingAlias = null;
    }
  }

  /** A person's aliases, sorted as names are compared, comma and space separated. */
  function aliasList(person: Person): string {
    return [...person.aliases]
      .sort((a, b) => {
        const x = a.toLowerCase();
        const y = b.toLowerCase();
        return x < y ? -1 : x > y ? 1 : 0;
      })
      .join(', ');
  }

  /**
   * A person's patrons with their shares in hundredths of a percent, in the order they were named:
   * 100.00 split equally, each share rounded half to even to two decimals, the remainder (100.00
   * minus the shares added up) going to the first-named patron.
   */
  function patronShares(person: Person): { patron: Person; share: number }[] {
    const patrons = person.patrons
      .map((id) => people.find((p) => p.id === id))
      .filter((p): p is Person => p !== undefined);
    const n = patrons.length;
    if (n === 0) return [];
    const whole = Math.floor(10000 / n);
    const rest = 10000 % n;
    const each = 2 * rest > n || (2 * rest === n && whole % 2 === 1) ? whole + 1 : whole;
    const first = 10000 - each * (n - 1);
    return patrons.map((patron, i) => ({ patron, share: i === 0 ? first : each }));
  }

  /** A person's patrons as "<name> <share>", sorted by name, comma and space separated. */
  function patronNames(person: Person): string {
    return patronShares(person)
      .sort((a, b) => (a.patron.name < b.patron.name ? -1 : a.patron.name > b.patron.name ? 1 : 0))
      .map(({ patron, share }) => `${shownName(patron)} ${formatCents(share)}`)
      .join(', ');
  }

  /**
   * A person's backing in cents: the sum over their patrons of the patron's figure (their settled
   * figures over their SETTLED claims dated within the 90 days up to and including the sheet's
   * today, each at its frozen figure) times the patron's share divided by 100, rounded half to
   * even; 0 with none.
   */
  function backing(person: Person): number {
    const today = figureDay();
    if (!today) return 0;
    const since = addDays(today, -89);
    return patronShares(person).reduce((sum, { patron, share }) => {
      const figure = patron.claims.reduce(
        (s, c) => s + (c.status === 'SETTLED' && c.settledDue !== null && c.date >= since && c.date <= today
          ? cents(c.settledDue) : 0),
        0,
      );
      return sum + dueCents(figure, formatCents(share), 'half-even');
    }, 0);
  }

  /** The patron picked on each row, by person id; and the error after a refused add, by person id. */
  let patronPicks = $state<Record<number, string>>({});
  let patronErrors = $state<Record<number, string>>({});
  let addingPatron = $state<number | null>(null);

  /** Name the picked person as the person's patron; the stored person replaces the row. */
  async function addPatron(person: Person): Promise<void> {
    if (addingPatron === person.id) return;
    delete patronErrors[person.id];
    delete rowErrors[person.id];
    const pick = patronPicks[person.id] ?? '';
    if (pick === '') {
      patronErrors[person.id] = 'Choose a patron.';
      return;
    }
    const patronId = Number(pick);
    if (patronId === person.id) {
      patronErrors[person.id] = 'A person cannot be their own patron.';
      return;
    }
    if (person.patrons.includes(patronId)) {
      patronErrors[person.id] = 'That person is already a patron.';
      return;
    }
    addingPatron = person.id;
    try {
      const saved = await postJson<Person>(`${base}/${person.id}/patrons`, { patronId });
      people = people.map((p) => (p.id === saved.id ? saved : p));
      delete patronPicks[person.id];
    } catch (err) {
      patronErrors[person.id] =
        err instanceof HttpError && err.status === 409
          ? 'That person is already a patron.'
          : err instanceof HttpError && err.status === 422
            ? 'A person cannot be their own patron.'
            : 'The patron could not be added.';
    } finally {
      addingPatron = null;
    }
  }

  /** Download every person (retired included), in list order, as a CSV file. */
  async function exportPeople(): Promise<void> {
    await until(() => figuresReady);
    const lines = ['name,grade,retired-from,due-total'];
    for (const p of people) {
      lines.push([p.name, gradeOn(p, figureDay()) ?? '', p.retiredFrom ?? '', showDue(dueTotal(p))].map(csvValue).join(','));
    }
    downloadCsv(lines, `people-${sheet}.csv`);
  }

  /**
   * Download every claim as a CSV file: people in list order (retired included, shown or not), each
   * person's claims oldest first, with their figures as the screen shows them.
   */
  async function exportClaims(): Promise<void> {
    await until(() => figuresReady);
    const lines = ['person,number,date,amount,due,status,period'];
    for (const p of people) {
      for (const c of [...p.claims].reverse()) {
        lines.push([p.name, c.number ?? '', c.date, c.amount, showDue(claimDue(p, c)), c.status,
          periodOf(periods, c.dueBy)?.name ?? ''].map(csvValue).join(','));
      }
    }
    downloadCsv(lines, `claims-${sheet}.csv`);
  }

  /**
   * Download the policy versions as a CSV file, oldest first: each with its from-date (start when it
   * holds from always), the setting it changed and its value, how many of the sheet's claims it is the
   * policy version of, and the due of those of them that count, added up.
   */
  async function exportPolicy(): Promise<void> {
    await until(() => figuresReady);
    const versions = sheetSettings?.policyVersions ?? [];
    const claims = versions.map(() => 0);
    const dues = versions.map(() => 0);
    for (const p of people) {
      for (const c of p.claims) {
        const on = policyOn(c.date);
        if (on === 0) continue;
        claims[on - 1]++;
        if (countsLive(p, c)) dues[on - 1] += claimDue(p, c) ?? 0;
      }
    }
    const lines = ['version,from,key,value,claims,due-total'];
    versions.forEach((v, i) => {
      lines.push([String(v.version), v.from ?? 'start', v.key, v.value ?? '', String(claims[i]), formatCents(dues[i])]
        .map(csvValue).join(','));
    });
    downloadCsv(lines, `policy-${sheet}.csv`);
  }

  /**
   * Download the period figures as a CSV file: one line per person (list order, retired included)
   * and period (in the order added), with each figure and carried figure as the person's row shows it.
   */
  async function exportPeriods(): Promise<void> {
    await until(() => figuresReady);
    const lines = ['person,period,figure,carried'];
    const added = [...periods].sort((a, b) => a.id - b.id);
    for (const p of people) {
      for (const period of added) {
        lines.push([p.name, period.name, formatCents(personPeriodDue(p, period)),
          formatCents(personPeriodCarried(p, period))].map(csvValue).join(','));
      }
    }
    downloadCsv(lines, `periods-${sheet}.csv`);
  }

  /**
   * Download the person's statement as a CSV file: each claim of theirs bound by their last statement,
   * oldest first, with the bound figure as the claim shows it.
   */
  async function exportStatement(person: Person): Promise<void> {
    delete rowErrors[person.id];
    await until(() => figuresReady);
    const lines = ['number,date,amount,figure,status'];
    for (const c of [...person.claims].reverse()) {
      if (!c.stated) continue;
      lines.push([c.number ?? '', c.date, c.amount, showDue(claimDue(person, c)), c.status].map(csvValue).join(','));
    }
    downloadCsv(lines, `statement-${sheet}-${person.id}.csv`);
  }

  /**
   * Download the person's row as a CSV file: a cell,value header, then one line per cell, each
   * with the value as the row shows it (computed the same way, whether or not its column is shown).
   */
  async function exportPerson(person: Person): Promise<void> {
    delete rowErrors[person.id];
    await until(() => figuresReady);
    const cells: [string, string][] = [
      ['person-name', shownName(person)],
      ['person-grade', gradeOn(person, figureDay()) ?? ''],
      ['person-claimed', figure(formatCents(claimed(person)))],
      ['person-due-total', figure(showDue(dueTotal(person)))],
      ['person-statement-count', String(person.statementCount)],
      ['person-overdue-total', figure(formatCents(overdueTotal(person)))],
      ['person-hold', person.held ? 'yes' : 'no'],
      ['person-retired', person.retiredFrom !== null ? 'yes' : 'no'],
      ['person-aliases', aliasList(person)],
      ['person-score', String(score(person))],
    ];
    downloadCsv(['cell,value', ...cells.map((c) => c.map(csvValue).join(','))], `person-${sheet}-${person.id}.csv`);
  }

  /** The people selected for a bulk action, by id. */
  let selectedPeople = $state<Record<number, true>>({});
  let bulkGradeValue = $state('A');
  /** The from-date of a bulk grade (blank: the sheet's today). */
  let bulkGradeFrom = $state('');
  let bulkGrading = $state(false);
  /** How many the last bulk grade changed; null while one runs or before any. */
  let bulkGraded = $state<number | null>(null);
  let bulkGradeError = $state('');

  function selectPerson(id: number, selected: boolean): void {
    bulkGradeError = '';
    bulkRetireError = '';
    bulkHoldError = '';
    delete rowErrors[id];
    if (selected) selectedPeople[id] = true;
    else delete selectedPeople[id];
  }

  /** Give every selected person the grade from the from-date, in list order, as the person form would. */
  async function bulkGrade(): Promise<void> {
    if (bulkGrading) return;
    bulkGraded = null;
    bulkGradeError = '';
    bulkGrading = true;
    try {
      const personIds = shownPeople.map((p) => p.id).filter((id) => selectedPeople[id]);
      const result = await postJson<{ changed: number }>(`/api/sheets/${encodeURIComponent(sheet)}/bulk-grade`,
        { personIds, grade: bulkGradeValue, from: bulkGradeFrom.trim() });
      people = await getJson<Person[]>(base);
      selectedPeople = {};
      bulkGraded = result.changed;
    } catch (err) {
      bulkGradeError = err instanceof HttpError && err.status === 400
        ? 'Choose a grade, and a from-date as YYYY-MM-DD.'
        : 'The grades could not be changed.';
    } finally {
      bulkGrading = false;
    }
  }

  /** The date of a bulk retire (blank: the sheet's today). */
  let bulkRetireDate = $state('');
  let bulkRetiring = $state(false);
  /** How many the last bulk retire retired; null while one runs or before any. */
  let bulkRetired = $state<number | null>(null);
  let bulkRetireError = $state('');

  /** Retire every selected person from the date, in list order, as the row's retire would. */
  async function bulkRetire(): Promise<void> {
    if (bulkRetiring) return;
    bulkRetired = null;
    bulkRetireError = '';
    bulkRetiring = true;
    try {
      const personIds = shownPeople.map((p) => p.id).filter((id) => selectedPeople[id]);
      const result = await postJson<{ retired: number }>(`/api/sheets/${encodeURIComponent(sheet)}/bulk-retire`,
        { personIds, date: bulkRetireDate.trim() });
      people = await getJson<Person[]>(base);
      selectedPeople = {};
      bulkRetired = result.retired;
    } catch (err) {
      bulkRetireError = err instanceof HttpError && err.status === 400
        ? 'Type the retirement date as YYYY-MM-DD.'
        : 'The people could not be retired.';
    } finally {
      bulkRetiring = false;
    }
  }

  /** The from-date (blank: the sheet's today) and to-date (blank: open ended) of a bulk hold. */
  let bulkHoldFrom = $state('');
  let bulkHoldTo = $state('');
  let bulkHolding = $state(false);
  /** How many the last bulk hold held; null while one runs or before any. */
  let bulkHeld = $state<number | null>(null);
  let bulkHoldError = $state('');

  /** Hold every selected person from the from-date to the to-date, in list order, as the row's hold would. */
  async function bulkHold(): Promise<void> {
    if (bulkHolding) return;
    bulkHeld = null;
    bulkHoldError = '';
    bulkHolding = true;
    try {
      const personIds = shownPeople.map((p) => p.id).filter((id) => selectedPeople[id]);
      const result = await postJson<{ held: number }>(`/api/sheets/${encodeURIComponent(sheet)}/bulk-hold`,
        { personIds, from: bulkHoldFrom.trim(), to: bulkHoldTo.trim() });
      people = await getJson<Person[]>(base);
      selectedPeople = {};
      bulkHeld = result.held;
    } catch (err) {
      bulkHoldError = err instanceof HttpError && err.status === 400
        ? 'Type the hold dates as YYYY-MM-DD.'
        : err instanceof HttpError && err.status === 422
          ? "A hold's to-date cannot be before its from-date."
          : 'The people could not be held.';
    } finally {
      bulkHolding = false;
    }
  }

  /** The claims selected for a bulk action, by id. */
  let selectedClaims = $state<Record<number, true>>({});
  let bulkOpening = $state(false);
  /** The last bulk open's counts; null while one runs or before any. */
  let bulkResult = $state<{ opened: number; refused: number } | null>(null);
  let bulkError = $state('');

  function selectClaim(id: number, selected: boolean): void {
    if (selected) selectedClaims[id] = true;
    else delete selectedClaims[id];
  }

  /** Open every selected claim that can be opened, in list order; the server numbers them. */
  async function bulkOpen(): Promise<void> {
    if (bulkOpening) return;
    bulkResult = null;
    bulkError = '';
    bulkOpening = true;
    try {
      // list order: people as listed, each person's newest claim first
      const claimIds = shownPeople.flatMap((p) => p.claims.map((c) => c.id)).filter((id) => selectedClaims[id]);
      const result = await postJson<{ opened: number; refused: number }>(
        `/api/sheets/${encodeURIComponent(sheet)}/bulk-open`, { claimIds });
      people = await getJson<Person[]>(base);
      selectedClaims = {};
      bulkResult = result;
    } catch {
      bulkError = 'The claims could not be opened.';
    } finally {
      bulkOpening = false;
    }
  }

  let bulkSettling = $state(false);
  /** The last bulk settle's counts; null while one runs or before any. */
  let bulkSettleResult = $state<{ settled: number; refused: number } | null>(null);
  let bulkSettleError = $state('');

  /**
   * Settle every selected claim by the rules of settling one, in list order; one sent to PENDING
   * counts as settled.
   */
  async function bulkSettle(): Promise<void> {
    if (bulkSettling) return;
    bulkSettleResult = null;
    bulkSettleError = '';
    bulkSettling = true;
    try {
      const claimIds = shownPeople.flatMap((p) => p.claims.map((c) => c.id)).filter((id) => selectedClaims[id]);
      const result = await postJson<{ settled: number; refused: number }>(
        `/api/sheets/${encodeURIComponent(sheet)}/bulk-settle`, { claimIds });
      [people, settleBatches] = await Promise.all([getJson<Person[]>(base),
        getJson<typeof settleBatches>(`/api/sheets/${encodeURIComponent(sheet)}/settle-batches`)]);
      selectedClaims = {};
      bulkSettleResult = result;
    } catch {
      bulkSettleError = 'The claims could not be settled.';
    } finally {
      bulkSettling = false;
    }
  }

  /** The person the selected claims are moved to, by id ('' until one is chosen). */
  let bulkReassignTo = $state('');
  let bulkReassigning = $state(false);
  /** The last bulk move's counts; null while one runs or before any. */
  let bulkReassignResult = $state<{ reassigned: number; refused: number } | null>(null);
  let bulkReassignError = $state('');

  /** Move every selected claim to the chosen person by the rules of moving one, in list order. */
  async function bulkReassign(): Promise<void> {
    if (bulkReassigning) return;
    bulkReassignResult = null;
    bulkReassignError = '';
    if (bulkReassignTo === '') {
      bulkReassignError = 'Choose the person to move the claims to.';
      return;
    }
    bulkReassigning = true;
    try {
      const claimIds = shownPeople.flatMap((p) => p.claims.map((c) => c.id)).filter((id) => selectedClaims[id]);
      const result = await postJson<{ reassigned: number; refused: number }>(
        `/api/sheets/${encodeURIComponent(sheet)}/bulk-reassign`, { claimIds, personId: Number(bulkReassignTo) });
      people = await getJson<Person[]>(base);
      selectedClaims = {};
      bulkReassignResult = result;
    } catch {
      bulkReassignError = 'The claims could not be moved.';
    } finally {
      bulkReassigning = false;
    }
  }

  /** The new date of a bulk re-date. */
  let bulkRedateDate = $state('');
  let bulkRedating = $state(false);
  /** The last bulk re-date's counts; null while one runs or before any. */
  let bulkRedateResult = $state<{ redated: number; refused: number } | null>(null);
  let bulkRedateError = $state('');

  /** Re-date every selected claim by the rules of re-dating one, in list order. */
  async function bulkRedate(): Promise<void> {
    if (bulkRedating) return;
    bulkRedateResult = null;
    bulkRedateError = '';
    bulkRedating = true;
    try {
      const claimIds = shownPeople.flatMap((p) => p.claims.map((c) => c.id)).filter((id) => selectedClaims[id]);
      const result = await postJson<{ redated: number; refused: number }>(
        `/api/sheets/${encodeURIComponent(sheet)}/bulk-redate`, { claimIds, date: bulkRedateDate.trim() });
      people = await getJson<Person[]>(base);
      selectedClaims = {};
      bulkRedateResult = result;
    } catch {
      bulkRedateError = 'The claims could not be re-dated.';
    } finally {
      bulkRedating = false;
    }
  }

  /** The reason chosen for a bulk void ('' until one is chosen). */
  let bulkVoidReason = $state('');
  let bulkVoiding = $state(false);
  /** The last bulk void's counts; null while one runs or before any. */
  let bulkVoidResult = $state<{ voided: number; refused: number } | null>(null);
  let bulkVoidError = $state('');

  /** Void every selected claim by the rules of voiding one, in list order. */
  async function bulkVoid(): Promise<void> {
    if (bulkVoiding) return;
    bulkVoidResult = null;
    bulkVoidError = '';
    bulkVoiding = true;
    try {
      const claimIds = shownPeople.flatMap((p) => p.claims.map((c) => c.id)).filter((id) => selectedClaims[id]);
      const body = bulkVoidReason !== '' && voidReasons.includes(bulkVoidReason)
        ? { claimIds, reason: bulkVoidReason } : { claimIds };
      const result = await postJson<{ voided: number; refused: number }>(
        `/api/sheets/${encodeURIComponent(sheet)}/bulk-void`, body);
      people = await getJson<Person[]>(base);
      selectedClaims = {};
      bulkVoidReason = '';
      bulkVoidResult = result;
    } catch {
      bulkVoidError = 'The claims could not be voided.';
    } finally {
      bulkVoiding = false;
    }
  }

  /** The people on screen: retired people are left out unless "show retired" is on. */
  /** Whether this screen shows the people-list column; display only, every figure is unchanged. */
  function shows(column: Column): boolean {
    return !session.hiddenColumns.includes(column);
  }

  function setColumn(column: Column, on: boolean): void {
    const rest = session.hiddenColumns.filter((c) => c !== column);
    session.hiddenColumns = on ? rest : [...rest, column];
  }

  /** Each crew's people (lead and members, by id), as the crews panel reports them. */
  let crewPeople = $state<number[][]>([]);
  /**
   * The people this user added on this screen since the sheet was last loaded: a restricted user
   * sees whom they just added until the sheet is loaded again.
   */
  let addedHere = $state<number[]>([]);
  /**
   * The ids a restricted user may see on the list: their person and the people of the crews that
   * person leads or belongs to (none without such a person); null for any other role: everyone.
   */
  const visibleIds = $derived.by(() => {
    if (myRole !== 'restricted') return null;
    if (!me) return new Set<number>(addedHere);
    const mine = me.id;
    return new Set<number>([mine, ...addedHere, ...crewPeople.filter((crew) => crew.includes(mine)).flat()]);
  });
  const shownPeople = $derived(
    people.filter((p) => (session.showRetired || p.retiredFrom === null) && (visibleIds === null || visibleIds.has(p.id))),
  );

  /** The shown people as the screen orders them (display only); equal keys keep list order. */
  const sortedPeople = $derived.by(() => {
    const by = session.sortBy;
    if (by === 'added') return shownPeople;
    const keyed = shownPeople.map((person, index) => ({ person, index, key: sortKey(person, by) }));
    keyed.sort((a, b) => compareKeys(a.key, b.key) || a.index - b.index);
    return keyed.map((k) => k.person);
  });

  function sortKey(person: Person, by: string): string | number | null {
    if (by === 'name') return nameKey(person.name);
    if (by === 'grade') return gradeOn(person, figureDay());
    return dueTotal(person);
  }

  /** Compares two sort keys ascending, with a missing key (n/a) last. */
  function compareKeys(a: string | number | null, b: string | number | null): number {
    if (a === null || b === null) return a === b ? 0 : a === null ? 1 : -1;
    return a < b ? -1 : a > b ? 1 : 0;
  }

  function statedTotal(person: Person): string {
    if (person.statementCount === 0) return '';
    return person.statedTotal ?? 'n/a';
  }

  const base = $derived(`/api/sheets/${encodeURIComponent(sheet)}/people`);

  /** Figures of one or more sheets: people count, due-total and overdue-total in cents, due-totals per grade in cents, and claim counts per status. */
  type TreeFigures = {
    peopleCount: number;
    dueTotal: number;
    overdueTotal: number;
    gradeDueTotals: Record<string, number>;
    statusCounts: Record<string, number>;
    /** How many overdue claims count. */
    overdueCount: number;
    /** Each person's due-total in cents (null: n/a), overdue-, settled-, open- and cut total in cents and the names they go by. */
    members: TreeMember[];
  };

  type TreeMember = {
    dueTotal: number | null; overdueTotal: number; settledTotal: number; openTotal: number; cutTotal: number; names: string[];
  };
  type LoadedMember = {
    dueTotal: string | null; overdueTotal: string; settledTotal: string; openTotal: string; cutTotal: string; names: string[];
  };

  const NO_FIGURES: TreeFigures = { peopleCount: 0, dueTotal: 0, overdueTotal: 0, gradeDueTotals: {}, statusCounts: {}, overdueCount: 0, members: [] };

  function membersFrom(loaded: LoadedMember[] | undefined): TreeMember[] {
    return (loaded ?? []).map((m) => ({
      dueTotal: m.dueTotal === null ? null : cents(m.dueTotal), overdueTotal: cents(m.overdueTotal),
      settledTotal: cents(m.settledTotal), openTotal: cents(m.openTotal), cutTotal: cents(m.cutTotal), names: m.names,
    }));
  }

  /** How many people the members are, counting once those whose names or aliases match (as names are compared). */
  function distinctPeople(members: TreeMember[]): number {
    const parent = members.map((_, i) => i);
    const find = (i: number): number => (parent[i] === i ? i : (parent[i] = find(parent[i])));
    const byKey = new Map<string, number>();
    members.forEach((m, i) => {
      for (const name of m.names) {
        const key = nameKey(name);
        const at = byKey.get(key);
        if (at === undefined) byKey.set(key, i);
        else parent[find(i)] = find(at);
      }
    });
    return new Set(members.map((_, i) => find(i))).size;
  }

  /** The figures of the sheet's descendants added up. */
  let descendants = $state<TreeFigures>(NO_FIGURES);
  /** The sheet's own figures, as of the as-of date while one is shown: consolidated with then. */
  let own = $state<TreeFigures>(NO_FIGURES);

  function centsByKey(values: Record<string, string> | undefined): Record<string, number> {
    return Object.fromEntries(Object.entries(values ?? {}).map(([k, v]) => [k, cents(v)]));
  }

  // the descendants' figures, re-read whenever the sheet is loaded
  $effect(() => {
    const url = `/api/sheets/${encodeURIComponent(sheet)}/descendants`;
    void session.user;
    void session.asOf;
    descendants = NO_FIGURES;
    own = NO_FIGURES;
    getJson<{
      peopleCount: number; dueTotal: string; overdueTotal: string;
      gradeDueTotals: Record<string, string>; statusCounts: Record<string, number>; overdueCount: number;
      ownPeopleCount: number; ownDueTotal: string; ownOverdueTotal: string;
      ownGradeDueTotals: Record<string, string>; ownStatusCounts: Record<string, number>; ownOverdueCount: number;
      members: LoadedMember[];
      ownMembers: LoadedMember[];
    }>(url)
      .then((loaded) => {
        if (url === `/api/sheets/${encodeURIComponent(sheet)}/descendants`) {
          descendants = {
            peopleCount: loaded.peopleCount, dueTotal: cents(loaded.dueTotal), overdueTotal: cents(loaded.overdueTotal),
            gradeDueTotals: centsByKey(loaded.gradeDueTotals), statusCounts: loaded.statusCounts ?? {},
            overdueCount: loaded.overdueCount ?? 0, members: membersFrom(loaded.members),
          };
          own = {
            peopleCount: loaded.ownPeopleCount, dueTotal: cents(loaded.ownDueTotal), overdueTotal: cents(loaded.ownOverdueTotal),
            gradeDueTotals: centsByKey(loaded.ownGradeDueTotals), statusCounts: loaded.ownStatusCounts ?? {},
            overdueCount: loaded.ownOverdueCount ?? 0, members: membersFrom(loaded.ownMembers),
          };
        }
      })
      .catch(() => (descendants = NO_FIGURES));
  });

  /** The role the signed-in user acts in on the sheet (as it stood on the as-of date while one is shown); '' until read. */
  let myRole = $state('');

  // the signed-in user's role, re-read whenever the sheet, the user or the as-of date changes
  $effect(() => {
    const url = `/api/sheets/${encodeURIComponent(sheet)}/my-role`;
    void session.user;
    void session.asOf;
    myRole = '';
    getJson<{ role: string }>(url)
      .then((loaded) => {
        if (url === `/api/sheets/${encodeURIComponent(sheet)}/my-role`) myRole = loaded.role;
      })
      .catch(() => (myRole = ''));
  });

  /** The steward's dashboard: PENDING, REVIEW and overdue-that-count claims over the sheet and all its descendants; blanks for anyone not a steward. */
  const dashboard = $derived(
    myRole === 'steward'
      ? {
          pending: String((ownShown.statusCounts.PENDING ?? 0) + (descendants.statusCounts.PENDING ?? 0)),
          review: String((ownShown.statusCounts.REVIEW ?? 0) + (descendants.statusCounts.REVIEW ?? 0)),
          overdue: String(ownShown.overdueCount + descendants.overdueCount),
        }
      : { pending: '', review: '', overdue: '' },
  );

  /** The sheet's own figures as it shows them now (or as of the as-of date while one is shown). */
  const ownShown = $derived<TreeFigures>(session.asOf
    ? own
    : {
        peopleCount: people.length,
        dueTotal: dueTotalAll,
        overdueTotal: overdueTotalAll,
        gradeDueTotals: Object.fromEntries(gradeSummary.map((g) => [g.grade, g.dueTotal])),
        statusCounts: Object.fromEntries(statusSummary.map((s) => [s.status, s.count])),
        overdueCount: overdueCountAll,
        members: people.map((p) => ({
          dueTotal: dueTotal(p), overdueTotal: overdueTotal(p), settledTotal: settledTotal(p), openTotal: openTotal(p),
          cutTotal: personCuts[p.id] ?? 0, names: [p.name, ...p.aliases],
        })),
      });

  /** Every person of the tree: the sheet's own and its descendants'. */
  const treeMembers = $derived([...ownShown.members, ...descendants.members]);

  /** The consolidated figures: the sheet's own and its descendants' (every sheet as of the as-of date while one is shown). */
  const consolidated = $derived({
    // each person once across the tree; the trim applies once over all people of the tree
    peopleCount: distinctPeople(treeMembers),
    dueTotal: trimmedTotal(treeMembers.map((m) => m.dueTotal).filter((d): d is number => d !== null)),
    overdueTotal: trimmedTotal(treeMembers.map((m) => m.overdueTotal)),
    settledTotal: trimmedTotal(treeMembers.map((m) => m.settledTotal)),
    openTotal: trimmedTotal(treeMembers.map((m) => m.openTotal)),
    cutTotal: trimmedTotal(treeMembers.map((m) => m.cutTotal)),
    grades: gradeCodes.map((grade) => ({
      grade,
      dueTotal: (ownShown.gradeDueTotals[grade] ?? 0) + (descendants.gradeDueTotals[grade] ?? 0),
    })),
    statuses: STATUSES.map((status) => ({
      status,
      count: (ownShown.statusCounts[status] ?? 0) + (descendants.statusCounts[status] ?? 0),
    })),
  });

  // the ancestors' rates, re-read whenever the sheet or its parent changes
  $effect(() => {
    const url = `/api/sheets/${encodeURIComponent(sheet)}/rates/inherited`;
    void session.parent;
    void session.asOf;
    void session.user;
    inheritedLoaded = false;
    getJson<Rate[][]>(url)
      .then((loaded) => {
        if (url === `/api/sheets/${encodeURIComponent(sheet)}/rates/inherited`) inheritedRates = loaded;
      })
      .catch(() => (inheritedRates = []))
      .finally(() => (inheritedLoaded = true));
  });

  $effect(() => {
    const url = base;
    const ratesUrl = `/api/sheets/${encodeURIComponent(sheet)}/rates`;
    const periodsUrl = `/api/sheets/${encodeURIComponent(sheet)}/periods`;
    loadError = '';
    peopleLoaded = false;
    const watchesUrl = `/api/sheets/${encodeURIComponent(sheet)}/watches`;
    const flagsUrl = `/api/sheets/${encodeURIComponent(sheet)}/flags`;
    const approversUrl = `/api/sheets/${encodeURIComponent(sheet)}/approvers`;
    getJson<Record<number, string>>(approversUrl).then((loaded) => {
      if (url === base) approvers = loaded;
    }).catch(() => (approvers = {}));
    void session.user;
    const tagsUrl = `/api/sheets/${encodeURIComponent(sheet)}/tags`;
    const commentsUrl = `/api/sheets/${encodeURIComponent(sheet)}/comments`;
    const batchesUrl = `/api/sheets/${encodeURIComponent(sheet)}/settle-batches`;
    const linesUrl = `/api/sheets/${encodeURIComponent(sheet)}/claim-lines`;
    const sharesUrl = `/api/sheets/${encodeURIComponent(sheet)}/claim-shares`;
    const plansUrl = `/api/sheets/${encodeURIComponent(sheet)}/plans`;
    getJson<Plan[]>(plansUrl).then((loaded) => {
      if (url === base) plans = loaded;
    }).catch(() => (plans = []));
    Promise.all([getJson<Person[]>(url), getJson<Rate[]>(ratesUrl), getJson<Period[]>(periodsUrl), getJson<number[]>(watchesUrl),
      getJson<string[]>(tagsUrl), getJson<Record<number, string[]>>(commentsUrl), getJson<typeof settleBatches>(batchesUrl),
      getJson<Record<number, string[]>>(linesUrl), getJson<typeof flags>(flagsUrl),
      getJson<Record<number, ClaimShare[]>>(sharesUrl)])
      .then(([list, loaded, loadedPeriods, watched, tags, loadedComments, batches, loadedLines, loadedFlags, loadedShares]) => {
        if (url !== base) return;
        claimShares = loadedShares;
        flags = loadedFlags;
        comments = loadedComments;
        claimLines = loadedLines;
        settleBatches = batches;
        session.shown = sheet;
        usedTags = tags;
        watchedIds = watched;
        rates = loaded;
        periods = loadedPeriods;
        people = list;
        addedHere = [];
        peopleLoaded = true;
      })
      .catch(() => {
        loadError = 'The people could not be loaded.';
        session.shown = sheet;
      });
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
  }

  function openEditor(person: Person): void {
    editingId = person.id;
    formName = person.name;
    formGrade = gradeOn(person, figureDay()) ?? 'A';
    formGradeFrom = '';
    formTerms = person.terms === null ? '' : String(person.terms);
    formTermsFrom = '';
    formContact = person.contact ?? '';
    formTags = (person.tags ?? []).join(', ');
    editingVersion = person.version;
    formError = '';
  }

  let quickName = $state('');
  let quickAmount = $state('');
  let quickError = $state('');
  let quickSaving = $state(false);

  /** Quick-add a draft claim for the named person (added with grade A when not on the sheet). */
  async function quickAdd(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (quickSaving) return;
    quickError = '';
    if (quickName.trim() === '') {
      quickError = 'A name is required.';
      return;
    }
    quickSaving = true;
    try {
      const saved = await postJson<Person>(`/api/sheets/${encodeURIComponent(sheet)}/quick-add`, {
        name: quickName.trim(),
        amount: quickAmount.trim(),
      });
      if (people.some((p) => p.id === saved.id)) people = people.map((p) => (p.id === saved.id ? saved : p));
      else {
        people.push(saved);
        addedHere.push(saved.id);
      }
      quickName = '';
      quickAmount = '';
    } catch (err) {
      quickError =
        err instanceof HttpError && err.status === 400
          ? 'Type a name and an amount of 0.00 or more with up to two decimals.'
          : 'The claim could not be added.';
    } finally {
      quickSaving = false;
    }
  }

  /** The sheet's plans, in the order they were added. */
  let plans = $state<Plan[]>([]);
  let generating = $state(false);
  /** How many claims the last generate made; null while one runs or before any. */
  let planGenerated = $state<number | null>(null);
  let planGenerateError = $state('');

  /** A plan's amount changed: its drafts may have taken the new amount, so the people are read again. */
  async function planChanged(plan: Plan): Promise<void> {
    plans = plans.map((p) => (p.id === plan.id ? plan : p));
    try {
      people = await getJson<Person[]>(base);
    } catch {
      // the people stay as shown until the sheet is loaded again
    }
  }

  /** Make the plans' due claims; the people and plans are read again. */
  async function generatePlans(): Promise<void> {
    if (generating) return;
    planGenerateError = '';
    planGenerated = null;
    generating = true;
    try {
      const result = await postJson<{ made: number }>(`/api/sheets/${encodeURIComponent(sheet)}/plans/generate`, {});
      [people, plans] = await Promise.all([getJson<Person[]>(base), getJson<Plan[]>(`/api/sheets/${encodeURIComponent(sheet)}/plans`)]);
      planGenerated = result.made;
    } catch {
      planGenerateError = 'The plans\' claims could not be made.';
    } finally {
      generating = false;
    }
  }

  let pasteText = $state('');
  let pasteError = $state('');
  let pasting = $state(false);
  /** How many lines the last paste put through; null while one runs or before any. */
  let pasteAdded = $state<number | null>(null);

  /** Paste lines of name,amount,date,note: each adds (or updates a matching DRAFT) and opens a claim, all or none. */
  async function pasteClaims(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (pasting) return;
    pasteError = '';
    pasteAdded = null;
    pasting = true;
    try {
      const result = await postJson<{ added: number; updated: number }>(
        `/api/sheets/${encodeURIComponent(sheet)}/paste-claims`, { text: pasteText });
      people = await getJson<Person[]>(base);
      pasteAdded = result.added;
    } catch (err) {
      pasteError =
        err instanceof HttpError && err.status === 409
          ? 'A reference (" #<reference>" at the end of a note) is already used on the sheet or repeated in the paste; nothing was added.'
          : err instanceof HttpError && err.status === 400
          ? 'Every line must be name,amount,date,note for a person on the sheet, by the claim form\'s rules; nothing was added.'
          : err instanceof HttpError && err.status === 403
          ? 'Your role may not open these claims; nothing was added.'
          : err instanceof HttpError && err.status === 422
          ? 'A claim needs a note to be opened; nothing was added.'
          : 'The claims could not be added and opened (a capped or closed period, a flag or a lock); nothing was added.';
    } finally {
      pasting = false;
    }
  }

  let importText = $state('');
  let importError = $state('');
  let importing = $state(false);
  /** How many people the last import added; null while one runs or before any. */
  let importAdded = $state<number | null>(null);
  /** How many people on the sheet the last import updated; null while one runs or before any. */
  let importUpdated = $state<number | null>(null);

  /**
   * Import lines of name,grade,terms,contact, all or none: a line naming a person on the sheet
   * updates them, any other adds a person.
   */
  async function importPeople(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (importing) return;
    importError = '';
    importAdded = null;
    importUpdated = null;
    importing = true;
    try {
      const result = await postJson<{ added: number; updated: number }>(
        `/api/sheets/${encodeURIComponent(sheet)}/import-people`, { text: importText });
      people = await getJson<Person[]>(base);
      importAdded = result.added;
      importUpdated = result.updated;
    } catch (err) {
      importError =
        err instanceof HttpError && err.status === 409
          ? 'A name or contact is already in use on the sheet or repeated in the paste; nothing was imported.'
          : err instanceof HttpError && err.status === 400
          ? 'Every line must be name,grade,terms,contact by the person form\'s rules; nothing was imported.'
          : 'The people could not be imported.';
    } finally {
      importing = false;
    }
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    // a second submit before the first has answered is dropped, so it stores nothing twice
    if (saving) return;
    formError = '';
    if (formName.trim() === '') {
      formError = 'A name is required.';
      return;
    }
    saving = true;
    try {
      const body = { name: formName.trim(), grade: formGrade, gradeFrom: formGradeFrom.trim(), terms: formTerms.trim(), termsFrom: formTermsFrom.trim(), contact: formContact.trim(), tags: formTags };
      if (editingId === null) {
        const added = await postJson<Person>(base, body);
        people.push(added);
        addedHere.push(added.id);
        noteTags(added);
      } else {
        const saved = await putJson<Person>(`${base}/${editingId}`, { ...body, version: editingVersion });
        people = people.map((p) => (p.id === saved.id ? saved : p));
        noteTags(saved);
      }
      resetForm();
    } catch (err) {
      if (err instanceof HttpError && err.status === 412 && err.body) {
        // saved by someone else since the editor opened: show what is stored now
        const current = err.body as Person;
        people = people.map((p) => (p.id === current.id ? current : p));
        if (editingId === current.id) {
          formName = current.name;
          formGrade = gradeOn(current, figureDay()) ?? 'A';
          formGradeFrom = '';
          formTerms = current.terms === null ? '' : String(current.terms);
          formTermsFrom = '';
          formContact = current.contact ?? '';
          formTags = (current.tags ?? []).join(', ');
          editingVersion = current.version;
        }
        formError = 'Someone else saved this person since you opened it; these are the current values.';
        return;
      }
      formError =
        err instanceof HttpError && err.status === 409
          ? 'That name or contact is already in use on this sheet.'
          : err instanceof HttpError && err.status === 400
            ? 'Type the grade’s from-date as YYYY-MM-DD, and terms as a whole number of days (or blank) with their from-date as YYYY-MM-DD (or blank).'
            : 'The person could not be saved.';
      // a refused save closes the editor, so the form is back to adding (the error stays showing)
      resetForm();
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="people">
  <Header peopleCount={people.length} statuses={statusSummary} dueTotal={dueTotalAll} overdueTotal={overdueTotalAll} mine={myFigures} myCrewDue={myCrewDue} {watchedDue} {dashboard} myReviews={myReviewsCount} />
  <p data-testid="consolidated">
    With descendant sheets: people <strong data-testid="consolidated-people-count">{consolidated.peopleCount}</strong>,
    due <strong data-testid="consolidated-due-total">{figure(formatCents(consolidated.dueTotal))}</strong>,
    overdue <strong data-testid="consolidated-overdue-total">{figure(formatCents(consolidated.overdueTotal))}</strong>,
    settled <strong data-testid="consolidated-settled-total">{figure(formatCents(consolidated.settledTotal))}</strong>,
    open <strong data-testid="consolidated-open-total">{figure(formatCents(consolidated.openTotal))}</strong>,
    cut <strong data-testid="consolidated-cut-total">{figure(formatCents(consolidated.cutTotal))}</strong>
  </p>
  <p data-testid="consolidated-grades">
    Due by grade:
    {#each consolidated.grades as g (g.grade)}
      {g.grade} <strong data-testid="consolidated-grade-{g.grade}-due-total">{figure(formatCents(g.dueTotal))}</strong>{' '}
    {/each}
  </p>
  <p data-testid="consolidated-statuses">
    Claims by status:
    {#each consolidated.statuses as s (s.status)}
      {s.status} <strong data-testid="consolidated-status-{s.status}-count">{s.count}</strong>{' '}
    {/each}
  </p>
  <h3>People</h3>
  <form data-testid="person-form" onsubmit={submit}>
    <label>
      Name
      <input data-testid="person-form-name" bind:value={formName} oninput={() => (formError = '')} />
    </label>
    <label>
      Grade
      <select data-testid="person-form-grade" bind:value={formGrade} onchange={() => (formError = '')}>
        {#each gradeCodes as g (g)}
          <option value={g}>{g}</option>
        {/each}
      </select>
    </label>
    <label>
      Grade from
      <input data-testid="person-form-grade-from" placeholder="YYYY-MM-DD" bind:value={formGradeFrom} oninput={() => (formError = '')} />
    </label>
    <label>
      Terms
      <input data-testid="person-form-terms" placeholder="days (blank: none)" bind:value={formTerms} oninput={() => (formError = '')} />
    </label>
    <label>
      Terms from
      <input data-testid="person-form-terms-from" placeholder="YYYY-MM-DD (blank: always)" bind:value={formTermsFrom} oninput={() => (formError = '')} />
    </label>
    <label>
      Contact
      <input data-testid="person-form-contact" placeholder="blank: none" bind:value={formContact} oninput={() => (formError = '')} />
    </label>
    <label>
      Tags
      <input data-testid="person-form-tags" placeholder="comma separated" bind:value={formTags} oninput={() => (formError = '')} />
    </label>
    <button type="submit" data-testid="person-form-submit" disabled={saving}>
      {editingId === null ? 'Add person' : 'Save person'}
    </button>
    {#if editingId !== null}
      <button type="button" data-testid="person-form-cancel" onclick={() => { resetForm(); formError = ''; }}>Cancel</button>
    {/if}
    {#if formError}<p data-testid="person-form-error" role="alert">{formError}</p>{/if}
  </form>

  <form data-testid="quick-add" onsubmit={quickAdd}>
    <label>Name <input data-testid="quick-name" bind:value={quickName} oninput={() => (quickError = '')} /></label>
    <label>Amount <input data-testid="quick-amount" bind:value={quickAmount} oninput={() => (quickError = '')} /></label>
    <button type="submit" data-testid="quick-submit" disabled={quickSaving}>Quick add</button>
    {#if quickError}<p data-testid="quick-error" role="alert">{quickError}</p>{/if}
  </form>

  <div data-testid="plan-generate-panel">
    <button type="button" data-testid="plan-generate" disabled={generating} onclick={generatePlans}>Generate plan claims</button>
    {#if planGenerated !== null}<p>Made <span data-testid="plan-generated-count">{planGenerated}</span></p>{/if}
    {#if planGenerateError}<p data-testid="plan-generate-error" role="alert">{planGenerateError}</p>{/if}
  </div>

  <form data-testid="paste-form" onsubmit={pasteClaims}>
    <label>
      Paste claims (name,amount,date,note per line; end a note with " #ref" for a reference)
      <textarea data-testid="paste-claims" rows="4" bind:value={pasteText} oninput={() => (pasteError = '')}></textarea>
    </label>
    <button type="submit" data-testid="paste-submit" disabled={pasting}>Add and open claims</button>
    {#if pasteAdded !== null}<p>Lines through <span data-testid="paste-added">{pasteAdded}</span></p>{/if}
    {#if pasteError}<p data-testid="paste-error" role="alert">{pasteError}</p>{/if}
  </form>

  <form data-testid="import-form" onsubmit={importPeople}>
    <label>
      Import people (name,grade,terms,contact per line; terms and contact may be left out)
      <textarea data-testid="import-people" rows="4" bind:value={importText} oninput={() => (importError = '')}></textarea>
    </label>
    <button type="submit" data-testid="import-submit" disabled={importing}>Import people</button>
    {#if importAdded !== null}
      <p>
        Added <span data-testid="import-added">{importAdded}</span>, updated
        <span data-testid="import-updated">{importUpdated}</span>
      </p>
    {/if}
    {#if importError}<p data-testid="import-error" role="alert">{importError}</p>{/if}
  </form>

  <Rates {sheet} grades={gradeCodes} {rates} inherited={inheritedRates} onsaved={(saved) => (rates = saved)} />
  <Grades {sheet} bind:grades={gradeRows} onmerged={async () => { people = await getJson<Person[]>(base); }} />
  <Settings {sheet} onsettings={(loaded) => { sheetSettings = loaded; policyDate = loaded.policyDate; session.parent = loaded.parent; }} onholiday={async () => (people = await getJson<Person[]>(base))} />
  <Periods {sheet} {periods} fiscalStartMonth={sheetSettings?.fiscalStartMonth ?? 1} dueTotal={periodDueTotal} claimsCount={periodClaimsCount} onsaved={(saved) => (periods = saved)} />

  <p>Claimed total <strong data-testid="rollup-claimed-total">{figure(formatCents(claimedTotal))}</strong></p>
  <p>Due total <strong data-testid="rollup-due-total">{figure(formatCents(dueTotalAll))}</strong></p>
  <p>Settled total <strong data-testid="rollup-settled-total">{figure(formatCents(settledTotalAll))}</strong></p>
  <p>Open total <strong data-testid="rollup-open-total">{figure(formatCents(openTotalAll))}</strong></p>
  <p>Overdue <strong data-testid="rollup-overdue-count">{overdueCountAll}</strong>
    totalling <strong data-testid="rollup-overdue-total">{figure(formatCents(overdueTotalAll))}</strong></p>
  <p>Cut total <strong data-testid="rollup-cut-total">{figure(formatCents(cutTotalAll))}</strong></p>
  <p>Aged 0–30 <strong data-testid="rollup-aged-0-30">{figure(formatCents(agedAll.a0))}</strong>
    31–60 <strong data-testid="rollup-aged-31-60">{figure(formatCents(agedAll.a31))}</strong>
    61+ <strong data-testid="rollup-aged-61">{figure(formatCents(agedAll.a61))}</strong></p>
  {#if sheetTags.length > 0}
    <ul data-testid="tag-totals">
      {#each sheetTags as tag (tag)}
        <li>Tag {tag}: due <strong data-testid="tag-{tag}-due-total">{figure(formatCents(tagDueTotal(tag)))}</strong></li>
      {/each}
    </ul>
  {/if}

  {#if sheetMonths.length > 0}
    <ul data-testid="month-totals">
      {#each sheetMonths as month (month)}
        <li>Month {month}: due <strong data-testid="month-{month}-due-total">{figure(formatCents(monthDueTotal(month)))}</strong></li>
      {/each}
    </ul>
  {/if}

  <VoidReasons {sheet} reasons={voidReasons} onchange={(loaded) => (voidReasons = loaded)} />
  <Pools {sheet} {people} {periods} ready={figuresReady} pot={sheetSettings?.pot ?? ''} reload={poolsReload + crewsChanged} oncuts={(byPerson) => (personCuts = byPerson)} />
  <Crews
    {sheet}
    {people}
    reload={poolsReload}
    onchange={() => crewsChanged++}
    ondues={(dues) => (crewDues = dues)}
    onpeople={(crews) => (crewPeople = crews)}
    nameOf={(id) => {
      const p = people.find((x) => x.id === id);
      return p ? shownName(p) : null;
    }}
    dueOf={(id) => {
      const p = people.find((x) => x.id === id);
      return p ? dueTotal(p) : null;
    }}
  />
  <ClaimTemplates {sheet} {templates} onchange={(loaded) => (templates = loaded)} />
  <SheetCompare {sheet} grades={gradeSummary} />
  <Summary grades={gradeSummary} periods={periodSummary} statuses={statusSummary} voids={voidSummary} reviewLate={reviewLateCount} pendingLate={pendingLateCount} />
  <ClassicSummary periods={classicPeriods} dueTotal={classicDueTotal} />

  <label>
    <input type="checkbox" data-testid="show-retired" bind:checked={session.showRetired} />
    Show retired
  </label>

  <button type="button" data-testid="export-people" onclick={exportPeople}>Export CSV</button>
  <button type="button" data-testid="export-claims" onclick={exportClaims}>Export claims CSV</button>
  <button type="button" data-testid="export-periods" onclick={exportPeriods}>Export periods CSV</button>
  <button type="button" data-testid="export-policy" onclick={exportPolicy}>Export policy CSV</button>

  <div data-testid="bulk-people">
    <label>Grade
      <select data-testid="bulk-grade" bind:value={bulkGradeValue} onchange={() => (bulkGradeError = '')}>
        {#each gradeCodes as g (g)}
          <option value={g}>{g}</option>
        {/each}
      </select>
    </label>
    <label>from
      <input data-testid="bulk-grade-from" placeholder="YYYY-MM-DD (blank: today)" bind:value={bulkGradeFrom} oninput={() => (bulkGradeError = '')} />
    </label>
    <button type="button" data-testid="bulk-grade-apply" disabled={bulkGrading} onclick={bulkGrade}>Grade selected</button>
    {#if bulkGraded !== null}<span>Changed <strong data-testid="bulk-graded">{bulkGraded}</strong></span>{/if}
    {#if bulkGradeError}<p data-testid="person-error" role="alert">{bulkGradeError}</p>{/if}
    <label>Retire from
      <input data-testid="bulk-retire-date" placeholder="YYYY-MM-DD (blank: today)" bind:value={bulkRetireDate} oninput={() => (bulkRetireError = '')} />
    </label>
    <button type="button" data-testid="bulk-retire" disabled={bulkRetiring} onclick={bulkRetire}>Retire selected</button>
    {#if bulkRetired !== null}<span>Retired <strong data-testid="bulk-retired">{bulkRetired}</strong></span>{/if}
    {#if bulkRetireError}<p data-testid="person-error" role="alert">{bulkRetireError}</p>{/if}
    <label>Hold from
      <input data-testid="bulk-hold-from" placeholder="YYYY-MM-DD (blank: today)" bind:value={bulkHoldFrom} oninput={() => (bulkHoldError = '')} />
    </label>
    <label>to
      <input data-testid="bulk-hold-to" placeholder="YYYY-MM-DD (blank: open ended)" bind:value={bulkHoldTo} oninput={() => (bulkHoldError = '')} />
    </label>
    <button type="button" data-testid="bulk-hold" disabled={bulkHolding} onclick={bulkHold}>Hold selected</button>
    {#if bulkHeld !== null}<span>Held <strong data-testid="bulk-held">{bulkHeld}</strong></span>{/if}
    {#if bulkHoldError}<p data-testid="person-error" role="alert">{bulkHoldError}</p>{/if}
  </div>

  <div data-testid="bulk-claims">
    <button type="button" data-testid="bulk-open" disabled={bulkOpening} onclick={bulkOpen}>Open selected</button>
    {#if bulkResult}
      <span>Opened <strong data-testid="bulk-opened">{bulkResult.opened}</strong></span>
      <span>refused <strong data-testid="bulk-refused">{bulkResult.refused}</strong></span>
    {/if}
    {#if bulkError}<p data-testid="bulk-open-error" role="alert">{bulkError}</p>{/if}
    <button type="button" data-testid="bulk-settle" disabled={bulkSettling} onclick={bulkSettle}>Settle selected</button>
    <span>Last batch <strong data-testid="bulk-settle-batch">{settleBatches.last ?? ''}</strong></span>
    {#if bulkSettleResult}
      <span>Settled <strong data-testid="bulk-settled">{bulkSettleResult.settled}</strong></span>
      <span>refused <strong data-testid="bulk-settle-refused">{bulkSettleResult.refused}</strong></span>
    {/if}
    {#if bulkSettleError}<p data-testid="bulk-settle-error" role="alert">{bulkSettleError}</p>{/if}
    <select data-testid="bulk-reassign-to" aria-label="Move selected to" bind:value={bulkReassignTo}
      onchange={() => (bulkReassignError = '')}>
      <option value="">Move to…</option>
      {#each people as p (p.id)}<option value={String(p.id)}>{p.name}</option>{/each}
    </select>
    <button type="button" data-testid="bulk-reassign" disabled={bulkReassigning} onclick={bulkReassign}>Move selected</button>
    {#if bulkReassignResult}
      <span>Moved <strong data-testid="bulk-reassigned">{bulkReassignResult.reassigned}</strong></span>
      <span>refused <strong data-testid="bulk-reassign-refused">{bulkReassignResult.refused}</strong></span>
    {/if}
    {#if bulkReassignError}<p data-testid="bulk-reassign-error" role="alert">{bulkReassignError}</p>{/if}
    <label>Re-date to
      <input data-testid="bulk-redate-date" placeholder="YYYY-MM-DD" bind:value={bulkRedateDate} oninput={() => (bulkRedateError = '')} />
    </label>
    <button type="button" data-testid="bulk-redate" disabled={bulkRedating} onclick={bulkRedate}>Re-date selected</button>
    {#if bulkRedateResult}
      <span>Re-dated <strong data-testid="bulk-redated">{bulkRedateResult.redated}</strong></span>
      <span>refused <strong data-testid="bulk-redate-refused">{bulkRedateResult.refused}</strong></span>
    {/if}
    {#if bulkRedateError}<p data-testid="bulk-redate-error" role="alert">{bulkRedateError}</p>{/if}
    {#if voidReasons.length > 0}
      <select data-testid="bulk-void-reason" aria-label="Reason to void selected" bind:value={bulkVoidReason}
        onchange={() => (bulkVoidError = '')}>
        <option value="">Reason…</option>
        {#each voidReasons as r (r)}<option value={r}>{r}</option>{/each}
      </select>
    {/if}
    <button type="button" data-testid="bulk-void" disabled={bulkVoiding} onclick={bulkVoid}>Void selected</button>
    {#if bulkVoidResult}
      <span>Voided <strong data-testid="bulk-voided">{bulkVoidResult.voided}</strong></span>
      <span>refused <strong data-testid="bulk-void-refused">{bulkVoidResult.refused}</strong></span>
    {/if}
    {#if bulkVoidError}<p data-testid="bulk-void-error" role="alert">{bulkVoidError}</p>{/if}
  </div>

  <fieldset data-testid="columns">
    <legend>Columns</legend>
    {#each COLUMNS as column (column)}
      <label>
        <input type="checkbox" data-testid="column-{column}" checked={shows(column)}
          onchange={(e) => setColumn(column, e.currentTarget.checked)} />
        {column}
      </label>
    {/each}
  </fieldset>

  <label>Sort by
    <select data-testid="sort-by" bind:value={session.sortBy}>
      <option value="added">added</option>
      <option value="name">name</option>
      <option value="grade">grade</option>
      <option value="due-total">due-total</option>
    </select>
  </label>

  {#if loadError}<p data-testid="people-error" role="alert">{loadError}</p>{/if}
  {#if shownPeople.length === 0}
    <p data-testid="home-empty">Nothing here yet.</p>
  {:else}
    <ul data-testid="people-list">
      {#each sortedPeople as person (person.id)}
        <li data-testid="person-row-{person.id}">
          <input type="checkbox" data-testid="person-select" checked={selectedPeople[person.id] === true} onchange={(e) => selectPerson(person.id, e.currentTarget.checked)} />
          <span data-testid="person-name" style="white-space: pre">{shownName(person)}</span>
          <span data-testid="person-origin" title="Transferred from">{person.origin ?? ''}</span>
          <button type="button" data-testid="person-move-up" disabled={moving === person.id} onclick={() => movePerson(person, 'up')}>Up</button>
          <button type="button" data-testid="person-move-down" disabled={moving === person.id} onclick={() => movePerson(person, 'down')}>Down</button>
          <span data-testid="person-grade">{gradeOn(person, figureDay()) ?? ''}</span>
          <select data-testid="person-inline-grade" value={inlineGrades[person.id] ?? gradeOn(person, figureDay()) ?? 'A'} onchange={(e) => { inlineGrades[person.id] = e.currentTarget.value; delete rowErrors[person.id]; }}>
            {#each gradeCodes as grade (grade)}<option value={grade}>{grade}</option>{/each}
          </select>
          <button type="button" data-testid="person-inline-grade-save" disabled={inlineGrading === person.id} onclick={() => saveInlineGrade(person)}>Save grade</button>
          {#if shows('terms')}<span>Terms <strong data-testid="person-terms">{person.terms ?? ''}</strong></span>{/if}
          {#if shows('contact')}<span>Contact <strong data-testid="person-contact">{person.contact ?? ''}</strong></span>{/if}
          <span>Tags <strong data-testid="person-tags">{(person.tags ?? []).join(', ')}</strong></span>
          {#if shows('aliases')}<span>Aliases <strong data-testid="person-aliases">{aliasList(person)}</strong></span>{/if}
          <span>Clashing <strong data-testid="person-clashing">{person.clashing ? 'yes' : 'no'}</strong></span>
          <label>
            Alias
            <input data-testid="person-alias-input" bind:value={aliasInputs[person.id]} oninput={() => delete rowErrors[person.id]} />
          </label>
          <button type="button" data-testid="person-alias-add" disabled={addingAlias === person.id} onclick={() => addAlias(person)}>Add alias</button>
          <button type="button" data-testid="person-edit-{person.id}" onclick={() => { delete rowErrors[person.id]; delete patronErrors[person.id]; openEditor(person); }}>Edit</button>
          <span>Active <strong data-testid="person-active">{active(person) ? 'yes' : 'no'}</strong></span>
          {#if shows('claimed')}<span>Claimed <strong data-testid="person-claimed">{figure(formatCents(claimed(person)))}</strong></span>{/if}
          {#if shows('due-total')}<span>Due <strong data-testid="person-due-total">{figure(showDue(dueTotal(person)))}</strong></span>{/if}
          <span>Snapshots
            {#each person.snapshots ?? [] as line, i (i)}<strong data-testid="person-snapshot-line">{line}</strong>{' '}{/each}
          </span>
          <span>Settled <strong data-testid="person-settled-total">{figure(formatCents(settledTotal(person)))}</strong></span>
          <span>Score <strong data-testid="person-score">{score(person)}</strong></span>
          <span>Band <strong data-testid="person-band">{band(person)}</strong></span>
          <span>Open claims <strong data-testid="person-claims-OPEN-count">{person.claims.filter((c) => c.status === 'OPEN').length}</strong></span>
          <span>Settled claims <strong data-testid="person-claims-SETTLED-count">{person.claims.filter((c) => c.status === 'SETTLED').length}</strong></span>
          <span>Open <strong data-testid="person-open-total">{figure(formatCents(openTotal(person)))}</strong></span>
          {#each periods as period (period.id)}
            <span>{period.name} <strong data-testid="person-period-{period.name}-due-total">{figure(formatCents(personPeriodDue(person, period)))}</strong></span>
            <span>{period.name} carried <strong data-testid="person-period-{period.name}-carried">{figure(formatCents(personPeriodCarried(person, period)))}</strong></span>
          {/each}
          <span>Aged 0–30 <strong data-testid="person-aged-0-30">{figure(formatCents(agedTotal(person, 0, 30)))}</strong></span>
          <span>31–60 <strong data-testid="person-aged-31-60">{figure(formatCents(agedTotal(person, 31, 60)))}</strong></span>
          <span>61+ <strong data-testid="person-aged-61">{figure(formatCents(agedTotal(person, 61, null)))}</strong></span>
          <span>Cut <strong data-testid="person-cut-total">{figure(formatCents(personCuts[person.id] ?? 0))}</strong></span>
          {#if shows('excess')}<span>Excess <strong data-testid="person-excess">{figure(formatCents(excess(person)))}</strong></span>{/if}
          {#if shows('overdue-count')}<span>Overdue <strong data-testid="person-overdue-count">{overdueClaims(person).length}</strong></span>{/if}
          {#if shows('overdue-total')}<span>totalling <strong data-testid="person-overdue-total">{figure(formatCents(overdueTotal(person)))}</strong></span>{/if}
          <label>
            Statement as of
            <input data-testid="person-statement-asof" placeholder="YYYY-MM-DD (blank: now)" bind:value={statementAsOfs[person.id]} oninput={() => delete rowErrors[person.id]} />
          </label>
          <button type="button" data-testid="person-statement" disabled={stating === person.id} onclick={() => takeStatement(person)}>Statement</button>
          <button type="button" data-testid="person-unstate" disabled={unstating === person.id} onclick={() => cancelStatement(person)}>Cancel statement</button>
          <button type="button" data-testid="person-export-statement" onclick={() => exportStatement(person)}>Export statement CSV</button>
          <button type="button" data-testid="person-export" onclick={() => exportPerson(person)}>Export row CSV</button>
          {#if shows('statement-count')}<span>Statements <strong data-testid="person-statement-count">{person.statementCount}</strong></span>{/if}
          {#if shows('stated-total')}<span>Last stated <strong data-testid="person-stated-total">{figure(statedTotal(person))}</strong></span>{/if}
          {#if shows('statement-date')}<span>on <strong data-testid="person-statement-date">{person.statementDate ?? ''}</strong></span>{/if}
          <span>Statement lines
            {#each person.statements ?? [] as line, i (i)}<strong data-testid="person-statement-line-line">{line}</strong>{' '}{/each}
          </span>
          {#if shows('retired')}<span>Retired <strong data-testid="person-retired">{person.retiredFrom !== null ? 'yes' : 'no'}</strong></span>{/if}
          <span>from <strong data-testid="person-retired-from">{person.retiredFrom ?? ''}</strong></span>
          <label>
            Retire from
            <input data-testid="person-retire-date" placeholder="YYYY-MM-DD" bind:value={retireDates[person.id]} oninput={() => delete rowErrors[person.id]} />
          </label>
          <button type="button" data-testid="person-retire" disabled={retiring === person.id} onclick={() => retire(person)}>Retire</button>
          <button type="button" data-testid="person-unretire" disabled={unretiring === person.id} onclick={() => unretire(person)}>Unretire</button>
          <ul>
            {#each person.retirements ?? [] as r, i (i)}
              <li data-testid="person-retirement-line">{r.from} to {r.to}</li>
            {/each}
          </ul>
          <ul>
            {#each timeline(person) as line, i (i)}
              <li data-testid="person-timeline-line">{line}</li>
            {/each}
          </ul>
          {#if shows('hold')}<span>Hold <strong data-testid="person-hold">{person.held ? 'yes' : 'no'}</strong></span>{/if}
          <ul>
            {#each person.holds as h (h.id)}
              <li data-testid="person-hold-line">held {h.from} to {h.to ?? 'open'}</li>
            {/each}
          </ul>
          <label>
            Hold from
            <input data-testid="person-hold-from" placeholder="YYYY-MM-DD (blank: today)" bind:value={holdFroms[person.id]} oninput={() => delete rowErrors[person.id]} />
          </label>
          <label>
            to
            <input data-testid="person-hold-to" placeholder="YYYY-MM-DD (blank: open)" bind:value={holdTos[person.id]} oninput={() => delete rowErrors[person.id]} />
          </label>
          <button type="button" data-testid="person-hold-toggle" disabled={holding === person.id} onclick={() => addHold(person)}>Hold</button>
          <PersonPlans {sheet} personId={person.id} plans={plans.filter((p) => p.personId === person.id)}
            onadd={(plan) => (plans = [...plans, plan])}
            onchange={planChanged} />
          <span>Flag <strong data-testid="person-flag-shown">{flagShown(person.id)}</strong></span>
          <label>
            Flag reason
            <input data-testid="person-flag-reason" bind:value={flagReasons[person.id]} oninput={() => delete rowErrors[person.id]} />
          </label>
          <label>
            until
            <input data-testid="person-flag-until" placeholder="YYYY-MM-DD" bind:value={flagUntils[person.id]} oninput={() => delete rowErrors[person.id]} />
          </label>
          <button type="button" data-testid="person-flag" disabled={flagging === person.id} onclick={() => flagPerson(person)}>Flag</button>
          <span>Approver <strong data-testid="person-approver">{approvers[person.id] ?? ''}</strong></span>
          <label>
            Approver
            <input data-testid="person-approver-input" bind:value={approverInputs[person.id]} oninput={() => delete rowErrors[person.id]} />
          </label>
          <button type="button" data-testid="person-approver-save" disabled={approving === person.id} onclick={() => setApprover(person)}>Set approver</button>
          <span>Watched <strong data-testid="person-watched">{watchedIds.includes(person.id) ? 'yes' : 'no'}</strong></span>
          <button type="button" data-testid="person-watch" disabled={watching === person.id} onclick={() => toggleWatch(person)}>{watchedIds.includes(person.id) ? 'Unwatch' : 'Watch'}</button>
          {#if shows('patrons')}<span>Patrons <strong data-testid="person-patrons">{patronNames(person)}</strong></span>{/if}
          {#if shows('backing')}<span>Backing <strong data-testid="person-backing">{figure(formatCents(backing(person)))}</strong></span>{/if}
          <label>
            Patron
            <select data-testid="person-patron-select" bind:value={patronPicks[person.id]} onchange={() => delete patronErrors[person.id]}>
              <option value="">Choose…</option>
              {#each people as other (other.id)}
                <option value={String(other.id)}>{other.name}</option>
              {/each}
            </select>
          </label>
          <button type="button" data-testid="person-patron-add" disabled={addingPatron === person.id} onclick={() => addPatron(person)}>Add patron</button>
          <label>
            Merge into
            <select data-testid="person-merge-into" bind:value={mergeInto[person.id]} onchange={() => delete rowErrors[person.id]}>
              <option value="">Choose…</option>
              {#each people as other (other.id)}
                <option value={String(other.id)}>{other.name}</option>
              {/each}
            </select>
          </label>
          <button type="button" data-testid="person-merge" disabled={merging === person.id} onclick={() => mergePerson(person)}>Merge</button>
          <button type="button" data-testid="person-merge-undo" disabled={merging === person.id} onclick={() => undoMerge(person)}>Undo merge</button>
          <label>
            Transfer to sheet
            <input type="text" data-testid="person-transfer-to" bind:value={transferTo[person.id]} oninput={() => delete rowErrors[person.id]} />
          </label>
          <button type="button" data-testid="person-transfer" disabled={transferring === person.id} onclick={() => transferPerson(person)}>Transfer</button>
          <button type="button" data-testid="person-transfer-undo" disabled={transferring === person.id} onclick={() => undoTransfer(person)}>Undo transfer</button>
          {#if patronErrors[person.id]}<p data-testid="person-patron-error" role="alert">{patronErrors[person.id]}</p>{/if}
          {#if rowErrors[person.id]}<p data-testid="person-error" role="alert">{rowErrors[person.id]}</p>{/if}
          <Claims {sheet} personId={person.id} claims={person.claims} rateFor={(date, seq) => personRateOn(person, date, seq)} {floorOn} {latePctOn} {policyOn} graceFor={(c) => graceOf(person, c)} {reviewSla} {pendingSla} {policyDate} {roundingOn} today={figureDay()} periodFor={(date) => periodOf(periods, date)?.name ?? ''} onsaved={claimSaved} isSelected={(id) => selectedClaims[id] === true} onselect={selectClaim} people={people} onreassigned={claimReassigned} {voidReasons} {templates} {comments} settleBatches={settleBatches.claims} oncommented={(id, lines) => (comments[id] = lines)} lines={claimLines} onlined={(id, lines) => (claimLines[id] = lines)} shares={claimShares} onshared={(id, shares) => (claimShares[id] = shares)} />
        </li>
      {/each}
    </ul>
  {/if}
</section>
