<script lang="ts" module>
  /** A user's role on the sheet (clerk, steward or viewer); any name not listed is a clerk. */
  export type Role = { user: string; role: string };

  /** The sheet's settings: the roles set, the clerk limit ("1.50"; null: no limit) and the floor
   *  ("1.00": no live due is below it) and the terms (business days: a claim is due by the terms-th business day after its date). */
  export type SheetSettings = { roles: Role[]; clerkLimit: string | null; floor: string; terms: number;
    /** The late percent ("0.00"): an overdue claim gains it of its figure every full 30 days. */
    latePct: string;
    /** The policy date (YYYY-MM-DD; '' when blank: the sheet's today). A claim dated before it
     *  rounds half up, on or after it half to even. */
    policyDate: string;
    /** Period numbering from (YYYY-MM-DD; '' when off). While set and the sheet's today is on or
     *  after it, a claim opened is numbered within its period (P2-1; X-1 for no period). */
    periodNumberingFrom: string;
    /** The entry date (YYYY-MM-DD; '' when blank: off). While set, a new claim with no date given
     *  is dated it instead of the sheet's today. */
    entryDate: string;
    /** The grace days (whole days; '' when off). When the sheet's today is changed, every open
     *  period whose to-date plus these is before the new today is closed. */
    graceDays: string;
    /** The pot ("10.00"; '' when blank: none), not dated: each balanced pool's members share it. */
    pot: string;
    /** The alert threshold ("2.50"; '' when blank: off), not dated: a person whose due-total
     *  crosses above it in a change is recorded with an ALERT line. */
    alertThreshold: string;
    /** The proof kinds ("receipt,photo"; '' when blank: none), not dated: while set, a claim above the
     *  proof threshold needs a proof of each listed kind to be settled or approved. */
    proofKinds: string;
    /** The default grade (A, B or C; '' when blank: A), not dated: the grade a person added by the
     *  quick-add bar, or by an import line with a blank grade, is given. */
    defaultGrade: string;
    /** The escalation gap (whole days; '' when blank: off), not dated: reminding a claim whose
     *  previous reminder was at least this many days before the sheet's today escalates it. */
    escalateAfter: string;
    /** The score thresholds (whole numbers; '' when blank), not dated: while both are set each
     *  person shows a band, HIGH at or above the high one, MID at or above the mid one, else LOW. */
    scoreMid: string;
    scoreHigh: string;
    /** The score log switch ('on', or '' when blank: off), not dated: while on, changing the sheet's
     *  today records each person's score as it stood on the day being left. */
    scoreLog: string;
    /** The review SLA (whole days; '' when blank: none), not dated: a REVIEW claim whose review day
     *  (the sheet's today on which it went to REVIEW) plus these is before the sheet's today is late. */
    reviewSla: string;
    /** The maximum of open claims per person (a whole number; '' when blank: none), not dated: opening
     *  a claim is refused while its person already has that many OPEN or PENDING claims. */
    maxOpen: string;
    /** The pending SLA (whole days; '' when blank: none), not dated: a PENDING claim whose pending day
     *  (the sheet's today on which it last went to PENDING) plus these is before the sheet's today is late. */
    pendingSla: string;
    /** The fiscal year start month (1 to 12; 1 unless set), not dated: a fiscal year FY<yyyy> runs
     *  from the first of that month in calendar year yyyy for twelve months. */
    fiscalStartMonth: number;
    /** The parent sheet's id ('' when none), not dated: a grade with no rate in force on a date on
     *  this sheet takes the parent's rate for it (then its parent's, up to three levels up). */
    parent: string;
    /** Each grade's own terms in days ('' when the grade uses the sheet's terms). */
    gradeTerms: Record<string, string>;
    /** Each grade's grace in days in force on the sheet's today ('' when none): a claim whose person's
     *  grade in force on its date has a grace in force on that date is overdue only once its due-by plus
     *  the grace is before the sheet's today (dated, grace-A..C). */
    gradeGrace: Record<string, string>;
    /** The cap ("8.00"; '' when blank: none): a person's due-total is at most it. */
    cap: string;
    /** The proof threshold in force on the sheet's today ('' when blank: none). */
    proofThreshold: string;
    /** Each grade's proof threshold in force on the sheet's today ('' when none): a claim whose person's
     *  grade in force on its date has one in force on that date uses it instead of the sheet's
     *  (dated, proof-threshold-A..C). */
    gradeProofThreshold: Record<string, string>;
    /** Each grade's clerk limit in force on the sheet's today ('' when none): a claim whose person's
     *  grade (on the sheet's today) has one uses it instead of the sheet's (dated, clerk-limit-A..C). */
    gradeClerkLimit: Record<string, string>;
    /** The note threshold in force on the sheet's today ('' when blank: none): a claim whose due is
     *  above the one in force on its date cannot be opened with an empty note. */
    noteThreshold: string;
    /** The review threshold in force on the sheet's today ('' when blank: none): a claim whose due is
     *  above the one in force on its date goes to REVIEW when opened (dated, review-threshold). */
    reviewThreshold: string;
    /** The rounding mode in force on the sheet's today ('half-up', 'half-even'; '' when none: a claim
     *  rounds by the policy date). Dated: a claim rounds by the mode in force on its date. */
    rounding: string;
    /** Each dated setting's recorded values by key (floor, late-pct, terms, terms-A..C, clerk-limit,
     *  cap), oldest from-date first; a null value is a blank. */
    history: Record<string, DatedValue[]>;
    /** The permission matrix: each action's roles as a comma separated list ('' when blank: the
     *  standing rule, open, settle, void and close by clerk and steward; reassign and reopen by steward). */
    permissions: Record<string, string>;
    /** The policy versions (a change to rounding, floor, cap, terms, late-pct or clerk-limit each), in
     *  the order made, numbered from 1; `from` is the date it holds from (null: always). */
    policyVersions?: PolicyVersion[] };

  /** A policy version: its number, the setting it changed, its from-date (null: counts always) and the value it set ('' when blank). */
  export type PolicyVersion = { version: number; key: string; from: string | null; value: string };

  /** The policy version in force on a date: how many versions hold from on or before it (one with no from-date counts always). */
  export function policyVersionOn(settings: SheetSettings | null, date: string | null): number {
    return (settings?.policyVersions ?? []).filter((v) => v.from === null || (date !== null && v.from <= date)).length;
  }

  /** A dated setting's value recorded from a date (null: blank). */
  export type DatedValue = { from: string; value: string | null };

  /** A dated setting's value in force on a date: the latest from-date on or before it, else (or when
   *  that value is blank) `start`, the sheet's starting value. */
  export function settingOn(settings: SheetSettings, key: string, date: string | null, start: string): string {
    let found: string | null = null;
    for (const v of settings.history[key] ?? []) {
      if (date !== null && v.from <= date) found = v.value;
    }
    return found ?? start;
  }

  /** The grades that may have terms of their own. */
  const GRADES = ['A', 'B', 'C'] as const;

  /** The actions of the permission matrix, with the roles each takes when its entry is blank. */
  const PERMISSIONS = [
    { action: 'open', standing: 'clerk,steward' },
    { action: 'settle', standing: 'clerk,steward' },
    { action: 'void', standing: 'clerk,steward' },
    { action: 'reassign', standing: 'steward' },
    { action: 'close', standing: 'clerk,steward' },
    { action: 'reopen', standing: 'steward' },
    { action: 'today', standing: 'clerk,steward' },
  ] as const;

  /** Whether a typed permission entry is blank or a comma separated list of clerk and steward. */
  function validRoles(text: string): boolean {
    return text === '' || text.split(',').every((r) => r.trim() === 'clerk' || r.trim() === 'steward');
  }
