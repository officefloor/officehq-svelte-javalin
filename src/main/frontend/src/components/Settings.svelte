<script lang="ts">
  import { figure } from '../locale.svelte';
  import { claims, counts, liveHolds, money } from '../claims.svelte';
  import { csvValue, downloadCsv } from '../csv';
  import { previewSettled } from '../preview.svelte';
  import { session } from '../session.svelte';
  import { settings, loadSettings, policyVersion, policyVersionOn, setRole, setClerkLimit, setFloor, setCap, setTerms, setLatePct, setPolicyDate, setPeriodNumberingFrom, setEntryDate, setPot, setAlertThreshold, setParent, setGraceDays, setEscalateAfter, setScoreThreshold, setScoreLog, setReviewSla, setPendingSla, setMaxOpen, setProofKinds, PROOF_KINDS, setDefaultGrade, setFiscalStartMonth, MONTH, setGradeTerms, setGradeGrace, setGradeProofThreshold, setGradeClerkLimit, setProofThreshold, setNoteThreshold, setReviewThreshold, setRounding, ROUNDING, setPermission, delegate, PERM_ACTIONS, PERM_DEFAULTS, PERM_ROLES, PERM_ROLE_NAMES, ROLES, LIMIT, DAYS, POLICY_DATE, type Role } from '../settings.svelte';
  import { GRADES, people } from '../people.svelte';
  import { claimDueCents, loadRates } from '../rates.svelte';

  let limit = $state('');
  /** Whether the policy versions are shown. */
  let policyShown = $state(false);
  /** Each policy version (oldest first) with how many of the sheet's claims it is the policy version of. */
  const policyRows = $derived.by(() => {
    const counts = new Map<number, number>();
    for (const c of claims.list) {
      const v = policyVersionOn(c.date);
      counts.set(v, (counts.get(v) ?? 0) + 1);
    }
    return settings.policyVersionLines.map((p, i) => ({ ...p, version: i + 1, claims: counts.get(i + 1) ?? 0 }));
  });
  /** Download the policy versions as CSV, oldest first: each with how many of the sheet's claims it is the
   *  policy version of, and the due of those of them that count, added up. */
  async function exportPolicy(): Promise<void> {
    await previewSettled();
    const due = new Map<number, number>();
    for (const c of claims.list) {
      const p = people.list.find((x) => x.id === c.personId);
      if (!p || !counts(c, liveHolds(p))) continue;
      const v = policyVersionOn(c.date);
      due.set(v, (due.get(v) ?? 0) + (claimDueCents(c, p.grades) ?? 0));
    }
    const lines = ['version,from,key,value,claims,due-total'];
    for (const r of policyRows) {
      lines.push([String(r.version), r.from ?? '', r.key, r.value, String(r.claims), money(due.get(r.version) ?? 0)].map(csvValue).join(','));
    }
    downloadCsv(`policy-${session.sheet ?? 'sheet'}.csv`, lines);
  }
  let floor = $state('');
  let cap = $state('');
  let terms = $state('');
  let latePct = $state('');
  let proofThreshold = $state('');
  let noteThreshold = $state('');
  let reviewThreshold = $state('');
  let rounding = $state('');
  let policyDate = $state('');
  let periodNumberingFrom = $state('');
  let entryDate = $state('');
  let graceDays = $state('');
  let escalateAfter = $state('');
  let scoreMid = $state('');
  let scoreLog = $state('');
  let scoreHigh = $state('');
  let reviewSla = $state('');
  let pendingSla = $state('');
  let maxOpen = $state('');
  let proofKinds = $state('');
  let defaultGrade = $state('');
  let fiscalStartMonth = $state('');
  let pot = $state('');
  let alertThreshold = $state('');
  let parent = $state('');
  // The from-date each dated setting is saved from, as typed; blank means the sheet's today.
  let from = $state({ limit: '', floor: '', cap: '', terms: '', latePct: '', proofThreshold: '', noteThreshold: '', reviewThreshold: '', rounding: '' });
  let gradeFrom = $state<Record<string, string>>({});
  // Each grade's own terms as typed; blank means the grade uses the sheet's terms.
  let gradeTerms = $state<Record<string, string>>({});
  const gradeEdited: Record<string, boolean> = {};
  $effect(() => {
    for (const g of GRADES) {
      const current = settings.gradeTerms[g] ?? '';
      if (!gradeEdited[g]) gradeTerms[g] = current;
    }
  });
  // Each grade's grace days as typed, and the from-date to save them from; blank means none.
  let gradeGrace = $state<Record<string, string>>({});
  let graceFrom = $state<Record<string, string>>({});
  const graceEdited: Record<string, boolean> = {};
  $effect(() => {
    for (const g of GRADES) {
      const current = settings.gradeGrace[g] ?? '';
      if (!graceEdited[g]) gradeGrace[g] = current;
    }
  });
  // Each grade's own proof threshold as typed, and the from-date to save it from; blank means the sheet's.
  let gradeProof = $state<Record<string, string>>({});
  let proofFrom = $state<Record<string, string>>({});
  const proofEdited: Record<string, boolean> = {};
  $effect(() => {
    for (const g of GRADES) {
      const current = settings.gradeProofThreshold[g] ?? '';
      if (!proofEdited[g]) gradeProof[g] = current;
    }
  });
  // Each grade's own clerk limit as typed, and the from-date to save it from; blank means the sheet's.
  let gradeLimit = $state<Record<string, string>>({});
  let limitFrom = $state<Record<string, string>>({});
  const limitEdited: Record<string, boolean> = {};
  $effect(() => {
    for (const g of GRADES) {
      const current = settings.gradeClerkLimit[g] ?? '';
      if (!limitEdited[g]) gradeLimit[g] = current;
    }
  });
  function editLimit(g: string): (event: KeyboardEvent) => void {
    return (event) => {
      if (event.key === 'Delete' || event.key === 'Backspace' || event.key.length === 1) {
        settingsError = '';
        limitEdited[g] = true;
      }
    };
  }
  function editProof(g: string): (event: KeyboardEvent) => void {
    return (event) => {
      if (event.key === 'Delete' || event.key === 'Backspace' || event.key.length === 1) {
        settingsError = '';
        proofEdited[g] = true;
      }
    };
  }
  function editGrace(g: string): (event: KeyboardEvent) => void {
    return (event) => {
      if (event.key === 'Delete' || event.key === 'Backspace' || event.key.length === 1) {
        settingsError = '';
        graceEdited[g] = true;
      }
    };
  }
  // Each permission matrix entry as typed; blank means the action keeps its standing rule.
  let perms = $state<Record<string, string>>({});
  const permEdited: Record<string, boolean> = {};
  $effect(() => {
    for (const a of PERM_ACTIONS) {
      const current = settings.permissions[a] ?? '';
      if (!permEdited[a]) perms[a] = current;
    }
  });
  function editPerm(a: string): (event: KeyboardEvent) => void {
    return (event) => {
      if (event.key === 'Delete' || event.key === 'Backspace' || event.key.length === 1) {
        settingsError = '';
        permEdited[a] = true;
      }
    };
  }
  // The settings typed into since the last save: only these are saved, so saving one leaves the other as it is.
  const edited = { limit: false, floor: false, cap: false, terms: false, latePct: false, proofThreshold: false, noteThreshold: false, reviewThreshold: false, rounding: false, policyDate: false, periodNumberingFrom: false, entryDate: false, pot: false, alertThreshold: false, parent: false, graceDays: false, escalateAfter: false, scoreMid: false, scoreHigh: false, scoreLog: false, reviewSla: false, pendingSla: false, maxOpen: false, proofKinds: false, defaultGrade: false, fiscalStartMonth: false };
  // Each input shows the value in force until it is typed into.
  $effect(() => {
    const current = settings.clerkLimit ?? '';
    if (!edited.limit) limit = current;
  });
  $effect(() => {
    const current = settings.floor;
    if (!edited.floor) floor = current;
  });
  $effect(() => {
    const current = settings.cap ?? '';
    if (!edited.cap) cap = current;
  });
  $effect(() => {
    const current = settings.terms;
    if (!edited.terms) terms = current;
  });
  $effect(() => {
    const current = settings.latePct;
    if (!edited.latePct) latePct = current;
  });
  $effect(() => {
    const current = settings.proofThreshold ?? '';
    if (!edited.proofThreshold) proofThreshold = current;
  });
  $effect(() => {
    const current = settings.noteThreshold ?? '';
    if (!edited.noteThreshold) noteThreshold = current;
  });
  $effect(() => {
    const current = settings.reviewThreshold ?? '';
    if (!edited.reviewThreshold) reviewThreshold = current;
  });
  $effect(() => {
    const current = settings.rounding ?? '';
    if (!edited.rounding) rounding = current;
  });
  $effect(() => {
    const current = settings.policyDate;
    if (!edited.policyDate) policyDate = current;
  });
  $effect(() => {
    const current = settings.periodNumberingFrom;
    if (!edited.periodNumberingFrom) periodNumberingFrom = current;
  });
  $effect(() => {
    const current = settings.entryDate;
    if (!edited.entryDate) entryDate = current;
  });
  $effect(() => {
    const current = settings.pot ?? '';
    if (!edited.pot) pot = current;
  });
  $effect(() => {
    const current = settings.alertThreshold ?? '';
    if (!edited.alertThreshold) alertThreshold = current;
  });
  $effect(() => {
    const current = settings.parent ?? '';
    if (!edited.parent) parent = current;
  });
  $effect(() => {
    const current = settings.graceDays;
    if (!edited.graceDays) graceDays = current;
  });
  $effect(() => {
    const current = settings.escalateAfter;
    if (!edited.escalateAfter) escalateAfter = current;
  });
  $effect(() => {
    const current = settings.scoreMid;
    if (!edited.scoreMid) scoreMid = current;
  });
  $effect(() => {
    const current = settings.scoreHigh;
    if (!edited.scoreHigh) scoreHigh = current;
  });
  $effect(() => {
    const current = settings.scoreLog;
    if (!edited.scoreLog) scoreLog = current;
  });
  $effect(() => {
    const current = settings.reviewSla;
    if (!edited.reviewSla) reviewSla = current;
  });
  $effect(() => {
    const current = settings.pendingSla;
    if (!edited.pendingSla) pendingSla = current;
  });
  $effect(() => {
    const current = settings.maxOpen;
    if (!edited.maxOpen) maxOpen = current;
  });
  $effect(() => {
    const current = settings.proofKinds;
    if (!edited.proofKinds) proofKinds = current;
  });
  $effect(() => {
    const current = settings.defaultGrade;
    if (!edited.defaultGrade) defaultGrade = current;
  });
  $effect(() => {
    const current = settings.fiscalStartMonth;
    if (!edited.fiscalStartMonth) fiscalStartMonth = current;
  });
  let settingsError = $state('');

  /** Marks a setting as typed into. Clearing a field that is already empty (Delete or Backspace) fires no
   *  input event, yet it is still an edit the save must send; so a key pressed in the field counts too. */
  function editKey(key: keyof typeof edited): (event: KeyboardEvent) => void {
    return (event) => {
      if (event.key === 'Delete' || event.key === 'Backspace' || event.key.length === 1) {
        settingsError = '';
        edited[key] = true;
      }
    };
  }
  let roleUser = $state('');
  let roleName = $state('');
  let roleError = $state('');
  // A form whose submit is waiting for its answer drops a second submit.
  const busy = { settings: false, role: false, delegate: false };
  let delegateUser = $state('');
  let delegateFrom = $state('');
  let delegateTo = $state('');
  let delegateError = $state('');

  async function saveSettings(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (busy.settings) return;
    settingsError = '';
    const value = limit.trim();
    if (edited.limit && value !== '' && !LIMIT.test(value)) {
      settingsError = 'Type a clerk limit of 0.00 or more, with up to two decimals, or leave it blank.';
      return;
    }
    const floorValue = floor.trim();
    if (edited.floor && !LIMIT.test(floorValue)) {
      settingsError = 'Type a floor of 0.00 or more, with up to two decimals.';
      return;
    }
    const capValue = cap.trim();
    if (edited.cap && capValue !== '' && !LIMIT.test(capValue)) {
      settingsError = 'Type a cap of 0.00 or more, with up to two decimals, or leave it blank.';
      return;
    }
    const termsValue = terms.trim();
    if (edited.terms && !DAYS.test(termsValue)) {
      settingsError = 'Type terms as a whole number of days, 0 or more.';
      return;
    }
    const latePctValue = latePct.trim();
    if (edited.latePct && !LIMIT.test(latePctValue)) {
      settingsError = 'Type a late percent of 0.00 or more, with up to two decimals.';
      return;
    }
    const proofThresholdValue = proofThreshold.trim();
    if (edited.proofThreshold && proofThresholdValue !== '' && !LIMIT.test(proofThresholdValue)) {
      settingsError = 'Type a proof threshold of 0.00 or more, with up to two decimals, or leave it blank.';
      return;
    }
    const noteThresholdValue = noteThreshold.trim();
    if (edited.noteThreshold && noteThresholdValue !== '' && !LIMIT.test(noteThresholdValue)) {
      settingsError = 'Type a note threshold of 0.00 or more, with up to two decimals, or leave it blank.';
      return;
    }
    const reviewThresholdValue = reviewThreshold.trim();
    if (edited.reviewThreshold && reviewThresholdValue !== '' && !LIMIT.test(reviewThresholdValue)) {
      settingsError = 'Type a review threshold of 0.00 or more, with up to two decimals, or leave it blank.';
      return;
    }
    const roundingValue = rounding.trim();
    if (edited.rounding && roundingValue !== '' && !ROUNDING.test(roundingValue)) {
      settingsError = 'Type a rounding mode of half-up or half-even, or leave it blank for none.';
      return;
    }
    const policyDateValue = policyDate.trim();
    if (edited.policyDate && policyDateValue !== '' && !POLICY_DATE.test(policyDateValue)) {
      settingsError = 'Type a policy date as YYYY-MM-DD, or leave it blank for the sheet\'s today.';
      return;
    }
    const periodNumberingFromValue = periodNumberingFrom.trim();
    if (edited.periodNumberingFrom && periodNumberingFromValue !== '' && !POLICY_DATE.test(periodNumberingFromValue)) {
      settingsError = 'Type period numbering from as YYYY-MM-DD, or leave it blank for off.';
      return;
    }
    const entryDateValue = entryDate.trim();
    if (edited.entryDate && entryDateValue !== '' && !POLICY_DATE.test(entryDateValue)) {
      settingsError = 'Type the entry date as YYYY-MM-DD, or leave it blank for off.';
      return;
    }
    const potValue = pot.trim();
    if (edited.pot && potValue !== '' && !LIMIT.test(potValue)) {
      settingsError = 'Type a pot of 0.00 or more, with up to two decimals, or leave it blank for none.';
      return;
    }
    const alertThresholdValue = alertThreshold.trim();
    if (edited.alertThreshold && alertThresholdValue !== '' && !LIMIT.test(alertThresholdValue)) {
      settingsError = 'Type an alert threshold of 0.00 or more, with up to two decimals, or leave it blank for off.';
      return;
    }
    const graceDaysValue = graceDays.trim();
    if (edited.graceDays && graceDaysValue !== '' && !DAYS.test(graceDaysValue)) {
      settingsError = 'Type the grace days as a whole number of days, 0 or more, or leave it blank for off.';
      return;
    }
    const escalateAfterValue = escalateAfter.trim();
    if (edited.escalateAfter && escalateAfterValue !== '' && !DAYS.test(escalateAfterValue)) {
      settingsError = 'Type the escalation gap as a whole number of days, 0 or more, or leave it blank for off.';
      return;
    }
    const scoreMidValue = scoreMid.trim();
    const scoreHighValue = scoreHigh.trim();
    if ((edited.scoreMid && scoreMidValue !== '' && !/^-?\d{1,9}$/.test(scoreMidValue))
      || (edited.scoreHigh && scoreHighValue !== '' && !/^-?\d{1,9}$/.test(scoreHighValue))) {
      settingsError = 'Type a score threshold as a whole number, or leave it blank for none.';
      return;
    }
    const scoreLogValue = scoreLog.trim();
    if (edited.scoreLog && scoreLogValue !== '' && scoreLogValue !== 'on') {
      settingsError = 'Type the score log as on, or leave it blank for off.';
      return;
    }
    const reviewSlaValue = reviewSla.trim();
    if (edited.reviewSla && reviewSlaValue !== '' && !DAYS.test(reviewSlaValue)) {
      settingsError = 'Type the review SLA as a whole number of days, 0 or more, or leave it blank for none.';
      return;
    }
    const pendingSlaValue = pendingSla.trim();
    if (edited.pendingSla && pendingSlaValue !== '' && !DAYS.test(pendingSlaValue)) {
      settingsError = 'Type the pending SLA as a whole number of days, 0 or more, or leave it blank for none.';
      return;
    }
    const maxOpenValue = maxOpen.trim();
    if (edited.maxOpen && maxOpenValue !== '' && !DAYS.test(maxOpenValue)) {
      settingsError = 'Type the maximum of open claims as a whole number, 0 or more, or leave it blank for none.';
      return;
    }
    const proofKindsValue = proofKinds.split(',').map((k) => k.trim()).filter((k, i, all) => k !== '' || all.length > 1).join(',');
    if (edited.proofKinds && proofKindsValue !== '' && !proofKindsValue.split(',').every((k) => (PROOF_KINDS as readonly string[]).includes(k))) {
      settingsError = `Type the proof kinds as a comma separated list of ${PROOF_KINDS.join(' and ')}, or leave it blank for none.`;
      return;
    }
    const defaultGradeValue = defaultGrade.trim();
    if (edited.defaultGrade && defaultGradeValue !== '' && !(GRADES as string[]).includes(defaultGradeValue)) {
      settingsError = `Type the default grade as one of ${GRADES.join(', ')}, or leave it blank for A.`;
      return;
    }
    const fiscalStartMonthValue = fiscalStartMonth.trim();
    if (edited.fiscalStartMonth && !MONTH.test(fiscalStartMonthValue)) {
      settingsError = 'Type the fiscal year start month as a month 1 to 12.';
      return;
    }
    const datedKeys = ['limit', 'floor', 'cap', 'terms', 'latePct', 'proofThreshold', 'noteThreshold', 'reviewThreshold', 'rounding'] as const;
    for (const k of datedKeys) {
      const f = from[k].trim();
      if (edited[k] && f !== '' && !POLICY_DATE.test(f)) {
        settingsError = 'Type a from-date as YYYY-MM-DD, or leave it blank for the sheet\'s today.';
        return;
      }
    }
    for (const g of GRADES) {
      const f = (gradeFrom[g] ?? '').trim();
      if (gradeEdited[g] && f !== '' && !POLICY_DATE.test(f)) {
        settingsError = 'Type a from-date as YYYY-MM-DD, or leave it blank for the sheet\'s today.';
        return;
      }
    }
    for (const g of GRADES) {
      if (gradeEdited[g] && (gradeTerms[g] ?? '').trim() !== '' && !DAYS.test((gradeTerms[g] ?? '').trim())) {
        settingsError = `Type grade ${g}'s terms as a whole number of days, 0 or more, or leave it blank for the sheet's terms.`;
        return;
      }
    }
    for (const g of GRADES) {
      const f = (graceFrom[g] ?? '').trim();
      if (graceEdited[g] && f !== '' && !POLICY_DATE.test(f)) {
        settingsError = 'Type a from-date as YYYY-MM-DD, or leave it blank for the sheet\'s today.';
        return;
      }
      if (graceEdited[g] && (gradeGrace[g] ?? '').trim() !== '' && !DAYS.test((gradeGrace[g] ?? '').trim())) {
        settingsError = `Type grade ${g}'s grace as a whole number of days, 0 or more, or leave it blank for none.`;
        return;
      }
    }
    for (const g of GRADES) {
      const f = (limitFrom[g] ?? '').trim();
      if (limitEdited[g] && f !== '' && !POLICY_DATE.test(f)) {
        settingsError = 'Type a from-date as YYYY-MM-DD, or leave it blank for the sheet\'s today.';
        return;
      }
      if (limitEdited[g] && (gradeLimit[g] ?? '').trim() !== '' && !LIMIT.test((gradeLimit[g] ?? '').trim())) {
        settingsError = `Type grade ${g}'s clerk limit as 0.00 or more with up to two decimals, or leave it blank for the sheet's.`;
        return;
      }
    }
    for (const g of GRADES) {
      const f = (proofFrom[g] ?? '').trim();
      if (proofEdited[g] && f !== '' && !POLICY_DATE.test(f)) {
        settingsError = 'Type a from-date as YYYY-MM-DD, or leave it blank for the sheet\'s today.';
        return;
      }
      if (proofEdited[g] && (gradeProof[g] ?? '').trim() !== '' && !LIMIT.test((gradeProof[g] ?? '').trim())) {
        settingsError = `Type grade ${g}'s proof threshold as 0.00 or more with up to two decimals, or leave it blank for the sheet's.`;
        return;
      }
    }
    for (const a of PERM_ACTIONS) {
      const v = (perms[a] ?? '').trim();
      if (permEdited[a] && v !== '' && !PERM_ROLES.test(v)) {
        settingsError = `Type who may ${a} as a comma separated list of ${PERM_ROLE_NAMES.join(' and ')}, or leave it blank for the standing rule.`;
        return;
      }
    }
    busy.settings = true;
    try {
      if (edited.limit) {
        await setClerkLimit(value, from.limit.trim());
        edited.limit = false;
        from.limit = '';
        limit = settings.clerkLimit ?? ''; // the input shows the value now in force
      }
      if (edited.floor) {
        await setFloor(floorValue, from.floor.trim());
        edited.floor = false;
        from.floor = '';
        floor = settings.floor; // the input shows the value now in force
      }
      if (edited.cap) {
        await setCap(capValue, from.cap.trim());
        edited.cap = false;
        from.cap = '';
        cap = settings.cap ?? ''; // the input shows the value now in force
      }
      if (edited.terms) {
        await setTerms(termsValue, from.terms.trim());
        edited.terms = false;
        from.terms = '';
        terms = settings.terms; // the input shows the value now in force
      }
      for (const g of GRADES) {
        if (gradeEdited[g]) {
          await setGradeTerms(g, (gradeTerms[g] ?? '').trim(), (gradeFrom[g] ?? '').trim());
          gradeEdited[g] = false;
          gradeFrom[g] = '';
          gradeTerms[g] = settings.gradeTerms[g] ?? '';
        }
      }
      for (const g of GRADES) {
        if (graceEdited[g]) {
          await setGradeGrace(g, (gradeGrace[g] ?? '').trim(), (graceFrom[g] ?? '').trim());
          graceEdited[g] = false;
          graceFrom[g] = '';
          gradeGrace[g] = settings.gradeGrace[g] ?? ''; // the input shows the value now in force
        }
      }
      if (edited.latePct) {
        await setLatePct(latePctValue, from.latePct.trim());
        edited.latePct = false;
        from.latePct = '';
        latePct = settings.latePct; // the input shows the value now in force
      }
      if (edited.proofThreshold) {
        await setProofThreshold(proofThresholdValue, from.proofThreshold.trim());
        edited.proofThreshold = false;
        from.proofThreshold = '';
        proofThreshold = settings.proofThreshold ?? ''; // the input shows the value now in force
      }
      for (const g of GRADES) {
        if (limitEdited[g]) {
          await setGradeClerkLimit(g, (gradeLimit[g] ?? '').trim(), (limitFrom[g] ?? '').trim());
          limitEdited[g] = false;
          limitFrom[g] = '';
          gradeLimit[g] = settings.gradeClerkLimit[g] ?? ''; // the input shows the value now in force
        }
      }
      for (const g of GRADES) {
        if (proofEdited[g]) {
          await setGradeProofThreshold(g, (gradeProof[g] ?? '').trim(), (proofFrom[g] ?? '').trim());
          proofEdited[g] = false;
          proofFrom[g] = '';
          gradeProof[g] = settings.gradeProofThreshold[g] ?? ''; // the input shows the value now in force
        }
      }
      if (edited.noteThreshold) {
        await setNoteThreshold(noteThresholdValue, from.noteThreshold.trim());
        edited.noteThreshold = false;
        from.noteThreshold = '';
        noteThreshold = settings.noteThreshold ?? ''; // the input shows the value now in force
      }
      if (edited.reviewThreshold) {
        await setReviewThreshold(reviewThresholdValue, from.reviewThreshold.trim());
        edited.reviewThreshold = false;
        from.reviewThreshold = '';
        reviewThreshold = settings.reviewThreshold ?? ''; // the input shows the value now in force
      }
      if (edited.rounding) {
        await setRounding(roundingValue, from.rounding.trim());
        edited.rounding = false;
        from.rounding = '';
        rounding = settings.rounding ?? ''; // the input shows the value now in force
      }
      if (edited.policyDate) {
        await setPolicyDate(policyDateValue);
        edited.policyDate = false;
      }
      if (edited.periodNumberingFrom) {
        await setPeriodNumberingFrom(periodNumberingFromValue);
        edited.periodNumberingFrom = false;
      }
      if (edited.entryDate) {
        await setEntryDate(entryDateValue);
        edited.entryDate = false;
      }
      if (edited.pot) {
        await setPot(potValue);
        edited.pot = false;
        pot = settings.pot ?? ''; // the input shows the value now set
      }
      if (edited.alertThreshold) {
        await setAlertThreshold(alertThresholdValue);
        edited.alertThreshold = false;
        alertThreshold = settings.alertThreshold ?? ''; // the input shows the value now set
      }
      if (edited.parent) {
        await setParent(parent.trim());
        edited.parent = false;
        parent = settings.parent ?? ''; // the input shows the value now set
        if (settings.sheet !== null) await loadRates(settings.sheet); // the rates grades take follow the parent
      }
      if (edited.graceDays) {
        await setGraceDays(graceDaysValue);
        edited.graceDays = false;
        graceDays = settings.graceDays; // the input shows the value now set
      }
      if (edited.escalateAfter) {
        await setEscalateAfter(escalateAfterValue);
        edited.escalateAfter = false;
        escalateAfter = settings.escalateAfter; // the input shows the value now set
      }
      if (edited.scoreMid) {
        await setScoreThreshold('score-mid', scoreMidValue);
        edited.scoreMid = false;
        scoreMid = settings.scoreMid;
      }
      if (edited.scoreHigh) {
        await setScoreThreshold('score-high', scoreHighValue);
        edited.scoreHigh = false;
        scoreHigh = settings.scoreHigh;
      }
      if (edited.scoreLog) {
        await setScoreLog(scoreLogValue);
        edited.scoreLog = false;
        scoreLog = settings.scoreLog;
      }
      if (edited.reviewSla) {
        await setReviewSla(reviewSlaValue);
        edited.reviewSla = false;
        reviewSla = settings.reviewSla; // the input shows the value now set
      }
      if (edited.pendingSla) {
        await setPendingSla(pendingSlaValue);
        edited.pendingSla = false;
        pendingSla = settings.pendingSla;
      }
      if (edited.maxOpen) {
        await setMaxOpen(maxOpenValue);
        edited.maxOpen = false;
        maxOpen = settings.maxOpen;
      }
      if (edited.proofKinds) {
        await setProofKinds(proofKindsValue);
        edited.proofKinds = false;
        proofKinds = settings.proofKinds; // the input shows the value now set
      }
      if (edited.defaultGrade) {
        await setDefaultGrade(defaultGradeValue);
        edited.defaultGrade = false;
        defaultGrade = settings.defaultGrade; // the input shows the value now set
      }
      if (edited.fiscalStartMonth) {
        await setFiscalStartMonth(fiscalStartMonthValue);
        edited.fiscalStartMonth = false;
        fiscalStartMonth = settings.fiscalStartMonth; // the input shows the value now set
      }
      for (const a of PERM_ACTIONS) {
        if (permEdited[a]) {
          await setPermission(a, (perms[a] ?? '').trim());
          permEdited[a] = false;
          perms[a] = settings.permissions[a] ?? '';
        }
      }
    } catch {
      settingsError = 'The settings could not be saved.';
    } finally {
      busy.settings = false;
    }
    // The floor's and the late percent's values by from-date, which claims' figures follow, are re-read.
    if (settings.sheet !== null) {
      try {
        await loadSettings(settings.sheet);
      } catch {
        // the values saved already show; the next load of the sheet re-reads them
      }
    }
  }

  async function saveRole(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (busy.role) return;
    roleError = '';
    const user = roleUser.trim();
    const role = roleName.trim();
    if (user === '') {
      roleError = 'Type a user name.';
      return;
    }
    if (!ROLES.includes(role as Role)) {
      roleError = `The role must be ${ROLES.join(' or ')}.`;
      return;
    }
    busy.role = true;
    try {
      await setRole(user, role as Role);
      roleUser = '';
      roleName = '';
    } catch {
      roleError = 'The role could not be set.';
    } finally {
      busy.role = false;
    }
  }

  async function saveDelegation(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (busy.delegate) return;
    delegateError = '';
    const user = delegateUser.trim();
    const from = delegateFrom.trim();
    const to = delegateTo.trim();
    if (user === '') {
      delegateError = 'Type a user name.';
      return;
    }
    if ((from !== '' && !POLICY_DATE.test(from)) || (to !== '' && !POLICY_DATE.test(to))) {
      delegateError = 'The dates must be YYYY-MM-DD, or blank.';
      return;
    }
    if (from !== '' && to !== '' && to < from) {
      delegateError = 'The to-date may not be before the from-date.';
      return;
    }
    busy.delegate = true;
    try {
      await delegate(user, from, to);
      delegateUser = '';
      delegateFrom = '';
      delegateTo = '';
    } catch {
      delegateError = 'The steward role could not be delegated: only a steward may delegate it.';
    } finally {
      busy.delegate = false;
    }
  }
