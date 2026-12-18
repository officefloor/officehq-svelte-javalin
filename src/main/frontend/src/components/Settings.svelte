<script lang="ts">
  import PolicyVersions from './PolicyVersions.svelte';
  import { fig, showCents } from '../locale.svelte';
  import { getJson, postJson } from '../api/http';
  import { grades } from '../grades.svelte';
  import { START_FLOOR, START_LATE_PCT, PROOF_KINDS, type Dated } from './Claims.svelte';

  // The sheet's settings (the clerk limit, the cap, the proof threshold, the floor, the terms, each grade's own terms and the late percent) and the roles assigned to user names. A
  // name with no role listed is a clerk. `loaded` changes on every sheet load, so the settings are
  // re-read. `cap` is bound by the owner: the most a person's due-total may be ('' for none). `floor` is bound by the owner: the least a claim's live due may be. `terms` is bound
  // too: the days after a claim's date by which it is due (a grade with terms of its own uses
  // those; a claim's due-by is fixed by the server when it is created); and `latePct`: the percent of an overdue
  // claim's figure charged for every full 30 days it is overdue; and `policyDate`: the date before
  // which a claim rounds half up ('' when none is set: the sheet's today).
  // The settings that carry a figure are dated: each save records its value from a from-date (blank:
  // the sheet's today) and the panel shows the value in force on the sheet's today. `floors` and
  // `latePcts` are bound by the owner: their recorded values, as a claim takes the one in force on its date.
  let {
    sheetId,
    loaded,
    cap = $bindable(''),
    caps = $bindable([]),
    policyFroms = $bindable([]),
    floors = $bindable([]),
    latePcts = $bindable([]),
    graces = $bindable({}),
    policyDate = $bindable(''),
    roundings = $bindable([]),
    pot = $bindable(''),
    parent = $bindable(''),
    fiscalStartMonth = $bindable(1),
    scoreMid = $bindable(''),
    scoreHigh = $bindable(''),
  }: { scoreMid?: string; scoreHigh?: string; sheetId: string; loaded: number; parent?: string; fiscalStartMonth?: number; cap?: string; caps?: Dated; policyFroms?: string[]; floors?: Dated; latePcts?: Dated; graces?: Record<string, Dated>; policyDate?: string; roundings?: Dated; pot?: string } = $props();

  // The current policy version: how many changes have been made to the policy settings (the rounding
  // mode, the floor, the cap, the terms, the late percent and the clerk limit), 0 with none.
  let policyVersion = $state(0);

  // The values in force on the sheet's today.
  let floor = $state(START_FLOOR);
  let terms = $state(14);
  let latePct = $state(START_LATE_PCT);

  // The period numbering from-date ('' when off): from it on, claims opened are numbered within their period.
  let numberingFrom = $state('');

  type Role = { user: string; role: string };
  type Settings = { clerkLimit: string | null; cap: string; proofThreshold: string; noteThreshold: string; reviewThreshold?: string; floor: string; terms: number; gradeTerms: Record<string, number>; gradeGrace: Record<string, string>; gradeProofThreshold?: Record<string, string>; gradeClerkLimit?: Record<string, string>; latePct: string; policyDate: string; roundingMode?: string; periodNumberingFrom: string; graceDays: string; escalateAfter?: string; maxOpen?: string; reviewSla?: string; pendingSla?: string; scoreMid?: string; scoreHigh?: string; scoreLog?: string; proofKinds?: string; defaultGrade?: string; entryDate: string; pot?: string; alertThreshold?: string; parent?: string; fiscalStartMonth?: number; roles: Role[]; dated: Record<string, Dated>; permissions: Record<string, string>; policyVersion?: number; policyFroms?: string[] };

  const ROLES = ['clerk', 'steward'];
  // The roles a user name can be assigned: a viewer sees everything and can change nothing; a
  // restricted user lists only their own person and the people of its crews.
  const ASSIGNABLE = [...ROLES, 'viewer', 'restricted'];
  // The permission matrix: for each action, the roles that may take it ('' keeps the standing rule).
  const ACTIONS = ['open', 'settle', 'void', 'reassign', 'close', 'reopen', 'today'];
  const STANDING: Record<string, string> = { open: 'clerk,steward', settle: 'clerk,steward', void: 'clerk,steward', reassign: 'steward', close: 'clerk,steward', reopen: 'steward', today: 'clerk,steward' };
  const GRADES = ['A', 'B', 'C'];
  const LIMIT = /^\d{1,12}(\.\d{1,2})?$/;
  const DAYS = /^\d{1,5}$/;
  const WHOLE = /^-?\d{1,9}$/;
  const MONTH = /^\d{1,2}$/;
  const PERCENT = /^\d{1,3}(\.\d{1,2})?$/;
  const DATE = /^\d{4}-\d{2}-\d{2}$/;
  // The dated settings, each with a from-date input of its own.
  const DATED = ['clerk-limit', 'cap', 'proof-threshold', 'note-threshold', 'review-threshold', 'floor', 'terms', ...GRADES.map((g) => `terms-${g}`), 'late-pct', ...GRADES.map((g) => `grace-${g}`), ...GRADES.map((g) => `proof-threshold-${g}`), 'rounding', ...GRADES.map((g) => `clerk-limit-${g}`)];
  // The from-date typed for each dated setting ('' for the sheet's today).
  let fromInput = $state<Record<string, string>>({});

  let clerkLimit = $state<string | null>(null);
  let roles = $state<Role[]>([]);
  // The inputs show the values in force once loaded; saving sends each setting that was typed in
  // or that differs from the value in force.
  let limitInput = $state('');
  let limitTouched = false;
  let capInput = $state('');
  let capTouched = false;
  // The proof threshold in force on the sheet's today ('' for none): a claim whose due is above the one in force on its date needs a proof to be settled.
  let proofThreshold = $state('');
  let thresholdInput = $state('');
  let thresholdTouched = false;
  // The note threshold in force on the sheet's today ('' for none): a claim whose due is above the one in force on its date cannot be opened with an empty note.
  // Each grade's proof threshold in force on the sheet's today ('' for none: the sheet's applies), and their inputs.
  let gradeThreshold = $state<Record<string, string>>({});
  let gradeThresholdInput = $state<Record<string, string>>({});
  let gradeThresholdTouched: Record<string, boolean> = {};
  let gradeLimit = $state<Record<string, string>>({});
  let gradeLimitInput = $state<Record<string, string>>({});
  let gradeLimitTouched: Record<string, boolean> = {};
  let noteThreshold = $state('');
  let noteThresholdInput = $state('');
  let noteThresholdTouched = false;
  let reviewThreshold = $state('');
  let reviewThresholdInput = $state('');
  let reviewThresholdTouched = false;
  let floorInput = $state('');
  let floorTouched = false;
  let termsInput = $state('');
  let termsTouched = false;
  // Each grade's own terms in days ('' when it uses the sheet's terms), and their inputs.
  let gradeTerms = $state<Record<string, string>>({});
  let gradeTermsInput = $state<Record<string, string>>({});
  let gradeTermsTouched: Record<string, boolean> = {};
  // Each grade's grace days in force on the sheet's today ('' for none), and their inputs: a claim is
  // overdue only once its due-by plus the grace in force on its date is before the sheet's today.
  let gradeGrace = $state<Record<string, string>>({});
  let gradeGraceInput = $state<Record<string, string>>({});
  let gradeGraceTouched: Record<string, boolean> = {};
  let lateInput = $state('');
  let lateTouched = false;
  let policyInput = $state('');
  let policyTouched = false;
  // The rounding mode in force on the sheet's today ('' for none: the policy date decides), and its input.
  const ROUNDING = ['half-up', 'half-even'];
  let rounding = $state('');
  let roundingInput = $state('');
  let roundingTouched = false;
  let numberingInput = $state('');
  let numberingTouched = false;
  // The grace days ('' when off): a today change closes every open period this many days past its to-date.
  let graceDays = $state('');
  // The fiscal year start month (1 to 12, bound by the owner) and its input: each fiscal year begins on its first day.
  let fiscalInput = $state('');
  let fiscalTouched = false;
  let graceInput = $state('');
  let graceTouched = false;
  // The escalation gap ('' when off): reminding a claim this many days or more after its previous reminder escalates it.
  let escalateAfter = $state('');
  let escalateInput = $state('');
  let escalateTouched = false;
  // The maximum of open claims per person ('' when none): opening a claim is refused when its person already has that many OPEN or PENDING claims. Not dated.
  let maxOpen = $state('');
  let maxOpenInput = $state('');
  let maxOpenTouched = false;
  // The proof kinds ('' when none): a comma separated list; a claim above the proof threshold needs a proof of each before it is settled or approved.
  let proofKinds = $state('');
  let proofKindsInput = $state('');
  let proofKindsTouched = false;
  // The review SLA ('' when none): a REVIEW claim whose review day plus this many days is before the sheet's today is review-late.
  let reviewSla = $state('');
  let reviewSlaInput = $state('');
  let reviewSlaTouched = false;
  // The pending SLA ('' when none): a PENDING claim whose pending day plus this many days is before the sheet's today is pending-late.
  let pendingSla = $state('');
  let pendingSlaInput = $state('');
  let pendingSlaTouched = false;
  // The score thresholds ('' when blank; bound by the owner): while both are set each person shows a band. Not dated.
  let scoreMidInput = $state('');
  let scoreMidTouched = false;
  // The score log switch ('on', or '' when blank): while on, a change of today logs each person's score. Not dated.
  let scoreLog = $state('');
  let scoreLogInput = $state('');
  let scoreLogTouched = false;
  let scoreHighInput = $state('');
  let scoreHighTouched = false;
  // The default grade ('' when blank: A): the grade the quick-add bar and an import line with a blank grade give a new person. Not dated.
  let defaultGrade = $state('');
  let defaultGradeInput = $state('');
  let defaultGradeTouched = false;
  // The entry date ('' when off): while set, the default date of a new claim in place of the sheet's today.
  let entryDate = $state('');
  let entryInput = $state('');
  let entryTouched = false;
  // The pot ('' when none; bound by the owner): shared out as cuts among each balanced pool's members.
  let potInput = $state('');
  let potTouched = false;
  // The alert threshold ('' when off): a change taking a person's due-total above it writes an ALERT line.
  let alertThreshold = $state('');
  let alertInput = $state('');
  let alertTouched = false;
  // The parent sheet ('' when none; bound by the owner): a grade with no rate in force on a date here goes by its rates.
  let parentInput = $state('');
  let parentTouched = false;
  // Each action's roles as set ('' for the standing rule), and their inputs.
  let permissions = $state<Record<string, string>>({});
  let permInput = $state<Record<string, string>>({});
  let permTouched: Record<string, boolean> = {};
  let settingsError = $state('');
  let settingsSaving = $state(false);
  let roleUser = $state('');
  let roleValue = $state('');
  let roleError = $state('');
  let roleSaving = $state(false);

  const base = $derived(`/api/sheets/${encodeURIComponent(sheetId)}`);

  $effect(() => {
    const path = base;
    void loaded;
    let current = true;
    clerkLimit = null;
    roles = [];
    limitInput = '';
    floorInput = '';
    limitTouched = false;
    cap = '';
    caps = [];
    policyFroms = [];
    policyVersion = 0;
    capInput = '';
    capTouched = false;
    proofThreshold = '';
    thresholdInput = '';
    thresholdTouched = false;
    gradeThreshold = {};
    gradeThresholdInput = {};
    gradeThresholdTouched = {};
    gradeLimit = {};
    gradeLimitInput = {};
    gradeLimitTouched = {};
    noteThreshold = '';
    noteThresholdInput = '';
    noteThresholdTouched = false;
    reviewThreshold = '';
    reviewThresholdInput = '';
    reviewThresholdTouched = false;
    floorTouched = false;
    termsInput = '';
    termsTouched = false;
    gradeTerms = {};
    gradeTermsInput = {};
    gradeTermsTouched = {};
    gradeGrace = {};
    gradeGraceInput = {};
    gradeGraceTouched = {};
    graces = {};
    lateInput = '';
    lateTouched = false;
    policyInput = '';
    policyTouched = false;
    rounding = '';
    roundings = [];
    roundingInput = '';
    roundingTouched = false;
    numberingFrom = '';
    numberingInput = '';
    numberingTouched = false;
    graceDays = '';
    graceInput = '';
    graceTouched = false;
    escalateAfter = '';
    escalateInput = '';
    escalateTouched = false;
    maxOpen = '';
    maxOpenInput = '';
    maxOpenTouched = false;
    proofKinds = '';
    proofKindsInput = '';
    proofKindsTouched = false;
    reviewSla = '';
    reviewSlaInput = '';
    reviewSlaTouched = false;
    pendingSla = '';
    pendingSlaInput = '';
    pendingSlaTouched = false;
    scoreMid = '';
    scoreMidInput = '';
    scoreMidTouched = false;
    scoreLog = '';
    scoreLogInput = '';
    scoreLogTouched = false;
    scoreHigh = '';
    scoreHighInput = '';
    scoreHighTouched = false;
    defaultGrade = '';
    defaultGradeInput = '';
    defaultGradeTouched = false;
    fiscalStartMonth = 1;
    fiscalInput = '1';
    fiscalTouched = false;
    entryDate = '';
    entryInput = '';
    entryTouched = false;
    pot = '';
    potInput = '';
    potTouched = false;
    alertThreshold = '';
    alertInput = '';
    alertTouched = false;
    parent = '';
    parentInput = '';
    parentTouched = false;
    fromInput = {};
    permissions = {};
    permInput = {};
    permTouched = {};
    settingsError = '';
    roleError = '';
    getJson<Settings>(`${path}/settings`)
      .then((s) => {
        if (current) apply(s);
      })
      .catch(() => {
        if (current) settingsError = 'The settings could not be loaded.';
      });
    return () => {
      current = false;
    };
  });

  /** Show the settings read from the server; an input typed in since is left as it is. */
  function apply(s: Settings): void {
          clerkLimit = s.clerkLimit;
          cap = s.cap;
          caps = s.dated['cap'] ?? [];
          policyFroms = s.policyFroms ?? [];
          policyVersion = s.policyVersion ?? 0;
          floor = s.floor;
          floors = s.dated['floor'] ?? [];
          latePcts = s.dated['late-pct'] ?? [];
          graces = Object.fromEntries(GRADES.map((g) => [g, s.dated[`grace-${g}`] ?? []]));
          gradeGrace = Object.fromEntries(GRADES.map((g) => [g, s.gradeGrace?.[g] ?? '']));
          for (const g of GRADES) if (!gradeGraceTouched[g]) gradeGraceInput[g] = gradeGrace[g];
          terms = s.terms;
          latePct = s.latePct;
          policyDate = s.policyDate;
          roles = s.roles;
          if (!limitTouched) limitInput = s.clerkLimit ?? '';
          if (!capTouched) capInput = s.cap;
          proofThreshold = s.proofThreshold;
          if (!thresholdTouched) thresholdInput = s.proofThreshold;
          gradeThreshold = Object.fromEntries(GRADES.map((g) => [g, s.gradeProofThreshold?.[g] ?? '']));
          for (const g of GRADES) if (!gradeThresholdTouched[g]) gradeThresholdInput[g] = gradeThreshold[g];
          gradeLimit = Object.fromEntries(GRADES.map((g) => [g, s.gradeClerkLimit?.[g] ?? '']));
          for (const g of GRADES) if (!gradeLimitTouched[g]) gradeLimitInput[g] = gradeLimit[g];
          noteThreshold = s.noteThreshold ?? '';
          if (!noteThresholdTouched) noteThresholdInput = noteThreshold;
          reviewThreshold = s.reviewThreshold ?? '';
          if (!reviewThresholdTouched) reviewThresholdInput = reviewThreshold;
          if (!floorTouched) floorInput = s.floor;
          if (!termsTouched) termsInput = String(s.terms);
          gradeTerms = Object.fromEntries(GRADES.map((g) => [g, s.gradeTerms[g] === undefined ? '' : String(s.gradeTerms[g])]));
          for (const g of GRADES) if (!gradeTermsTouched[g]) gradeTermsInput[g] = gradeTerms[g];
          if (!lateTouched) lateInput = s.latePct;
          if (!policyTouched) policyInput = s.policyDate;
          roundings = s.dated['rounding'] ?? [];
          rounding = s.roundingMode ?? '';
          if (!roundingTouched) roundingInput = rounding;
          numberingFrom = s.periodNumberingFrom;
          if (!numberingTouched) numberingInput = s.periodNumberingFrom;
          graceDays = s.graceDays ?? '';
          if (!graceTouched) graceInput = graceDays;
          escalateAfter = s.escalateAfter ?? '';
          if (!escalateTouched) escalateInput = escalateAfter;
          maxOpen = s.maxOpen ?? '';
          if (!maxOpenTouched) maxOpenInput = maxOpen;
          proofKinds = s.proofKinds ?? '';
          if (!proofKindsTouched) proofKindsInput = proofKinds;
          reviewSla = s.reviewSla ?? '';
          if (!reviewSlaTouched) reviewSlaInput = reviewSla;
          pendingSla = s.pendingSla ?? '';
          if (!pendingSlaTouched) pendingSlaInput = pendingSla;
          scoreMid = s.scoreMid ?? '';
          if (!scoreMidTouched) scoreMidInput = scoreMid;
          scoreLog = s.scoreLog ?? '';
          if (!scoreLogTouched) scoreLogInput = scoreLog;
          scoreHigh = s.scoreHigh ?? '';
          if (!scoreHighTouched) scoreHighInput = scoreHigh;
          defaultGrade = s.defaultGrade ?? '';
          if (!defaultGradeTouched) defaultGradeInput = defaultGrade;
          fiscalStartMonth = s.fiscalStartMonth ?? 1;
          if (!fiscalTouched) fiscalInput = String(fiscalStartMonth);
          entryDate = s.entryDate ?? '';
          if (!entryTouched) entryInput = entryDate;
          pot = s.pot ?? '';
          if (!potTouched) potInput = pot;
          alertThreshold = s.alertThreshold ?? '';
          if (!alertTouched) alertInput = alertThreshold;
          parent = s.parent ?? '';
          if (!parentTouched) parentInput = parent;
          permissions = { ...(s.permissions ?? {}) };
          for (const a of ACTIONS) if (!permTouched[a]) permInput[a] = permissions[a] ?? '';
  }

  async function saveSettings(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (settingsSaving) return;
    settingsError = '';
    const limit = limitInput.trim();
    const floorValue = floorInput.trim();
    if (limit !== '' && !LIMIT.test(limit)) {
      settingsError = 'Type the clerk limit as a number with up to two decimals, or leave it blank for no limit.';
      return;
    }
    for (const g of GRADES) {
      const v = (gradeLimitInput[g] ?? '').trim();
      if (v !== '' && !LIMIT.test(v)) {
        settingsError = `Type grade ${g}'s clerk limit as a number with up to two decimals, or leave it blank for the sheet's.`;
        return;
      }
    }
    const capValue = capInput.trim();
    if (capValue !== '' && !LIMIT.test(capValue)) {
      settingsError = 'Type the cap as a number with up to two decimals, or leave it blank for no cap.';
      return;
    }
    const thresholdValue = thresholdInput.trim();
    if (thresholdValue !== '' && !LIMIT.test(thresholdValue)) {
      settingsError = 'Type the proof threshold as a number with up to two decimals, or leave it blank for none.';
      return;
    }
    for (const g of GRADES) {
      const v = (gradeThresholdInput[g] ?? '').trim();
      if (v !== '' && !LIMIT.test(v)) {
        settingsError = `Type grade ${g}'s proof threshold as a number with up to two decimals, or leave it blank for the sheet's.`;
        return;
      }
    }
    const noteThresholdValue = noteThresholdInput.trim();
    if (noteThresholdValue !== '' && !LIMIT.test(noteThresholdValue)) {
      settingsError = 'Type the note threshold as a number with up to two decimals, or leave it blank for none.';
      return;
    }
    const reviewThresholdValue = reviewThresholdInput.trim();
    if (reviewThresholdValue !== '' && !LIMIT.test(reviewThresholdValue)) {
      settingsError = 'Type the review threshold as a number with up to two decimals, or leave it blank for none.';
      return;
    }
    if (!LIMIT.test(floorValue) && (floorTouched || floorValue !== '')) {
      settingsError = 'Type the floor as a number with up to two decimals.';
      return;
    }
    const termsValue = termsInput.trim();
    if (!DAYS.test(termsValue) && (termsTouched || termsValue !== '')) {
      settingsError = 'Type the terms as a whole number of days.';
      return;
    }
    for (const g of GRADES) {
      const v = (gradeTermsInput[g] ?? '').trim();
      if (v !== '' && !DAYS.test(v)) {
        settingsError = `Type grade ${g}'s terms as a whole number of days, or leave them blank for the sheet's terms.`;
        return;
      }
    }
    for (const g of GRADES) {
      const v = (gradeGraceInput[g] ?? '').trim();
      if (v !== '' && !DAYS.test(v)) {
        settingsError = `Type grade ${g}'s grace as a whole number of days, or leave it blank for none.`;
        return;
      }
    }
    const lateValue = lateInput.trim();
    if ((!PERCENT.test(lateValue) || Number(lateValue) > 100) && (lateTouched || lateValue !== '')) {
      settingsError = 'Type the late percent as a number from 0.00 to 100.00 with up to two decimals.';
      return;
    }
    const policyValue = policyInput.trim();
    if (policyValue !== '' && !DATE.test(policyValue)) {
      settingsError = 'Type the policy date as yyyy-mm-dd, or leave it blank for the sheet\'s today.';
      return;
    }
    const roundingValue = roundingInput.trim();
    if (roundingValue !== '' && !ROUNDING.includes(roundingValue)) {
      settingsError = 'Type the rounding mode as half-up or half-even, or leave it blank for none.';
      return;
    }
    const numberingValue = numberingInput.trim();
    if (numberingValue !== '' && !DATE.test(numberingValue)) {
      settingsError = 'Type the period numbering date as yyyy-mm-dd, or leave it blank for none.';
      return;
    }
    const graceValue = graceInput.trim();
    if (graceValue !== '' && !DAYS.test(graceValue)) {
      settingsError = 'Type the grace days as a whole number of days, or leave them blank for off.';
      return;
    }
    const escalateValue = escalateInput.trim();
    if (escalateValue !== '' && !DAYS.test(escalateValue)) {
      settingsError = 'Type the escalation gap as a whole number of days, or leave it blank for off.';
      return;
    }
    const maxOpenValue = maxOpenInput.trim();
    if (maxOpenValue !== '' && !DAYS.test(maxOpenValue)) {
      settingsError = 'Type the maximum of open claims as a whole number, or leave it blank for none.';
      return;
    }
    const proofKindsValue = proofKindsInput
      .split(',')
      .map((k) => k.trim())
      .join(',');
    if (proofKindsInput.trim() !== '' && !proofKindsValue.split(',').every((k) => PROOF_KINDS.includes(k))) {
      settingsError = 'Type the proof kinds as a comma separated list of receipt and photo, or leave them blank for none.';
      return;
    }
    const reviewSlaValue = reviewSlaInput.trim();
    if (reviewSlaValue !== '' && !DAYS.test(reviewSlaValue)) {
      settingsError = 'Type the review SLA as a whole number of days, or leave it blank for none.';
      return;
    }
    const pendingSlaValue = pendingSlaInput.trim();
    if (pendingSlaValue !== '' && !DAYS.test(pendingSlaValue)) {
      settingsError = 'Type the pending SLA as a whole number of days, or leave it blank for none.';
      return;
    }
    const scoreMidValue = scoreMidInput.trim();
    const scoreHighValue = scoreHighInput.trim();
    if ((scoreMidValue !== '' && !WHOLE.test(scoreMidValue)) || (scoreHighValue !== '' && !WHOLE.test(scoreHighValue))) {
      settingsError = 'Type each score threshold as a whole number, or leave it blank for none.';
      return;
    }
    const scoreLogValue = scoreLogInput.trim();
    if (scoreLogValue !== '' && scoreLogValue !== 'on') {
      settingsError = 'Type the score log as on, or leave it blank for off.';
      return;
    }
    const defaultGradeValue = defaultGradeInput.trim();
    if (defaultGradeValue !== '' && !grades.includes(defaultGradeValue)) {
      settingsError = "Type the default grade as one of the sheet's grades, or leave it blank for A.";
      return;
    }
    const fiscalValue = fiscalInput.trim();
    if ((fiscalTouched || fiscalValue !== '') && !(MONTH.test(fiscalValue) && Number(fiscalValue) >= 1 && Number(fiscalValue) <= 12)) {
      settingsError = 'Type the fiscal year start month as a whole number from 1 to 12.';
      return;
    }
    const entryValue = entryInput.trim();
    if (entryValue !== '' && !DATE.test(entryValue)) {
      settingsError = 'Type the entry date as yyyy-mm-dd, or leave it blank for off.';
      return;
    }
    const potValue = potInput.trim();
    if (potValue !== '' && !LIMIT.test(potValue)) {
      settingsError = 'Type the pot as a number with up to two decimals, or leave it blank for none.';
      return;
    }
    const alertValue = alertInput.trim();
    if (alertValue !== '' && !LIMIT.test(alertValue)) {
      settingsError = 'Type the alert threshold as a number with up to two decimals, or leave it blank for off.';
      return;
    }
    for (const a of ACTIONS) {
      const v = (permInput[a] ?? '').trim();
      if (v !== '' && !v.split(',').every((r) => ROLES.includes(r.trim().toLowerCase()))) {
        settingsError = `Type who may ${a} as roles (clerk, steward) separated by commas, or leave it blank for the standing rule.`;
        return;
      }
    }
    for (const key of DATED) {
      const from = (fromInput[key] ?? '').trim();
      if (from !== '' && !DATE.test(from)) {
        settingsError = 'Type a from-date as yyyy-mm-dd, or leave it blank for the sheet\'s today.';
        return;
      }
    }
    const dated = (key: string) => (fromInput[key] ?? '').trim() !== '';
    const changes: { key: string; value: string; from?: string }[] = [];
    if (limitTouched || dated('clerk-limit') || limit !== (clerkLimit ?? '')) changes.push({ key: 'clerk-limit', value: limit });
    for (const g of GRADES) {
      const v = (gradeLimitInput[g] ?? '').trim();
      if (gradeLimitTouched[g] || dated(`clerk-limit-${g}`) || v !== (gradeLimit[g] ?? '')) changes.push({ key: `clerk-limit-${g}`, value: v });
    }
    if (capTouched || dated('cap') || capValue !== cap) changes.push({ key: 'cap', value: capValue });
    if (thresholdTouched || dated('proof-threshold') || thresholdValue !== proofThreshold) changes.push({ key: 'proof-threshold', value: thresholdValue });
    for (const g of GRADES) {
      const v = (gradeThresholdInput[g] ?? '').trim();
      if (gradeThresholdTouched[g] || dated(`proof-threshold-${g}`) || v !== (gradeThreshold[g] ?? '')) changes.push({ key: `proof-threshold-${g}`, value: v });
    }
    if (noteThresholdTouched || dated('note-threshold') || noteThresholdValue !== noteThreshold) changes.push({ key: 'note-threshold', value: noteThresholdValue });
    if (reviewThresholdTouched || dated('review-threshold') || reviewThresholdValue !== reviewThreshold) changes.push({ key: 'review-threshold', value: reviewThresholdValue });
    if (floorValue !== '' && (floorTouched || dated('floor') || floorValue !== floor)) changes.push({ key: 'floor', value: floorValue });
    if (termsValue !== '' && (termsTouched || dated('terms') || Number(termsValue) !== terms)) changes.push({ key: 'terms', value: termsValue });
    for (const g of GRADES) {
      const v = (gradeTermsInput[g] ?? '').trim();
      if (gradeTermsTouched[g] || dated(`terms-${g}`) || v !== (gradeTerms[g] ?? '')) changes.push({ key: `terms-${g}`, value: v });
    }
    for (const g of GRADES) {
      const v = (gradeGraceInput[g] ?? '').trim();
      if (gradeGraceTouched[g] || dated(`grace-${g}`) || v !== (gradeGrace[g] ?? '')) changes.push({ key: `grace-${g}`, value: v });
    }
    if (lateValue !== '' && (lateTouched || dated('late-pct') || lateValue !== latePct)) changes.push({ key: 'late-pct', value: lateValue });
    if (policyTouched || policyValue !== policyDate) changes.push({ key: 'policy-date', value: policyValue });
    if (roundingTouched || dated('rounding') || roundingValue !== rounding) changes.push({ key: 'rounding', value: roundingValue });
    if (numberingTouched || numberingValue !== numberingFrom) changes.push({ key: 'period-numbering-from', value: numberingValue });
    if (graceTouched || graceValue !== graceDays) changes.push({ key: 'grace-days', value: graceValue });
    if (escalateTouched || escalateValue !== escalateAfter) changes.push({ key: 'escalate-after', value: escalateValue });
    if (maxOpenTouched || maxOpenValue !== maxOpen) changes.push({ key: 'max-open', value: maxOpenValue });
    if (proofKindsTouched || proofKindsValue !== proofKinds) changes.push({ key: 'proof-kinds', value: proofKindsInput.trim() === '' ? '' : proofKindsValue });
    if (reviewSlaTouched || reviewSlaValue !== reviewSla) changes.push({ key: 'review-sla', value: reviewSlaValue });
    if (pendingSlaTouched || pendingSlaValue !== pendingSla) changes.push({ key: 'pending-sla', value: pendingSlaValue });
    if (scoreMidTouched || scoreMidValue !== scoreMid) changes.push({ key: 'score-mid', value: scoreMidValue });
    if (scoreHighTouched || scoreHighValue !== scoreHigh) changes.push({ key: 'score-high', value: scoreHighValue });
    if (scoreLogTouched || scoreLogValue !== scoreLog) changes.push({ key: 'score-log', value: scoreLogValue });
    if (defaultGradeTouched || defaultGradeValue !== defaultGrade) changes.push({ key: 'default-grade', value: defaultGradeValue });
    if (fiscalValue !== '' && (fiscalTouched || Number(fiscalValue) !== fiscalStartMonth)) changes.push({ key: 'fiscal-start-month', value: fiscalValue });
    if (entryTouched || entryValue !== entryDate) changes.push({ key: 'entry-date', value: entryValue });
    if (potTouched || potValue !== pot) changes.push({ key: 'pot', value: potValue });
    if (alertTouched || alertValue !== alertThreshold) changes.push({ key: 'alert-threshold', value: alertValue });
    const parentValue = parentInput.trim();
    if (parentTouched || parentValue !== parent) changes.push({ key: 'parent', value: parentValue });
    for (const a of ACTIONS) {
      const v = (permInput[a] ?? '').trim();
      if (permTouched[a] || v !== (permissions[a] ?? '')) changes.push({ key: `perm-${a}`, value: v });
    }
    for (const change of changes) if (DATED.includes(change.key)) change.from = (fromInput[change.key] ?? '').trim();
    const path = base;
    settingsSaving = true;
    try {
      for (const change of changes) {
        const saved = await postJson<{ key: string; value: string }>(`${path}/settings`, change);
        if (path !== base) return;
        // The value shown is the one in force on the sheet's today, which a from-date after it leaves as it was.
        delete fromInput[saved.key];
        if (saved.key === 'clerk-limit') {
          clerkLimit = saved.value === '' ? null : saved.value;
          limitInput = saved.value;
          limitTouched = false;
        } else if (saved.key.startsWith('clerk-limit-')) {
          const g = saved.key.slice('clerk-limit-'.length);
          gradeLimit[g] = saved.value;
          gradeLimitInput[g] = saved.value;
          gradeLimitTouched[g] = false;
        } else if (saved.key === 'cap') {
          cap = saved.value;
          capInput = saved.value;
          capTouched = false;
        } else if (saved.key === 'proof-threshold') {
          proofThreshold = saved.value;
          thresholdInput = saved.value;
          thresholdTouched = false;
        } else if (saved.key.startsWith('proof-threshold-')) {
          const g = saved.key.slice('proof-threshold-'.length);
          gradeThreshold[g] = saved.value;
          gradeThresholdInput[g] = saved.value;
          gradeThresholdTouched[g] = false;
        } else if (saved.key === 'note-threshold') {
          noteThreshold = saved.value;
          noteThresholdInput = saved.value;
          noteThresholdTouched = false;
        } else if (saved.key === 'review-threshold') {
          reviewThreshold = saved.value;
          reviewThresholdInput = saved.value;
          reviewThresholdTouched = false;
        } else if (saved.key === 'terms') {
          terms = Number(saved.value);
          termsInput = saved.value;
          termsTouched = false;
        } else if (saved.key.startsWith('terms-')) {
          const g = saved.key.slice('terms-'.length);
          gradeTerms[g] = saved.value;
          gradeTermsInput[g] = saved.value;
          gradeTermsTouched[g] = false;
        } else if (saved.key.startsWith('grace-') && saved.key !== 'grace-days') {
          const g = saved.key.slice('grace-'.length);
          gradeGrace[g] = saved.value;
          gradeGraceInput[g] = saved.value;
          gradeGraceTouched[g] = false;
        } else if (saved.key === 'policy-date') {
          policyDate = saved.value;
          policyInput = saved.value;
          policyTouched = false;
        } else if (saved.key === 'rounding') {
          rounding = saved.value;
          roundingInput = saved.value;
          roundingTouched = false;
        } else if (saved.key === 'period-numbering-from') {
          numberingFrom = saved.value;
          numberingInput = saved.value;
          numberingTouched = false;
        } else if (saved.key === 'grace-days') {
          graceDays = saved.value;
          graceInput = saved.value;
          graceTouched = false;
        } else if (saved.key === 'escalate-after') {
          escalateAfter = saved.value;
          escalateInput = saved.value;
          escalateTouched = false;
        } else if (saved.key === 'max-open') {
          maxOpen = saved.value;
          maxOpenInput = saved.value;
          maxOpenTouched = false;
        } else if (saved.key === 'proof-kinds') {
          proofKinds = saved.value;
          proofKindsInput = saved.value;
          proofKindsTouched = false;
        } else if (saved.key === 'review-sla') {
          reviewSla = saved.value;
          reviewSlaInput = saved.value;
          reviewSlaTouched = false;
        } else if (saved.key === 'pending-sla') {
          pendingSla = saved.value;
          pendingSlaInput = saved.value;
          pendingSlaTouched = false;
        } else if (saved.key === 'score-mid') {
          scoreMid = saved.value;
          scoreMidInput = saved.value;
          scoreMidTouched = false;
        } else if (saved.key === 'score-log') {
          scoreLog = saved.value;
          scoreLogInput = saved.value;
          scoreLogTouched = false;
        } else if (saved.key === 'score-high') {
          scoreHigh = saved.value;
          scoreHighInput = saved.value;
          scoreHighTouched = false;
        } else if (saved.key === 'default-grade') {
          defaultGrade = saved.value;
          defaultGradeInput = saved.value;
          defaultGradeTouched = false;
        } else if (saved.key === 'fiscal-start-month') {
          fiscalStartMonth = Number(saved.value);
          fiscalInput = saved.value;
          fiscalTouched = false;
        } else if (saved.key === 'entry-date') {
          entryDate = saved.value;
          entryInput = saved.value;
          entryTouched = false;
        } else if (saved.key === 'parent') {
          parent = saved.value;
          parentInput = saved.value;
          parentTouched = false;
        } else if (saved.key === 'alert-threshold') {
          alertThreshold = saved.value;
          alertInput = saved.value;
          alertTouched = false;
        } else if (saved.key === 'pot') {
          pot = saved.value;
          potInput = saved.value;
          potTouched = false;
        } else if (saved.key.startsWith('perm-')) {
          const a = saved.key.slice('perm-'.length);
          permissions[a] = saved.value;
          permInput[a] = saved.value;
          permTouched[a] = false;
        } else if (saved.key === 'late-pct') {
          latePct = saved.value;
          lateInput = saved.value;
          lateTouched = false;
        } else {
          floor = saved.value;
          floorInput = saved.value;
          floorTouched = false;
        }
      }
      // Re-read the recorded values, which the claims' figures follow.
      if (changes.length > 0) {
        const s = await getJson<Settings>(`${path}/settings`);
        if (path === base) apply(s);
      }
    } catch {
      if (path === base) settingsError = 'The settings could not be saved.';
    } finally {
      settingsSaving = false;
    }
  }

  async function saveRole(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (roleSaving) return;
    roleError = '';
    const user = roleUser.trim();
    const role = roleValue.trim().toLowerCase();
    if (!user) {
      roleError = 'Type a user name.';
      return;
    }
    if (!ASSIGNABLE.includes(role)) {
      roleError = 'A role is clerk, steward, viewer or restricted.';
      return;
    }
    const path = base;
    roleSaving = true;
    try {
      const saved = await postJson<Role>(`${path}/roles`, { user, role });
      if (path === base) {
        roles = [...roles.filter((r) => r.user !== saved.user), saved].sort((a, b) => a.user.localeCompare(b.user));
        roleUser = '';
        roleValue = '';
      }
    } catch {
      if (path === base) roleError = 'The role could not be set.';
    } finally {
      roleSaving = false;
    }
  }