</script>

<script lang="ts">
  import { getJson, putJson } from '../api/http';
  import { validRate, figure } from '../money';
  import { session, figureDay } from '../session.svelte';
  import Delegations from './Delegations.svelte';
  import Holidays from './Holidays.svelte';

  /** Whether a typed date is a real calendar date as YYYY-MM-DD. */
  function validDate(text: string): boolean {
    if (!/^\d{4}-\d{2}-\d{2}$/.test(text)) return false;
    const parsed = new Date(`${text}T00:00:00Z`);
    return !Number.isNaN(parsed.getTime()) && parsed.toISOString().slice(0, 10) === text;
  }

  let {
    sheet,
    onsettings,
    onholiday,
  }: {
    sheet: string;
    /** Told the settings in force each time they are loaded or saved. */
    onsettings: (settings: SheetSettings) => void;
    /** Told once a holiday is added. */
    onholiday?: () => void;
  } = $props();

  let settings = $state<SheetSettings>({ roles: [], clerkLimit: null, floor: '1.00', terms: 14, latePct: '0.00', policyDate: '',
    periodNumberingFrom: '', entryDate: '', graceDays: '', pot: '', alertThreshold: '', proofKinds: '', defaultGrade: '', escalateAfter: '', scoreMid: '', scoreHigh: '', scoreLog: '', reviewSla: '', maxOpen: '', pendingSla: '', fiscalStartMonth: 1, parent: '', gradeTerms: { A: '', B: '', C: '' }, gradeGrace: { A: '', B: '', C: '' }, gradeProofThreshold: { A: '', B: '', C: '' }, gradeClerkLimit: { A: '', B: '', C: '' }, cap: '', proofThreshold: '', noteThreshold: '', reviewThreshold: '', rounding: '', history: {}, permissions: {} });
  let loadError = $state('');

  let roleUser = $state('');
  let roleValue = $state('');
  let roleError = $state('');
  let roleSaving = $state(false);

  let clerkLimit = $state('');
  let floor = $state('');
  /** Which settings were touched (focused or typed in) since the last load or save: only those are
   *  saved, so a blank typed over a blank still saves. */
  let clerkLimitTyped = $state(false);
  let floorTyped = $state(false);
  let terms = $state('');
  let termsTyped = $state(false);
  let latePct = $state('');
  let latePctTyped = $state(false);
  let policyDate = $state('');
  let policyDateTyped = $state(false);
  let entryDate = $state('');
  let entryDateTyped = $state(false);
  let periodNumberingFrom = $state('');
  let periodNumberingFromTyped = $state(false);
  let graceDays = $state('');
  let graceDaysTyped = $state(false);
  let pot = $state('');
  let potTyped = $state(false);
  let alertThreshold = $state('');
  let alertThresholdTyped = $state(false);
  let proofKinds = $state('');
  let proofKindsTyped = $state(false);
  let defaultGrade = $state('');
  let defaultGradeTyped = $state(false);
  let escalateAfter = $state('');
  let escalateAfterTyped = $state(false);
  let scoreMid = $state('');
  let scoreMidTyped = $state(false);
  let scoreHigh = $state('');
  let scoreHighTyped = $state(false);
  let scoreLog = $state('');
  let scoreLogTyped = $state(false);
  let reviewSla = $state('');
  let reviewSlaTyped = $state(false);
  let maxOpen = $state('');
  let maxOpenTyped = $state(false);
  let pendingSla = $state('');
  let pendingSlaTyped = $state(false);
  let fiscalStartMonth = $state('');
  let fiscalStartMonthTyped = $state(false);
  let parent = $state('');
  let parentTyped = $state(false);
  let cap = $state('');
  let capTyped = $state(false);
  let proofThreshold = $state('');
  let proofThresholdTyped = $state(false);
  let noteThreshold = $state('');
  let noteThresholdTyped = $state(false);
  let reviewThreshold = $state('');
  let reviewThresholdTyped = $state(false);
  let rounding = $state('');
  let roundingTyped = $state(false);
  /** Each grade's own terms as typed, and which were touched since the last load or save. */
  let gradeTerms = $state<Record<string, string>>({ A: '', B: '', C: '' });
  let gradeTermsTyped = $state<Record<string, boolean>>({});
  /** Each grade's grace as typed, and which were touched since the last load or save. */
  let gradeGrace = $state<Record<string, string>>({ A: '', B: '', C: '' });
  let gradeGraceTyped = $state<Record<string, boolean>>({});
  let gradeThreshold = $state<Record<string, string>>({ A: '', B: '', C: '' });
  let gradeThresholdTyped = $state<Record<string, boolean>>({});
  /** Each grade's clerk limit as typed, and which were touched since the last load or save. */
  let gradeLimit = $state<Record<string, string>>({ A: '', B: '', C: '' });
  let gradeLimitTyped = $state<Record<string, boolean>>({});
  /** Each permission entry as typed, and which were touched since the last load or save. */
  let permissions = $state<Record<string, string>>({});
  let permissionsTyped = $state<Record<string, boolean>>({});
  /** The from-date typed for each dated setting, by key ('' or absent: the sheet's today). */
  let fromDates = $state<Record<string, string>>({});
  let settingsError = $state('');
  let settingsSaving = $state(false);

  /** Each dated setting's value in force on the sheet's today, as the panel shows it ('' for a key
   *  with no starting value and nothing recorded on or before today). */
  const current = $derived({
    clerkLimit: settingOn(settings, 'clerk-limit', figureDay(), ''),
    gradeLimit: Object.fromEntries(GRADES.map((g) => [g, settingOn(settings, `clerk-limit-${g}`, figureDay(), '')])) as Record<string, string>,
    floor: settingOn(settings, 'floor', figureDay(), '1.00'),
    terms: settingOn(settings, 'terms', figureDay(), '14'),
    latePct: settingOn(settings, 'late-pct', figureDay(), '0.00'),
    cap: settingOn(settings, 'cap', figureDay(), ''),
    proofThreshold: settingOn(settings, 'proof-threshold', figureDay(), ''),
    noteThreshold: settingOn(settings, 'note-threshold', figureDay(), ''),
    reviewThreshold: settingOn(settings, 'review-threshold', figureDay(), ''),
    rounding: settingOn(settings, 'rounding', figureDay(), ''),
    gradeTerms: Object.fromEntries(GRADES.map((g) => [g, settingOn(settings, `terms-${g}`, figureDay(), '')])) as Record<string, string>,
    gradeGrace: Object.fromEntries(GRADES.map((g) => [g, settingOn(settings, `grace-${g}`, figureDay(), '')])) as Record<string, string>,
    gradeThreshold: Object.fromEntries(GRADES.map((g) => [g, settingOn(settings, `proof-threshold-${g}`, figureDay(), '')])) as Record<string, string>,
  });

  const url = $derived(`/api/sheets/${encodeURIComponent(sheet)}/settings`);

  $effect(() => {
    const at = url;
    loadError = '';
    getJson<SheetSettings>(at)
      .then((loaded) => {
        if (at !== url) return;
        settings = loaded;
        clerkLimit = loaded.clerkLimit ?? '';
        floor = loaded.floor;
        terms = String(loaded.terms);
        latePct = loaded.latePct;
        latePctTyped = false;
        policyDate = loaded.policyDate;
        policyDateTyped = false;
        entryDate = loaded.entryDate;
        entryDateTyped = false;
        periodNumberingFrom = loaded.periodNumberingFrom;
        periodNumberingFromTyped = false;
        graceDays = loaded.graceDays;
        graceDaysTyped = false;
        pot = loaded.pot;
        potTyped = false;
        alertThreshold = loaded.alertThreshold;
        alertThresholdTyped = false;
        proofKinds = loaded.proofKinds ?? '';
        proofKindsTyped = false;
        defaultGrade = loaded.defaultGrade ?? '';
        defaultGradeTyped = false;
        escalateAfter = loaded.escalateAfter;
        escalateAfterTyped = false;
        scoreMid = loaded.scoreMid ?? '';
        scoreMidTyped = false;
        scoreHigh = loaded.scoreHigh ?? '';
        scoreHighTyped = false;
        scoreLog = loaded.scoreLog ?? '';
        scoreLogTyped = false;
        reviewSla = loaded.reviewSla ?? '';
        reviewSlaTyped = false;
        maxOpen = loaded.maxOpen ?? '';
        maxOpenTyped = false;
        pendingSla = loaded.pendingSla ?? '';
        pendingSlaTyped = false;
        fiscalStartMonth = String(loaded.fiscalStartMonth);
        fiscalStartMonthTyped = false;
        parent = loaded.parent;
        parentTyped = false;
        cap = loaded.cap;
        capTyped = false;
        proofThreshold = loaded.proofThreshold;
        proofThresholdTyped = false;
        noteThreshold = loaded.noteThreshold;
        noteThresholdTyped = false;
        reviewThreshold = loaded.reviewThreshold ?? '';
        reviewThresholdTyped = false;
        rounding = loaded.rounding;
        roundingTyped = false;
        clerkLimitTyped = false;
        floorTyped = false;
        termsTyped = false;
        gradeTerms = { ...loaded.gradeTerms };
        gradeTermsTyped = {};
        gradeGrace = { ...(loaded.gradeGrace ?? { A: '', B: '', C: '' }) };
        gradeGraceTyped = {};
        gradeThreshold = { ...(loaded.gradeProofThreshold ?? { A: '', B: '', C: '' }) };
        gradeThresholdTyped = {};
        gradeLimit = { ...(loaded.gradeClerkLimit ?? { A: '', B: '', C: '' }) };
        gradeLimitTyped = {};
        permissions = { ...loaded.permissions };
        permissionsTyped = {};
        fromDates = {};
        onsettings(loaded);
      })
      .catch(() => (loadError = 'The settings could not be loaded.'));
  });

  async function saveRole(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (roleSaving) return;
    roleError = '';
    const user = roleUser.trim();
    const role = roleValue.trim();
    if (!user) {
      roleError = 'Type a user name.';
      return;
    }
    if (role !== 'clerk' && role !== 'steward' && role !== 'viewer' && role !== 'restricted') {
      roleError = 'A role is clerk, steward, viewer or restricted.';
      return;
    }
    roleSaving = true;
    try {
      settings = await putJson<SheetSettings>(`/api/sheets/${encodeURIComponent(sheet)}/roles`, { user, role });
    } catch {
      roleError = 'The role could not be set.';
    } finally {
      roleSaving = false;
    }
  }

  async function saveSettings(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (settingsSaving) return;
    settingsError = '';
    const limit = clerkLimit.trim();
    if (limit !== '' && !/^\d+(\.\d{1,2})?$/.test(limit)) {
      settingsError = 'A clerk limit is an amount of 0.00 or more with up to two decimals, or blank for no limit.';
      return;
    }
    const floorValue = floor.trim();
    if (floorTyped && floorValue !== '' && !/^\d+(\.\d{1,2})?$/.test(floorValue)) {
      settingsError = 'A floor is an amount of 0.00 or more with up to two decimals, or blank for 1.00.';
      return;
    }
    const termsValue = terms.trim();
    if (termsTyped && termsValue !== '' && !/^\d{1,4}$/.test(termsValue)) {
      settingsError = 'Terms are a whole number of days, 0 or more, or blank for 14.';
      return;
    }
    const gradeValues: Record<string, string> = {};
    for (const grade of GRADES) {
      if (!gradeTermsTyped[grade]) continue;
      const value = (gradeTerms[grade] ?? '').trim();
      if (value !== '' && !/^\d{1,4}$/.test(value)) {
        settingsError = `Terms for grade ${grade} are a whole number of days, 0 or more, or blank for the sheet's terms.`;
        return;
      }
      gradeValues[grade] = value;
    }
    const graceValues: Record<string, string> = {};
    for (const grade of GRADES) {
      if (!gradeGraceTyped[grade]) continue;
      const value = (gradeGrace[grade] ?? '').trim();
      if (value !== '' && !/^\d{1,4}$/.test(value)) {
        settingsError = `Grace for grade ${grade} is a whole number of days, 0 or more, or blank for none.`;
        return;
      }
      graceValues[grade] = value;
    }
    const thresholdValues: Record<string, string> = {};
    for (const grade of GRADES) {
      if (!gradeThresholdTyped[grade]) continue;
      const value = (gradeThreshold[grade] ?? '').trim();
      if (value !== '' && !/^\d+(\.\d{1,2})?$/.test(value)) {
        settingsError = `A proof threshold for grade ${grade} is an amount of 0.00 or more with up to two decimals, or blank for the sheet's.`;
        return;
      }
      thresholdValues[grade] = value;
    }
    const limitValues: Record<string, string> = {};
    for (const grade of GRADES) {
      if (!gradeLimitTyped[grade]) continue;
      const value = (gradeLimit[grade] ?? '').trim();
      if (value !== '' && !/^\d+(\.\d{1,2})?$/.test(value)) {
        settingsError = `A clerk limit for grade ${grade} is an amount of 0.00 or more with up to two decimals, or blank for the sheet's.`;
        return;
      }
      limitValues[grade] = value;
    }
    const permissionValues: Record<string, string> = {};
    for (const { action } of PERMISSIONS) {
      if (!permissionsTyped[action]) continue;
      const value = (permissions[action] ?? '').trim();
      if (!validRoles(value)) {
        settingsError = `The roles for ${action} are a comma separated list of clerk and steward, or blank for the standing rule.`;
        return;
      }
      permissionValues[action] = value;
    }
    const lateValue = latePct.trim();
    if (latePctTyped && lateValue !== '' && !validRate(lateValue)) {
      settingsError = 'A late percent is 0.00 or more with up to two decimals, or blank for 0.00.';
      return;
    }
    const policyValue = policyDate.trim();
    if (policyDateTyped && policyValue !== '' && !validDate(policyValue)) {
      settingsError = "A policy date is a date (YYYY-MM-DD), or blank for the sheet's today.";
      return;
    }
    const entryValue = entryDate.trim();
    if (entryDateTyped && entryValue !== '' && !validDate(entryValue)) {
      settingsError = 'An entry date is a date (YYYY-MM-DD), or blank for off.';
      return;
    }
    const numberingValue = periodNumberingFrom.trim();
    if (periodNumberingFromTyped && numberingValue !== '' && !validDate(numberingValue)) {
      settingsError = 'Period numbering from is a date (YYYY-MM-DD), or blank for off.';
      return;
    }
    const graceValue = graceDays.trim();
    if (graceDaysTyped && graceValue !== '' && !/^\d{1,4}$/.test(graceValue)) {
      settingsError = 'Grace days are a whole number of days, 0 or more, or blank for off.';
      return;
    }
    const potValue = pot.trim();
    if (potTyped && potValue !== '' && !/^\d+(\.\d{1,2})?$/.test(potValue)) {
      settingsError = 'A pot is an amount of 0.00 or more with up to two decimals, or blank for none.';
      return;
    }
    const alertValue = alertThreshold.trim();
    if (alertThresholdTyped && alertValue !== '' && !/^\d+(\.\d{1,2})?$/.test(alertValue)) {
      settingsError = 'An alert threshold is an amount of 0.00 or more with up to two decimals, or blank for off.';
      return;
    }
    const kindsValue = proofKinds.trim();
    if (proofKindsTyped && kindsValue !== ''
      && !kindsValue.split(',').every((k) => k.trim() === 'receipt' || k.trim() === 'photo')) {
      settingsError = 'The proof kinds are a comma separated list of receipt and photo, or blank for none.';
      return;
    }
    const defaultGradeValue = defaultGrade.trim();
    if (defaultGradeTyped && defaultGradeValue !== '' && !/^[A-Z]{1,3}$/.test(defaultGradeValue)) {
      settingsError = "A default grade is one of the sheet's grades, or blank for A.";
      return;
    }
    const escalateValue = escalateAfter.trim();
    if (escalateAfterTyped && escalateValue !== '' && !/^\d{1,4}$/.test(escalateValue)) {
      settingsError = 'An escalation gap is a whole number of days, 0 or more, or blank for off.';
      return;
    }
    const scoreMidValue = scoreMid.trim();
    if (scoreMidTyped && scoreMidValue !== '' && !/^-?\d{1,6}$/.test(scoreMidValue)) {
      settingsError = 'A mid score threshold is a whole number, or blank for none.';
      return;
    }
    const scoreHighValue = scoreHigh.trim();
    if (scoreHighTyped && scoreHighValue !== '' && !/^-?\d{1,6}$/.test(scoreHighValue)) {
      settingsError = 'A high score threshold is a whole number, or blank for none.';
      return;
    }
    const scoreLogValue = scoreLog.trim();
    if (scoreLogTyped && scoreLogValue !== '' && scoreLogValue !== 'on') {
      settingsError = 'The score log is on, or blank for off.';
      return;
    }
    const reviewSlaValue = reviewSla.trim();
    if (reviewSlaTyped && reviewSlaValue !== '' && !/^\d{1,4}$/.test(reviewSlaValue)) {
      settingsError = 'A review SLA is a whole number of days, 0 or more, or blank for none.';
      return;
    }
    const maxOpenValue = maxOpen.trim();
    if (maxOpenTyped && maxOpenValue !== '' && !/^\d{1,4}$/.test(maxOpenValue)) {
      settingsError = 'A maximum of open claims is a whole number, 0 or more, or blank for none.';
      return;
    }
    const pendingSlaValue = pendingSla.trim();
    if (pendingSlaTyped && pendingSlaValue !== '' && !/^\d{1,4}$/.test(pendingSlaValue)) {
      settingsError = 'A pending SLA is a whole number of days, 0 or more, or blank for none.';
      return;
    }
    const fiscalValue = fiscalStartMonth.trim();
    if (fiscalStartMonthTyped && fiscalValue !== '' && !(/^\d{1,2}$/.test(fiscalValue) && +fiscalValue >= 1 && +fiscalValue <= 12)) {
      settingsError = 'The fiscal year start month is a whole number from 1 to 12, or blank for 1.';
      return;
    }
    const capValue = cap.trim();
    if (capTyped && capValue !== '' && !/^\d+(\.\d{1,2})?$/.test(capValue)) {
      settingsError = 'A cap is an amount of 0.00 or more with up to two decimals, or blank for none.';
      return;
    }
    const thresholdValue = proofThreshold.trim();
    if (proofThresholdTyped && thresholdValue !== '' && !/^\d+(\.\d{1,2})?$/.test(thresholdValue)) {
      settingsError = 'A proof threshold is an amount of 0.00 or more with up to two decimals, or blank for none.';
      return;
    }
    const noteThresholdValue = noteThreshold.trim();
    if (noteThresholdTyped && noteThresholdValue !== '' && !/^\d+(\.\d{1,2})?$/.test(noteThresholdValue)) {
      settingsError = 'A note threshold is an amount of 0.00 or more with up to two decimals, or blank for none.';
      return;
    }
    const reviewThresholdValue = reviewThreshold.trim();
    if (reviewThresholdTyped && reviewThresholdValue !== '' && !/^\d+(\.\d{1,2})?$/.test(reviewThresholdValue)) {
      settingsError = 'A review threshold is an amount of 0.00 or more with up to two decimals, or blank for none.';
      return;
    }
    const roundingValue = rounding.trim();
    if (roundingTyped && roundingValue !== '' && roundingValue !== 'half-up' && roundingValue !== 'half-even') {
      settingsError = 'A rounding mode is half-up or half-even, or blank for none.';
      return;
    }
    // the from-date of each setting saved; blank: the sheet's today
    const typed: Record<string, boolean> = {
      'clerk-limit': clerkLimitTyped, floor: floorTyped, terms: termsTyped, 'late-pct': latePctTyped, cap: capTyped,
      'proof-threshold': proofThresholdTyped, 'note-threshold': noteThresholdTyped,
      'review-threshold': reviewThresholdTyped,
      rounding: roundingTyped,
    };
    for (const grade of GRADES) typed[`terms-${grade}`] = !!gradeTermsTyped[grade];
    for (const grade of GRADES) typed[`grace-${grade}`] = !!gradeGraceTyped[grade];
    for (const grade of GRADES) typed[`proof-threshold-${grade}`] = !!gradeThresholdTyped[grade];
    for (const grade of GRADES) typed[`clerk-limit-${grade}`] = !!gradeLimitTyped[grade];
    const from: Record<string, string> = {};
    for (const [key, isTyped] of Object.entries(typed)) {
      if (!isTyped) continue;
      const value = (fromDates[key] ?? '').trim();
      if (value !== '' && !validDate(value)) {
        settingsError = "A from-date is a date (YYYY-MM-DD), or blank for the sheet's today.";
        return;
      }
      if (value !== '') from[key] = value;
    }
    settingsSaving = true;
    try {
      settings = await putJson<SheetSettings>(url, {
        clerkLimit: clerkLimitTyped ? limit : null,
        floor: floorTyped ? floorValue : null,
        terms: termsTyped ? termsValue : null,
        latePct: latePctTyped ? lateValue : null,
        policyDate: policyDateTyped ? policyValue : null,
        entryDate: entryDateTyped ? entryValue : null,
        periodNumberingFrom: periodNumberingFromTyped ? numberingValue : null,
        graceDays: graceDaysTyped ? graceValue : null,
        pot: potTyped ? potValue : null,
        alertThreshold: alertThresholdTyped ? alertValue : null,
        proofKinds: proofKindsTyped ? kindsValue : null,
        defaultGrade: defaultGradeTyped ? defaultGradeValue : null,
        escalateAfter: escalateAfterTyped ? escalateValue : null,
        scoreMid: scoreMidTyped ? scoreMidValue : null,
        scoreHigh: scoreHighTyped ? scoreHighValue : null,
        scoreLog: scoreLogTyped ? scoreLogValue : null,
        reviewSla: reviewSlaTyped ? reviewSlaValue : null,
        maxOpen: maxOpenTyped ? maxOpenValue : null,
        pendingSla: pendingSlaTyped ? pendingSlaValue : null,
        fiscalStartMonth: fiscalStartMonthTyped ? fiscalValue : null,
        parent: parentTyped ? parent.trim() : null,
        gradeTerms: gradeValues,
        gradeGrace: graceValues,
        cap: capTyped ? capValue : null,
        proofThreshold: proofThresholdTyped ? thresholdValue : null,
        gradeProofThreshold: thresholdValues,
        gradeClerkLimit: limitValues,
        noteThreshold: noteThresholdTyped ? noteThresholdValue : null,
        reviewThreshold: reviewThresholdTyped ? reviewThresholdValue : null,
        rounding: roundingTyped ? roundingValue : null,
        permissions: permissionValues,
        from,
      });
      fromDates = {};
      cap = settings.cap;
      capTyped = false;
      proofThreshold = settings.proofThreshold;
      proofThresholdTyped = false;
      noteThreshold = settings.noteThreshold;
      noteThresholdTyped = false;
      reviewThreshold = settings.reviewThreshold ?? '';
      reviewThresholdTyped = false;
      rounding = settings.rounding;
      roundingTyped = false;
      gradeTerms = { ...settings.gradeTerms };
      gradeTermsTyped = {};
      gradeGrace = { ...(settings.gradeGrace ?? { A: '', B: '', C: '' }) };
      gradeGraceTyped = {};
      gradeThreshold = { ...(settings.gradeProofThreshold ?? { A: '', B: '', C: '' }) };
      gradeThresholdTyped = {};
      gradeLimit = { ...(settings.gradeClerkLimit ?? { A: '', B: '', C: '' }) };
      gradeLimitTyped = {};
      permissions = { ...settings.permissions };
      permissionsTyped = {};
      policyDate = settings.policyDate;
      policyDateTyped = false;
      entryDate = settings.entryDate;
      entryDateTyped = false;
      periodNumberingFrom = settings.periodNumberingFrom;
      periodNumberingFromTyped = false;
      graceDays = settings.graceDays;
      graceDaysTyped = false;
      pot = settings.pot;
      potTyped = false;
      alertThreshold = settings.alertThreshold;
      alertThresholdTyped = false;
      proofKinds = settings.proofKinds ?? '';
      proofKindsTyped = false;
      defaultGrade = settings.defaultGrade ?? '';
      defaultGradeTyped = false;
      escalateAfter = settings.escalateAfter;
      escalateAfterTyped = false;
      scoreMid = settings.scoreMid ?? '';
      scoreMidTyped = false;
      scoreHigh = settings.scoreHigh ?? '';
      scoreHighTyped = false;
      scoreLog = settings.scoreLog ?? '';
      scoreLogTyped = false;
      reviewSla = settings.reviewSla ?? '';
      reviewSlaTyped = false;
      maxOpen = settings.maxOpen ?? '';
      maxOpenTyped = false;
      pendingSla = settings.pendingSla ?? '';
      pendingSlaTyped = false;
      fiscalStartMonth = String(settings.fiscalStartMonth);
      fiscalStartMonthTyped = false;
      parent = settings.parent;
      parentTyped = false;
      latePct = settings.latePct;
      latePctTyped = false;
      clerkLimit = settings.clerkLimit ?? '';
      floor = settings.floor;
      terms = String(settings.terms);
      clerkLimitTyped = false;
      floorTyped = false;
      termsTyped = false;
      onsettings(settings);
    } catch {
      settingsError = 'The settings could not be saved.';
    } finally {
      settingsSaving = false;
    }
  }
