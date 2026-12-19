<script lang="ts">
  import { gradeCodes } from '../state/grades.svelte';
  import { fig } from '../state/locale.svelte';
  import { session } from '../state/session.svelte';
  import { floor } from '../state/floor.svelte';
  import { late } from '../state/late.svelte';
  import { policy } from '../state/policy.svelte';
  import { parentSheet } from '../state/parent.svelte';
  import { fiscal } from '../state/fiscal.svelte';
  import { PROOF_KINDS, cents } from '../api/claims';
  import { DATE, PCT } from '../api/rates';
  import { type Grade } from '../api/people';
  import { downloadCsv } from '../lib/csv';
  import { DAYS, WHOLE, LIMIT, PERM, PERM_ACTIONS, ROLES, ROUNDING_MODES, STANDING, getPolicyVersions, getSettings, saveSettings, setRole, type PermAction, type PolicyVersion, type Settings, type SettingsChange } from '../api/settings';

  const sheet = session.sheet;

  // The policy versions as last shown (null: not shown, or being read again).
  let policyShown = $state<PolicyVersion[] | null>(null);
  let policyError = $state('');

  async function showPolicy() {
    policyShown = null;
    policyError = '';
    try {
      policyShown = await getPolicyVersions(sheet);
    } catch {
      policyError = 'Could not read the policy versions.';
    }
  }
  let policyExportError = $state('');

  /** Download the policy versions as a CSV file, oldest first, each with its claims' count and the
   *  due of those that count, added up. */
  async function exportPolicy() {
    policyExportError = '';
    try {
      const versions = await getPolicyVersions(sheet);
      downloadCsv([['version', 'from', 'key', 'value', 'claims', 'due-total'],
        ...versions.map((v) => [String(v.version), v.from ?? '', v.key, v.value, String(v.claims), v.dueTotal])],
        `policy-${sheet}.csv`);
    } catch {
      policyExportError = 'Could not export the policy versions.';
    }
  }
  parentSheet.id = null; // until this sheet's settings are read

  let settings = $state<Settings>({ clerkLimit: null, floor: '1.00', terms: 14, latePct: '0.00', roles: [], policyDate: null, periodNumberingFrom: null, gradeTerms: {}, cap: null, capDated: [], policyVersions: [], floorDated: [], latePctDated: [], proofThreshold: null, noteThreshold: null, reviewThreshold: null, permissions: {}, graceDays: null, escalateAfter: null, reviewSla: null, pendingSla: null, maxOpen: null, scoreMid: null, scoreHigh: null, scoreLog: null, proofKinds: '', defaultGrade: null, entryDate: null, gradeGrace: {}, gradeProofThreshold: {}, pot: null, parent: null, fiscalStartMonth: 1, alertThreshold: null, rounding: null, roundingDated: [], gradeClerkLimit: {} });

  /** The settings that are dated, by the key of their fields; each is saved from its from-date. */
  // A grade's own dated settings are keyed by the grade's code (A, B, C or one added to the sheet).
  type DatedKey = 'clerk-limit' | `clerk-limit-${Grade}` | 'floor' | 'terms' | `terms-${Grade}` | `grace-${Grade}` | 'late-pct' | 'cap' | 'proof-threshold' | `proof-threshold-${Grade}` | 'note-threshold' | 'review-threshold' | 'rounding';
  const NO_FROM: Record<DatedKey, string> = { 'clerk-limit': '', 'clerk-limit-A': '', 'clerk-limit-B': '', 'clerk-limit-C': '', floor: '', terms: '', 'terms-A': '', 'terms-B': '', 'terms-C': '', 'grace-A': '', 'grace-B': '', 'grace-C': '', 'late-pct': '', cap: '', 'proof-threshold': '', 'proof-threshold-A': '', 'proof-threshold-B': '', 'proof-threshold-C': '', 'note-threshold': '', 'review-threshold': '', rounding: '' };
  // The from-date typed for each dated setting ('' for the sheet's today).
  let fromValue = $state<Record<DatedKey, string>>({ ...NO_FROM });

  // Each field shows the setting in force; only the fields entered or typed in since are saved
  // (saving a field as it is still records the setting).
  let clerkLimit = $state('');
  let clerkLimitTyped = $state(false);
  let gradeClerkValue = $state<Record<Grade, string>>({ A: '', B: '', C: '' });
  let gradeClerkTyped = $state<Record<Grade, boolean>>({ A: false, B: false, C: false });
  let floorValue = $state('');
  let floorTyped = $state(false);
  let termsValue = $state('');
  let termsTyped = $state(false);
  let gradeTermsValue = $state<Record<Grade, string>>({ A: '', B: '', C: '' });
  let gradeTermsTyped = $state<Record<Grade, boolean>>({ A: false, B: false, C: false });
  let gradeGraceValue = $state<Record<Grade, string>>({ A: '', B: '', C: '' });
  let gradeGraceTyped = $state<Record<Grade, boolean>>({ A: false, B: false, C: false });
  let latePctValue = $state('');
  let latePctTyped = $state(false);
  let policyDateValue = $state('');
  let policyDateTyped = $state(false);
  let numberingFromValue = $state('');
  let numberingFromTyped = $state(false);
  let capValue = $state('');
  let capTyped = $state(false);
  let proofThresholdValue = $state('');
  let proofThresholdTyped = $state(false);
  let gradeProofValue = $state<Record<Grade, string>>({ A: '', B: '', C: '' });
  let gradeProofTyped = $state<Record<Grade, boolean>>({ A: false, B: false, C: false });
  let noteThresholdValue = $state('');
  let noteThresholdTyped = $state(false);
  let reviewThresholdValue = $state('');
  let reviewThresholdTyped = $state(false);
  const NO_PERMS: Record<PermAction, string> = { open: '', settle: '', void: '', reassign: '', close: '', reopen: '', today: '' };
  let permValue = $state<Record<PermAction, string>>({ ...NO_PERMS });
  let permTyped = $state<Record<PermAction, boolean>>({ open: false, settle: false, void: false, reassign: false, close: false, reopen: false, today: false });
  let graceDaysValue = $state('');
  let graceDaysTyped = $state(false);
  let escalateAfterValue = $state('');
  let escalateAfterTyped = $state(false);
  let reviewSlaValue = $state('');
  let reviewSlaTyped = $state(false);
  let pendingSlaValue = $state('');
  let pendingSlaTyped = $state(false);
  let maxOpenValue = $state('');
  let maxOpenTyped = $state(false);
  let scoreMidValue = $state('');
  let scoreMidTyped = $state(false);
  let scoreHighValue = $state('');
  let scoreHighTyped = $state(false);
  let scoreLogValue = $state('');
  let scoreLogTyped = $state(false);
  let proofKindsValue = $state('');
  let proofKindsTyped = $state(false);
  let defaultGradeValue = $state('');
  let defaultGradeTyped = $state(false);
  let entryDateValue = $state('');
  let entryDateTyped = $state(false);
  let potValue = $state('');
  let potTyped = $state(false);
  let alertThresholdValue = $state('');
  let alertThresholdTyped = $state(false);
  let roundingValue = $state('');
  let roundingTyped = $state(false);
  let parentValue = $state('');
  let parentTyped = $state(false);
  let fiscalStartValue = $state('');
  let fiscalStartTyped = $state(false);
  let settingsError = $state('');
  let savingSettings = $state(false);

  let roleUser = $state('');
  let roleValue = $state('');
  let roleError = $state('');
  let savingRole = $state(false);

  /** Show the settings in force, in the fields as well. */
  function show(s: Settings): void {
    settings = s;
    floor.dated = s.floorDated;
    clerkLimit = s.clerkLimit ?? '';
    clerkLimitTyped = false;
    floorValue = s.floor;
    floorTyped = false;
    termsValue = String(s.terms);
    termsTyped = false;
    for (const g of gradeCodes()) {
      gradeTermsValue[g] = s.gradeTerms[g] === undefined ? '' : String(s.gradeTerms[g]);
      gradeTermsTyped[g] = false;
      gradeGraceValue[g] = s.gradeGrace[g] === undefined ? '' : String(s.gradeGrace[g]);
      gradeGraceTyped[g] = false;
      gradeProofValue[g] = s.gradeProofThreshold[g] ?? '';
      gradeProofTyped[g] = false;
      gradeClerkValue[g] = s.gradeClerkLimit?.[g] ?? '';
      gradeClerkTyped[g] = false;
    }
    late.pct = s.latePctDated;
    latePctValue = s.latePct;
    latePctTyped = false;
    late.policyDate = s.policyDate ?? '';
    policyDateValue = s.policyDate ?? '';
    policyDateTyped = false;
    numberingFromValue = s.periodNumberingFrom ?? '';
    numberingFromTyped = false;
    policy.caps = s.capDated;
    policy.versions = s.policyVersions;
    capValue = s.cap ?? '';
    capTyped = false;
    proofThresholdValue = s.proofThreshold ?? '';
    proofThresholdTyped = false;
    noteThresholdValue = s.noteThreshold ?? '';
    noteThresholdTyped = false;
    reviewThresholdValue = s.reviewThreshold ?? '';
    reviewThresholdTyped = false;
    for (const a of PERM_ACTIONS) {
      permValue[a] = s.permissions[a] ?? '';
      permTyped[a] = false;
    }
    graceDaysValue = s.graceDays === null ? '' : String(s.graceDays);
    graceDaysTyped = false;
    escalateAfterValue = s.escalateAfter === null ? '' : String(s.escalateAfter);
    escalateAfterTyped = false;
    reviewSlaValue = s.reviewSla === null ? '' : String(s.reviewSla);
    reviewSlaTyped = false;
    pendingSlaValue = s.pendingSla === null ? '' : String(s.pendingSla);
    pendingSlaTyped = false;
    maxOpenValue = s.maxOpen === null ? '' : String(s.maxOpen);
    maxOpenTyped = false;
    scoreMidValue = s.scoreMid === null ? '' : String(s.scoreMid);
    scoreMidTyped = false;
    scoreHighValue = s.scoreHigh === null ? '' : String(s.scoreHigh);
    scoreHighTyped = false;
    scoreLogValue = s.scoreLog ?? '';
    scoreLogTyped = false;
    proofKindsValue = s.proofKinds;
    proofKindsTyped = false;
    defaultGradeValue = s.defaultGrade ?? '';
    defaultGradeTyped = false;
    entryDateValue = s.entryDate ?? '';
    entryDateTyped = false;
    potValue = s.pot ?? '';
    potTyped = false;
    alertThresholdValue = s.alertThreshold ?? '';
    alertThresholdTyped = false;
    late.rounding = s.roundingDated;
    roundingValue = s.rounding ?? '';
    roundingTyped = false;
    parentValue = s.parent ?? '';
    parentTyped = false;
    parentSheet.id = s.parent;
    fiscal.startMonth = s.fiscalStartMonth;
    fiscalStartValue = String(s.fiscalStartMonth);
    fiscalStartTyped = false;
    fromValue = { ...NO_FROM };
  }

  // Re-read whenever the sheet's today changes: the dated settings in force follow it.
  $effect(() => {
    void session.today;
    getSettings(sheet).then(show).catch(() => (settingsError = 'Could not load the settings.'));
  });

  /** The from-date typed for a setting, trimmed; undefined for none (the sheet's today). */
  function fromOf(key: DatedKey): string | undefined {
    const from = (fromValue[key] ?? '').trim();
    return from === '' ? undefined : from;
  }

  async function submitSettings(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (savingSettings) return;
    settingsError = '';
    const change: SettingsChange = {};
    if (clerkLimitTyped) {
      change.clerkLimit = clerkLimit.trim();
      change.clerkLimitFrom = fromOf('clerk-limit');
    }
    const typedClerks = gradeCodes().filter((g) => gradeClerkTyped[g]);
    if (typedClerks.length > 0) {
      change.gradeClerkLimit = Object.fromEntries(typedClerks.map((g) => [g, (gradeClerkValue[g] ?? "").trim()]));
      change.gradeClerkLimitFrom = Object.fromEntries(typedClerks.flatMap((g) => {
        const from = fromOf(`clerk-limit-${g}`);
        return from === undefined ? [] : [[g, from]];
      }));
    }
    if (floorTyped) {
      change.floor = floorValue.trim();
      change.floorFrom = fromOf('floor');
    }
    if (termsTyped) {
      change.terms = termsValue.trim();
      change.termsFrom = fromOf('terms');
    }
    const typedGrades = gradeCodes().filter((g) => gradeTermsTyped[g]);
    if (typedGrades.length > 0) {
      change.gradeTerms = Object.fromEntries(typedGrades.map((g) => [g, (gradeTermsValue[g] ?? "").trim()]));
      change.gradeTermsFrom = Object.fromEntries(typedGrades.flatMap((g) => {
        const from = fromOf(`terms-${g}`);
        return from === undefined ? [] : [[g, from]];
      }));
    }
    const typedGraces = gradeCodes().filter((g) => gradeGraceTyped[g]);
    if (typedGraces.length > 0) {
      change.gradeGrace = Object.fromEntries(typedGraces.map((g) => [g, (gradeGraceValue[g] ?? "").trim()]));
      change.gradeGraceFrom = Object.fromEntries(typedGraces.flatMap((g) => {
        const from = fromOf(`grace-${g}`);
        return from === undefined ? [] : [[g, from]];
      }));
    }
    if (latePctTyped) {
      change.latePct = latePctValue.trim();
      change.latePctFrom = fromOf('late-pct');
    }
    if (policyDateTyped) change.policyDate = policyDateValue.trim();
    if (numberingFromTyped) change.periodNumberingFrom = numberingFromValue.trim();
    if (capTyped) {
      change.cap = capValue.trim();
      change.capFrom = fromOf('cap');
    }
    if (proofThresholdTyped) {
      change.proofThreshold = proofThresholdValue.trim();
      change.proofThresholdFrom = fromOf('proof-threshold');
    }
    const typedProofs = gradeCodes().filter((g) => gradeProofTyped[g]);
    if (typedProofs.length > 0) {
      change.gradeProofThreshold = Object.fromEntries(typedProofs.map((g) => [g, (gradeProofValue[g] ?? "").trim()]));
      change.gradeProofThresholdFrom = Object.fromEntries(typedProofs.flatMap((g) => {
        const from = fromOf(`proof-threshold-${g}`);
        return from === undefined ? [] : [[g, from]];
      }));
    }
    if (noteThresholdTyped) {
      change.noteThreshold = noteThresholdValue.trim();
      change.noteThresholdFrom = fromOf('note-threshold');
    }
    if (reviewThresholdTyped) {
      change.reviewThreshold = reviewThresholdValue.trim();
      change.reviewThresholdFrom = fromOf('review-threshold');
    }
    if (graceDaysTyped) change.graceDays = graceDaysValue.trim();
    if (escalateAfterTyped) change.escalateAfter = escalateAfterValue.trim();
    if (reviewSlaTyped) change.reviewSla = reviewSlaValue.trim();
    if (pendingSlaTyped) change.pendingSla = pendingSlaValue.trim();
    if (maxOpenTyped) change.maxOpen = maxOpenValue.trim();
    if (scoreMidTyped) change.scoreMid = scoreMidValue.trim();
    if (scoreHighTyped) change.scoreHigh = scoreHighValue.trim();
    if (scoreLogTyped) change.scoreLog = scoreLogValue.trim();
    if (proofKindsTyped) change.proofKinds = proofKindsValue.trim();
    if (defaultGradeTyped) change.defaultGrade = defaultGradeValue.trim().toUpperCase();
    if (entryDateTyped) change.entryDate = entryDateValue.trim();
    if (potTyped) change.pot = potValue.trim();
    if (alertThresholdTyped) change.alertThreshold = alertThresholdValue.trim();
    if (roundingTyped) {
      change.rounding = roundingValue.trim();
      change.roundingFrom = fromOf('rounding');
    }
    if (parentTyped) change.parent = parentValue.trim();
    if (fiscalStartTyped) change.fiscalStartMonth = fiscalStartValue.trim();
    const typedPerms = PERM_ACTIONS.filter((a) => permTyped[a]);
    if (typedPerms.length > 0) {
      change.permissions = Object.fromEntries(typedPerms.map((a) => [a, permValue[a].trim()]));
    }
    for (const a of typedPerms) {
      const roles = change.permissions?.[a];
      if (roles && !PERM.test(roles)) {
        settingsError = `Type who may ${a} as a comma separated list of roles (clerk, steward), or leave it blank for the standing rule.`;
        return;
      }
    }
    const typedFroms = [change.clerkLimitFrom, change.floorFrom, change.termsFrom, change.latePctFrom, change.capFrom, change.proofThresholdFrom, change.noteThresholdFrom, change.reviewThresholdFrom, change.roundingFrom,
      ...Object.values(change.gradeTermsFrom ?? {}), ...Object.values(change.gradeGraceFrom ?? {}),
      ...Object.values(change.gradeProofThresholdFrom ?? {}), ...Object.values(change.gradeClerkLimitFrom ?? {})];
    if (typedFroms.some((from) => from !== undefined && !(DATE.test(from) && !Number.isNaN(Date.parse(from))))) {
      settingsError = "Type each from-date as a date (YYYY-MM-DD), or leave it blank for the sheet's today.";
      return;
    }
    if (change.cap && !LIMIT.test(change.cap)) {
      settingsError = 'Type the cap as an amount of 0.00 or more, with up to two decimals, or leave it blank for no cap.';
      return;
    }
    if (change.proofThreshold && !LIMIT.test(change.proofThreshold)) {
      settingsError = 'Type the proof threshold as an amount of 0.00 or more, with up to two decimals, or leave it blank for none.';
      return;
    }
    for (const g of typedProofs) {
      const amount = change.gradeProofThreshold?.[g];
      if (amount && !LIMIT.test(amount)) {
        settingsError = `Type the proof threshold for grade ${g} as an amount of 0.00 or more, with up to two decimals, or leave it blank for the sheet's.`;
        return;
      }
    }
    if (change.noteThreshold && !LIMIT.test(change.noteThreshold)) {
      settingsError = 'Type the note threshold as an amount of 0.00 or more, with up to two decimals, or leave it blank for none.';
      return;
    }
    if (change.reviewThreshold && !LIMIT.test(change.reviewThreshold)) {
      settingsError = 'Type the review threshold as an amount of 0.00 or more, with up to two decimals, or leave it blank for none.';
      return;
    }
    if (change.clerkLimit && !LIMIT.test(change.clerkLimit)) {
      settingsError = 'Type the clerk limit as an amount of 0.00 or more, with up to two decimals, or leave it blank.';
      return;
    }
    for (const g of typedClerks) {
      const amount = change.gradeClerkLimit?.[g];
      if (amount && !LIMIT.test(amount)) {
        settingsError = `Type the clerk limit for grade ${g} as an amount of 0.00 or more, with up to two decimals, or leave it blank for the sheet's.`;
        return;
      }
    }
    if (change.floor && !LIMIT.test(change.floor)) {
      settingsError = 'Type the floor as an amount of 0.00 or more, with up to two decimals, or leave it blank for 1.00.';
      return;
    }
    if (change.terms && !DAYS.test(change.terms)) {
      settingsError = 'Type the terms as a whole number of days, 0 or more, or leave them blank for 14.';
      return;
    }
    for (const g of typedGrades) {
      const days = change.gradeTerms?.[g];
      if (days && !DAYS.test(days)) {
        settingsError = `Type the terms for grade ${g} as a whole number of days, 0 or more, or leave them blank for the sheet's terms.`;
        return;
      }
    }
    for (const g of typedGraces) {
      const days = change.gradeGrace?.[g];
      if (days && !DAYS.test(days)) {
        settingsError = `Type the grace for grade ${g} as a whole number of days, 0 or more, or leave it blank for none.`;
        return;
      }
    }
    if (change.latePct && !PCT.test(change.latePct)) {
      settingsError = 'Type the late percent as a percent of 0.00 or more, with up to two decimals, or leave it blank for 0.00.';
      return;
    }
    if (change.policyDate && !(DATE.test(change.policyDate) && !Number.isNaN(Date.parse(change.policyDate)))) {
      settingsError = "Type the policy date as a date (YYYY-MM-DD), or leave it blank for the sheet's today.";
      return;
    }
    if (change.periodNumberingFrom && !(DATE.test(change.periodNumberingFrom) && !Number.isNaN(Date.parse(change.periodNumberingFrom)))) {
      settingsError = 'Type the period numbering from as a date (YYYY-MM-DD), or leave it blank for off.';
      return;
    }
    if (change.graceDays && !DAYS.test(change.graceDays)) {
      settingsError = 'Type the grace days as a whole number of days, 0 or more, or leave them blank for off.';
      return;
    }
    if (change.escalateAfter && !DAYS.test(change.escalateAfter)) {
      settingsError = 'Type the escalation gap as a whole number of days, 0 or more, or leave it blank for off.';
      return;
    }
    if (change.reviewSla && !DAYS.test(change.reviewSla)) {
      settingsError = 'Type the review SLA as a whole number of days, 0 or more, or leave it blank for none.';
      return;
    }
    if (change.pendingSla && !DAYS.test(change.pendingSla)) {
      settingsError = 'Type the pending SLA as a whole number of days, 0 or more, or leave it blank for none.';
      return;
    }
    if (change.maxOpen && !DAYS.test(change.maxOpen)) {
      settingsError = 'Type the maximum of open claims as a whole number, 0 or more, or leave it blank for none.';
      return;
    }
    if ((change.scoreMid && !WHOLE.test(change.scoreMid)) || (change.scoreHigh && !WHOLE.test(change.scoreHigh))) {
      settingsError = 'Type each score threshold as a whole number, or leave it blank for none.';
      return;
    }
    if (change.scoreLog && change.scoreLog !== 'on') {
      settingsError = 'Type the score log as on, or leave it blank for off.';
      return;
    }
    if (change.proofKinds && change.proofKinds.split(',').some((k) => k.trim() !== '' && !(PROOF_KINDS as readonly string[]).includes(k.trim().toLowerCase()))) {
      settingsError = `Type the proof kinds as a comma separated list of ${PROOF_KINDS.join(' and ')}, or leave them blank for none.`;
      return;
    }
    if (change.defaultGrade && !gradeCodes().includes(change.defaultGrade)) {
      settingsError = `Type the default grade as one of ${gradeCodes().join(', ')}, or leave it blank for A.`;
      return;
    }
    if (change.entryDate && !(DATE.test(change.entryDate) && !Number.isNaN(Date.parse(change.entryDate)))) {
      settingsError = 'Type the entry date as a date (YYYY-MM-DD), or leave it blank for off.';
      return;
    }
    if (change.pot && !LIMIT.test(change.pot)) {
      settingsError = 'Type the pot as an amount of 0.00 or more, with up to two decimals, or leave it blank for none.';
      return;
    }
    if (change.alertThreshold && !LIMIT.test(change.alertThreshold)) {
      settingsError = 'Type the alert threshold as an amount of 0.00 or more, with up to two decimals, or leave it blank for off.';
      return;
    }
    if (change.rounding && !(ROUNDING_MODES as string[]).includes(change.rounding)) {
      settingsError = 'Type the rounding mode as half-up or half-even, or leave it blank for none (then the policy date decides).';
      return;
    }
    if (change.fiscalStartMonth && !(/^\d{1,2}$/.test(change.fiscalStartMonth) && Number(change.fiscalStartMonth) >= 1 && Number(change.fiscalStartMonth) <= 12)) {
      settingsError = 'Type the fiscal year start month as a month, 1 to 12, or leave it blank for 1.';
      return;
    }
    if (change.parent && change.parent === sheet) {
      settingsError = 'A sheet cannot be its own parent.';
      return;
    }
    savingSettings = true;
    try {
      show(await saveSettings(sheet, change));
    } catch {
      settingsError = change.parent
        ? `Could not save the settings: the parent must be a sheet that has been loaded and does not have this sheet as an ancestor.`
        : 'Could not save the settings.';
    } finally {
      savingSettings = false;
    }
  }

  async function submitRole(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (savingRole) return;
    roleError = '';
    const user = roleUser.trim();
    const role = roleValue.trim();
    if (!user || /\s/.test(user)) {
      roleError = 'Type a user name, without spaces.';
      return;
    }
    if (!(ROLES as string[]).includes(role)) {
      roleError = 'The role must be clerk, steward, viewer or restricted.';
      return;
    }
    savingRole = true;
    try {
      settings = await setRole(sheet, user, role);
      roleUser = '';
      roleValue = '';
    } catch {
      roleError = `Could not set the role for ${user}.`;
    } finally {
      savingRole = false;
    }
  }
