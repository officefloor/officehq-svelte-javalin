<script lang="ts">
  import { grades } from '../grades.svelte';
  import { fig } from '../locale.svelte';
  import { settings, policyVersion, policyVersionOn, setRole, delegate, saveSettings, loadSettings, ROLES, ASSIGNABLE_ROLES, PERM_ACTIONS, type PermAction, LIMIT, DAYS, DATE, ROUNDING_MODES, type RoundingMode, type Role, type DatedKey, type SettingsValues } from '../settings.svelte';
  import { session } from '../session.svelte';
  import { PCT, loadRates, claimDueCents, showHundredths } from '../rates.svelte';
  import { GRADES, type Grade, people, loadPeople, liveClaims } from '../people.svelte';
  import { PROOF_KINDS, claims, loadClaims, claimsOf } from '../claims.svelte';
  import { loadPeriods } from '../periods.svelte';
  import { loadHolidays } from '../holidays.svelte';
  import { csvValue, downloadCsv } from '../csv';

  let roleUser = $state('');
  let roleValue = $state('');
  let roleError = $state('');
  let delegateUser = $state('');
  let delegateFrom = $state('');
  let delegateTo = $state('');
  let delegateError = $state('');
  // The fields show the values in force until edited; only the settings whose field was entered
  // (focused) or edited since the last save are saved — so saving a field cleared to what it
  // already shows still saves it.
  let limit = $state('');
  let floor = $state('');
  let cap = $state('');
  let terms = $state('');
  // Terms per grade: blank means the grade uses the sheet's terms.
  let gradeTerms = $state<Record<Grade, string>>({ A: '', B: '', C: '' });
  let gradeTermsTouched = $state<Record<Grade, boolean>>({ A: false, B: false, C: false });
  // Grace days per grade: blank means the grade has none.
  let gradeGrace = $state<Record<Grade, string>>({ A: '', B: '', C: '' });
  let gradeGraceTouched = $state<Record<Grade, boolean>>({ A: false, B: false, C: false });
  // Clerk limit per grade: blank means the grade follows the sheet's.
  let gradeClerkLimit = $state<Record<Grade, string>>({ A: '', B: '', C: '' });
  let gradeClerkLimitTouched = $state<Record<Grade, boolean>>({ A: false, B: false, C: false });
  let latePct = $state('');
  let proofThreshold = $state('');
  // Proof threshold per grade: blank means the grade follows the sheet's.
  let gradeProofThreshold = $state<Record<Grade, string>>({ A: '', B: '', C: '' });
  let gradeProofThresholdTouched = $state<Record<Grade, boolean>>({ A: false, B: false, C: false });
  let noteThreshold = $state('');
  let reviewThreshold = $state('');
  // The rounding mode: blank means none (claims round as the policy date says).
  let rounding = $state('');
  let policyDate = $state('');
  let periodNumberingFrom = $state('');
  // Grace days: blank means off (no period is closed when the sheet's today moves).
  let graceDays = $state('');
  let escalateAfter = $state('');
  let reviewSla = $state('');
  let pendingSla = $state('');
  let maxOpen = $state('');
  let scoreMid = $state('');
  let scoreHigh = $state('');
  let scoreLog = $state('');
  // The month (1 to 12) the fiscal year starts in; not dated.
  let fiscalStartMonth = $state('');
  // The entry date: blank means off (a new claim without a date takes the sheet's today).
  let entryDate = $state('');
  // The pot: blank means none (not dated).
  let pot = $state('');
  // The alert threshold: blank means off (not dated).
  let alertThreshold = $state('');
  // The proof kinds: a comma separated list of receipt and photo; blank means none (not dated).
  let proofKinds = $state('');
  // The default grade (not dated): blank means A.
  let defaultGrade = $state('');
  // The parent sheet: blank means none (not dated).
  let parent = $state('');
  // The from-date of each dated setting: blank means the sheet's today.
  let from = $state<Record<DatedKey, string>>({ clerkLimit: '', 'clerk-limit-A': '', 'clerk-limit-B': '', 'clerk-limit-C': '', floor: '', cap: '', terms: '', 'terms-A': '', 'terms-B': '', 'terms-C': '', 'grace-A': '', 'grace-B': '', 'grace-C': '', latePct: '', proofThreshold: '', 'proof-threshold-A': '', 'proof-threshold-B': '', 'proof-threshold-C': '', noteThreshold: '', reviewThreshold: '', rounding: '' });
  const NO_FROM: Record<DatedKey, string> = { clerkLimit: '', 'clerk-limit-A': '', 'clerk-limit-B': '', 'clerk-limit-C': '', floor: '', cap: '', terms: '', 'terms-A': '', 'terms-B': '', 'terms-C': '', 'grace-A': '', 'grace-B': '', 'grace-C': '', latePct: '', proofThreshold: '', 'proof-threshold-A': '', 'proof-threshold-B': '', 'proof-threshold-C': '', noteThreshold: '', reviewThreshold: '', rounding: '' };
  // The values in force follow the sheet's today: re-read them when it changes.
  let seenToday = '';
  $effect(() => {
    const today = session.today;
    const sheet = session.sheet;
    if (!sheet || !today || today === seenToday) return;
    const first = seenToday === '';
    seenToday = today;
    if (!first) loadSettings(sheet).catch(() => {});
  });
  let touched = $state({ limit: false, floor: false, cap: false, terms: false, latePct: false, proofThreshold: false, noteThreshold: false, reviewThreshold: false, rounding: false, policyDate: false, periodNumberingFrom: false, graceDays: false, escalateAfter: false, reviewSla: false, pendingSla: false, maxOpen: false, scoreMid: false, scoreHigh: false, scoreLog: false, fiscalStartMonth: false, entryDate: false, pot: false, alertThreshold: false, proofKinds: false, defaultGrade: false, parent: false });
  $effect(() => {
    const inForce = settings.clerkLimit ?? '';
    if (!touched.limit) limit = inForce;
  });
  $effect(() => {
    for (const g of GRADES) {
      const inForce = settings.gradeClerkLimit[g] ?? '';
      if (!gradeClerkLimitTouched[g]) gradeClerkLimit[g] = inForce;
    }
  });
  $effect(() => {
    const inForce = settings.floor;
    if (!touched.floor) floor = inForce;
  });
  $effect(() => {
    const inForce = settings.cap ?? '';
    if (!touched.cap) cap = inForce;
  });
  $effect(() => {
    const inForce = String(settings.terms);
    if (!touched.terms) terms = inForce;
  });
  $effect(() => {
    for (const g of GRADES) {
      const own = settings.gradeTerms[g];
      const inForce = own === null ? '' : String(own);
      if (!gradeTermsTouched[g]) gradeTerms[g] = inForce;
    }
  });
  $effect(() => {
    for (const g of GRADES) {
      const own = settings.gradeGrace[g];
      const inForce = own === null || own === undefined ? '' : String(own);
      if (!gradeGraceTouched[g]) gradeGrace[g] = inForce;
    }
  });
  $effect(() => {
    const inForce = settings.latePct;
    if (!touched.latePct) latePct = inForce;
  });
  $effect(() => {
    const inForce = settings.proofThreshold ?? '';
    if (!touched.proofThreshold) proofThreshold = inForce;
  });
  $effect(() => {
    for (const g of GRADES) {
      const inForce = settings.gradeProofThreshold[g] ?? '';
      if (!gradeProofThresholdTouched[g]) gradeProofThreshold[g] = inForce;
    }
  });
  $effect(() => {
    const inForce = settings.noteThreshold ?? '';
    if (!touched.noteThreshold) noteThreshold = inForce;
  });
  $effect(() => {
    const inForce = settings.reviewThreshold ?? '';
    if (!touched.reviewThreshold) reviewThreshold = inForce;
  });
  $effect(() => {
    const inForce = settings.rounding;
    if (!touched.rounding) rounding = inForce;
  });
  $effect(() => {
    const inForce = settings.policyDate;
    if (!touched.policyDate) policyDate = inForce;
  });
  $effect(() => {
    const inForce = settings.periodNumberingFrom;
    if (!touched.periodNumberingFrom) periodNumberingFrom = inForce;
  });
  $effect(() => {
    const inForce = settings.graceDays;
    if (!touched.graceDays) graceDays = inForce;
  });
  $effect(() => {
    const inForce = settings.escalateAfter;
    if (!touched.escalateAfter) escalateAfter = inForce;
  });
  $effect(() => {
    const inForce = settings.reviewSla;
    if (!touched.reviewSla) reviewSla = inForce;
  });
  $effect(() => {
    const inForce = settings.pendingSla;
    if (!touched.pendingSla) pendingSla = inForce;
  });
  $effect(() => {
    const inForce = settings.maxOpen;
    if (!touched.maxOpen) maxOpen = inForce;
  });
  $effect(() => {
    const inForce = settings.scoreMid;
    if (!touched.scoreMid) scoreMid = inForce;
  });
  $effect(() => {
    const inForce = settings.scoreHigh;
    if (!touched.scoreHigh) scoreHigh = inForce;
  });
  $effect(() => {
    const inForce = settings.scoreLog;
    if (!touched.scoreLog) scoreLog = inForce;
  });
  $effect(() => {
    const inForce = settings.fiscalStartMonth;
    if (!touched.fiscalStartMonth) fiscalStartMonth = inForce;
  });
  $effect(() => {
    const inForce = settings.entryDate;
    if (!touched.entryDate) entryDate = inForce;
  });
  $effect(() => {
    const inForce = settings.pot;
    if (!touched.pot) pot = inForce;
  });
  $effect(() => {
    const inForce = settings.alertThreshold;
    if (!touched.alertThreshold) alertThreshold = inForce;
  });
  $effect(() => {
    const inForce = settings.proofKinds;
    if (!touched.proofKinds) proofKinds = inForce;
  });
  $effect(() => {
    const inForce = settings.defaultGrade;
    if (!touched.defaultGrade) defaultGrade = inForce;
  });
  $effect(() => {
    const inForce = settings.parent;
    if (!touched.parent) parent = inForce;
  });
  // The permission matrix: each action's roles, comma separated; blank keeps the standing rule.
  let perms = $state<Record<PermAction, string>>({ open: '', settle: '', void: '', reassign: '', close: '', reopen: '', today: '' });
  let permsTouched = $state<Record<PermAction, boolean>>({ open: false, settle: false, void: false, reassign: false, close: false, reopen: false, today: false });
  $effect(() => {
    for (const a of PERM_ACTIONS) {
      const inForce = settings.permissions[a];
      if (!permsTouched[a]) perms[a] = inForce;
    }
  });
  let settingsError = $state('');
  // A submit still waiting for its answer: a second submit of the same form meanwhile is ignored.
  const pending = { role: false, settings: false, delegate: false };

  async function submitRole(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (pending.role) return;
    roleError = '';
    const user = roleUser.trim();
    const role = roleValue.trim();
    if (!user) {
      roleError = 'A user name is required.';
      return;
    }
    if (!(ASSIGNABLE_ROLES as string[]).includes(role)) {
      roleError = 'The role must be clerk, steward or viewer.';
      return;
    }
    pending.role = true;
    try {
      await setRole(user, role as Role);
      roleUser = '';
      roleValue = '';
    } catch {
      roleError = 'Could not set the role.';
    } finally {
      pending.role = false;
    }
  }

  async function submitDelegate(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (pending.delegate) return;
    delegateError = '';
    const user = delegateUser.trim();
    const from = delegateFrom.trim();
    const to = delegateTo.trim();
    if (!user) {
      delegateError = 'A user name is required.';
      return;
    }
    if ((from && !DATE.test(from)) || (to && !DATE.test(to))) {
      delegateError = 'The dates must be yyyy-mm-dd.';
      return;
    }
    if (from && to && to < from) {
      delegateError = 'The to-date must not be before the from-date.';
      return;
    }
    pending.delegate = true;
    try {
      await delegate(user, from, to);
      delegateUser = '';
      delegateFrom = '';
      delegateTo = '';
    } catch {
      delegateError = 'Could not delegate: only a steward can delegate the steward role.';
    } finally {
      pending.delegate = false;
    }
  }

  async function submitSettings(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (pending.settings) return;
    settingsError = '';
    const values: SettingsValues = {};
    const dated = (key: DatedKey): boolean => {
      const value = from[key].trim();
      if (value && !DATE.test(value)) {
        settingsError = 'A from-date must be a date (yyyy-mm-dd).';
        return false;
      }
      if (value) values[`${key}From`] = value;
      return true;
    };
    if (touched.limit) {
      const value = limit.trim();
      if (value && !LIMIT.test(value)) {
        settingsError = 'The clerk limit must be 0.00 or more, with up to two decimals.';
        return;
      }
      values.clerkLimit = value;
      if (!dated('clerkLimit')) return;
    }
    for (const g of GRADES) {
      if (!gradeClerkLimitTouched[g]) continue;
      const value = gradeClerkLimit[g].trim();
      if (value && !LIMIT.test(value)) {
        settingsError = `The clerk limit of grade ${g} must be 0.00 or more, with up to two decimals.`;
        return;
      }
      values[`clerk-limit-${g}`] = value;
      if (!dated(`clerk-limit-${g}`)) return;
    }
    if (touched.floor) {
      const value = floor.trim();
      if (value && !LIMIT.test(value)) {
        settingsError = 'The floor must be 0.00 or more, with up to two decimals.';
        return;
      }
      values.floor = value;
      if (!dated('floor')) return;
    }
    if (touched.cap) {
      const value = cap.trim();
      if (value && !LIMIT.test(value)) {
        settingsError = 'The cap must be 0.00 or more, with up to two decimals.';
        return;
      }
      values.cap = value;
      if (!dated('cap')) return;
    }
    if (touched.terms) {
      const value = terms.trim();
      if (value && !DAYS.test(value)) {
        settingsError = 'The terms must be a whole number of days, 0 or more.';
        return;
      }
      values.terms = value;
      if (!dated('terms')) return;
    }
    for (const g of GRADES) {
      if (!gradeTermsTouched[g]) continue;
      const value = gradeTerms[g].trim();
      if (value && !DAYS.test(value)) {
        settingsError = `The terms of grade ${g} must be a whole number of days, 0 or more.`;
        return;
      }
      values[`terms-${g}`] = value;
      if (!dated(`terms-${g}`)) return;
    }
    for (const g of GRADES) {
      if (!gradeGraceTouched[g]) continue;
      const value = gradeGrace[g].trim();
      if (value && !DAYS.test(value)) {
        settingsError = `The grace days of grade ${g} must be a whole number of days, 0 or more.`;
        return;
      }
      values[`grace-${g}`] = value;
      if (!dated(`grace-${g}`)) return;
    }
    if (touched.latePct) {
      const value = latePct.trim();
      if (value && !PCT.test(value)) {
        settingsError = 'The late percent must be 0.00 or more, with up to two decimals.';
        return;
      }
      values.latePct = value;
      if (!dated('latePct')) return;
    }
    if (touched.proofThreshold) {
      const value = proofThreshold.trim();
      if (value && !LIMIT.test(value)) {
        settingsError = 'The proof threshold must be 0.00 or more, with up to two decimals.';
        return;
      }
      values.proofThreshold = value;
      if (!dated('proofThreshold')) return;
    }
    for (const g of GRADES) {
      if (!gradeProofThresholdTouched[g]) continue;
      const value = gradeProofThreshold[g].trim();
      if (value && !LIMIT.test(value)) {
        settingsError = `The proof threshold of grade ${g} must be 0.00 or more, with up to two decimals.`;
        return;
      }
      values[`proof-threshold-${g}`] = value;
      if (!dated(`proof-threshold-${g}`)) return;
    }
    if (touched.noteThreshold) {
      const value = noteThreshold.trim();
      if (value && !LIMIT.test(value)) {
        settingsError = 'The note threshold must be 0.00 or more, with up to two decimals.';
        return;
      }
      values.noteThreshold = value;
      if (!dated('noteThreshold')) return;
    }
    if (touched.reviewThreshold) {
      const value = reviewThreshold.trim();
      if (value && !LIMIT.test(value)) {
        settingsError = 'The review threshold must be 0.00 or more, with up to two decimals.';
        return;
      }
      values.reviewThreshold = value;
      if (!dated('reviewThreshold')) return;
    }
    if (touched.rounding) {
      const value = rounding.trim();
      if (value && !ROUNDING_MODES.includes(value as RoundingMode)) {
        settingsError = 'The rounding mode must be half-up or half-even.';
        return;
      }
      values.rounding = value;
      if (!dated('rounding')) return;
    }
    if (touched.policyDate) {
      const value = policyDate.trim();
      if (value && !DATE.test(value)) {
        settingsError = 'The policy date must be a date (yyyy-mm-dd).';
        return;
      }
      values.policyDate = value;
    }
    if (touched.periodNumberingFrom) {
      const value = periodNumberingFrom.trim();
      if (value && !DATE.test(value)) {
        settingsError = 'The period numbering from-date must be a date (yyyy-mm-dd).';
        return;
      }
      values.periodNumberingFrom = value;
    }
    if (touched.graceDays) {
      const value = graceDays.trim();
      if (value && !/^\d{1,4}$/.test(value)) {
        settingsError = 'The grace days must be a whole number of days, 0 or more.';
        return;
      }
      values.graceDays = value;
    }
    if (touched.escalateAfter) {
      const value = escalateAfter.trim();
      if (value && !/^\d{1,4}$/.test(value)) {
        settingsError = 'The escalation gap must be a whole number of days, 0 or more.';
        return;
      }
      values.escalateAfter = value;
    }
    if (touched.reviewSla) {
      const value = reviewSla.trim();
      if (value && !/^\d{1,4}$/.test(value)) {
        settingsError = 'The review SLA must be a whole number of days, 0 or more.';
        return;
      }
      values.reviewSla = value;
    }
    if (touched.pendingSla) {
      const value = pendingSla.trim();
      if (value && !/^\d{1,4}$/.test(value)) {
        settingsError = 'The pending SLA must be a whole number of days, 0 or more.';
        return;
      }
      values.pendingSla = value;
    }
    if (touched.maxOpen) {
      const value = maxOpen.trim();
      if (value && !/^\d{1,4}$/.test(value)) {
        settingsError = 'The maximum of open claims must be a whole number, 0 or more.';
        return;
      }
      values.maxOpen = value;
    }
    if (touched.scoreMid) {
      const value = scoreMid.trim();
      if (value && !/^-?\d{1,9}$/.test(value)) {
        settingsError = 'The mid score threshold must be a whole number.';
        return;
      }
      values.scoreMid = value;
    }
    if (touched.scoreHigh) {
      const value = scoreHigh.trim();
      if (value && !/^-?\d{1,9}$/.test(value)) {
        settingsError = 'The high score threshold must be a whole number.';
        return;
      }
      values.scoreHigh = value;
    }
    if (touched.scoreLog) {
      const value = scoreLog.trim();
      if (value && value !== 'on') {
        settingsError = 'The score log must be on or blank.';
        return;
      }
      values.scoreLog = value;
    }
    if (touched.fiscalStartMonth) {
      const value = fiscalStartMonth.trim();
      if (value && !(/^\d{1,2}$/.test(value) && Number(value) >= 1 && Number(value) <= 12)) {
        settingsError = 'The fiscal year start month must be a month, 1 to 12.';
        return;
      }
      values.fiscalStartMonth = value;
    }
    if (touched.entryDate) {
      const value = entryDate.trim();
      if (value && !DATE.test(value)) {
        settingsError = 'The entry date must be a date (yyyy-mm-dd).';
        return;
      }
      values.entryDate = value;
    }
    if (touched.pot) {
      const value = pot.trim();
      if (value && !LIMIT.test(value)) {
        settingsError = 'The pot must be 0.00 or more, with up to two decimals.';
        return;
      }
      values.pot = value;
    }
    if (touched.alertThreshold) {
      const value = alertThreshold.trim();
      if (value && !LIMIT.test(value)) {
        settingsError = 'The alert threshold must be 0.00 or more, with up to two decimals.';
        return;
      }
      values.alertThreshold = value;
    }
    if (touched.proofKinds) {
      const kinds = proofKinds.trim() === '' ? [] : proofKinds.split(',').map((k) => k.trim());
      if (kinds.some((k) => !(PROOF_KINDS as readonly string[]).includes(k))) {
        settingsError = 'The proof kinds must be receipt or photo, separated by commas.';
        return;
      }
      values.proofKinds = [...new Set(kinds)].join(',');
    }
    if (touched.defaultGrade) {
      const value = defaultGrade.trim();
      if (value && !grades.list.includes(value)) {
        settingsError = 'The default grade must be one of the sheet\'s grades, or blank.';
        return;
      }
      values.defaultGrade = value;
    }
    if (touched.parent) {
      const value = parent.trim();
      if (value && value === session.sheet) {
        settingsError = 'A sheet cannot be its own parent.';
        return;
      }
      values.parent = value;
    }
    for (const a of PERM_ACTIONS) {
      if (!permsTouched[a]) continue;
      const roles = perms[a].split(',').map((r) => r.trim()).filter((r) => r !== '');
      if (roles.some((r) => !(ROLES as string[]).includes(r))) {
        settingsError = `The roles of ${a} must be clerk or steward, separated by commas.`;
        return;
      }
      values[`perm-${a}`] = roles.join(',');
    }
    pending.settings = true;
    try {
      await saveSettings(values);
      permsTouched = { open: false, settle: false, void: false, reassign: false, close: false, reopen: false, today: false };
      touched = { limit: false, floor: false, cap: false, terms: false, latePct: false, proofThreshold: false, noteThreshold: false, reviewThreshold: false, rounding: false, policyDate: false, periodNumberingFrom: false, graceDays: false, escalateAfter: false, reviewSla: false, pendingSla: false, maxOpen: false, scoreMid: false, scoreHigh: false, scoreLog: false, fiscalStartMonth: false, entryDate: false, pot: false, alertThreshold: false, proofKinds: false, defaultGrade: false, parent: false };
      gradeTermsTouched = { A: false, B: false, C: false };
      gradeGraceTouched = { A: false, B: false, C: false };
      gradeProofThresholdTouched = { A: false, B: false, C: false };
      gradeClerkLimitTouched = { A: false, B: false, C: false };
      from = { ...NO_FROM };
    } catch {
      settingsError = 'Could not save the settings.';
    } finally {
      pending.settings = false;
    }
  }

  /** Whether the policy versions are shown. */
  let showPolicy = $state(false);

  /** For each policy version, how many of the sheet's claims (a deleted one counting nowhere) it is the policy version of. */
  const policyClaims = $derived.by(() => {
    const counts: Record<number, number> = {};
    for (const c of claims.list) {
      if (c.status === 'DELETED') continue;
      const v = policyVersionOn(c.date);
      counts[v] = (counts[v] ?? 0) + 1;
    }
    return counts;
  });

  // Downloads the policy versions, in version order, each with how many claims it is the policy
  // version of (see policyClaims) and the dues of those of them that count (see liveClaims), added up.
  // The sheet is re-read first, so the file carries the figures the store holds now.
  let exportPolicyError = $state('');
  async function exportPolicy(): Promise<void> {
    exportPolicyError = '';
    const sheet = session.sheet;
    try {
      await Promise.all([loadClaims(sheet), loadPeople(sheet), loadRates(sheet), loadPeriods(sheet), loadSettings(sheet), loadHolidays(sheet)]);
    } catch {
      exportPolicyError = 'Could not read the policy versions of this sheet.';
      return;
    }
    const dues: Record<number, bigint> = {};
    for (const p of people.list) {
      for (const c of liveClaims(p, claimsOf(p.id))) {
        const cents = claimDueCents(c, p);
        if (cents === null) continue;
        const v = policyVersionOn(c.date);
        dues[v] = (dues[v] ?? 0n) + cents;
      }
    }
    const lines = ['version,from,key,value,claims,due-total'];
    for (const v of settings.policyVersions) {
      lines.push([String(v.version), v.from, v.key, v.value, String(policyClaims[v.version] ?? 0), showHundredths(dues[v.version] ?? 0n)].map(csvValue).join(','));
    }
    downloadCsv(lines, `policy-${sheet}.csv`);
  }