</script>

{#snippet fromField(key: string)}
  <label>
    from
    <input
      data-testid="setting-{key}-from"
      placeholder="blank: today"
      bind:value={fromInput[key]}
      onbeforeinput={() => (settingsError = '')}
      oninput={() => (settingsError = '')}
    />
  </label>
{/snippet}

<section data-testid="settings">
  <h2>Settings</h2>
  <p>Policy version: <strong data-testid="policy-version">{policyVersion}</strong></p>
  <PolicyVersions {sheetId} {loaded} />
  <p>Parent sheet: <strong data-testid="sheet-parent">{parent}</strong>{parent === '' ? ' none' : ''}</p>

  <form data-testid="settings-form" onsubmit={saveSettings}>
    <label>
      Clerk limit
      <input
        data-testid="setting-clerk-limit"
        inputmode="decimal"
        placeholder="blank: no limit"
        bind:value={limitInput}
        onbeforeinput={() => {
          // also when clearing a field that is already blank, which changes no value
          settingsError = '';
          limitTouched = true;
        }}
        oninput={() => {
          settingsError = '';
          limitTouched = true;
        }}
      />
    </label>
    <span>Now: <strong data-testid="setting-clerk-limit-current">{fig(clerkLimit ?? '')}</strong>{clerkLimit === null ? 'no limit' : ''}</span>
    {@render fromField('clerk-limit')}
    {#each GRADES as g (g)}
      <label>
        Clerk limit for grade {g}
        <input
          data-testid="setting-clerk-limit-{g}"
          inputmode="decimal"
          placeholder="blank: the sheet's"
          bind:value={gradeLimitInput[g]}
          onbeforeinput={() => {
            // also when clearing a field that is already blank, which changes no value
            settingsError = '';
            gradeLimitTouched[g] = true;
          }}
          oninput={() => {
            settingsError = '';
            gradeLimitTouched[g] = true;
          }}
        />
      </label>
      <span>Now: <strong data-testid="setting-clerk-limit-{g}-current">{fig(gradeLimit[g] ?? '')}</strong>{(gradeLimit[g] ?? '') === '' ? "the sheet's" : ''}</span>
      {@render fromField(`clerk-limit-${g}`)}
    {/each}
    <label>
      Cap
      <input
        data-testid="setting-cap"
        inputmode="decimal"
        placeholder="blank: no cap"
        bind:value={capInput}
        onbeforeinput={() => {
          // also when clearing a field that is already blank, which changes no value
          settingsError = '';
          capTouched = true;
        }}
        oninput={() => {
          settingsError = '';
          capTouched = true;
        }}
      />
    </label>
    <span>Now: <strong data-testid="setting-cap-current">{fig(cap)}</strong>{cap === '' ? 'no cap' : ''}</span>
    {@render fromField('cap')}
    <label>
      Proof threshold
      <input
        data-testid="setting-proof-threshold"
        inputmode="decimal"
        placeholder="blank: none"
        bind:value={thresholdInput}
        onbeforeinput={() => {
          // also when clearing a field that is already blank, which changes no value
          settingsError = '';
          thresholdTouched = true;
        }}
        oninput={() => {
          settingsError = '';
          thresholdTouched = true;
        }}
      />
    </label>
    <span>Now: <strong data-testid="setting-proof-threshold-current">{fig(proofThreshold)}</strong>{proofThreshold === '' ? 'none' : ''}</span>
    {@render fromField('proof-threshold')}
    {#each GRADES as g (g)}
      <label>
        Proof threshold for grade {g}
        <input
          data-testid="setting-proof-threshold-{g}"
          inputmode="decimal"
          placeholder="blank: the sheet's"
          bind:value={gradeThresholdInput[g]}
          onbeforeinput={() => {
            // also when clearing a field that is already blank, which changes no value
            settingsError = '';
            gradeThresholdTouched[g] = true;
          }}
          oninput={() => {
            settingsError = '';
            gradeThresholdTouched[g] = true;
          }}
        />
      </label>
      <span>Now: <strong data-testid="setting-proof-threshold-{g}-current">{fig(gradeThreshold[g] ?? '')}</strong>{(gradeThreshold[g] ?? '') === '' ? "the sheet's" : ''}</span>
      {@render fromField(`proof-threshold-${g}`)}
    {/each}
    <label>
      Note threshold
      <input
        data-testid="setting-note-threshold"
        inputmode="decimal"
        placeholder="blank: none"
        bind:value={noteThresholdInput}
        onbeforeinput={() => {
          // also when clearing a field that is already blank, which changes no value
          settingsError = '';
          noteThresholdTouched = true;
        }}
        oninput={() => {
          settingsError = '';
          noteThresholdTouched = true;
        }}
      />
    </label>
    <span>Now: <strong data-testid="setting-note-threshold-current">{fig(noteThreshold)}</strong>{noteThreshold === '' ? 'none' : ''}</span>
    {@render fromField('note-threshold')}
    <label>
      Review threshold
      <input
        data-testid="setting-review-threshold"
        inputmode="decimal"
        placeholder="blank: none"
        bind:value={reviewThresholdInput}
        onbeforeinput={() => {
          // also when clearing a field that is already blank, which changes no value
          settingsError = '';
          reviewThresholdTouched = true;
        }}
        oninput={() => {
          settingsError = '';
          reviewThresholdTouched = true;
        }}
      />
    </label>
    <span>Now: <strong data-testid="setting-review-threshold-current">{fig(reviewThreshold)}</strong>{reviewThreshold === '' ? 'none' : ''}</span>
    {@render fromField('review-threshold')}
    <label>
      Floor
      <input
        data-testid="setting-floor"
        inputmode="decimal"
        placeholder="least live due"
        bind:value={floorInput}
        onbeforeinput={() => {
          // also when clearing a field that is already blank, which changes no value
          settingsError = '';
          floorTouched = true;
        }}
        oninput={() => {
          settingsError = '';
          floorTouched = true;
        }}
      />
    </label>
    <span>Now: <strong data-testid="setting-floor-current">{fig(floor)}</strong></span>
    {@render fromField('floor')}
    <label>
      Terms (days)
      <input
        data-testid="setting-terms"
        inputmode="numeric"
        placeholder="days to pay"
        bind:value={termsInput}
        onbeforeinput={() => {
          // also when clearing a field that is already blank, which changes no value
          settingsError = '';
          termsTouched = true;
        }}
        oninput={() => {
          settingsError = '';
          termsTouched = true;
        }}
      />
    </label>
    <span>Now: <strong data-testid="setting-terms-current">{terms}</strong></span>
    {@render fromField('terms')}
    {#each GRADES as g (g)}
      <label>
        Terms for grade {g} (days)
        <input
          data-testid="setting-terms-{g}"
          inputmode="numeric"
          placeholder="blank: the sheet's terms"
          bind:value={gradeTermsInput[g]}
          onbeforeinput={() => {
            // also when clearing a field that is already blank, which changes no value
            settingsError = '';
            gradeTermsTouched[g] = true;
          }}
          oninput={() => {
            settingsError = '';
            gradeTermsTouched[g] = true;
          }}
        />
      </label>
      <span>Now: <strong data-testid="setting-terms-{g}-current">{gradeTerms[g] ?? ''}</strong>{(gradeTerms[g] ?? '') === '' ? "the sheet's terms" : ''}</span>
      {@render fromField(`terms-${g}`)}
    {/each}
    <label>
      Late percent
      <input
        data-testid="setting-late-pct"
        inputmode="decimal"
        placeholder="per 30 days overdue"
        bind:value={lateInput}
        onbeforeinput={() => {
          // also when clearing a field that is already blank, which changes no value
          settingsError = '';
          lateTouched = true;
        }}
        oninput={() => {
          settingsError = '';
          lateTouched = true;
        }}
      />
    </label>
    <span>Now: <strong data-testid="setting-late-pct-current">{fig(latePct)}</strong></span>
    {@render fromField('late-pct')}
    {#each GRADES as g (g)}
      <label>
        Grace for grade {g} (days)
        <input
          data-testid="setting-grace-{g}"
          inputmode="numeric"
          placeholder="blank: none"
          bind:value={gradeGraceInput[g]}
          onbeforeinput={() => {
            // also when clearing a field that is already blank, which changes no value
            settingsError = '';
            gradeGraceTouched[g] = true;
          }}
          oninput={() => {
            settingsError = '';
            gradeGraceTouched[g] = true;
          }}
        />
      </label>
      <span>Now: <strong data-testid="setting-grace-{g}-current">{fig(gradeGrace[g] ?? '')}</strong>{(gradeGrace[g] ?? '') === '' ? 'none' : ''}</span>
      {@render fromField(`grace-${g}`)}
    {/each}
    <label>
      Policy date
      <input
        data-testid="setting-policy-date"
        placeholder="blank: the sheet's today"
        bind:value={policyInput}
        onbeforeinput={() => {
          // also when clearing a field that is already blank, which changes no value
          settingsError = '';
          policyTouched = true;
        }}
        oninput={() => {
          settingsError = '';
          policyTouched = true;
        }}
      />
    </label>
    <span>Now: <strong data-testid="setting-policy-date-current">{policyDate}</strong>{policyDate === '' ? "the sheet's today" : ''}</span>
    <label>
      Rounding mode
      <input
        data-testid="setting-rounding"
        placeholder="half-up, half-even; blank: by the policy date"
        bind:value={roundingInput}
        onbeforeinput={() => {
          // also when clearing a field that is already blank, which changes no value
          settingsError = '';
          roundingTouched = true;
        }}
        oninput={() => {
          settingsError = '';
          roundingTouched = true;
        }}
      />
    </label>
    <span>Now: <strong data-testid="setting-rounding-current">{rounding}</strong></span>
    {@render fromField('rounding')}
    <label>
      Period numbering from
      <input
        data-testid="setting-period-numbering-from"
        placeholder="blank: off"
        bind:value={numberingInput}
        onbeforeinput={() => {
          // also when clearing a field that is already blank, which changes no value
          settingsError = '';
          numberingTouched = true;
        }}
        oninput={() => {
          settingsError = '';
          numberingTouched = true;
        }}
      />
    </label>
    <span>Now: <strong data-testid="setting-period-numbering-from-current">{numberingFrom}</strong>{numberingFrom === '' ? 'off' : ''}</span>
    <label>
      Grace days
      <input
        data-testid="setting-grace-days"
        placeholder="blank: off"
        bind:value={graceInput}
        onbeforeinput={() => {
          // also when clearing a field that is already blank, which changes no value
          settingsError = '';
          graceTouched = true;
        }}
        oninput={() => {
          settingsError = '';
          graceTouched = true;
        }}
      />
    </label>
    <span>Now: <strong data-testid="setting-grace-days-current">{graceDays}</strong>{graceDays === '' ? 'off' : ''}</span>
    <label>
      Escalate after (days)
      <input
        data-testid="setting-escalate-after"
        placeholder="blank: off"
        bind:value={escalateInput}
        onbeforeinput={() => {
          // also when clearing a field that is already blank, which changes no value
          settingsError = '';
          escalateTouched = true;
        }}
        oninput={() => {
          settingsError = '';
          escalateTouched = true;
        }}
      />
    </label>
    <span>Now: <strong data-testid="setting-escalate-after-current">{escalateAfter}</strong>{escalateAfter === '' ? 'off' : ''}</span>
    <label>
      Max open claims per person
      <input
        data-testid="setting-max-open"
        placeholder="blank: none"
        bind:value={maxOpenInput}
        onbeforeinput={() => {
          // also when clearing a field that is already blank, which changes no value
          settingsError = '';
          maxOpenTouched = true;
        }}
        oninput={() => {
          settingsError = '';
          maxOpenTouched = true;
        }}
      />
    </label>
    <span>Now: <strong data-testid="setting-max-open-current">{maxOpen}</strong>{maxOpen === '' ? 'none' : ''}</span>
    <label>
      Proof kinds
      <input
        data-testid="setting-proof-kinds"
        placeholder="e.g. receipt,photo; blank: none"
        bind:value={proofKindsInput}
        onbeforeinput={() => {
          settingsError = '';
          proofKindsTouched = true;
        }}
        oninput={() => {
          settingsError = '';
          proofKindsTouched = true;
        }}
      />
    </label>
    <span>Now: <strong data-testid="setting-proof-kinds-current">{proofKinds}</strong>{proofKinds === '' ? 'none' : ''}</span>
    <label>
      Review SLA (days)
      <input
        data-testid="setting-review-sla"
        placeholder="blank: none"
        bind:value={reviewSlaInput}
        onbeforeinput={() => {
          // also when clearing a field that is already blank, which changes no value
          settingsError = '';
          reviewSlaTouched = true;
        }}
        oninput={() => {
          settingsError = '';
          reviewSlaTouched = true;
        }}
      />
    </label>
    <span>Now: <strong data-testid="setting-review-sla-current">{reviewSla}</strong>{reviewSla === '' ? 'none' : ''}</span>
    <label>
      Pending SLA (days)
      <input
        data-testid="setting-pending-sla"
        placeholder="blank: none"
        bind:value={pendingSlaInput}
        onbeforeinput={() => {
          // also when clearing a field that is already blank, which changes no value
          settingsError = '';
          pendingSlaTouched = true;
        }}
        oninput={() => {
          settingsError = '';
          pendingSlaTouched = true;
        }}
      />
    </label>
    <span>Now: <strong data-testid="setting-pending-sla-current">{pendingSla}</strong>{pendingSla === '' ? 'none' : ''}</span>
    <label>
      Score mid threshold
      <input
        data-testid="setting-score-mid"
        placeholder="blank: none"
        bind:value={scoreMidInput}
        onbeforeinput={() => {
          // also when clearing a field that is already blank, which changes no value
          settingsError = '';
          scoreMidTouched = true;
        }}
        oninput={() => {
          settingsError = '';
          scoreMidTouched = true;
        }}
      />
    </label>
    <span>Now: <strong data-testid="setting-score-mid-current">{scoreMid}</strong>{scoreMid === '' ? 'none' : ''}</span>
    <label>
      Score high threshold
      <input
        data-testid="setting-score-high"
        placeholder="blank: none"
        bind:value={scoreHighInput}
        onbeforeinput={() => {
          // also when clearing a field that is already blank, which changes no value
          settingsError = '';
          scoreHighTouched = true;
        }}
        oninput={() => {
          settingsError = '';
          scoreHighTouched = true;
        }}
      />
    </label>
    <span>Now: <strong data-testid="setting-score-high-current">{scoreHigh}</strong>{scoreHigh === '' ? 'none' : ''}</span>
    <label>
      Score log
      <input
        data-testid="setting-score-log"
        placeholder="on, or blank: off"
        bind:value={scoreLogInput}
        onbeforeinput={() => {
          // also when clearing a field that is already blank, which changes no value
          settingsError = '';
          scoreLogTouched = true;
        }}
        oninput={() => {
          settingsError = '';
          scoreLogTouched = true;
        }}
      />
    </label>
    <span>Now: <strong data-testid="setting-score-log-current">{scoreLog}</strong>{scoreLog === '' ? 'off' : ''}</span>
    <label>
      Default grade
      <input
        data-testid="setting-default-grade"
        placeholder="blank: A"
        bind:value={defaultGradeInput}
        onbeforeinput={() => {
          // also when clearing a field that is already blank, which changes no value
          settingsError = '';
          defaultGradeTouched = true;
        }}
        oninput={() => {
          settingsError = '';
          defaultGradeTouched = true;
        }}
      />
    </label>
    <span>Now: <strong data-testid="setting-default-grade-current">{defaultGrade}</strong>{defaultGrade === '' ? 'A' : ''}</span>
    <label>
      Fiscal year start month
      <input
        data-testid="setting-fiscal-start-month"
        inputmode="numeric"
        placeholder="1 to 12"
        bind:value={fiscalInput}
        onbeforeinput={() => {
          // also when clearing a field that is already blank, which changes no value
          settingsError = '';
          fiscalTouched = true;
        }}
        oninput={() => {
          settingsError = '';
          fiscalTouched = true;
        }}
      />
    </label>
    <span>Now: <strong data-testid="setting-fiscal-start-month-current">{fiscalStartMonth}</strong></span>
    <label>
      Entry date
      <input
        data-testid="setting-entry-date"
        placeholder="blank: off"
        bind:value={entryInput}
        onbeforeinput={() => {
          // also when clearing a field that is already blank, which changes no value
          settingsError = '';
          entryTouched = true;
        }}
        oninput={() => {
          settingsError = '';
          entryTouched = true;
        }}
      />
    </label>
    <span>Now: <strong data-testid="setting-entry-date-current">{entryDate}</strong>{entryDate === '' ? "off: the sheet's today" : ''}</span>
    <label>
      Pot
      <input
        data-testid="setting-pot"
        inputmode="decimal"
        placeholder="blank: none"
        bind:value={potInput}
        onbeforeinput={() => {
          // also when clearing a field that is already blank, which changes no value
          settingsError = '';
          potTouched = true;
        }}
        oninput={() => {
          settingsError = '';
          potTouched = true;
        }}
      />
    </label>
    <span>Now: <strong data-testid="setting-pot-current">{fig(pot)}</strong>{pot === '' ? 'none' : ''}</span>
    <label>
      Alert threshold
      <input
        data-testid="setting-alert-threshold"
        inputmode="decimal"
        placeholder="blank: off"
        bind:value={alertInput}
        onbeforeinput={() => {
          // also when clearing a field that is already blank, which changes no value
          settingsError = '';
          alertTouched = true;
        }}
        oninput={() => {
          settingsError = '';
          alertTouched = true;
        }}
      />
    </label>
    <span>Now: <strong data-testid="setting-alert-threshold-current">{fig(alertThreshold)}</strong>{alertThreshold === '' ? 'off' : ''}</span>
    <label>
      Parent sheet
      <input
        data-testid="setting-parent"
        placeholder="blank: none"
        bind:value={parentInput}
        onbeforeinput={() => {
          // also when clearing a field that is already blank, which changes no value
          settingsError = '';
          parentTouched = true;
        }}
        oninput={() => {
          settingsError = '';
          parentTouched = true;
        }}
      />
    </label>
    <span>Now: <strong data-testid="setting-parent-current">{parent}</strong>{parent === '' ? 'none' : ''}</span>
    <h3>Who may</h3>
    {#each ACTIONS as a (a)}
      <label>
        {a}
        <input
          data-testid="setting-perm-{a}"
          placeholder="blank: {STANDING[a]}"
          bind:value={permInput[a]}
          onbeforeinput={() => {
            // also when clearing a field that is already blank, which changes no value
            settingsError = '';
            permTouched[a] = true;
          }}
          oninput={() => {
            settingsError = '';
            permTouched[a] = true;
          }}
        />
      </label>
      <span>Now: <strong data-testid="setting-perm-{a}-current">{permissions[a] ?? ''}</strong>{(permissions[a] ?? '') === '' ? STANDING[a] : ''}</span>
    {/each}
    <button type="submit" data-testid="settings-save" disabled={settingsSaving}>Save settings</button>
    {#if settingsError}<p data-testid="settings-error">{settingsError}</p>{/if}
  </form>

  <h3>Roles</h3>
  <form data-testid="role-form" onsubmit={saveRole}>
    <label>
      User
      <input data-testid="role-form-user" bind:value={roleUser} oninput={() => (roleError = '')} />
    </label>
    <label>
      Role
      <input data-testid="role-form-role" list="role-options" placeholder="clerk or steward" bind:value={roleValue} oninput={() => (roleError = '')} />
      <datalist id="role-options">
        {#each ROLES as r (r)}<option value={r}></option>{/each}
      </datalist>
    </label>
    <button type="submit" data-testid="role-form-submit" disabled={roleSaving}>Set role</button>
    {#if roleError}<p data-testid="role-form-error">{roleError}</p>{/if}
  </form>

  <p>Anyone not listed is a clerk.</p>
  <ul data-testid="role-rows">
    {#each roles as r (r.user)}
      <li data-testid="role-row-{r.user}"><span>{r.user}</span>: <span data-testid="role-value">{r.role}</span></li>
    {/each}
  </ul>
</section>