</script>

<section data-testid="settings">
  <h2>Settings</h2>
  <form data-testid="settings-form" onsubmit={submitSettings} oninput={() => (settingsError = '')}>
    <p>Clerk limit in force (on the sheet's today): <span data-testid="setting-clerk-limit-current">{fig(settings.clerkLimit ?? '')}</span></p>
    <label>
      Clerk limit (blank: no limit)
      <input data-testid="setting-clerk-limit" inputmode="decimal" bind:value={clerkLimit} onfocus={() => (clerkLimitTyped = true)} oninput={() => (clerkLimitTyped = true)} />
    </label>
    <label>
      Clerk limit from (blank: the sheet's today)
      <input data-testid="setting-clerk-limit-from" inputmode="numeric" placeholder="YYYY-MM-DD" bind:value={fromValue['clerk-limit']} oninput={() => (clerkLimitTyped = true)} />
    </label>
    {#each gradeCodes() as g (g)}
      <p>Clerk limit for grade {g} in force (on the sheet's today; blank: the sheet's): <span data-testid="setting-clerk-limit-{g}-current">{fig(settings.gradeClerkLimit?.[g] ?? '')}</span></p>
      <label>
        Clerk limit for grade {g}: used instead of the sheet's for a claim of a person of grade {g} (blank: none, the sheet's)
        <input data-testid="setting-clerk-limit-{g}" inputmode="decimal" bind:value={gradeClerkValue[g]} onfocus={() => (gradeClerkTyped[g] = true)} oninput={() => (gradeClerkTyped[g] = true)} />
      </label>
      <label>
        Clerk limit for grade {g} from (blank: the sheet's today)
        <input data-testid="setting-clerk-limit-{g}-from" inputmode="numeric" placeholder="YYYY-MM-DD" bind:value={fromValue[`clerk-limit-${g}`]} oninput={() => (gradeClerkTyped[g] = true)} />
      </label>
    {/each}
    <p>Floor in force: <span data-testid="setting-floor-current">{fig(settings.floor)}</span></p>
    <label>
      Floor: the least a claim's live due can be (blank: 1.00)
      <input data-testid="setting-floor" inputmode="decimal" bind:value={floorValue} onfocus={() => (floorTyped = true)} oninput={() => (floorTyped = true)} />
    </label>
    <label>
      Floor from (blank: the sheet's today)
      <input data-testid="setting-floor-from" inputmode="numeric" placeholder="YYYY-MM-DD" bind:value={fromValue['floor']} oninput={() => (floorTyped = true)} />
    </label>
    <p>Terms in force (days): <span data-testid="setting-terms-current">{settings.terms}</span></p>
    <label>
      Terms: days after its date a claim is due by, for a grade without its own; fixed on a claim when it is added (blank: 14)
      <input data-testid="setting-terms" inputmode="numeric" bind:value={termsValue} onfocus={() => (termsTyped = true)} oninput={() => (termsTyped = true)} />
    </label>
    <label>
      Terms from (blank: the sheet's today)
      <input data-testid="setting-terms-from" inputmode="numeric" placeholder="YYYY-MM-DD" bind:value={fromValue['terms']} oninput={() => (termsTyped = true)} />
    </label>
    {#each gradeCodes() as g (g)}
      <p>Terms for grade {g} in force (days; blank: the sheet's terms): <span data-testid="setting-terms-{g}-current">{settings.gradeTerms[g] ?? ''}</span></p>
      <label>
        Terms for grade {g}: days after its date a claim of a person of grade {g} is due by (blank: the sheet's terms)
        <input data-testid="setting-terms-{g}" inputmode="numeric" bind:value={gradeTermsValue[g]} onfocus={() => (gradeTermsTyped[g] = true)} oninput={() => (gradeTermsTyped[g] = true)} />
      </label>
      <label>
        Terms for grade {g} from (blank: the sheet's today)
        <input data-testid="setting-terms-{g}-from" inputmode="numeric" placeholder="YYYY-MM-DD" bind:value={fromValue[`terms-${g}`]} oninput={() => (gradeTermsTyped[g] = true)} />
      </label>
    {/each}
    {#each gradeCodes() as g (g)}
      <p>Grace for grade {g} in force (days; blank: none): <span data-testid="setting-grace-{g}-current">{settings.gradeGrace[g] ?? ''}</span></p>
      <label>
        Grace for grade {g}: days past its due-by before a claim of a person of grade {g} on its date is overdue, and its late charge counts from (blank: none)
        <input data-testid="setting-grace-{g}" inputmode="numeric" bind:value={gradeGraceValue[g]} onfocus={() => (gradeGraceTyped[g] = true)} oninput={() => (gradeGraceTyped[g] = true)} />
      </label>
      <label>
        Grace for grade {g} from (blank: the sheet's today)
        <input data-testid="setting-grace-{g}-from" inputmode="numeric" placeholder="YYYY-MM-DD" bind:value={fromValue[`grace-${g}`]} oninput={() => (gradeGraceTyped[g] = true)} />
      </label>
    {/each}
    <p>Late percent in force: <span data-testid="setting-late-pct-current">{fig(settings.latePct)}</span></p>
    <label>
      Late percent: added to an overdue claim's due for every full 30 days overdue (blank: 0.00)
      <input data-testid="setting-late-pct" inputmode="decimal" bind:value={latePctValue} onfocus={() => (latePctTyped = true)} oninput={() => (latePctTyped = true)} />
    </label>
    <label>
      Late percent from (blank: the sheet's today)
      <input data-testid="setting-late-pct-from" inputmode="numeric" placeholder="YYYY-MM-DD" bind:value={fromValue['late-pct']} oninput={() => (latePctTyped = true)} />
    </label>
    <p>Policy date in force: <span data-testid="setting-policy-date-current">{settings.policyDate ?? ''}</span></p>
    <label>
      Policy date: a claim dated before it rounds half up, on or after it half to even (blank: the sheet's today)
      <input data-testid="setting-policy-date" inputmode="numeric" placeholder="YYYY-MM-DD" bind:value={policyDateValue} onfocus={() => (policyDateTyped = true)} oninput={() => (policyDateTyped = true)} />
    </label>
    <p>Period numbering from in force: <span data-testid="setting-period-numbering-from-current">{settings.periodNumberingFrom ?? ''}</span></p>
    <label>
      Period numbering from: once the sheet's today is on or after it, a claim opened is numbered within its period (blank: off)
      <input data-testid="setting-period-numbering-from" inputmode="numeric" placeholder="YYYY-MM-DD" bind:value={numberingFromValue} onfocus={() => (numberingFromTyped = true)} oninput={() => (numberingFromTyped = true)} />
    </label>
    <p>Policy version: <span data-testid="policy-version">{settings.policyVersions.length}</span></p>
    <button type="button" data-testid="policy-show" onclick={showPolicy}>Show policy versions</button>
    {#if policyError}<p data-testid="policy-error" role="alert">{policyError}</p>{/if}
    <button type="button" data-testid="export-policy" onclick={exportPolicy}>Export policy CSV</button>
    {#if policyExportError}<p data-testid="export-policy-error" role="alert">{policyExportError}</p>{/if}
    {#if policyShown}
      <ul>
        {#each policyShown as v (v.version)}
          <li data-testid="policy-line">{v.version} {v.from ?? 'start'} {v.key}={v.value} {v.claims}</li>
        {/each}
      </ul>
    {/if}
    <p>Cap in force: <span data-testid="setting-cap-current">{fig(settings.cap ?? '')}</span></p>
    <label>
      Cap: the most a person's due-total can be (blank: no cap)
      <input data-testid="setting-cap" inputmode="decimal" bind:value={capValue} onfocus={() => (capTyped = true)} oninput={() => (capTyped = true)} />
    </label>
    <label>
      Cap from (blank: the sheet's today)
      <input data-testid="setting-cap-from" inputmode="numeric" placeholder="YYYY-MM-DD" bind:value={fromValue['cap']} oninput={() => (capTyped = true)} />
    </label>
    <p>Proof threshold in force: <span data-testid="setting-proof-threshold-current">{fig(settings.proofThreshold ?? '')}</span></p>
    <label>
      Proof threshold: a claim whose due is above the one in force on its date needs a proof to be settled or approved (blank: none)
      <input data-testid="setting-proof-threshold" inputmode="decimal" bind:value={proofThresholdValue} onfocus={() => (proofThresholdTyped = true)} oninput={() => (proofThresholdTyped = true)} />
    </label>
    <label>
      Proof threshold from (blank: the sheet's today)
      <input data-testid="setting-proof-threshold-from" inputmode="numeric" placeholder="YYYY-MM-DD" bind:value={fromValue['proof-threshold']} oninput={() => (proofThresholdTyped = true)} />
    </label>
    {#each gradeCodes() as g (g)}
      <p>Proof threshold for grade {g} in force (blank: the sheet's): <span data-testid="setting-proof-threshold-{g}-current">{fig(settings.gradeProofThreshold[g] ?? '')}</span></p>
      <label>
        Proof threshold for grade {g}: used instead of the sheet's for a claim of a person of grade {g} on its date (blank: none, the sheet's)
        <input data-testid="setting-proof-threshold-{g}" inputmode="decimal" bind:value={gradeProofValue[g]} onfocus={() => (gradeProofTyped[g] = true)} oninput={() => (gradeProofTyped[g] = true)} />
      </label>
      <label>
        Proof threshold for grade {g} from (blank: the sheet's today)
        <input data-testid="setting-proof-threshold-{g}-from" inputmode="numeric" placeholder="YYYY-MM-DD" bind:value={fromValue[`proof-threshold-${g}`]} oninput={() => (gradeProofTyped[g] = true)} />
      </label>
    {/each}
    <p>Note threshold in force: <span data-testid="setting-note-threshold-current">{fig(settings.noteThreshold ?? '')}</span></p>
    <label>
      Note threshold: a claim whose due is above the one in force on its date cannot be opened with an empty note (blank: none)
      <input data-testid="setting-note-threshold" inputmode="decimal" bind:value={noteThresholdValue} onfocus={() => (noteThresholdTyped = true)} oninput={() => (noteThresholdTyped = true)} />
    </label>
    <label>
      Note threshold from (blank: the sheet's today)
      <input data-testid="setting-note-threshold-from" inputmode="numeric" placeholder="YYYY-MM-DD" bind:value={fromValue['note-threshold']} oninput={() => (noteThresholdTyped = true)} />
    </label>
    <p>Review threshold in force: <span data-testid="setting-review-threshold-current">{fig(settings.reviewThreshold ?? '')}</span></p>
    <label>
      Review threshold: a claim whose due is above the one in force on its date goes to review when opened, for a steward to open (blank: none)
      <input data-testid="setting-review-threshold" inputmode="decimal" bind:value={reviewThresholdValue} onfocus={() => (reviewThresholdTyped = true)} oninput={() => (reviewThresholdTyped = true)} />
    </label>
    <label>
      Review threshold from (blank: the sheet's today)
      <input data-testid="setting-review-threshold-from" inputmode="numeric" placeholder="YYYY-MM-DD" bind:value={fromValue['review-threshold']} oninput={() => (reviewThresholdTyped = true)} />
    </label>
    <p>Grace days in force (blank: off): <span data-testid="setting-grace-days-current">{settings.graceDays ?? ''}</span></p>
    <label>
      Grace days: when the sheet's today is changed, every open period whose to-date plus them is before it is closed (blank: off)
      <input data-testid="setting-grace-days" inputmode="numeric" bind:value={graceDaysValue} onfocus={() => (graceDaysTyped = true)} oninput={() => (graceDaysTyped = true)} />
    </label>
    <p>Escalation gap (blank: off): <span data-testid="setting-escalate-after-current">{settings.escalateAfter ?? ''}</span></p>
    <label>
      Escalation gap: reminding a claim at least this many days after its previous reminder escalates it, once per claim (blank: off)
      <input data-testid="setting-escalate-after" inputmode="numeric" bind:value={escalateAfterValue} onfocus={() => (escalateAfterTyped = true)} oninput={() => (escalateAfterTyped = true)} />
    </label>
    <p>Review SLA (blank: none): <span data-testid="setting-review-sla-current">{settings.reviewSla ?? ''}</span></p>
    <label>
      Review SLA: a claim still in review more than this many days after it went to review is review-late (blank: none)
      <input data-testid="setting-review-sla" inputmode="numeric" bind:value={reviewSlaValue} onfocus={() => (reviewSlaTyped = true)} oninput={() => (reviewSlaTyped = true)} />
    </label>
    <p>Pending SLA (blank: none): <span data-testid="setting-pending-sla-current">{settings.pendingSla ?? ''}</span></p>
    <label>
      Pending SLA: a claim still pending more than this many days after it went to pending is pending-late (blank: none)
      <input data-testid="setting-pending-sla" inputmode="numeric" bind:value={pendingSlaValue} onfocus={() => (pendingSlaTyped = true)} oninput={() => (pendingSlaTyped = true)} />
    </label>
    <p>Maximum open claims per person (blank: none): <span data-testid="setting-max-open-current">{settings.maxOpen ?? ''}</span></p>
    <label>
      Maximum open claims: opening a claim is refused while its person already has this many OPEN or PENDING claims (blank: none)
      <input data-testid="setting-max-open" inputmode="numeric" bind:value={maxOpenValue} onfocus={() => (maxOpenTyped = true)} oninput={() => (maxOpenTyped = true)} />
    </label>
    <p>Mid score threshold (blank: none): <span data-testid="setting-score-mid-current">{settings.scoreMid ?? ''}</span></p>
    <label>
      Mid score threshold: while both thresholds are set, a person whose score is at or above this is MID (blank: none)
      <input data-testid="setting-score-mid" inputmode="numeric" bind:value={scoreMidValue} onfocus={() => (scoreMidTyped = true)} oninput={() => (scoreMidTyped = true)} />
    </label>
    <p>High score threshold (blank: none): <span data-testid="setting-score-high-current">{settings.scoreHigh ?? ''}</span></p>
    <label>
      High score threshold: while both thresholds are set, a person whose score is at or above this is HIGH (blank: none)
      <input data-testid="setting-score-high" inputmode="numeric" bind:value={scoreHighValue} onfocus={() => (scoreHighTyped = true)} oninput={() => (scoreHighTyped = true)} />
    </label>
    <p>Score log (on, or blank: off): <span data-testid="setting-score-log-current">{settings.scoreLog ?? ''}</span></p>
    <label>
      Score log: while on, changing the sheet's today records each person's score on the day being left (on, or blank: off)
      <input data-testid="setting-score-log" bind:value={scoreLogValue} onfocus={() => (scoreLogTyped = true)} oninput={() => (scoreLogTyped = true)} />
    </label>
    <p>Proof kinds (blank: none): <span data-testid="setting-proof-kinds-current">{settings.proofKinds}</span></p>
    <label>
      Proof kinds: while set, a claim above the proof threshold needs at least one proof of each listed kind (comma separated: receipt, photo) before it can be settled or approved (blank: none)
      <input data-testid="setting-proof-kinds" bind:value={proofKindsValue} onfocus={() => (proofKindsTyped = true)} oninput={() => (proofKindsTyped = true)} />
    </label>
    <p>Default grade (blank: A): <span data-testid="setting-default-grade-current">{settings.defaultGrade ?? ''}</span></p>
    <label>
      Default grade: the grade the quick-add bar gives a new person, and an imported line with a blank grade takes (blank: A)
      <input data-testid="setting-default-grade" bind:value={defaultGradeValue} onfocus={() => (defaultGradeTyped = true)} oninput={() => (defaultGradeTyped = true)} />
    </label>
    <p>Entry date in force (blank: off): <span data-testid="setting-entry-date-current">{settings.entryDate ?? ''}</span></p>
    <label>
      Entry date: while set, a new claim with no date typed is dated it instead of the sheet's today (blank: off)
      <input data-testid="setting-entry-date" inputmode="numeric" placeholder="YYYY-MM-DD" bind:value={entryDateValue} onfocus={() => (entryDateTyped = true)} oninput={() => (entryDateTyped = true)} />
    </label>
    <p>Pot (blank: none): <span data-testid="setting-pot-current">{fig(settings.pot ?? '')}</span></p>
    <label>
      Pot: shared out among each balanced pool's members as their cuts (blank: none)
      <input data-testid="setting-pot" inputmode="decimal" bind:value={potValue} onfocus={() => (potTyped = true)} oninput={() => (potTyped = true)} />
    </label>
    <p>Alert threshold (blank: off): <span data-testid="setting-alert-threshold-current">{fig(settings.alertThreshold ?? '')}</span></p>
    <label>
      Alert threshold: a person whose due-total rises above it is alerted in the audit (blank: off)
      <input data-testid="setting-alert-threshold" inputmode="decimal" bind:value={alertThresholdValue} onfocus={() => (alertThresholdTyped = true)} oninput={() => (alertThresholdTyped = true)} />
    </label>
    <p>Rounding mode in force (blank: none, the policy date decides): <span data-testid="setting-rounding-current">{settings.rounding ?? ''}</span></p>
    <label>
      Rounding mode: half-up or half-even; a claim whose date has one in force rounds every live figure by it (blank: none)
      <input data-testid="setting-rounding" list="rounding-modes" bind:value={roundingValue} onfocus={() => (roundingTyped = true)} oninput={() => (roundingTyped = true)} />
      <datalist id="rounding-modes">{#each ROUNDING_MODES as m (m)}<option value={m}></option>{/each}</datalist>
    </label>
    <label>
      Rounding mode from (blank: the sheet's today)
      <input data-testid="setting-rounding-from" inputmode="numeric" placeholder="YYYY-MM-DD" bind:value={fromValue['rounding']} oninput={() => (roundingTyped = true)} />
    </label>
    <p>Parent sheet (blank: none): <span data-testid="setting-parent-current">{settings.parent ?? ''}</span></p>
    <label>
      Parent sheet: a grade with no rate in force on a date here takes the parent's, up to three levels up, then a cloned sheet takes the rates of the sheet it was cloned from (blank: none)
      <input data-testid="setting-parent" bind:value={parentValue} onfocus={() => (parentTyped = true)} oninput={() => (parentTyped = true)} />
    </label>
    <p>Fiscal year start month in force: <span data-testid="setting-fiscal-start-month-current">{settings.fiscalStartMonth}</span></p>
    <label>
      Fiscal year start month: a fiscal year starts on the first of it, and is named FY&lt;yyyy&gt; by the year it starts in (blank: 1)
      <input data-testid="setting-fiscal-start-month" inputmode="numeric" bind:value={fiscalStartValue} onfocus={() => (fiscalStartTyped = true)} oninput={() => (fiscalStartTyped = true)} />
    </label>
    <fieldset>
      <legend>Permissions: the roles that may take each action, comma separated (blank: the standing rule)</legend>
      {#each PERM_ACTIONS as a (a)}
        <p>May {a} in force (blank: the standing rule, {STANDING[a]}): <span data-testid="setting-perm-{a}-current">{settings.permissions[a] ?? ''}</span></p>
        <label>
          Roles that may {a}
          <input data-testid="setting-perm-{a}" placeholder={STANDING[a]} bind:value={permValue[a]} onfocus={() => (permTyped[a] = true)} oninput={() => (permTyped[a] = true)} />
        </label>
      {/each}
    </fieldset>
    <button type="submit" data-testid="settings-save" disabled={savingSettings}>Save settings</button>
    {#if settingsError}<p data-testid="settings-error" role="alert">{settingsError}</p>{/if}
  </form>

  <h3>Roles</h3>
  <p>Any name not listed is a clerk.</p>
  <ul data-testid="roles-list">
    {#each settings.roles as r (r.user)}
      <li data-testid="role-row-{r.user}">
        <span data-testid="role-user">{r.user}</span>: <span data-testid="role-value">{r.role}</span>
      </li>
    {/each}
  </ul>
  <form data-testid="role-form" onsubmit={submitRole} oninput={() => (roleError = '')}>
    <label>
      User
      <input data-testid="role-form-user" bind:value={roleUser} />
    </label>
    <label>
      Role
      <input data-testid="role-form-role" list="role-options" bind:value={roleValue} />
      <datalist id="role-options">
        {#each ROLES as r (r)}<option value={r}></option>{/each}
      </datalist>
    </label>
    <button type="submit" data-testid="role-form-submit" disabled={savingRole}>Set role</button>
    {#if roleError}<p data-testid="role-form-error" role="alert">{roleError}</p>{/if}
  </form>
</section>