</script>

<section data-testid="settings">
  <h2>Settings</h2>
  <form data-testid="settings-form" onsubmit={saveSettings}>
    <label>
      Clerk limit
      <input data-testid="setting-clerk-limit" inputmode="decimal" bind:value={limit} oninput={() => ((settingsError = ''), (edited.limit = true))} onkeydown={editKey('limit')} />
    </label>
    <label>
      Clerk limit from
      <input data-testid="setting-clerk-limit-from" placeholder="YYYY-MM-DD (blank: today)" bind:value={from.limit} oninput={() => ((settingsError = ''), (edited.limit = true))} onkeydown={editKey('limit')} />
    </label>
    {#each GRADES as g (g)}
      <label>
        Clerk limit for grade {g}
        <input data-testid="setting-clerk-limit-{g}" inputmode="decimal" placeholder="blank: the sheet's" bind:value={gradeLimit[g]}
          oninput={() => ((settingsError = ''), (limitEdited[g] = true))} onkeydown={editLimit(g)} />
      </label>
      <label>
        Clerk limit for grade {g} from
        <input data-testid="setting-clerk-limit-{g}-from" placeholder="YYYY-MM-DD (blank: today)" bind:value={limitFrom[g]}
          oninput={() => ((settingsError = ''), (limitEdited[g] = true))} onkeydown={editLimit(g)} />
      </label>
    {/each}
    <label>
      Floor
      <input data-testid="setting-floor" inputmode="decimal" bind:value={floor} oninput={() => ((settingsError = ''), (edited.floor = true))} onkeydown={editKey('floor')} />
    </label>
    <label>
      Floor from
      <input data-testid="setting-floor-from" placeholder="YYYY-MM-DD (blank: today)" bind:value={from.floor} oninput={() => ((settingsError = ''), (edited.floor = true))} onkeydown={editKey('floor')} />
    </label>
    <label>
      Cap
      <input data-testid="setting-cap" inputmode="decimal" placeholder="blank: none" bind:value={cap} oninput={() => ((settingsError = ''), (edited.cap = true))} onkeydown={editKey('cap')} />
    </label>
    <label>
      Cap from
      <input data-testid="setting-cap-from" placeholder="YYYY-MM-DD (blank: today)" bind:value={from.cap} oninput={() => ((settingsError = ''), (edited.cap = true))} onkeydown={editKey('cap')} />
    </label>
    <label>
      Terms (business days)
      <input data-testid="setting-terms" inputmode="numeric" bind:value={terms} oninput={() => ((settingsError = ''), (edited.terms = true))} onkeydown={editKey('terms')} />
    </label>
    <label>
      Terms from
      <input data-testid="setting-terms-from" placeholder="YYYY-MM-DD (blank: today)" bind:value={from.terms} oninput={() => ((settingsError = ''), (edited.terms = true))} onkeydown={editKey('terms')} />
    </label>
    {#each GRADES as g (g)}
      <label>
        Terms for grade {g} (days)
        <input data-testid="setting-terms-{g}" inputmode="numeric" placeholder="blank: the sheet's terms" bind:value={gradeTerms[g]}
          oninput={() => ((settingsError = ''), (gradeEdited[g] = true))}
          onkeydown={(event) => { if (event.key === 'Delete' || event.key === 'Backspace' || event.key.length === 1) { settingsError = ''; gradeEdited[g] = true; } }} />
      </label>
      <label>
        Terms for grade {g} from
        <input data-testid="setting-terms-{g}-from" placeholder="YYYY-MM-DD (blank: today)" bind:value={gradeFrom[g]}
          oninput={() => ((settingsError = ''), (gradeEdited[g] = true))}
          onkeydown={(event) => { if (event.key === 'Delete' || event.key === 'Backspace' || event.key.length === 1) { settingsError = ''; gradeEdited[g] = true; } }} />
      </label>
    {/each}
    {#each GRADES as g (g)}
      <label>
        Grace for grade {g} (days)
        <input data-testid="setting-grace-{g}" inputmode="numeric" placeholder="blank: none" bind:value={gradeGrace[g]}
          oninput={() => ((settingsError = ''), (graceEdited[g] = true))} onkeydown={editGrace(g)} />
      </label>
      <label>
        Grace for grade {g} from
        <input data-testid="setting-grace-{g}-from" placeholder="YYYY-MM-DD (blank: today)" bind:value={graceFrom[g]}
          oninput={() => ((settingsError = ''), (graceEdited[g] = true))} onkeydown={editGrace(g)} />
      </label>
    {/each}
    <label>
      Late percent
      <input data-testid="setting-late-pct" inputmode="decimal" bind:value={latePct} oninput={() => ((settingsError = ''), (edited.latePct = true))} onkeydown={editKey('latePct')} />
    </label>
    <label>
      Late percent from
      <input data-testid="setting-late-pct-from" placeholder="YYYY-MM-DD (blank: today)" bind:value={from.latePct} oninput={() => ((settingsError = ''), (edited.latePct = true))} onkeydown={editKey('latePct')} />
    </label>
    <label>
      Proof threshold
      <input data-testid="setting-proof-threshold" inputmode="decimal" placeholder="blank: none" bind:value={proofThreshold} oninput={() => ((settingsError = ''), (edited.proofThreshold = true))} onkeydown={editKey('proofThreshold')} />
    </label>
    <label>
      Proof threshold from
      <input data-testid="setting-proof-threshold-from" placeholder="YYYY-MM-DD (blank: today)" bind:value={from.proofThreshold} oninput={() => ((settingsError = ''), (edited.proofThreshold = true))} onkeydown={editKey('proofThreshold')} />
    </label>
    {#each GRADES as g (g)}
      <label>
        Proof threshold for grade {g}
        <input data-testid="setting-proof-threshold-{g}" inputmode="decimal" placeholder="blank: the sheet's" bind:value={gradeProof[g]}
          oninput={() => ((settingsError = ''), (proofEdited[g] = true))} onkeydown={editProof(g)} />
      </label>
      <label>
        Proof threshold for grade {g} from
        <input data-testid="setting-proof-threshold-{g}-from" placeholder="YYYY-MM-DD (blank: today)" bind:value={proofFrom[g]}
          oninput={() => ((settingsError = ''), (proofEdited[g] = true))} onkeydown={editProof(g)} />
      </label>
    {/each}
    <label>
      Note threshold
      <input data-testid="setting-note-threshold" inputmode="decimal" placeholder="blank: none" bind:value={noteThreshold} oninput={() => ((settingsError = ''), (edited.noteThreshold = true))} onkeydown={editKey('noteThreshold')} />
    </label>
    <label>
      Note threshold from
      <input data-testid="setting-note-threshold-from" placeholder="YYYY-MM-DD (blank: today)" bind:value={from.noteThreshold} oninput={() => ((settingsError = ''), (edited.noteThreshold = true))} onkeydown={editKey('noteThreshold')} />
    </label>
    <label>
      Review threshold
      <input data-testid="setting-review-threshold" inputmode="decimal" placeholder="blank: none" bind:value={reviewThreshold} oninput={() => ((settingsError = ''), (edited.reviewThreshold = true))} onkeydown={editKey('reviewThreshold')} />
    </label>
    <label>
      Review threshold from
      <input data-testid="setting-review-threshold-from" placeholder="YYYY-MM-DD (blank: today)" bind:value={from.reviewThreshold} oninput={() => ((settingsError = ''), (edited.reviewThreshold = true))} onkeydown={editKey('reviewThreshold')} />
    </label>
    <label>
      Rounding
      <input data-testid="setting-rounding" placeholder="half-up or half-even (blank: none)" bind:value={rounding} oninput={() => ((settingsError = ''), (edited.rounding = true))} onkeydown={editKey('rounding')} />
    </label>
    <label>
      Rounding from
      <input data-testid="setting-rounding-from" placeholder="YYYY-MM-DD (blank: today)" bind:value={from.rounding} oninput={() => ((settingsError = ''), (edited.rounding = true))} onkeydown={editKey('rounding')} />
    </label>
    <label>
      Policy date
      <input data-testid="setting-policy-date" placeholder="YYYY-MM-DD (blank: today)" bind:value={policyDate} oninput={() => ((settingsError = ''), (edited.policyDate = true))} onkeydown={editKey('policyDate')} />
    </label>
    <label>
      Period numbering from
      <input data-testid="setting-period-numbering-from" placeholder="YYYY-MM-DD (blank: off)" bind:value={periodNumberingFrom} oninput={() => ((settingsError = ''), (edited.periodNumberingFrom = true))} onkeydown={editKey('periodNumberingFrom')} />
    </label>
    <label>
      Entry date
      <input data-testid="setting-entry-date" placeholder="YYYY-MM-DD (blank: off)" bind:value={entryDate} oninput={() => ((settingsError = ''), (edited.entryDate = true))} onkeydown={editKey('entryDate')} />
    </label>
    <label>
      Pot
      <input data-testid="setting-pot" inputmode="decimal" placeholder="blank: none" bind:value={pot} oninput={() => ((settingsError = ''), (edited.pot = true))} onkeydown={editKey('pot')} />
    </label>
    <label>
      Alert threshold
      <input data-testid="setting-alert-threshold" inputmode="decimal" placeholder="blank: off" bind:value={alertThreshold} oninput={() => ((settingsError = ''), (edited.alertThreshold = true))} onkeydown={editKey('alertThreshold')} />
    </label>
    <label>
      Parent sheet
      <input data-testid="setting-parent" placeholder="sheet id (blank: none)" bind:value={parent} oninput={() => ((settingsError = ''), (edited.parent = true))} onkeydown={editKey('parent')} />
    </label>
    <label>
      Grace days
      <input data-testid="setting-grace-days" inputmode="numeric" placeholder="blank: off" bind:value={graceDays} oninput={() => ((settingsError = ''), (edited.graceDays = true))} onkeydown={editKey('graceDays')} />
    </label>
    <label>
      Escalate after (days)
      <input data-testid="setting-escalate-after" inputmode="numeric" placeholder="blank: off" bind:value={escalateAfter} oninput={() => ((settingsError = ''), (edited.escalateAfter = true))} onkeydown={editKey('escalateAfter')} />
    </label>
    <label>
      Score mid threshold
      <input data-testid="setting-score-mid" inputmode="numeric" placeholder="blank: none" bind:value={scoreMid} oninput={() => ((settingsError = ''), (edited.scoreMid = true))} onkeydown={editKey('scoreMid')} />
    </label>
    <label>
      Score high threshold
      <input data-testid="setting-score-high" inputmode="numeric" placeholder="blank: none" bind:value={scoreHigh} oninput={() => ((settingsError = ''), (edited.scoreHigh = true))} onkeydown={editKey('scoreHigh')} />
    </label>
    <label>
      Score log
      <input data-testid="setting-score-log" placeholder="on (blank: off)" bind:value={scoreLog} oninput={() => ((settingsError = ''), (edited.scoreLog = true))} onkeydown={editKey('scoreLog')} />
    </label>
    <label>
      Review SLA (days)
      <input data-testid="setting-review-sla" inputmode="numeric" placeholder="blank: none" bind:value={reviewSla} oninput={() => ((settingsError = ''), (edited.reviewSla = true))} onkeydown={editKey('reviewSla')} />
    </label>
    <label>
      Pending SLA (days)
      <input data-testid="setting-pending-sla" inputmode="numeric" placeholder="blank: none" bind:value={pendingSla} oninput={() => ((settingsError = ''), (edited.pendingSla = true))} onkeydown={editKey('pendingSla')} />
    </label>
    <label>
      Max open claims per person
      <input data-testid="setting-max-open" inputmode="numeric" placeholder="blank: none" bind:value={maxOpen} oninput={() => ((settingsError = ''), (edited.maxOpen = true))} onkeydown={editKey('maxOpen')} />
    </label>
    <label>
      Proof kinds
      <input data-testid="setting-proof-kinds" placeholder="e.g. receipt,photo (blank: none)" bind:value={proofKinds} oninput={() => ((settingsError = ''), (edited.proofKinds = true))} onkeydown={editKey('proofKinds')} />
    </label>
    <label>
      Default grade
      <input data-testid="setting-default-grade" placeholder="A, B or C (blank: A)" bind:value={defaultGrade} oninput={() => ((settingsError = ''), (edited.defaultGrade = true))} onkeydown={editKey('defaultGrade')} />
    </label>
    <label>
      Fiscal year start month
      <input data-testid="setting-fiscal-start-month" inputmode="numeric" placeholder="1 to 12" bind:value={fiscalStartMonth} oninput={() => ((settingsError = ''), (edited.fiscalStartMonth = true))} onkeydown={editKey('fiscalStartMonth')} />
    </label>
    <fieldset>
      <legend>Permissions: which roles may take each action (comma separated; blank: the standing rule)</legend>
      {#each PERM_ACTIONS as a (a)}
        <label>
          May {a}
          <input data-testid="setting-perm-{a}" placeholder="blank: {PERM_DEFAULTS[a]}" bind:value={perms[a]}
            oninput={() => ((settingsError = ''), (permEdited[a] = true))} onkeydown={editPerm(a)} />
        </label>
      {/each}
    </fieldset>
    <button type="submit" data-testid="settings-save">Save settings</button>
    {#if settingsError}<p data-testid="settings-error" role="alert">{settingsError}</p>{/if}
  </form>
  <p>Clerk limit in force: <strong data-testid="setting-clerk-limit-current">{figure(settings.clerkLimit ?? '')}</strong></p>
  {#each GRADES as g (g)}
    <p>Grade {g} clerk limit: <strong data-testid="setting-clerk-limit-{g}-current">{figure(settings.gradeClerkLimit[g] ?? '')}</strong>{#if settings.gradeClerkLimit[g] === undefined} (the sheet's){/if}</p>
  {/each}
  <p>A clerk settles a claim whose due is above the clerk limit in force — its person's grade's own on the sheet's today when one is set, else the sheet's — only as far as PENDING.</p>
  <p>Floor in force: <strong data-testid="setting-floor-current">{figure(settings.floor)}</strong></p>
  <p>Policy version: <strong data-testid="policy-version">{policyVersion()}</strong></p>
  <button type="button" data-testid="policy-show" onclick={() => (policyShown = true)}>Show policy versions</button>
  <button type="button" data-testid="export-policy" onclick={exportPolicy}>Export policy CSV</button>
  {#if policyShown}
    <ul>
      {#each policyRows as p (p.version)}
        <li data-testid="policy-line">{p.version} {p.from ?? 'start'} {p.key}={p.value} {p.claims}</li>
      {/each}
    </ul>
  {/if}
  <p>Cap in force: <strong data-testid="setting-cap-current">{figure(settings.cap ?? '')}</strong>{#if settings.cap === null} (none){/if}</p>
  <p>A person's due-total is at most the cap; what their figures add up to above it shows as their excess.</p>
  <p>Terms in force: <strong data-testid="setting-terms-current">{settings.terms}</strong> days</p>
  {#each GRADES as g (g)}
    <p>Grade {g} terms: <strong data-testid="setting-terms-{g}-current">{settings.gradeTerms[g] ?? ''}</strong>{#if settings.gradeTerms[g] === undefined} (the sheet's terms){/if}</p>
  {/each}
  {#each GRADES as g (g)}
    <p>Grade {g} grace: <strong data-testid="setting-grace-{g}-current">{settings.gradeGrace[g] ?? ''}</strong>{#if settings.gradeGrace[g] === undefined} (none){/if} days</p>
  {/each}
  <p>A claim whose person's grade on its date has grace days in force on that date is overdue, and gathers its late charge, only from its due-by plus them; its due-by is unchanged.</p>
  <p>A claim's due-by is fixed when it is created: its date plus the first of its person's own terms, the terms of their grade and the sheet's terms, each as in force on that date.</p>
  <p>The floor, the late percent and the terms a claim takes are those in force on its date; the clerk limit and the cap, those in force on the sheet's today. Each is saved from a from-date (blank: the sheet's today); the values shown here are those in force on the sheet's today.</p>
  <p>Late percent in force: <strong data-testid="setting-late-pct-current">{figure(settings.latePct)}</strong></p>
  <p>Proof threshold in force: <strong data-testid="setting-proof-threshold-current">{figure(settings.proofThreshold ?? '')}</strong>{#if settings.proofThreshold === null} (none){/if}</p>
  {#each GRADES as g (g)}
    <p>Grade {g} proof threshold: <strong data-testid="setting-proof-threshold-{g}-current">{figure(settings.gradeProofThreshold[g] ?? '')}</strong>{#if settings.gradeProofThreshold[g] === undefined} (the sheet's){/if}</p>
  {/each}
  <p>A claim whose due is above the proof threshold in force on its date — its person's grade's own on that date when one is set, else the sheet's — cannot be settled or approved until it has a proof.</p>
  <p>Rounding in force: <strong data-testid="setting-rounding-current">{settings.rounding ?? ''}</strong>{#if settings.rounding === null} (none: by the policy date){/if}</p>
  <p>Note threshold in force: <strong data-testid="setting-note-threshold-current">{figure(settings.noteThreshold ?? '')}</strong>{#if settings.noteThreshold === null} (none){/if}</p>
  <p>A claim whose due is above the note threshold in force on its date cannot be opened while its note is empty.</p>
  <p>Review threshold in force: <strong data-testid="setting-review-threshold-current">{figure(settings.reviewThreshold ?? '')}</strong>{#if settings.reviewThreshold === null} (none){/if}</p>
  <p>A claim whose due is above the review threshold in force on its date goes to REVIEW when opened, until a steward reviews it.</p>
  <p>Policy date: <strong data-testid="setting-policy-date-current">{settings.policyDate}</strong>{#if settings.policyDate === ''} (the sheet's today){/if}</p>
  <p>A claim dated before the policy date rounds half up; on or after it, half to even.</p>
  <p>Period numbering from: <strong data-testid="setting-period-numbering-from-current">{settings.periodNumberingFrom}</strong>{#if settings.periodNumberingFrom === ''} (off){/if}</p>
  <p>Entry date: <strong data-testid="setting-entry-date-current">{settings.entryDate}</strong>{#if settings.entryDate === ''} (off){/if}</p>
  <p>While the entry date is set, a new claim left without a date is dated it instead of the sheet's today.</p>
  <p>Pot: <strong data-testid="setting-pot-current">{figure(settings.pot ?? '')}</strong>{#if settings.pot === null} (none){/if}</p>
  <p>Alert threshold: <strong data-testid="setting-alert-threshold-current">{figure(settings.alertThreshold ?? '')}</strong>{#if settings.alertThreshold === null} (off){/if}</p>
  <p>Each member of a balanced pool takes a cut of the pot by their share; the member with the smallest non-zero cut (the latest added on a tie) takes what rounding leaves over.</p>
  <p>Parent sheet: <strong data-testid="setting-parent-current">{settings.parent ?? ''}</strong>{#if settings.parent === null} (none){/if}</p>
  <p>A grade with no rate in force on a date on this sheet takes its parent's rate for that grade and date, then the parent's parent, up to three levels up.</p>
  <p>Grace days: <strong data-testid="setting-grace-days-current">{settings.graceDays}</strong>{#if settings.graceDays === ''} (off){/if}</p>
  <p>Escalate after: <strong data-testid="setting-escalate-after-current">{settings.escalateAfter}</strong>{#if settings.escalateAfter === ''} (off){/if} days</p>
  <p>Reminding a claim whose previous reminder was at least that many days before the sheet's today escalates it, once per claim.</p>
  <p>Score mid: <strong data-testid="setting-score-mid-current">{settings.scoreMid}</strong>{#if settings.scoreMid === ''} (none){/if}; score high: <strong data-testid="setting-score-high-current">{settings.scoreHigh}</strong>{#if settings.scoreHigh === ''} (none){/if}</p>
  <p>Score log: <strong data-testid="setting-score-log-current">{settings.scoreLog}</strong>{#if settings.scoreLog === ''} (off){/if}</p>
  <p>While both are set each person shows a band: HIGH at or above the high threshold, MID at or above the mid one, else LOW.</p>
  <p>Max open claims per person: <strong data-testid="setting-max-open-current">{settings.maxOpen}</strong>{#if settings.maxOpen === ''} (none){/if}</p>
  <p>Review SLA: <strong data-testid="setting-review-sla-current">{settings.reviewSla}</strong>{#if settings.reviewSla === ''} (none){/if} days</p>
  <p>Pending SLA: <strong data-testid="setting-pending-sla-current">{settings.pendingSla}</strong>{#if settings.pendingSla === ''} (none){/if} days</p>
  <p>A REVIEW claim whose review day (the sheet's today when it went to REVIEW) plus the SLA days is before the sheet's today is late for review.</p>
  <p>Proof kinds: <strong data-testid="setting-proof-kinds-current">{settings.proofKinds}</strong>{#if settings.proofKinds === ''} (none){/if}</p>
  <p>While proof kinds are set, a claim whose due is above the proof threshold needs at least one proof of each listed kind before it can be settled or approved.</p>
  <p>Default grade: <strong data-testid="setting-default-grade-current">{settings.defaultGrade}</strong>{#if settings.defaultGrade === ''} (A){/if}</p>
  <p>The quick-add bar gives a new person the default grade, and an import line with a blank grade uses it. Changing it changes no one.</p>
  <p>Fiscal year start month: <strong data-testid="setting-fiscal-start-month-current">{settings.fiscalStartMonth}</strong></p>
  <p>A fiscal year is named FY and the calendar year its first day falls in.</p>
  <p>When the sheet's today is changed, each open period whose to-date plus the grace days is before the new today is closed.</p>
  <p>From that date on, a claim opened is numbered within its period (P1-1, P1-2, …; X-1 for a claim in no period).</p>
  <h3>Permissions</h3>
  {#each PERM_ACTIONS as a (a)}
    <p>May {a}: <strong data-testid="setting-perm-{a}-current">{settings.permissions[a] ?? ''}</strong>{#if settings.permissions[a] === undefined} (standing rule: {PERM_DEFAULTS[a].replace(',', ' and ')}){/if}</p>
  {/each}
  <p>The opener, and the user who last edited a claim, still cannot settle it, the clerk limit and the proof threshold still apply, and only a steward approves or rejects a pending claim.</p>

  <h3>Roles</h3>
  <form data-testid="role-form" onsubmit={saveRole}>
    <label>User <input data-testid="role-form-user" bind:value={roleUser} oninput={() => (roleError = '')} /></label>
    <label>
      Role
      <input data-testid="role-form-role" list="role-options" bind:value={roleName} oninput={() => (roleError = '')} />
      <datalist id="role-options">{#each ROLES as r (r)}<option value={r}></option>{/each}</datalist>
    </label>
    <button type="submit" data-testid="role-form-submit">Set role</button>
    {#if roleError}<p data-testid="role-form-error" role="alert">{roleError}</p>{/if}
  </form>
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
  <p>Any other name is a clerk.</p>

  <h3>Delegations</h3>
  <form data-testid="delegate-form" onsubmit={saveDelegation}>
    <label>User <input data-testid="delegate-user" bind:value={delegateUser} oninput={() => (delegateError = '')} /></label>
    <label>From <input data-testid="delegate-from" placeholder="YYYY-MM-DD" bind:value={delegateFrom} oninput={() => (delegateError = '')} /></label>
    <label>To <input data-testid="delegate-to" placeholder="YYYY-MM-DD" bind:value={delegateTo} oninput={() => (delegateError = '')} /></label>
    <button type="submit" data-testid="delegate-submit">Delegate steward role</button>
    {#if delegateError}<p data-testid="delegate-error" role="alert">{delegateError}</p>{/if}
  </form>
  <ul data-testid="delegations-list">
    {#each settings.delegations as d, i (i)}
      <li data-testid="delegate-line">{d.user} acts as a steward for {d.by} from {d.from} to {d.to}</li>
    {/each}
  </ul>
</section>