</script>

<section data-testid="settings">
  <h2>Settings</h2>
  <p>Policy version <strong data-testid="policy-version">{policyVersion()}</strong></p>
  <button type="button" data-testid="policy-show" onclick={() => (showPolicy = true)}>Show policy versions</button>
  <button type="button" data-testid="export-policy" onclick={exportPolicy}>Export policy versions (CSV)</button>
  {#if exportPolicyError}<p data-testid="export-policy-error" role="alert">{exportPolicyError}</p>{/if}
  {#if showPolicy}
    <ul data-testid="policy-lines">
      {#each settings.policyVersions as v (v.version)}
        <li data-testid="policy-line">{v.version} {v.from || 'start'} {v.key}={v.value} {policyClaims[v.version] ?? 0}</li>
      {/each}
    </ul>
  {/if}
  <form data-testid="settings-form" onsubmit={submitSettings} oninput={() => (settingsError = '')}>
    <label>Clerk limit
      <input data-testid="setting-clerk-limit" inputmode="decimal" placeholder="no limit" bind:value={limit}
        onfocus={() => (touched.limit = true)} oninput={() => (touched.limit = true)} />
    </label>
    <span>In force: <strong data-testid="setting-clerk-limit-current">{fig(settings.clerkLimit ?? '')}</strong></span>
    <label>From
      <input data-testid="setting-clerk-limit-from" placeholder="the sheet's today" bind:value={from['clerkLimit']}
        oninput={() => (touched.limit = true)} />
    </label>
    {#each GRADES as g (g)}
      <label>Clerk limit of grade {g}
        <input data-testid="setting-clerk-limit-{g}" inputmode="decimal" placeholder="the sheet's" bind:value={gradeClerkLimit[g]}
          onfocus={() => (gradeClerkLimitTouched[g] = true)} oninput={() => (gradeClerkLimitTouched[g] = true)} />
      </label>
      <span>Own limit: <strong data-testid="setting-clerk-limit-{g}-current">{fig(settings.gradeClerkLimit[g] ?? '')}</strong></span>
      <label>From
        <input data-testid="setting-clerk-limit-{g}-from" placeholder="the sheet's today" bind:value={from[`clerk-limit-${g}`]}
          oninput={() => (gradeClerkLimitTouched[g] = true)} />
      </label>
    {/each}
    <label>Floor
      <input data-testid="setting-floor" inputmode="decimal" placeholder="1.00" bind:value={floor}
        onfocus={() => (touched.floor = true)} oninput={() => (touched.floor = true)} />
    </label>
    <span>In force: <strong data-testid="setting-floor-current">{fig(settings.floor)}</strong></span>
    <label>From
      <input data-testid="setting-floor-from" placeholder="the sheet's today" bind:value={from['floor']}
        oninput={() => (touched.floor = true)} />
    </label>
    <label>Cap
      <input data-testid="setting-cap" inputmode="decimal" placeholder="no cap" bind:value={cap}
        onfocus={() => (touched.cap = true)} oninput={() => (touched.cap = true)} />
    </label>
    <span>In force: <strong data-testid="setting-cap-current">{fig(settings.cap ?? '')}</strong></span>
    <label>From
      <input data-testid="setting-cap-from" placeholder="the sheet's today" bind:value={from['cap']}
        oninput={() => (touched.cap = true)} />
    </label>
    <label>Terms (days)
      <input data-testid="setting-terms" inputmode="numeric" placeholder="14" bind:value={terms}
        onfocus={() => (touched.terms = true)} oninput={() => (touched.terms = true)} />
    </label>
    <span>In force: <strong data-testid="setting-terms-current">{settings.terms}</strong></span>
    <label>From
      <input data-testid="setting-terms-from" placeholder="the sheet's today" bind:value={from['terms']}
        oninput={() => (touched.terms = true)} />
    </label>
    {#each GRADES as g (g)}
      <label>Terms of grade {g} (days)
        <input data-testid="setting-terms-{g}" inputmode="numeric" placeholder="the sheet's terms" bind:value={gradeTerms[g]}
          onfocus={() => (gradeTermsTouched[g] = true)} oninput={() => (gradeTermsTouched[g] = true)} />
      </label>
      <span>Own terms: <strong data-testid="setting-terms-{g}-current">{settings.gradeTerms[g] ?? ''}</strong></span>
      <label>From
        <input data-testid="setting-terms-{g}-from" placeholder="the sheet's today" bind:value={from[`terms-${g}`]}
          oninput={() => (gradeTermsTouched[g] = true)} />
      </label>
    {/each}
    {#each GRADES as g (g)}
      <label>Grace days of grade {g}
        <input data-testid="setting-grace-{g}" inputmode="numeric" placeholder="none" bind:value={gradeGrace[g]}
          onfocus={() => (gradeGraceTouched[g] = true)} oninput={() => (gradeGraceTouched[g] = true)} />
      </label>
      <span>Grace: <strong data-testid="setting-grace-{g}-current">{settings.gradeGrace[g] ?? ''}</strong></span>
      <label>From
        <input data-testid="setting-grace-{g}-from" placeholder="the sheet's today" bind:value={from[`grace-${g}`]}
          oninput={() => (gradeGraceTouched[g] = true)} />
      </label>
    {/each}
    <label>Late percent
      <input data-testid="setting-late-pct" inputmode="decimal" placeholder="0.00" bind:value={latePct}
        onfocus={() => (touched.latePct = true)} oninput={() => (touched.latePct = true)} />
    </label>
    <span>In force: <strong data-testid="setting-late-pct-current">{fig(settings.latePct)}</strong></span>
    <label>From
      <input data-testid="setting-late-pct-from" placeholder="the sheet's today" bind:value={from['latePct']}
        oninput={() => (touched.latePct = true)} />
    </label>
    <label>Proof threshold
      <input data-testid="setting-proof-threshold" inputmode="decimal" placeholder="none" bind:value={proofThreshold}
        onfocus={() => (touched.proofThreshold = true)} oninput={() => (touched.proofThreshold = true)} />
    </label>
    <span>In force: <strong data-testid="setting-proof-threshold-current">{fig(settings.proofThreshold ?? '')}</strong></span>
    <label>From
      <input data-testid="setting-proof-threshold-from" placeholder="the sheet's today" bind:value={from['proofThreshold']}
        oninput={() => (touched.proofThreshold = true)} />
    </label>
    {#each GRADES as g (g)}
      <label>Proof threshold of grade {g}
        <input data-testid="setting-proof-threshold-{g}" inputmode="decimal" placeholder="the sheet's" bind:value={gradeProofThreshold[g]}
          onfocus={() => (gradeProofThresholdTouched[g] = true)} oninput={() => (gradeProofThresholdTouched[g] = true)} />
      </label>
      <span>Own threshold: <strong data-testid="setting-proof-threshold-{g}-current">{fig(settings.gradeProofThreshold[g] ?? '')}</strong></span>
      <label>From
        <input data-testid="setting-proof-threshold-{g}-from" placeholder="the sheet's today" bind:value={from[`proof-threshold-${g}`]}
          oninput={() => (gradeProofThresholdTouched[g] = true)} />
      </label>
    {/each}
    <label>Note threshold
      <input data-testid="setting-note-threshold" inputmode="decimal" placeholder="none" bind:value={noteThreshold}
        onfocus={() => (touched.noteThreshold = true)} oninput={() => (touched.noteThreshold = true)} />
    </label>
    <span>In force: <strong data-testid="setting-note-threshold-current">{fig(settings.noteThreshold ?? '')}</strong></span>
    <label>From
      <input data-testid="setting-note-threshold-from" placeholder="the sheet's today" bind:value={from['noteThreshold']}
        oninput={() => (touched.noteThreshold = true)} />
    </label>
    <label>Review threshold
      <input data-testid="setting-review-threshold" inputmode="decimal" placeholder="none" bind:value={reviewThreshold}
        onfocus={() => (touched.reviewThreshold = true)} oninput={() => (touched.reviewThreshold = true)} />
    </label>
    <span>In force: <strong data-testid="setting-review-threshold-current">{fig(settings.reviewThreshold ?? '')}</strong></span>
    <label>From
      <input data-testid="setting-review-threshold-from" placeholder="the sheet's today" bind:value={from['reviewThreshold']}
        oninput={() => (touched.reviewThreshold = true)} />
    </label>
    <label>Rounding mode
      <input data-testid="setting-rounding" placeholder="none (half-up or half-even)" bind:value={rounding}
        onfocus={() => (touched.rounding = true)} oninput={() => (touched.rounding = true)} />
    </label>
    <span>In force: <strong data-testid="setting-rounding-current">{settings.rounding}</strong></span>
    <label>From
      <input data-testid="setting-rounding-from" placeholder="the sheet's today" bind:value={from['rounding']}
        oninput={() => (touched.rounding = true)} />
    </label>
    <label>Policy date
      <input data-testid="setting-policy-date" placeholder="the sheet's today" bind:value={policyDate}
        onfocus={() => (touched.policyDate = true)} oninput={() => (touched.policyDate = true)} />
    </label>
    <span>In force: <strong data-testid="setting-policy-date-current">{settings.policyDate}</strong></span>
    <label>Period numbering from
      <input data-testid="setting-period-numbering-from" placeholder="off" bind:value={periodNumberingFrom}
        onfocus={() => (touched.periodNumberingFrom = true)} oninput={() => (touched.periodNumberingFrom = true)} />
    </label>
    <span>In force: <strong data-testid="setting-period-numbering-from-current">{settings.periodNumberingFrom}</strong></span>
    <label>Grace days
      <input data-testid="setting-grace-days" placeholder="off" bind:value={graceDays}
        onfocus={() => (touched.graceDays = true)} oninput={() => (touched.graceDays = true)} />
    </label>
    <span>In force: <strong data-testid="setting-grace-days-current">{settings.graceDays}</strong></span>
    <label>Escalate after (days)
      <input data-testid="setting-escalate-after" placeholder="off" bind:value={escalateAfter}
        onfocus={() => (touched.escalateAfter = true)} oninput={() => (touched.escalateAfter = true)} />
    </label>
    <span>In force: <strong data-testid="setting-escalate-after-current">{settings.escalateAfter}</strong></span>
    <label>Review SLA (days)
      <input data-testid="setting-review-sla" inputmode="numeric" placeholder="none" bind:value={reviewSla}
        onfocus={() => (touched.reviewSla = true)} oninput={() => (touched.reviewSla = true)} />
    </label>
    <span>In force: <strong data-testid="setting-review-sla-current">{settings.reviewSla}</strong></span>
    <label>Pending SLA (days)
      <input data-testid="setting-pending-sla" inputmode="numeric" placeholder="none" bind:value={pendingSla}
        onfocus={() => (touched.pendingSla = true)} oninput={() => (touched.pendingSla = true)} />
    </label>
    <span>In force: <strong data-testid="setting-pending-sla-current">{settings.pendingSla}</strong></span>
    <label>Max open claims per person
      <input data-testid="setting-max-open" inputmode="numeric" placeholder="none" bind:value={maxOpen}
        onfocus={() => (touched.maxOpen = true)} oninput={() => (touched.maxOpen = true)} />
    </label>
    <span>In force: <strong data-testid="setting-max-open-current">{settings.maxOpen}</strong></span>
    <label>Mid score threshold
      <input data-testid="setting-score-mid" inputmode="numeric" placeholder="none" bind:value={scoreMid}
        onfocus={() => (touched.scoreMid = true)} oninput={() => (touched.scoreMid = true)} />
    </label>
    <span>In force: <strong data-testid="setting-score-mid-current">{settings.scoreMid}</strong></span>
    <label>High score threshold
      <input data-testid="setting-score-high" inputmode="numeric" placeholder="none" bind:value={scoreHigh}
        onfocus={() => (touched.scoreHigh = true)} oninput={() => (touched.scoreHigh = true)} />
    </label>
    <span>In force: <strong data-testid="setting-score-high-current">{settings.scoreHigh}</strong></span>
    <label>Score log
      <input data-testid="setting-score-log" placeholder="off" bind:value={scoreLog}
        onfocus={() => (touched.scoreLog = true)} oninput={() => (touched.scoreLog = true)} />
    </label>
    <span>In force: <strong data-testid="setting-score-log-current">{settings.scoreLog}</strong></span>
    <label>Fiscal year start month
      <input data-testid="setting-fiscal-start-month" inputmode="numeric" placeholder="1" bind:value={fiscalStartMonth}
        onfocus={() => (touched.fiscalStartMonth = true)} oninput={() => (touched.fiscalStartMonth = true)} />
    </label>
    <span>In force: <strong data-testid="setting-fiscal-start-month-current">{settings.fiscalStartMonth}</strong></span>
    <label>Entry date
      <input data-testid="setting-entry-date" placeholder="off" bind:value={entryDate}
        onfocus={() => (touched.entryDate = true)} oninput={() => (touched.entryDate = true)} />
    </label>
    <span>In force: <strong data-testid="setting-entry-date-current">{settings.entryDate}</strong></span>
    <label>Pot
      <input data-testid="setting-pot" inputmode="decimal" placeholder="none" bind:value={pot}
        onfocus={() => (touched.pot = true)} oninput={() => (touched.pot = true)} />
    </label>
    <span>In force: <strong data-testid="setting-pot-current">{fig(settings.pot)}</strong></span>
    <label>Alert threshold
      <input data-testid="setting-alert-threshold" inputmode="decimal" placeholder="off" bind:value={alertThreshold}
        onfocus={() => (touched.alertThreshold = true)} oninput={() => (touched.alertThreshold = true)} />
    </label>
    <span>In force: <strong data-testid="setting-alert-threshold-current">{fig(settings.alertThreshold)}</strong></span>
    <label>Proof kinds
      <input data-testid="setting-proof-kinds" placeholder="none" bind:value={proofKinds}
        onfocus={() => (touched.proofKinds = true)} oninput={() => (touched.proofKinds = true)} />
    </label>
    <span>In force: <strong data-testid="setting-proof-kinds-current">{settings.proofKinds}</strong></span>
    <label>Default grade
      <input data-testid="setting-default-grade" placeholder="A" bind:value={defaultGrade}
        onfocus={() => (touched.defaultGrade = true)} oninput={() => (touched.defaultGrade = true)} />
    </label>
    <span>In force: <strong data-testid="setting-default-grade-current">{settings.defaultGrade}</strong></span>
    <label>Parent sheet
      <input data-testid="setting-parent" placeholder="none" bind:value={parent}
        onfocus={() => (touched.parent = true)} oninput={() => (touched.parent = true)} />
    </label>
    <span>In force: <strong data-testid="setting-parent-current">{settings.parent}</strong></span>
    <h3>Permissions</h3>
    <p>Roles that may take each action, comma separated; blank keeps the standing rule.</p>
    {#each PERM_ACTIONS as a (a)}
      <label>{a}
        <input data-testid="setting-perm-{a}" placeholder={a === 'reassign' || a === 'reopen' ? 'steward' : a === 'today' ? 'anyone but a viewer' : 'clerk,steward'} bind:value={perms[a]}
          onfocus={() => (permsTouched[a] = true)} oninput={() => (permsTouched[a] = true)} />
      </label>
      <span>In force: <strong data-testid="setting-perm-{a}-current">{settings.permissions[a]}</strong></span>
    {/each}
    <button type="submit" data-testid="settings-save">Save settings</button>
    {#if settingsError}<p data-testid="settings-error" role="alert">{settingsError}</p>{/if}
  </form>

  <h3>Roles</h3>
  <form data-testid="role-form" onsubmit={submitRole} oninput={() => (roleError = '')}>
    <label>User <input data-testid="role-form-user" bind:value={roleUser} /></label>
    <label>Role <input data-testid="role-form-role" list="role-options" placeholder="clerk, steward or viewer" bind:value={roleValue} /></label>
    <datalist id="role-options">
      {#each ASSIGNABLE_ROLES as r (r)}<option value={r}></option>{/each}
    </datalist>
    <button type="submit" data-testid="role-form-submit">Set role</button>
    {#if roleError}<p data-testid="role-form-error" role="alert">{roleError}</p>{/if}
  </form>
  <p>Anyone not listed is a clerk.</p>
  <table data-testid="roles-list">
    <thead><tr><th>User</th><th>Role</th></tr></thead>
    <tbody>
      {#each settings.roles as r (r.user)}
        <tr data-testid="role-row-{r.user}">
          <td data-testid="role-user">{r.user}</td>
          <td data-testid="role-value">{r.role}</td>
        </tr>
      {/each}
    </tbody>
  </table>

  <h3>Delegation</h3>
  <form data-testid="delegate-form" onsubmit={submitDelegate} oninput={() => (delegateError = '')}>
    <label>User <input data-testid="delegate-user" bind:value={delegateUser} /></label>
    <label>From <input data-testid="delegate-from" placeholder="yyyy-mm-dd" bind:value={delegateFrom} /></label>
    <label>To <input data-testid="delegate-to" placeholder="yyyy-mm-dd" bind:value={delegateTo} /></label>
    <button type="submit" data-testid="delegate-submit">Delegate steward role</button>
    {#if delegateError}<p data-testid="delegate-error" role="alert">{delegateError}</p>{/if}
  </form>
  <ul data-testid="delegations-list">
    {#each settings.delegations as d (d.id)}
      <li data-testid="delegate-line">{d.user} acts as a steward for {d.by} from {d.from} to {d.to}</li>
    {/each}
  </ul>
</section>
