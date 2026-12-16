<script lang="ts">
  import { fig } from '../locale.svelte';
  import { session } from '../session.svelte';
  import { money, people, PERM_ACTIONS, policyClaimCount, policyDueCents, policyVersion, type PermAction, type Settings } from '../people.svelte';
  import { postJson } from '../api/http';

  const LIMIT = /^\d{1,12}(\.\d{1,2})?$/;
  const ROLES = ['clerk', 'steward'];
  // The roles a user name may be given: those of the permission matrix, viewer (changes nothing) and
  // restricted (sees on the people list only their crews and themselves).
  const ASSIGNABLE = [...ROLES, 'viewer', 'restricted'];

  let clerkLimit = $state('');
  let floor = $state('');
  let cap = $state('');
  let capTouched = $state(false);
  // The pot (blank for none; the value in force now — each save is also kept with the day it was saved on, for the cut history): shared out as cuts among each balanced pool's members.
  let pot = $state('');
  let potTouched = $state(false);
  // The alert threshold (blank for off; not dated): a due-total crossing above it writes an ALERT.
  let alertThreshold = $state('');
  let alertTouched = $state(false);
  // The escalation gap (whole days, blank for off; not dated): reminding a claim at least that many
  // days after its previous reminder escalates it, once.
  let escalateAfter = $state('');
  let escalateTouched = $state(false);
  // The score thresholds (whole numbers; blank for none): bands show while both are set.
  let scoreMid = $state('');
  let scoreMidTouched = $state(false);
  let scoreHigh = $state('');
  let scoreHighTouched = $state(false);
  let scoreLog = $state('');
  let scoreLogTouched = $state(false);
  // The review SLA (whole days, blank for none; not dated): a REVIEW claim is late once its review
  // day plus that many days is before the sheet's today.
  let reviewSla = $state('');
  let reviewSlaTouched = $state(false);
  let pendingSla = $state('');
  let pendingSlaTouched = $state(false);
  // The maximum of open claims per person (a whole number, blank for none; not dated): a claim is
  // not opened while its person already has that many OPEN or PENDING claims.
  let maxOpen = $state('');
  let maxOpenTouched = $state(false);
  // The default grade (one of the grades, blank for A; not dated): the grade the quick-add bar gives
  // a new person, and the grade of an import line with a blank grade.
  let defaultGrade = $state('');
  let defaultGradeTouched = $state(false);
  // The proof kinds (a comma separated list of receipt and photo; blank for none; not dated): while
  // set, a claim whose due is above its proof threshold needs a proof of each to be settled or approved.
  let proofKinds = $state('');
  let proofKindsTouched = $state(false);
  // The fiscal year start month (1 to 12; not dated): each fiscal year runs twelve months from it.
  let fiscalStartMonth = $state('');
  let fiscalTouched = $state(false);
  // The parent sheet's id (blank for none; not dated): its rates stand in for a grade with none here.
  let parent = $state('');
  let parentTouched = $state(false);
  // The proof threshold (blank for none): a claim whose due is above the one in force on its date
  // cannot be settled or approved while it has no proof.
  let proofThreshold = $state('');
  let proofTouched = $state(false);
  // Each grade's own proof threshold as typed (dated); blank clears it (the grade then uses the sheet's).
  let gradeProof = $state<Record<SettingGrade, string>>({ A: '', B: '', C: '' });
  let proofGradeTouched = $state<Record<SettingGrade, boolean>>({ A: false, B: false, C: false });
  // Each grade's own clerk limit as typed (dated); blank clears it (the grade then uses the sheet's).
  let gradeLimit = $state<Record<SettingGrade, string>>({ A: '', B: '', C: '' });
  let limitGradeTouched = $state<Record<SettingGrade, boolean>>({ A: false, B: false, C: false });
  // The grade whose clerk limit was focused last (while lastFocused is 'gradeLimit').
  let limitGradeFocused = $state<SettingGrade | null>(null);
  // The note threshold (blank for none): a claim whose due is above the one in force on its date
  // cannot be opened while its note is empty.
  let noteThreshold = $state('');
  let noteTouched = $state(false);
  // The review threshold (blank for none; dated): a claim whose due is above the one in force on
  // its date goes to REVIEW when opened, for a steward to review.
  let reviewThreshold = $state('');
  let reviewTouched = $state(false);
  // The settings typed into since the last save: only those are saved.
  let limitTouched = $state(false);
  let floorTouched = $state(false);
  // The rounding mode (half-up, half-even, or blank for none; dated): a claim with one in force on
  // its date rounds every live figure by it instead of by the policy date.
  let rounding = $state('');
  let roundingTouched = $state(false);
  let terms = $state('');
  let termsTouched = $state(false);
  // Each grade's own terms as typed; blank clears them (the grade then uses the sheet's terms).
  // The grades with settings of their own (terms, grace, proof threshold, clerk limit): A, B and C.
  type SettingGrade = 'A' | 'B' | 'C';
  const GRADES: SettingGrade[] = ['A', 'B', 'C'];
  let gradeTerms = $state<Record<SettingGrade, string>>({ A: '', B: '', C: '' });
  let gradeTouched = $state<Record<SettingGrade, boolean>>({ A: false, B: false, C: false });
  // Each grade's grace days as typed (dated); blank clears them (the grade then has none): a claim
  // is overdue only once its due-by plus them is past.
  let gradeGrace = $state<Record<SettingGrade, string>>({ A: '', B: '', C: '' });
  let graceGradeTouched = $state<Record<SettingGrade, boolean>>({ A: false, B: false, C: false });
  let latePct = $state('');
  let lateTouched = $state(false);
  let policyShown = $state(false);
  let policyDate = $state('');
  let policyTouched = $state(false);
  let numberingFrom = $state('');
  let numberingTouched = $state(false);
  // The grace days (whole days, blank for off; not dated): a today change closes every open period
  // whose to-date plus them is before the new today.
  let graceDays = $state('');
  let graceTouched = $state(false);
  // The entry date (blank for off; not dated): while set, the default date of a new claim in place
  // of the sheet's today.
  let entryDate = $state('');
  let entryTouched = $state(false);
  // The date setting last focused since the last save, even without a keystroke (blanking an
  // already blank field types nothing): with nothing typed into, that is the one saved.
  let lastFocused = $state<'policy' | 'numbering' | 'cap' | 'limit' | 'proof' | 'note' | 'review' | 'grace' | 'entry' | 'pot' | 'alert' | 'escalate' | 'scoreMid' | 'scoreHigh' | 'scoreLog' | 'reviewSla' | 'pendingSla' | 'maxOpen' | 'defaultGrade' | 'proofKinds' | 'parent' | 'fiscal' | 'gradeLimit' | null>(null);
  // The from-date typed for each dated setting (blank: from the sheet's today).
  type DatedKey = 'clerk-limit' | 'floor' | 'terms' | 'terms-A' | 'terms-B' | 'terms-C' | 'grace-A' | 'grace-B' | 'grace-C' | 'late-pct' | 'cap' | 'proof-threshold' | 'proof-threshold-A' | 'proof-threshold-B' | 'proof-threshold-C' | 'clerk-limit-A' | 'clerk-limit-B' | 'clerk-limit-C' | 'note-threshold' | 'review-threshold' | 'rounding';
  let froms = $state<Record<DatedKey, string>>({
    'clerk-limit': '', floor: '', terms: '', 'terms-A': '', 'terms-B': '', 'terms-C': '', 'grace-A': '', 'grace-B': '', 'grace-C': '', 'late-pct': '', cap: '', 'proof-threshold': '', 'proof-threshold-A': '', 'proof-threshold-B': '', 'proof-threshold-C': '', 'clerk-limit-A': '', 'clerk-limit-B': '', 'clerk-limit-C': '', 'note-threshold': '', 'review-threshold': '', rounding: '',
  });
  // The permission matrix as typed: each action's roles, comma separated; blank for the standing rule.
  // An entry is saved when typed into, or when it was the field last focused while nothing else was
  // typed into (blanking an already blank field types nothing).
  const STANDING: Record<PermAction, string> = {
    open: 'clerk and steward', settle: 'clerk and steward', void: 'clerk and steward',
    reassign: 'steward', close: 'clerk and steward', reopen: 'steward', today: 'anyone but a viewer',
  };
  const blankPerms = (): Record<PermAction, string> => ({ open: '', settle: '', void: '', reassign: '', close: '', reopen: '', today: '' });
  let perms = $state(blankPerms());
  let permTouched = $state<Record<PermAction, boolean>>({ open: false, settle: false, void: false, reassign: false, close: false, reopen: false, today: false });
  let permFocused = $state<PermAction | null>(null);
  let settingsError = $state('');
  let savingSettings = $state(false);

  let roleUser = $state('');
  let roleValue = $state('');
  let roleError = $state('');
  let savingRole = $state(false);

  // Delegating the steward role: to a user, from a from-date (blank: the sheet's today) to a to-date.
  let delegateUser = $state('');
  let delegateFrom = $state('');
  let delegateTo = $state('');
  let delegateError = $state('');
  let delegating = $state(false);

  const base = () => `/api/sheets/${encodeURIComponent(session.sheet)}`;

  /** Whether a text is a real yyyy-MM-dd date. */
  function validDate(text: string): boolean {
    if (!/^\d{4}-\d{2}-\d{2}$/.test(text)) return false;
    const d = new Date(`${text}T00:00:00Z`);
    return !Number.isNaN(d.getTime()) && d.toISOString().slice(0, 10) === text;
  }

  async function saveSettings(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (savingSettings) return; // a second submit before the first has answered
    settingsError = '';
    // A grade's clerk limit last focused is saved, even with no keystroke, while nothing was typed into.
    const nothingTyped = !limitTouched && !floorTouched && !roundingTouched && !termsTouched && !lateTouched && !capTouched
      && !potTouched && !alertTouched && !escalateTouched && !scoreMidTouched && !scoreHighTouched && !scoreLogTouched && !reviewSlaTouched && !pendingSlaTouched && !maxOpenTouched && !defaultGradeTouched && !proofKindsTouched
      && !parentTouched && !fiscalTouched && !proofTouched && !noteTouched && !reviewTouched && !policyTouched
      && !numberingTouched && !graceTouched && !entryTouched
      && !GRADES.some((g) => gradeTouched[g] || graceGradeTouched[g] || proofGradeTouched[g] || limitGradeTouched[g])
      && !PERM_ACTIONS.some((a) => permTouched[a]);
    if (nothingTyped && lastFocused === 'gradeLimit' && limitGradeFocused !== null) limitGradeTouched[limitGradeFocused] = true;
    const limit = clerkLimit.trim();
    const least = floor.trim();
    // With nothing typed into, the save sends both settings as they are typed.
    const days = terms.trim();
    const late = latePct.trim();
    const policy = policyDate.trim();
    // With no other setting typed into, a policy date that differs from the one saved counts as
    // typed into, even with no keystroke (blanking an already blank field changes it back to the
    // sheet's today). Saving another setting leaves an untouched policy date as it is stored.
    const numbering = numberingFrom.trim();
    const anyGradeTouched = GRADES.some((g) => gradeTouched[g] || graceGradeTouched[g] || proofGradeTouched[g] || limitGradeTouched[g]);
    // The clerk limit is saved when typed into, or when it was the field last focused while no other
    // setting was typed into (blanking an already blank field types nothing).
    const limitChanged = limitTouched || (!floorTouched && !roundingTouched && !termsTouched && !lateTouched && !anyGradeTouched
      && !capTouched && !proofTouched && !noteTouched && !policyTouched && !numberingTouched && !graceTouched && !entryTouched && lastFocused === 'limit');
    // The pot is saved when typed into, or when it was the field last focused.
    const potChanged = potTouched || lastFocused === 'pot';
    // The alert threshold likewise.
    const alertChanged = alertTouched || lastFocused === 'alert';
    // The escalation gap likewise.
    const escalateChanged = escalateTouched || lastFocused === 'escalate';
    // The score thresholds likewise.
    const scoreMidChanged = scoreMidTouched || lastFocused === 'scoreMid';
    const scoreHighChanged = scoreHighTouched || lastFocused === 'scoreHigh';
    // The score log likewise.
    const scoreLogChanged = scoreLogTouched || lastFocused === 'scoreLog';
    // The review SLA likewise.
    const reviewSlaChanged = reviewSlaTouched || lastFocused === 'reviewSla';
    const pendingSlaChanged = pendingSlaTouched || lastFocused === 'pendingSla';
    // The maximum of open claims likewise.
    const maxOpenChanged = maxOpenTouched || lastFocused === 'maxOpen';
    // The default grade likewise.
    const defaultGradeChanged = defaultGradeTouched || lastFocused === 'defaultGrade';
    // The proof kinds likewise.
    const proofKindsChanged = proofKindsTouched || lastFocused === 'proofKinds';
    // The review threshold likewise.
    const reviewChanged = reviewTouched || lastFocused === 'review';
    // The parent sheet likewise.
    const parentChanged = parentTouched || lastFocused === 'parent';
    // The fiscal year start month likewise.
    const fiscalChanged = fiscalTouched || lastFocused === 'fiscal';
    const othersTouched = reviewChanged || fiscalChanged || parentChanged || potChanged || alertChanged || escalateChanged || scoreMidChanged || scoreHighChanged || scoreLogChanged || reviewSlaChanged || pendingSlaChanged || maxOpenChanged || defaultGradeChanged || proofKindsChanged || limitChanged || floorTouched || roundingTouched || termsTouched || lateTouched || anyGradeTouched;
    // The grace days are saved when typed into, or when they were the field last focused while no
    // other setting was typed into (blanking an already blank field types nothing).
    const graceChanged = graceTouched || (!othersTouched && !capTouched && !proofTouched && !noteTouched && !policyTouched
      && !numberingTouched && !entryTouched && !PERM_ACTIONS.some((a) => permTouched[a]) && lastFocused === 'grace');
    // The entry date likewise: saved when typed into, or when it was the field last focused while no
    // other setting was typed into.
    const entryChanged = entryTouched || (!othersTouched && !graceChanged && !capTouched && !proofTouched && !noteTouched
      && !policyTouched && !numberingTouched && !PERM_ACTIONS.some((a) => permTouched[a]) && lastFocused === 'entry');
    const body: { from?: Partial<Record<DatedKey, string>>; clerkLimit?: string; floor?: string; terms?: string; latePct?: string; rounding?: string; policyDate?: string; periodNumberingFrom?: string; graceDays?: string; entryDate?: string; cap?: string; pot?: string; alertThreshold?: string; escalateAfter?: string; scoreMid?: string; scoreHigh?: string; scoreLog?: string; reviewSla?: string; pendingSla?: string; maxOpen?: string; defaultGrade?: string; proofKinds?: string; parent?: string; fiscalStartMonth?: string; proofThreshold?: string; noteThreshold?: string; reviewThreshold?: string; gradeTerms?: Partial<Record<SettingGrade, string>>; gradeGrace?: Partial<Record<SettingGrade, string>>; gradeProof?: Partial<Record<SettingGrade, string>>; gradeLimit?: Partial<Record<SettingGrade, string>>; permissions?: Partial<Record<PermAction, string>> } = {};
    const anyPermTouched = PERM_ACTIONS.some((a) => permTouched[a]);
    for (const a of PERM_ACTIONS) {
      if (!permTouched[a] && !(permFocused === a && lastFocused === null && !anyPermTouched && !othersTouched
        && !capTouched && !proofTouched && !noteTouched && !policyTouched && !numberingTouched && !graceChanged && !entryChanged)) continue;
      const roles = perms[a].split(',').map((r) => r.trim());
      if (perms[a].trim() !== '' && roles.some((r) => !ROLES.includes(r))) {
        settingsError = `Type the roles that may ${a} as a comma separated list of clerk and steward, or leave it blank for the standing rule.`;
        return;
      }
      body.permissions = { ...body.permissions, [a]: perms[a].trim() === '' ? '' : roles.join(',') };
    }
    const permChanged = body.permissions !== undefined;
    // The cap is saved when typed into, or when it was the field last focused while no other
    // setting was typed into (blanking an already blank field types nothing).
    const capChanged = capTouched || (!othersTouched && !graceChanged && !entryChanged && !proofTouched && !noteTouched && !policyTouched && !numberingTouched && lastFocused === 'cap');
    // The proof threshold likewise.
    const proofChanged = proofTouched || (!othersTouched && !graceChanged && !entryChanged && !capChanged && !noteTouched && !policyTouched && !numberingTouched && lastFocused === 'proof');
    // The note threshold likewise.
    const noteChanged = noteTouched || (!othersTouched && !graceChanged && !entryChanged && !capChanged && !proofChanged && !policyTouched && !numberingTouched && lastFocused === 'note');
    // The period numbering from date is saved likewise: when typed into, or when it differs from
    // the one saved while no other setting was typed into.
    const numberingChanged = numberingTouched
      || (!othersTouched && !graceChanged && !entryChanged && !permChanged && !capChanged && !proofChanged && !noteChanged && !policyTouched && lastFocused !== 'policy'
        && (lastFocused === 'numbering' || numbering !== people.settings.periodNumberingFrom));
    const policyChanged = policyTouched
      || (!othersTouched && !graceChanged && !entryChanged && !permChanged && !capChanged && !proofChanged && !noteChanged && !numberingTouched && lastFocused !== 'numbering'
        && (lastFocused === 'policy' || policy !== people.settings.policyDate));
    const both = !othersTouched && !graceChanged && !entryChanged && !capChanged && !proofChanged && !noteChanged && !policyChanged && !numberingChanged && !permChanged;
    if (limitChanged || both) {
      if (limit !== '' && !LIMIT.test(limit)) {
        settingsError = 'Type the clerk limit as 0.00 or more, with up to two decimals, or leave it blank.';
        return;
      }
      body.clerkLimit = limit;
    }
    if (floorTouched || (both && least !== '')) {
      if (!LIMIT.test(least)) {
        settingsError = 'Type the floor as 0.00 or more, with up to two decimals.';
        return;
      }
      body.floor = least;
    }
    if (roundingTouched) {
      const mode = rounding.trim();
      if (mode !== '' && mode !== 'half-up' && mode !== 'half-even') {
        settingsError = 'Type the rounding mode as half-up or half-even, or leave it blank for none.';
        return;
      }
      body.rounding = mode;
    }
    if (termsTouched || (both && days !== '')) {
      if (!/^\d{1,4}$/.test(days)) {
        settingsError = 'Type the terms as a whole number of days, 0 or more.';
        return;
      }
      body.terms = days;
    }
    for (const g of GRADES) {
      if (!gradeTouched[g]) continue;
      const own = gradeTerms[g].trim();
      if (own !== '' && !/^\d{1,4}$/.test(own)) {
        settingsError = `Type the terms of grade ${g} as a whole number of days, 0 or more, or leave it blank for the sheet's terms.`;
        return;
      }
      body.gradeTerms = { ...body.gradeTerms, [g]: own };
    }
    for (const g of GRADES) {
      if (!graceGradeTouched[g]) continue;
      const own = gradeGrace[g].trim();
      if (own !== '' && !/^\d{1,4}$/.test(own)) {
        settingsError = `Type the grace days of grade ${g} as a whole number of days, 0 or more, or leave it blank for none.`;
        return;
      }
      body.gradeGrace = { ...body.gradeGrace, [g]: own };
    }
    for (const g of GRADES) {
      if (!proofGradeTouched[g]) continue;
      const own = gradeProof[g].trim();
      if (own !== '' && !LIMIT.test(own)) {
        settingsError = `Type the proof threshold of grade ${g} as 0.00 or more, with up to two decimals, or leave it blank for the sheet's.`;
        return;
      }
      body.gradeProof = { ...body.gradeProof, [g]: own };
    }
    for (const g of GRADES) {
      if (!limitGradeTouched[g]) continue;
      const own = gradeLimit[g].trim();
      if (own !== '' && !LIMIT.test(own)) {
        settingsError = `Type the clerk limit of grade ${g} as 0.00 or more, with up to two decimals, or leave it blank for the sheet's.`;
        return;
      }
      body.gradeLimit = { ...body.gradeLimit, [g]: own };
    }
    if (lateTouched || (both && late !== '')) {
      if (!LIMIT.test(late)) {
        settingsError = 'Type the late percent as 0.00 or more, with up to two decimals.';
        return;
      }
      body.latePct = late;
    }
    if (capChanged) {
      const most = cap.trim();
      if (most !== '' && !LIMIT.test(most)) {
        settingsError = 'Type the cap as 0.00 or more, with up to two decimals, or leave it blank for no cap.';
        return;
      }
      body.cap = most;
    }
    if (potChanged) {
      const amount = pot.trim();
      if (amount !== '' && !LIMIT.test(amount)) {
        settingsError = 'Type the pot as 0.00 or more, with up to two decimals, or leave it blank for none.';
        return;
      }
      body.pot = amount;
    }
    if (alertChanged) {
      const amount = alertThreshold.trim();
      if (amount !== '' && !LIMIT.test(amount)) {
        settingsError = 'Type the alert threshold as 0.00 or more, with up to two decimals, or leave it blank for off.';
        return;
      }
      body.alertThreshold = amount;
    }
    if (escalateChanged) {
      const days = escalateAfter.trim();
      if (days !== '' && !/^\d{1,4}$/.test(days)) {
        settingsError = 'Type the escalation gap as a whole number of days, 0 or more, or leave it blank for off.';
        return;
      }
      body.escalateAfter = days;
    }
    if (scoreMidChanged) {
      const n = scoreMid.trim();
      if (n !== '' && !/^-?\d{1,6}$/.test(n)) {
        settingsError = 'Type the mid score threshold as a whole number, or leave it blank.';
        return;
      }
      body.scoreMid = n;
    }
    if (scoreHighChanged) {
      const n = scoreHigh.trim();
      if (n !== '' && !/^-?\d{1,6}$/.test(n)) {
        settingsError = 'Type the high score threshold as a whole number, or leave it blank.';
        return;
      }
      body.scoreHigh = n;
    }
    if (scoreLogChanged) {
      const v = scoreLog.trim();
      if (v !== '' && v !== 'on') {
        settingsError = 'Type the score log as on, or leave it blank for off.';
        return;
      }
      body.scoreLog = v;
    }
    if (reviewSlaChanged) {
      const days = reviewSla.trim();
      if (days !== '' && !/^\d{1,4}$/.test(days)) {
        settingsError = 'Type the review SLA as a whole number of days, 0 or more, or leave it blank for none.';
        return;
      }
      body.reviewSla = days;
    }
    if (pendingSlaChanged) {
      const days = pendingSla.trim();
      if (days !== '' && !/^\d{1,4}$/.test(days)) {
        settingsError = 'Type the pending SLA as a whole number of days, 0 or more, or leave it blank for none.';
        return;
      }
      body.pendingSla = days;
    }
    if (maxOpenChanged) {
      const max = maxOpen.trim();
      if (max !== '' && !/^\d{1,4}$/.test(max)) {
        settingsError = 'Type the maximum of open claims as a whole number, 0 or more, or leave it blank for none.';
        return;
      }
      body.maxOpen = max;
    }
    if (defaultGradeChanged) {
      const grade = defaultGrade.trim();
      if (grade !== '' && !people.grades.includes(grade)) {
        settingsError = `Type the default grade as one of ${people.grades.join(', ')}, or leave it blank for A.`;
        return;
      }
      body.defaultGrade = grade;
    }
    if (proofKindsChanged) {
      const kinds = proofKinds.trim();
      if (kinds !== '' && kinds.split(',').some((k) => !['receipt', 'photo'].includes(k.trim()))) {
        settingsError = 'Type the proof kinds as a comma separated list of receipt and photo, or leave it blank for none.';
        return;
      }
      body.proofKinds = kinds;
    }
    if (parentChanged) {
      body.parent = parent.trim();
    }
    if (fiscalChanged) {
      const month = fiscalStartMonth.trim();
      if (!/^\d{1,2}$/.test(month) || Number(month) < 1 || Number(month) > 12) {
        settingsError = 'Type the fiscal year start month as a whole number from 1 to 12.';
        return;
      }
      body.fiscalStartMonth = month;
    }
    if (proofChanged) {
      const most = proofThreshold.trim();
      if (most !== '' && !LIMIT.test(most)) {
        settingsError = 'Type the proof threshold as 0.00 or more, with up to two decimals, or leave it blank for none.';
        return;
      }
      body.proofThreshold = most;
    }
    if (noteChanged) {
      const most = noteThreshold.trim();
      if (most !== '' && !LIMIT.test(most)) {
        settingsError = 'Type the note threshold as 0.00 or more, with up to two decimals, or leave it blank for none.';
        return;
      }
      body.noteThreshold = most;
    }
    if (reviewChanged) {
      const most = reviewThreshold.trim();
      if (most !== '' && !LIMIT.test(most)) {
        settingsError = 'Type the review threshold as 0.00 or more, with up to two decimals, or leave it blank for none.';
        return;
      }
      body.reviewThreshold = most;
    }
    if (policyChanged) {
      if (policy !== '' && !validDate(policy)) {
        settingsError = 'Type the policy date as yyyy-MM-dd, or leave it blank for the sheet\'s today.';
        return;
      }
      body.policyDate = policy;
    }
    if (numberingChanged) {
      if (numbering !== '' && !validDate(numbering)) {
        settingsError = 'Type the period numbering from date as yyyy-MM-dd, or leave it blank for off.';
        return;
      }
      body.periodNumberingFrom = numbering;
    }
    if (graceChanged) {
      const grace = graceDays.trim();
      if (grace !== '' && !/^\d{1,4}$/.test(grace)) {
        settingsError = 'Type the grace days as a whole number of days, 0 or more, or leave it blank for off.';
        return;
      }
      body.graceDays = grace;
    }
    if (entryChanged) {
      const entry = entryDate.trim();
      if (entry !== '' && !validDate(entry)) {
        settingsError = 'Type the entry date as yyyy-MM-dd, or leave it blank for off.';
        return;
      }
      body.entryDate = entry;
    }
    // Each dated setting saved goes with its from-date, when one is typed.
    const saved: DatedKey[] = [];
    if (body.clerkLimit !== undefined) saved.push('clerk-limit');
    for (const g of GRADES) if (body.gradeLimit?.[g] !== undefined) saved.push(`clerk-limit-${g}`);
    if (body.floor !== undefined) saved.push('floor');
    if (body.rounding !== undefined) saved.push('rounding');
    if (body.terms !== undefined) saved.push('terms');
    for (const g of GRADES) if (body.gradeTerms?.[g] !== undefined) saved.push(`terms-${g}`);
    for (const g of GRADES) if (body.gradeGrace?.[g] !== undefined) saved.push(`grace-${g}`);
    if (body.latePct !== undefined) saved.push('late-pct');
    if (body.cap !== undefined) saved.push('cap');
    if (body.proofThreshold !== undefined) saved.push('proof-threshold');
    for (const g of GRADES) if (body.gradeProof?.[g] !== undefined) saved.push(`proof-threshold-${g}`);
    if (body.noteThreshold !== undefined) saved.push('note-threshold');
    if (body.reviewThreshold !== undefined) saved.push('review-threshold');
    for (const key of saved) {
      const from = froms[key].trim();
      if (from === '') continue;
      if (!validDate(from)) {
        settingsError = `Type the from-date of the ${key} setting as yyyy-MM-dd, or leave it blank for the sheet's today.`;
        return;
      }
      body.from = { ...body.from, [key]: from };
    }
    savingSettings = true;
    try {
      people.settings = await postJson<Settings>(`${base()}/settings`, body);
      limitTouched = false;
      floorTouched = false;
      roundingTouched = false;
      termsTouched = false;
      gradeTouched = { A: false, B: false, C: false };
      graceGradeTouched = { A: false, B: false, C: false };
      proofGradeTouched = { A: false, B: false, C: false };
      limitGradeTouched = { A: false, B: false, C: false };
      lateTouched = false;
      capTouched = false;
      potTouched = false;
      alertTouched = false;
      escalateTouched = false;
      scoreMidTouched = false;
      scoreHighTouched = false;
      scoreLogTouched = false;
      reviewSlaTouched = false;
      pendingSlaTouched = false;
      maxOpenTouched = false;
      defaultGradeTouched = false;
      proofKindsTouched = false;
      parentTouched = false;
      fiscalTouched = false;
      proofTouched = false;
      noteTouched = false;
      reviewTouched = false;
      policyTouched = false;
      numberingTouched = false;
      graceTouched = false;
      entryTouched = false;
      lastFocused = null;
      permTouched = { open: false, settle: false, void: false, reassign: false, close: false, reopen: false, today: false };
      permFocused = null;
    } catch {
      settingsError = 'The settings could not be saved.';
    } finally {
      savingSettings = false;
    }
  }

  /** Typing a from-date counts as typing into its setting. */
  function fromTyped(key: DatedKey): void {
    settingsError = '';
    if (key === 'clerk-limit') limitTouched = true;
    else if (key === 'floor') floorTouched = true;
    else if (key === 'rounding') roundingTouched = true;
    else if (key === 'terms') termsTouched = true;
    else if (key === 'late-pct') lateTouched = true;
    else if (key === 'cap') capTouched = true;
    else if (key === 'proof-threshold') proofTouched = true;
    else if (key === 'note-threshold') noteTouched = true;
    else if (key === 'review-threshold') reviewTouched = true;
    else if (key.startsWith('clerk-limit-')) limitGradeTouched[key.slice(12) as SettingGrade] = true;
    else if (key.startsWith('proof-threshold-')) proofGradeTouched[key.slice(16) as SettingGrade] = true;
    else if (key.startsWith('grace-')) graceGradeTouched[key.slice(6) as SettingGrade] = true;
    else gradeTouched[key.slice(6) as SettingGrade] = true;
  }

  async function saveRole(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (savingRole) return; // a second submit before the first has answered
    roleError = '';
    const user = roleUser.trim();
    const role = roleValue.trim();
    if (user === '') {
      roleError = 'Type a user name.';
      return;
    }
    if (!ASSIGNABLE.includes(role)) {
      roleError = 'The role must be clerk, steward, viewer or restricted.';
      return;
    }
    savingRole = true;
    try {
      people.settings = await postJson<Settings>(`${base()}/roles`, { user, role });
    } catch {
      roleError = 'The role could not be set.';
    } finally {
      savingRole = false;
    }
  }

  async function saveDelegation(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (delegating) return;
    delegateError = '';
    const user = delegateUser.trim();
    const from = delegateFrom.trim();
    const to = delegateTo.trim();
    if (user === '') {
      delegateError = 'Type a user name.';
      return;
    }
    if ((from !== '' && !validDate(from)) || !validDate(to)) {
      delegateError = 'Type the dates as yyyy-MM-dd.';
      return;
    }
    if (from !== '' && to < from) {
      delegateError = 'The to-date cannot be before the from-date.';
      return;
    }
    delegating = true;
    try {
      people.settings = await postJson<Settings>(`${base()}/delegations`, { user, from, to });
    } catch {
      delegateError = 'The steward role could not be delegated: only a steward can delegate it.';
    } finally {
      delegating = false;
    }
  }

  /** A CSV value, quoted when it holds a comma, a quote or a line break (quotes inside doubled). */
  function csvValue(v: string): string {
    return /[",\r\n]/.test(v) ? `"${v.replaceAll('"', '""')}"` : v;
  }

  /** Downloads the policy versions, in the order made, as CSV: each with its claims' count and the due of those that count, added up. */
  function exportPolicy(): void {
    const lines = ['version,from,key,value,claims,due-total'];
    for (const v of people.settings.policyHistory ?? []) {
      lines.push([String(v.version), v.from ?? '', v.key, v.value ?? '', String(policyClaimCount(v.version)),
        money(policyDueCents(v.version))].map(csvValue).join(','));
    }
    const url = URL.createObjectURL(new Blob([lines.join('\n') + '\n'], { type: 'text/csv' }));
    const a = document.createElement('a');
    a.href = url;
    a.download = `policy-${session.sheet}.csv`;
    a.click();
    setTimeout(() => URL.revokeObjectURL(url), 0);
  }
</script>

<section data-testid="settings">
  <h2>Settings</h2>
  <p>Policy version <strong data-testid="policy-version">{policyVersion()}</strong></p>
  <p>
    <button type="button" data-testid="policy-show" onclick={() => (policyShown = true)}>Show policy versions</button>
    <button type="button" data-testid="export-policy" onclick={exportPolicy}>Export policy versions (CSV)</button>
    {#if policyShown}<button type="button" data-testid="policy-hide" onclick={() => (policyShown = false)}>Hide</button>{/if}
  </p>
  {#if policyShown}
    <ul data-testid="policy-lines">
      {#each people.settings.policyHistory ?? [] as v (v.version)}
        <li data-testid="policy-line">{v.version} {v.from ?? 'start'} {v.key}={v.value ?? ''} {policyClaimCount(v.version)}</li>
      {/each}
    </ul>
  {/if}
  <form data-testid="settings-form" onsubmit={saveSettings}>
    <p>Clerk limit <strong data-testid="setting-clerk-limit-current">{fig(people.settings.clerkLimit ?? '')}</strong></p>
    <label>
      Clerk limit (blank for no limit)
      <input data-testid="setting-clerk-limit" bind:value={clerkLimit}
        onfocus={() => (lastFocused = 'limit')}
        oninput={() => { settingsError = ''; limitTouched = true; }} />
    </label>
    <label>
      From (blank for the sheet's today)
      <input data-testid="setting-clerk-limit-from" bind:value={froms['clerk-limit']}
        oninput={() => fromTyped('clerk-limit')} />
    </label>
    {#each GRADES as g (g)}
      <p>Clerk limit of grade {g} <strong data-testid="setting-clerk-limit-{g}-current">{fig(people.settings.gradeLimit?.[g] ?? '')}</strong>
        {#if people.settings.gradeLimit?.[g] === undefined}(uses the sheet's){/if}</p>
      <label>
        Clerk limit of grade {g} (blank for the sheet's)
        <input data-testid="setting-clerk-limit-{g}" bind:value={gradeLimit[g]}
          onfocus={() => { lastFocused = 'gradeLimit'; limitGradeFocused = g; }}
          oninput={() => { settingsError = ''; limitGradeTouched[g] = true; }} />
      </label>
      <label>
        From (blank for the sheet's today)
        <input data-testid="setting-clerk-limit-{g}-from" bind:value={froms[`clerk-limit-${g}`]}
          oninput={() => fromTyped(`clerk-limit-${g}`)} />
      </label>
    {/each}
    <p>Floor <strong data-testid="setting-floor-current">{fig(people.settings.floor)}</strong></p>
    <label>
      Floor (the least a claim's live due can be)
      <input data-testid="setting-floor" bind:value={floor}
        oninput={() => { settingsError = ''; floorTouched = true; }} />
    </label>
    <label>
      From (blank for the sheet's today)
      <input data-testid="setting-floor-from" bind:value={froms['floor']}
        oninput={() => fromTyped('floor')} />
    </label>
    <p>Rounding mode <strong data-testid="setting-rounding-current">{people.settings.rounding}</strong></p>
    <label>
      Rounding mode (half-up or half-even; blank for none: claims round by the policy date)
      <input data-testid="setting-rounding" bind:value={rounding}
        oninput={() => { settingsError = ''; roundingTouched = true; }} />
    </label>
    <label>
      From (blank for the sheet's today)
      <input data-testid="setting-rounding-from" bind:value={froms['rounding']}
        oninput={() => fromTyped('rounding')} />
    </label>
    <p>Terms (days) <strong data-testid="setting-terms-current">{people.settings.terms}</strong></p>
    <label>
      Terms (days a claim is due within)
      <input data-testid="setting-terms" bind:value={terms}
        oninput={() => { settingsError = ''; termsTouched = true; }} />
    </label>
    <label>
      From (blank for the sheet's today)
      <input data-testid="setting-terms-from" bind:value={froms['terms']}
        oninput={() => fromTyped('terms')} />
    </label>
    {#each GRADES as g (g)}
      <p>Terms of grade {g} (days) <strong data-testid="setting-terms-{g}-current">{people.settings.gradeTerms[g] ?? ''}</strong>
        {#if people.settings.gradeTerms[g] === undefined}(uses the sheet's terms){/if}</p>
      <label>
        Terms of grade {g} (blank for the sheet's terms)
        <input data-testid="setting-terms-{g}" bind:value={gradeTerms[g]}
          oninput={() => { settingsError = ''; gradeTouched[g] = true; }} />
      </label>
      <label>
        From (blank for the sheet's today)
        <input data-testid="setting-terms-{g}-from" bind:value={froms[`terms-${g}`]}
          oninput={() => fromTyped(`terms-${g}`)} />
      </label>
    {/each}
    {#each GRADES as g (g)}
      <p>Grace days of grade {g} <strong data-testid="setting-grace-{g}-current">{people.settings.gradeGrace?.[g] ?? ''}</strong>
        {#if people.settings.gradeGrace?.[g] === undefined}(none){/if}</p>
      <label>
        Grace days of grade {g} (a claim is overdue only once its due-by plus them is past; blank for none)
        <input data-testid="setting-grace-{g}" bind:value={gradeGrace[g]}
          oninput={() => { settingsError = ''; graceGradeTouched[g] = true; }} />
      </label>
      <label>
        From (blank for the sheet's today)
        <input data-testid="setting-grace-{g}-from" bind:value={froms[`grace-${g}`]}
          oninput={() => fromTyped(`grace-${g}`)} />
      </label>
    {/each}
    <p>Late percent <strong data-testid="setting-late-pct-current">{fig(people.settings.latePct)}</strong></p>
    <label>
      Late percent (of an overdue claim's figure, for every full 30 days overdue)
      <input data-testid="setting-late-pct" bind:value={latePct}
        oninput={() => { settingsError = ''; lateTouched = true; }} />
    </label>
    <label>
      From (blank for the sheet's today)
      <input data-testid="setting-late-pct-from" bind:value={froms['late-pct']}
        oninput={() => fromTyped('late-pct')} />
    </label>
    <p>Cap <strong data-testid="setting-cap-current">{fig(people.settings.cap ?? '')}</strong></p>
    <label>
      Cap (the most a person's due-total can be; blank for no cap)
      <input data-testid="setting-cap" bind:value={cap}
        onfocus={() => (lastFocused = 'cap')}
        oninput={() => { settingsError = ''; capTouched = true; }} />
    </label>
    <label>
      From (blank for the sheet's today)
      <input data-testid="setting-cap-from" bind:value={froms['cap']}
        oninput={() => fromTyped('cap')} />
    </label>
    <p>Pot <strong data-testid="setting-pot-current">{fig(people.settings.pot ?? '')}</strong></p>
    <label>
      Pot (shared out as cuts among each balanced pool's members; blank for none)
      <input data-testid="setting-pot" bind:value={pot}
        onfocus={() => (lastFocused = 'pot')}
        oninput={() => { settingsError = ''; potTouched = true; }} />
    </label>
    <p>Alert threshold <strong data-testid="setting-alert-threshold-current">{fig(people.settings.alertThreshold ?? '')}</strong></p>
    <label>
      Alert threshold (an alert when a person's due-total goes above it; blank for off)
      <input data-testid="setting-alert-threshold" bind:value={alertThreshold}
        onfocus={() => (lastFocused = 'alert')}
        oninput={() => { settingsError = ''; alertTouched = true; }} />
    </label>
    <p>Escalation gap <strong data-testid="setting-escalate-after-current">{people.settings.escalateAfter}</strong></p>
    <label>
      Escalate after (days since the previous reminder that escalate a reminded claim; blank for off)
      <input data-testid="setting-escalate-after" bind:value={escalateAfter}
        onfocus={() => (lastFocused = 'escalate')}
        oninput={() => { settingsError = ''; escalateTouched = true; }} />
    </label>
    <p>Mid score threshold <strong data-testid="setting-score-mid-current">{people.settings.scoreMid}</strong></p>
    <label>
      Mid score threshold (a score at or above it is MID; blank for no bands)
      <input data-testid="setting-score-mid" bind:value={scoreMid}
        onfocus={() => (lastFocused = 'scoreMid')}
        oninput={() => { settingsError = ''; scoreMidTouched = true; }} />
    </label>
    <p>High score threshold <strong data-testid="setting-score-high-current">{people.settings.scoreHigh}</strong></p>
    <label>
      High score threshold (a score at or above it is HIGH; blank for no bands)
      <input data-testid="setting-score-high" bind:value={scoreHigh}
        onfocus={() => (lastFocused = 'scoreHigh')}
        oninput={() => { settingsError = ''; scoreHighTouched = true; }} />
    </label>
    <p>Score log <strong data-testid="setting-score-log-current">{people.settings.scoreLog}</strong></p>
    <label>
      Score log (on: a change of the sheet's today logs each person's score on the day being left; blank for off)
      <input data-testid="setting-score-log" bind:value={scoreLog}
        onfocus={() => (lastFocused = 'scoreLog')}
        oninput={() => { settingsError = ''; scoreLogTouched = true; }} />
    </label>
    <p>Review SLA <strong data-testid="setting-review-sla-current">{people.settings.reviewSla}</strong></p>
    <label>
      Review SLA (days a claim may wait in review before it is late; blank for none)
      <input data-testid="setting-review-sla" bind:value={reviewSla}
        onfocus={() => (lastFocused = 'reviewSla')}
        oninput={() => { settingsError = ''; reviewSlaTouched = true; }} />
    </label>
    <p>Pending SLA <strong data-testid="setting-pending-sla-current">{people.settings.pendingSla}</strong></p>
    <label>
      Pending SLA (days a claim may wait pending before it is late; blank for none)
      <input data-testid="setting-pending-sla" bind:value={pendingSla}
        onfocus={() => (lastFocused = 'pendingSla')}
        oninput={() => { settingsError = ''; pendingSlaTouched = true; }} />
    </label>
    <p>Maximum open claims <strong data-testid="setting-max-open-current">{people.settings.maxOpen}</strong></p>
    <label>
      Maximum open claims (per person, OPEN or PENDING; blank for none)
      <input data-testid="setting-max-open" bind:value={maxOpen}
        onfocus={() => (lastFocused = 'maxOpen')}
        oninput={() => { settingsError = ''; maxOpenTouched = true; }} />
    </label>
    <p>Default grade <strong data-testid="setting-default-grade-current">{people.settings.defaultGrade}</strong></p>
    <label>
      Default grade (the grade a quick-added person, or an imported line with a blank grade, gets; blank for A)
      <input data-testid="setting-default-grade" bind:value={defaultGrade}
        onfocus={() => (lastFocused = 'defaultGrade')}
        oninput={() => { settingsError = ''; defaultGradeTouched = true; }} />
    </label>
    <p>Proof kinds <strong data-testid="setting-proof-kinds-current">{people.settings.proofKinds}</strong></p>
    <label>
      Proof kinds (receipt, photo: a claim due above its proof threshold needs a proof of each to be settled; blank for none)
      <input data-testid="setting-proof-kinds" bind:value={proofKinds}
        onfocus={() => (lastFocused = 'proofKinds')}
        oninput={() => { settingsError = ''; proofKindsTouched = true; }} />
    </label>
    <p>Fiscal year start month <strong data-testid="setting-fiscal-start-month-current">{people.settings.fiscalStartMonth}</strong></p>
    <label>
      Fiscal year start month (1 to 12)
      <input data-testid="setting-fiscal-start-month" bind:value={fiscalStartMonth}
        onfocus={() => (lastFocused = 'fiscal')}
        oninput={() => { settingsError = ''; fiscalTouched = true; }} />
    </label>
    <p>Parent sheet <strong data-testid="setting-parent-current">{people.settings.parent}</strong></p>
    <label>
      Parent sheet (its rates are used for a grade with none in force here; blank for none)
      <input data-testid="setting-parent" bind:value={parent}
        onfocus={() => (lastFocused = 'parent')}
        oninput={() => { settingsError = ''; parentTouched = true; }} />
    </label>
    <p>Proof threshold <strong data-testid="setting-proof-threshold-current">{fig(people.settings.proofThreshold ?? '')}</strong></p>
    <label>
      Proof threshold (a claim due above it needs a proof to be settled; blank for none)
      <input data-testid="setting-proof-threshold" bind:value={proofThreshold}
        onfocus={() => (lastFocused = 'proof')}
        oninput={() => { settingsError = ''; proofTouched = true; }} />
    </label>
    <label>
      From (blank for the sheet's today)
      <input data-testid="setting-proof-threshold-from" bind:value={froms['proof-threshold']}
        oninput={() => fromTyped('proof-threshold')} />
    </label>
    {#each GRADES as g (g)}
      <p>Proof threshold of grade {g} <strong data-testid="setting-proof-threshold-{g}-current">{fig(people.settings.gradeProof?.[g] ?? '')}</strong>
        {#if people.settings.gradeProof?.[g] === undefined}(uses the sheet's){/if}</p>
      <label>
        Proof threshold of grade {g} (blank for the sheet's)
        <input data-testid="setting-proof-threshold-{g}" bind:value={gradeProof[g]}
          oninput={() => { settingsError = ''; proofGradeTouched[g] = true; }} />
      </label>
      <label>
        From (blank for the sheet's today)
        <input data-testid="setting-proof-threshold-{g}-from" bind:value={froms[`proof-threshold-${g}`]}
          oninput={() => fromTyped(`proof-threshold-${g}`)} />
      </label>
    {/each}
    <p>Note threshold <strong data-testid="setting-note-threshold-current">{fig(people.settings.noteThreshold ?? '')}</strong></p>
    <label>
      Note threshold (a claim due above it needs a note to be opened; blank for none)
      <input data-testid="setting-note-threshold" bind:value={noteThreshold}
        onfocus={() => (lastFocused = 'note')}
        oninput={() => { settingsError = ''; noteTouched = true; }} />
    </label>
    <label>
      From (blank for the sheet's today)
      <input data-testid="setting-note-threshold-from" bind:value={froms['note-threshold']}
        oninput={() => fromTyped('note-threshold')} />
    </label>
    <p>Review threshold <strong data-testid="setting-review-threshold-current">{fig(people.settings.reviewThreshold ?? '')}</strong></p>
    <label>
      Review threshold (a claim due above it goes to review when opened; blank for none)
      <input data-testid="setting-review-threshold" bind:value={reviewThreshold}
        onfocus={() => (lastFocused = 'review')}
        oninput={() => { settingsError = ''; reviewTouched = true; }} />
    </label>
    <label>
      From (blank for the sheet's today)
      <input data-testid="setting-review-threshold-from" bind:value={froms['review-threshold']}
        oninput={() => fromTyped('review-threshold')} />
    </label>
    <p>Policy date <strong data-testid="setting-policy-date-current">{people.settings.policyDate}</strong></p>
    <label>
      Policy date (claims dated before it round half up, on or after it half to even; blank for the sheet's today)
      <input data-testid="setting-policy-date" bind:value={policyDate}
        onfocus={() => (lastFocused = 'policy')}
        oninput={() => { settingsError = ''; policyTouched = true; }} />
    </label>
    <p>Period numbering from <strong data-testid="setting-period-numbering-from-current">{people.settings.periodNumberingFrom}</strong></p>
    <label>
      Period numbering from (claims settled on or after it are numbered within their period; blank for off)
      <input data-testid="setting-period-numbering-from" bind:value={numberingFrom}
        onfocus={() => (lastFocused = 'numbering')}
        oninput={() => { settingsError = ''; numberingTouched = true; }} />
    </label>
    <p>Grace days <strong data-testid="setting-grace-days-current">{people.settings.graceDays}</strong></p>
    <label>
      Grace days (a today change closes each open period whose to-date plus them is before the new today; blank for off)
      <input data-testid="setting-grace-days" bind:value={graceDays}
        onfocus={() => (lastFocused = 'grace')}
        oninput={() => { settingsError = ''; graceTouched = true; }} />
    </label>
    <p>Entry date <strong data-testid="setting-entry-date-current">{people.settings.entryDate}</strong></p>
    <label>
      Entry date (while set, the default date of a new claim in place of the sheet's today; blank for off)
      <input data-testid="setting-entry-date" bind:value={entryDate}
        onfocus={() => (lastFocused = 'entry')}
        oninput={() => { settingsError = ''; entryTouched = true; }} />
    </label>
    <h3>Permissions</h3>
    {#each PERM_ACTIONS as a (a)}
      <p>May {a === 'today' ? "change the sheet's today" : a} <strong data-testid="setting-perm-{a}-current">{people.settings.permissions?.[a] ?? ''}</strong>
        {#if !people.settings.permissions?.[a]}(standing rule: {STANDING[a]}){/if}</p>
      <label>
        Roles that may {a === 'today' ? "change the sheet's today" : a} (comma separated; blank for the standing rule)
        <input data-testid="setting-perm-{a}" bind:value={perms[a]}
          onfocus={() => { permFocused = a; lastFocused = null; }}
          oninput={() => { settingsError = ''; permTouched[a] = true; }} />
      </label>
    {/each}
    <button type="submit" data-testid="settings-save" disabled={savingSettings}>Save settings</button>
    {#if settingsError}<p data-testid="settings-error">{settingsError}</p>{/if}
  </form>

  <h3>Roles</h3>
  <p>Any name without a role here is a clerk.</p>
  <table data-testid="roles-list">
    <thead><tr><th>User</th><th>Role</th></tr></thead>
    <tbody>
      {#each people.settings.roles as r (r.user)}
        <tr data-testid="role-row-{r.user}">
          <td data-testid="role-user">{r.user}</td>
          <td data-testid="role-value">{fig(r.role)}</td>
        </tr>
      {/each}
    </tbody>
  </table>
  <form data-testid="role-form" onsubmit={saveRole}>
    <label>
      User
      <input data-testid="role-form-user" bind:value={roleUser} oninput={() => (roleError = '')} />
    </label>
    <label>
      Role (clerk or steward)
      <input data-testid="role-form-role" list="role-options" bind:value={roleValue} oninput={() => (roleError = '')} />
      <datalist id="role-options">{#each ASSIGNABLE as r (r)}<option value={r}></option>{/each}</datalist>
    </label>
    <button type="submit" data-testid="role-form-submit" disabled={savingRole}>Set role</button>
    {#if roleError}<p data-testid="role-form-error">{roleError}</p>{/if}
  </form>

  <h3>Delegations</h3>
  <p>While the sheet's today is inside a delegation, its user acts as a steward.</p>
  <ul data-testid="delegations-list">
    {#each people.settings.delegations as d, i (i)}
      <li data-testid="delegate-line">{d.user} for {d.by}, {d.from} to {d.to}</li>
    {/each}
  </ul>
  <form data-testid="delegate-form" onsubmit={saveDelegation}>
    <label>
      User
      <input data-testid="delegate-user" bind:value={delegateUser} oninput={() => (delegateError = '')} />
    </label>
    <label>
      From (blank: today)
      <input data-testid="delegate-from" bind:value={delegateFrom} oninput={() => (delegateError = '')} />
    </label>
    <label>
      To
      <input data-testid="delegate-to" bind:value={delegateTo} oninput={() => (delegateError = '')} />
    </label>
    <button type="submit" data-testid="delegate-submit" disabled={delegating}>Delegate steward role</button>
    {#if delegateError}<p data-testid="delegate-error">{delegateError}</p>{/if}
  </form>
</section>