</script>

<section data-testid="settings">
  <h3>Settings</h3>
  {#if loadError}<p data-testid="settings-load-error" role="alert">{loadError}</p>{/if}
  <form data-testid="settings-form" onsubmit={saveSettings}>
    <label>
      Clerk limit
      <input
        data-testid="setting-clerk-limit"
        placeholder="blank: no limit"
        bind:value={clerkLimit}
        onfocus={() => (clerkLimitTyped = true)}
        oninput={() => {
          settingsError = '';
          clerkLimitTyped = true;
        }}
      />
    </label>
    <label>
      from
      <input
        data-testid="setting-clerk-limit-from"
        placeholder="blank: the sheet's today"
        bind:value={fromDates['clerk-limit']}
        oninput={() => {
          settingsError = '';
          clerkLimitTyped = true;
        }}
      />
    </label>
    {#each GRADES as grade (grade)}
      <label>
        Clerk limit for grade {grade}
        <input
          data-testid="setting-clerk-limit-{grade}"
          placeholder="blank: the sheet's"
          bind:value={gradeLimit[grade]}
          onfocus={() => (gradeLimitTyped[grade] = true)}
          oninput={() => {
            settingsError = '';
            gradeLimitTyped[grade] = true;
          }}
        />
      </label>
      <label>
        from
        <input
          data-testid="setting-clerk-limit-{grade}-from"
          placeholder="blank: the sheet's today"
          bind:value={fromDates[`clerk-limit-${grade}`]}
          oninput={() => {
            settingsError = '';
            gradeLimitTyped[grade] = true;
          }}
        />
      </label>
    {/each}
    <label>
      Floor
      <input
        data-testid="setting-floor"
        placeholder="blank: 1.00"
        bind:value={floor}
        onfocus={() => (floorTyped = true)}
        oninput={() => {
          settingsError = '';
          floorTyped = true;
        }}
      />
    </label>
    <label>
      from
      <input
        data-testid="setting-floor-from"
        placeholder="blank: the sheet's today"
        bind:value={fromDates['floor']}
        oninput={() => {
          settingsError = '';
          floorTyped = true;
        }}
      />
    </label>
    <label>
      Terms (days)
      <input
        data-testid="setting-terms"
        placeholder="blank: 14"
        bind:value={terms}
        onfocus={() => (termsTyped = true)}
        oninput={() => {
          settingsError = '';
          termsTyped = true;
        }}
      />
    </label>
    <label>
      from
      <input
        data-testid="setting-terms-from"
        placeholder="blank: the sheet's today"
        bind:value={fromDates['terms']}
        oninput={() => {
          settingsError = '';
          termsTyped = true;
        }}
      />
    </label>
    {#each GRADES as grade (grade)}
      <label>
        Terms for grade {grade} (days)
        <input
          data-testid="setting-terms-{grade}"
          placeholder="blank: the sheet's terms"
          bind:value={gradeTerms[grade]}
          onfocus={() => (gradeTermsTyped[grade] = true)}
          oninput={() => {
            settingsError = '';
            gradeTermsTyped[grade] = true;
          }}
        />
      </label>
      <label>
        from
        <input
          data-testid="setting-terms-{grade}-from"
          placeholder="blank: the sheet's today"
          bind:value={fromDates[`terms-${grade}`]}
          oninput={() => {
            settingsError = '';
            gradeTermsTyped[grade] = true;
          }}
        />
      </label>
    {/each}
    {#each GRADES as grade (grade)}
      <label>
        Grace for grade {grade} (days)
        <input
          data-testid="setting-grace-{grade}"
          placeholder="blank: none"
          bind:value={gradeGrace[grade]}
          onfocus={() => (gradeGraceTyped[grade] = true)}
          oninput={() => {
            settingsError = '';
            gradeGraceTyped[grade] = true;
          }}
        />
      </label>
      <label>
        from
        <input
          data-testid="setting-grace-{grade}-from"
          placeholder="blank: the sheet's today"
          bind:value={fromDates[`grace-${grade}`]}
          oninput={() => {
            settingsError = '';
            gradeGraceTyped[grade] = true;
          }}
        />
      </label>
    {/each}
    <label>
      Late percent
      <input
        data-testid="setting-late-pct"
        placeholder="blank: 0.00"
        bind:value={latePct}
        onfocus={() => (latePctTyped = true)}
        oninput={() => {
          settingsError = '';
          latePctTyped = true;
        }}
      />
    </label>
    <label>
      from
      <input
        data-testid="setting-late-pct-from"
        placeholder="blank: the sheet's today"
        bind:value={fromDates['late-pct']}
        oninput={() => {
          settingsError = '';
          latePctTyped = true;
        }}
      />
    </label>
    <label>
      Policy date
      <input
        data-testid="setting-policy-date"
        placeholder="blank: the sheet's today"
        bind:value={policyDate}
        onfocus={() => (policyDateTyped = true)}
        oninput={() => {
          settingsError = '';
          policyDateTyped = true;
        }}
      />
    </label>
    <label>
      Entry date
      <input
        data-testid="setting-entry-date"
        placeholder="blank: off"
        bind:value={entryDate}
        onfocus={() => (entryDateTyped = true)}
        oninput={() => {
          settingsError = '';
          entryDateTyped = true;
        }}
      />
    </label>
    <label>
      Period numbering from
      <input
        data-testid="setting-period-numbering-from"
        placeholder="blank: off"
        bind:value={periodNumberingFrom}
        onfocus={() => (periodNumberingFromTyped = true)}
        oninput={() => {
          settingsError = '';
          periodNumberingFromTyped = true;
        }}
      />
    </label>
    <label>
      Grace days
      <input
        data-testid="setting-grace-days"
        placeholder="blank: off"
        bind:value={graceDays}
        onfocus={() => (graceDaysTyped = true)}
        oninput={() => {
          settingsError = '';
          graceDaysTyped = true;
        }}
      />
    </label>
    <label>
      Pot
      <input
        data-testid="setting-pot"
        placeholder="blank: none"
        bind:value={pot}
        onfocus={() => (potTyped = true)}
        oninput={() => {
          settingsError = '';
          potTyped = true;
        }}
      />
    </label>
    <label>
      Alert threshold
      <input
        data-testid="setting-alert-threshold"
        placeholder="blank: off"
        bind:value={alertThreshold}
        onfocus={() => (alertThresholdTyped = true)}
        oninput={() => {
          settingsError = '';
          alertThresholdTyped = true;
        }}
      />
    </label>
    <label>
      Proof kinds
      <input
        data-testid="setting-proof-kinds"
        placeholder="receipt,photo; blank: none"
        bind:value={proofKinds}
        onfocus={() => (proofKindsTyped = true)}
        oninput={() => {
          settingsError = '';
          proofKindsTyped = true;
        }}
      />
    </label>
    <label>
      Default grade
      <input
        data-testid="setting-default-grade"
        placeholder="A, B or C; blank: A"
        bind:value={defaultGrade}
        onfocus={() => (defaultGradeTyped = true)}
        oninput={() => {
          settingsError = '';
          defaultGradeTyped = true;
        }}
      />
    </label>
    <label>
      Escalate after (days)
      <input
        data-testid="setting-escalate-after"
        placeholder="blank: off"
        bind:value={escalateAfter}
        onfocus={() => (escalateAfterTyped = true)}
        oninput={() => {
          settingsError = '';
          escalateAfterTyped = true;
        }}
      />
    </label>
    <label>
      Score mid threshold
      <input
        data-testid="setting-score-mid"
        placeholder="blank: none"
        bind:value={scoreMid}
        onfocus={() => (scoreMidTyped = true)}
        oninput={() => {
          settingsError = '';
          scoreMidTyped = true;
        }}
      />
    </label>
    <label>
      Score high threshold
      <input
        data-testid="setting-score-high"
        placeholder="blank: none"
        bind:value={scoreHigh}
        onfocus={() => (scoreHighTyped = true)}
        oninput={() => {
          settingsError = '';
          scoreHighTyped = true;
        }}
      />
    </label>
    <label>
      Score log
      <input
        data-testid="setting-score-log"
        placeholder="on, or blank: off"
        bind:value={scoreLog}
        onfocus={() => (scoreLogTyped = true)}
        oninput={() => {
          settingsError = '';
          scoreLogTyped = true;
        }}
      />
    </label>
    <label>
      Review SLA (days)
      <input
        data-testid="setting-review-sla"
        placeholder="blank: none"
        bind:value={reviewSla}
        onfocus={() => (reviewSlaTyped = true)}
        oninput={() => {
          settingsError = '';
          reviewSlaTyped = true;
        }}
      />
    </label>
    <label>
      Max open claims per person
      <input
        data-testid="setting-max-open"
        placeholder="blank: none"
        bind:value={maxOpen}
        onfocus={() => (maxOpenTyped = true)}
        oninput={() => {
          settingsError = '';
          maxOpenTyped = true;
        }}
      />
    </label>
    <label>
      Pending SLA (days)
      <input
        data-testid="setting-pending-sla"
        placeholder="blank: none"
        bind:value={pendingSla}
        onfocus={() => (pendingSlaTyped = true)}
        oninput={() => {
          settingsError = '';
          pendingSlaTyped = true;
        }}
      />
    </label>
    <label>
      Fiscal year start month
      <input
        data-testid="setting-fiscal-start-month"
        placeholder="1 to 12; blank: 1"
        bind:value={fiscalStartMonth}
        onfocus={() => (fiscalStartMonthTyped = true)}
        oninput={() => {
          settingsError = '';
          fiscalStartMonthTyped = true;
        }}
      />
    </label>
    <label>
      Parent sheet
      <input
        data-testid="setting-parent"
        placeholder="blank: none"
        bind:value={parent}
        onfocus={() => (parentTyped = true)}
        oninput={() => {
          settingsError = '';
          parentTyped = true;
        }}
      />
    </label>
    <label>
      Cap
      <input
        data-testid="setting-cap"
        placeholder="blank: none"
        bind:value={cap}
        onfocus={() => (capTyped = true)}
        oninput={() => {
          settingsError = '';
          capTyped = true;
        }}
      />
    </label>
    <label>
      from
      <input
        data-testid="setting-cap-from"
        placeholder="blank: the sheet's today"
        bind:value={fromDates['cap']}
        oninput={() => {
          settingsError = '';
          capTyped = true;
        }}
      />
    </label>
    <label>
      Proof threshold
      <input
        data-testid="setting-proof-threshold"
        placeholder="blank: none"
        bind:value={proofThreshold}
        onfocus={() => (proofThresholdTyped = true)}
        oninput={() => {
          settingsError = '';
          proofThresholdTyped = true;
        }}
      />
    </label>
    <label>
      from
      <input
        data-testid="setting-proof-threshold-from"
        placeholder="blank: the sheet's today"
        bind:value={fromDates['proof-threshold']}
        oninput={() => {
          settingsError = '';
          proofThresholdTyped = true;
        }}
      />
    </label>
    {#each GRADES as grade (grade)}
      <label>
        Proof threshold for grade {grade}
        <input
          data-testid="setting-proof-threshold-{grade}"
          placeholder="blank: the sheet's"
          bind:value={gradeThreshold[grade]}
          onfocus={() => (gradeThresholdTyped[grade] = true)}
          oninput={() => {
            settingsError = '';
            gradeThresholdTyped[grade] = true;
          }}
        />
      </label>
      <label>
        from
        <input
          data-testid="setting-proof-threshold-{grade}-from"
          placeholder="blank: the sheet's today"
          bind:value={fromDates[`proof-threshold-${grade}`]}
          oninput={() => {
            settingsError = '';
            gradeThresholdTyped[grade] = true;
          }}
        />
      </label>
    {/each}
    <label>
      Note threshold
      <input
        data-testid="setting-note-threshold"
        placeholder="blank: none"
        bind:value={noteThreshold}
        onfocus={() => (noteThresholdTyped = true)}
        oninput={() => {
          settingsError = '';
          noteThresholdTyped = true;
        }}
      />
    </label>
    <label>
      from
      <input
        data-testid="setting-note-threshold-from"
        placeholder="blank: the sheet's today"
        bind:value={fromDates['note-threshold']}
        oninput={() => {
          settingsError = '';
          noteThresholdTyped = true;
        }}
      />
    </label>
    <label>
      Review threshold
      <input
        data-testid="setting-review-threshold"
        placeholder="blank: none"
        bind:value={reviewThreshold}
        onfocus={() => (reviewThresholdTyped = true)}
        oninput={() => {
          settingsError = '';
          reviewThresholdTyped = true;
        }}
      />
    </label>
    <label>
      from
      <input
        data-testid="setting-review-threshold-from"
        placeholder="blank: the sheet's today"
        bind:value={fromDates['review-threshold']}
        oninput={() => {
          settingsError = '';
          reviewThresholdTyped = true;
        }}
      />
    </label>
    <label>
      Rounding mode
      <input
        data-testid="setting-rounding"
        placeholder="half-up, half-even; blank: by the policy date"
        bind:value={rounding}
        onfocus={() => (roundingTyped = true)}
        oninput={() => {
          settingsError = '';
          roundingTyped = true;
        }}
      />
    </label>
    <label>
      from
      <input
        data-testid="setting-rounding-from"
        placeholder="blank: the sheet's today"
        bind:value={fromDates['rounding']}
        oninput={() => {
          settingsError = '';
          roundingTyped = true;
        }}
      />
    </label>
    {#each PERMISSIONS as p (p.action)}
      <label>
        Roles that may {p.action}
        <input
          data-testid="setting-perm-{p.action}"
          placeholder="blank: {p.standing}"
          bind:value={permissions[p.action]}
          onfocus={() => (permissionsTyped[p.action] = true)}
          oninput={() => {
            settingsError = '';
            permissionsTyped[p.action] = true;
          }}
        />
      </label>
    {/each}
    <button type="submit" data-testid="settings-save" disabled={settingsSaving}>Save settings</button>
    {#if settingsError}<p data-testid="settings-error" role="alert">{settingsError}</p>{/if}
  </form>
  <p>Clerk limit now <strong data-testid="setting-clerk-limit-current">{figure(current.clerkLimit)}</strong></p>
  {#each GRADES as grade (grade)}
    <p>Clerk limit for grade {grade} now <strong data-testid="setting-clerk-limit-{grade}-current">{figure(current.gradeLimit[grade])}</strong>
      {current.gradeLimit[grade] ? '' : "(the sheet's)"}</p>
  {/each}
  <p>Floor now <strong data-testid="setting-floor-current">{figure(current.floor)}</strong></p>
  <p>Terms now <strong data-testid="setting-terms-current">{current.terms}</strong> business days</p>
  {#each GRADES as grade (grade)}
    <p>Terms for grade {grade} now <strong data-testid="setting-terms-{grade}-current">{current.gradeTerms[grade]}</strong>
      {current.gradeTerms[grade] ? 'business days' : "(the sheet's terms)"}</p>
  {/each}
  {#each GRADES as grade (grade)}
    <p>Grace for grade {grade} now <strong data-testid="setting-grace-{grade}-current">{current.gradeGrace[grade]}</strong>
      {current.gradeGrace[grade] ? 'days' : '(none)'}</p>
  {/each}
  <p>Late percent now <strong data-testid="setting-late-pct-current">{figure(current.latePct)}</strong></p>
  <p>Policy date now <strong data-testid="setting-policy-date-current">{settings.policyDate}</strong></p>
  <p>Entry date <strong data-testid="setting-entry-date-current">{settings.entryDate}</strong></p>
  <p>Period numbering from <strong data-testid="setting-period-numbering-from-current">{settings.periodNumberingFrom}</strong></p>
  <p>Grace days <strong data-testid="setting-grace-days-current">{settings.graceDays}</strong></p>
  <p>Pot <strong data-testid="setting-pot-current">{figure(settings.pot)}</strong></p>
  <p>Alert threshold <strong data-testid="setting-alert-threshold-current">{figure(settings.alertThreshold)}</strong></p>
  <p>Proof kinds <strong data-testid="setting-proof-kinds-current">{settings.proofKinds}</strong></p>
  <p>Default grade <strong data-testid="setting-default-grade-current">{settings.defaultGrade}</strong></p>
  <p>Escalate after <strong data-testid="setting-escalate-after-current">{settings.escalateAfter}</strong></p>
  <p>Score mid threshold <strong data-testid="setting-score-mid-current">{settings.scoreMid}</strong></p>
  <p>Score high threshold <strong data-testid="setting-score-high-current">{settings.scoreHigh}</strong></p>
  <p>Score log <strong data-testid="setting-score-log-current">{settings.scoreLog}</strong></p>
  <p>Review SLA <strong data-testid="setting-review-sla-current">{settings.reviewSla}</strong></p>
  <p>Max open claims per person <strong data-testid="setting-max-open-current">{settings.maxOpen}</strong></p>
  <p>Pending SLA <strong data-testid="setting-pending-sla-current">{settings.pendingSla}</strong></p>
  <p>Fiscal year start month <strong data-testid="setting-fiscal-start-month-current">{settings.fiscalStartMonth}</strong></p>
  <p>Parent sheet <strong data-testid="setting-parent-current">{settings.parent}</strong></p>
  <p>Policy version <strong data-testid="policy-version">{(settings.policyVersions ?? []).length}</strong></p>
  <p>Cap now <strong data-testid="setting-cap-current">{figure(current.cap)}</strong></p>
  <p>Proof threshold now <strong data-testid="setting-proof-threshold-current">{figure(current.proofThreshold)}</strong></p>
  {#each GRADES as grade (grade)}
    <p>Proof threshold for grade {grade} now <strong data-testid="setting-proof-threshold-{grade}-current">{figure(current.gradeThreshold[grade])}</strong>
      {current.gradeThreshold[grade] ? '' : "(the sheet's)"}</p>
  {/each}
  <p>Note threshold now <strong data-testid="setting-note-threshold-current">{figure(current.noteThreshold)}</strong></p>
  <p>Review threshold now <strong data-testid="setting-review-threshold-current">{figure(current.reviewThreshold)}</strong></p>
  <p>Rounding mode now <strong data-testid="setting-rounding-current">{current.rounding}</strong>
    {current.rounding ? '' : '(by the policy date)'}</p>
  {#each PERMISSIONS as p (p.action)}
    <p>Roles that may {p.action} <strong data-testid="setting-perm-{p.action}-current">{settings.permissions[p.action] ?? ''}</strong>
      {settings.permissions[p.action] ? '' : `(the standing rule: ${p.standing})`}</p>
  {/each}

  <h4>Roles</h4>
  <form data-testid="role-form" onsubmit={saveRole}>
    <label>User <input data-testid="role-form-user" bind:value={roleUser} oninput={() => (roleError = '')} /></label>
    <label>
      Role
      <input
        data-testid="role-form-role"
        placeholder="clerk, steward or viewer"
        list="role-options"
        bind:value={roleValue}
        oninput={() => (roleError = '')}
      />
    </label>
    <datalist id="role-options">
      <option value="clerk"></option>
      <option value="steward"></option>
      <option value="viewer"></option>
    </datalist>
    <button type="submit" data-testid="role-form-submit" disabled={roleSaving}>Set role</button>
    {#if roleError}<p data-testid="role-form-error" role="alert">{roleError}</p>{/if}
  </form>
  <p>Anyone not listed is a clerk. A viewer sees everything and may change nothing.</p>
  <ul data-testid="role-rows">
    {#each settings.roles as r (r.user)}
      <li data-testid="role-row-{r.user}">
        <span data-testid="role-user">{r.user}</span>: <span data-testid="role-value">{r.role}</span>
      </li>
    {/each}
  </ul>
  <Delegations {sheet} />
  <Holidays {sheet} onadded={onholiday} />
</section>
