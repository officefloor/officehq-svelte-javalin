<script lang="ts">
  import { fig } from '../locale.svelte';
  import { onMount } from 'svelte';
  import { isPct } from '../api/rates';
  import { getSettings, isLimit, isRounding, isMonth, isPermRoles, isPolicyDate, isScoreThreshold, isTerms, isRole, PERM_ACTIONS, saveSettings, setRole, delegate, type Delegation, settingOn, type DatedKey, type PermAction, type Role } from '../api/settings';
  import { type Grade } from '../api/people';
  import { PROOF_KINDS } from '../api/claims';
  import { session } from '../session.svelte';

  // The sheet's settings: the clerk limit, the floor (the least a claim's live due can be) and the
  // terms (the days after its date by which a claim is due; a grade may have its own, else it uses
  // the sheet's), the late percent and the policy
  // date (how a claim's live figures round; blank for the sheet's today), the period numbering
  // from-date (blank: off; numbers opened claims within their period), the cap (the most a
  // person's due-total can be; blank: none), the proof threshold (a claim due above the one in
  // force on its date needs a proof before it is settled or approved; blank: none; a grade may have
  // its own, which a claim whose person has that grade on its date uses in place of the sheet's), the note threshold (a claim due above
  // the one in force on its date cannot be opened with an empty note; blank: none), the rounding mode
  // (half-up or half-even; blank: none, the policy date decides; a claim's live figures round by the one in force on its date) — the figures' ones shared through the session so
  // the figures follow them —, the grace days (blank: off; a change of today closes a period once
  // it is past its to-date plus them), the entry date (blank: off; while set, a new claim's default
  // date in place of the sheet's today), the pot (blank: none; not dated; shared out over each
  // balanced pool's members by their shares), the parent sheet (blank: none; not dated; a grade with
  // no rate of this sheet's in force on a date takes the parent's, and so on up) and the role each user name has (clerk
  // unless set).
  // The settings that carry a figure (the clerk limit, the floor, the terms — the sheet's and each
  // grade's —, each grade's grace days, the late percent and the cap) are dated: a save records the value from the from-date
  // typed beside it (blank: the sheet's today), and each shows the value in force on the sheet's today.
  // The parent re-mounts this for every sheet load, so they are re-read from the store each time.
  let { sheetId }: { sheetId: string } = $props();

  // The values in force on the sheet's today, worked out from every value recorded.
  const inForce = (key: string): string | null => settingOn(session.dated, key, session.today);
  const clerkLimit = $derived(inForce('clerk-limit'));
  const floorNow = $derived(inForce('floor') ?? '');
  const termsNow = $derived(inForce('terms') ?? '');
  const latePctNow = $derived(inForce('late-pct') ?? '');
  const capNow = $derived(inForce('cap') ?? '');
  const proofThresholdNow = $derived(inForce('proof-threshold') ?? '');
  const noteThresholdNow = $derived(inForce('note-threshold') ?? '');
  const reviewThresholdNow = $derived(inForce('review-threshold') ?? '');
  // The rounding mode (half-up or half-even) in force on the sheet's today; blank: none (the policy date decides).
  const roundingNow = $derived(inForce('rounding') ?? '');
  const gradeTermsNow = (g: Grade): string => inForce(`terms-${g}`) ?? termsNow;
  // A grade's grace days in force on the sheet's today; blank: none.
  const gradeGraceNow = (g: Grade): string => inForce(`grace-${g}`) ?? '';
  // A grade's own proof threshold in force on the sheet's today; blank: none (the sheet's applies).
  const gradeProofThresholdNow = (g: Grade): string => inForce(`proof-threshold-${g}`) ?? '';
  // A grade's own clerk limit in force on the sheet's today; blank: none (the sheet's applies).
  const gradeClerkLimitNow = (g: Grade): string => inForce(`clerk-limit-${g}`) ?? '';

  // The from-date typed beside each dated setting, by key; blank: the sheet's today.
  let fromInput = $state<Record<DatedKey, string>>({
    'clerk-limit': '', 'clerk-limit-A': '', 'clerk-limit-B': '', 'clerk-limit-C': '', floor: '', terms: '', 'terms-A': '', 'terms-B': '', 'terms-C': '', 'grace-A': '', 'grace-B': '', 'grace-C': '', 'late-pct': '', cap: '', 'proof-threshold': '', 'proof-threshold-A': '', 'proof-threshold-B': '', 'proof-threshold-C': '', 'note-threshold': '', 'review-threshold': '', rounding: '',
  });
  let roles = $state<Role[]>([]);
  let loadError = $state('');

  let limitInput = $state('');
  let floorInput = $state('');
  let termsInput = $state('');
  let lateInput = $state('');
  let policyInput = $state('');
  let numberingInput = $state('');
  let numberingFrom = $state('');
  // The grades' own terms as typed.
  let gradeTermsInput = $state<Record<Grade, string>>({ A: '', B: '', C: '' });
  let gradeTermsTyped = $state<Record<Grade, boolean>>({ A: false, B: false, C: false });
  // The grades' grace days as typed (blank: none).
  let gradeGraceInput = $state<Record<Grade, string>>({ A: '', B: '', C: '' });
  let gradeGraceTyped = $state<Record<Grade, boolean>>({ A: false, B: false, C: false });
  // The grades' own proof thresholds as typed (blank: none, the sheet's applies).
  let gradeProofInput = $state<Record<Grade, string>>({ A: '', B: '', C: '' });
  let gradeProofTyped = $state<Record<Grade, boolean>>({ A: false, B: false, C: false });
  // The grades' own clerk limits as typed (blank: none, the sheet's applies).
  let gradeLimitInput = $state<Record<Grade, string>>({ A: '', B: '', C: '' });
  let gradeLimitTyped = $state<Record<Grade, boolean>>({ A: false, B: false, C: false });
  // The settings typed into since the last save: only those are saved.
  let limitTyped = $state(false);
  let floorTyped = $state(false);
  let termsTyped = $state(false);
  let lateTyped = $state(false);
  let policyTyped = $state(false);
  let numberingTyped = $state(false);
  // The grace days (blank: off), as typed and as in force; not dated.
  let graceInput = $state('');
  let graceNow = $state('');
  let graceTyped = $state(false);
  // The escalation gap in days (blank: off), as typed and as in force; not dated.
  let escalateInput = $state('');
  let escalateNow = $state('');
  let escalateTyped = $state(false);
  // The maximum of open claims per person (blank: none), as typed and as in force; not dated.
  let maxOpenInput = $state('');
  let maxOpenNow = $state('');
  let maxOpenTyped = $state(false);
  // The review SLA in days (blank: none), as typed; the one in force is session.reviewSla. Not dated.
  let reviewSlaInput = $state('');
  let reviewSlaTyped = $state(false);
  // The pending SLA in days (blank: none), as typed; the one in force is session.pendingSla. Not dated.
  let pendingSlaInput = $state('');
  let pendingSlaTyped = $state(false);
  // The score thresholds (whole numbers, blank: unset), as typed; those in force are session.scoreMid
  // and session.scoreHigh. Not dated.
  let scoreMidInput = $state('');
  let scoreMidTyped = $state(false);
  let scoreHighInput = $state('');
  let scoreHighTyped = $state(false);
  // The score log switch ('on', blank: off), as typed, and the one in force. Not dated.
  let scoreLogInput = $state('');
  let scoreLogNow = $state('');
  let scoreLogTyped = $state(false);
  // The proof kinds (comma separated receipt, photo; blank: none), as typed; the ones in force are
  // session.proofKinds. Not dated.
  let proofKindsInput = $state('');
  let proofKindsTyped = $state(false);
  // The default grade (one of the sheet's grades; blank: A), as typed and as in force; not dated.
  let defaultGradeInput = $state('');
  let defaultGradeNow = $state('');
  let defaultGradeTyped = $state(false);
  // The entry date (blank: off), as typed and as in force; not dated.
  let entryInput = $state('');
  let entryNow = $state('');
  let entryTyped = $state(false);
  // The pot (blank: none), as typed and as in force; not dated.
  let potInput = $state('');
  let potNow = $state('');
  let potTyped = $state(false);
  // The alert threshold (blank: off), as typed and as in force; not dated.
  let alertInput = $state('');
  let alertNow = $state('');
  let alertTyped = $state(false);
  // The fiscal year start month (1 to 12), as typed; the one in force is session.fiscalStartMonth. Not dated.
  let fiscalInput = $state('1');
  let fiscalTyped = $state(false);
  // The parent sheet (blank: none), as typed; the one in force is session.parent. Not dated.
  let parentInput = $state('');
  let parentTyped = $state(false);
  let capInput = $state('');
  let capTyped = $state(false);
  let proofThresholdInput = $state('');
  let proofThresholdTyped = $state(false);
  let noteThresholdInput = $state('');
  let noteThresholdTyped = $state(false);
  let reviewThresholdInput = $state('');
  let reviewThresholdTyped = $state(false);
  let roundingInput = $state('');
  let roundingTyped = $state(false);
  // The permission matrix: the entries in force (blank: the standing rule) and as typed, by action.
  const emptyPerms = (): Record<PermAction, string> => ({ open: '', settle: '', void: '', reassign: '', close: '', reopen: '', today: '' });
  const noneTyped = (): Record<PermAction, boolean> => ({ open: false, settle: false, void: false, reassign: false, close: false, reopen: false, today: false });
  let permsNow = $state<Record<PermAction, string>>(emptyPerms());
  let permInput = $state<Record<PermAction, string>>(emptyPerms());
  let permTyped = $state<Record<PermAction, boolean>>(noneTyped());
  const STANDING: Record<PermAction, string> = {
    open: 'clerk,steward', settle: 'clerk,steward', void: 'clerk,steward', close: 'clerk,steward',
    reassign: 'steward', reopen: 'steward', today: 'clerk,steward',
  };
  function showPerms(set: Partial<Record<PermAction, string>>): void {
    for (const a of PERM_ACTIONS) permsNow[a] = set[a] ?? '';
  }
  // The setting field last focused: saved when none was typed into (clearing an already blank
  // field types nothing, yet is meant to save it).
  type SettingKey = 'limit' | 'floor' | 'terms' | 'late' | 'policy' | 'numbering' | 'grace' | 'escalate' | 'max-open' | 'review-sla' | 'pending-sla' | 'score-mid' | 'score-high' | 'score-log' | 'proof-kinds' | 'default-grade' | 'entry' | 'pot' | 'alert-threshold' | 'parent' | 'fiscal' | 'cap' | 'proof-threshold' | 'note-threshold' | 'review-threshold' | 'rounding' | `terms-${Grade}` | `grace-${Grade}` | `proof-threshold-${Grade}` | `clerk-limit-${Grade}` | `perm-${PermAction}`;
  let lastFocused = $state<SettingKey>('limit');
  let settingsError = $state('');
  let savingSettings = $state(false);

  let roleUser = $state('');
  let roleName = $state('');
  let roleError = $state('');
  let savingRole = $state(false);

  let delegations = $state<Delegation[]>([]);
  let delegateUser = $state('');
  let delegateFrom = $state('');
  let delegateTo = $state('');
  let delegateError = $state('');
  let savingDelegate = $state(false);

  onMount(async () => {
    try {
      const s = await getSettings(sheetId);
      roles = s.roles;
      delegations = s.delegations;
      session.dated = s.dated;
      session.policyVersions = s.policyVersions;
      limitInput = s.clerkLimit ?? '';
      floorInput = s.floor;
      termsInput = String(s.terms);
      lateInput = s.latePct;
      policyInput = s.policyDate;
      session.policyDate = s.policyDate;
      numberingInput = s.periodNumberingFrom;
      numberingFrom = s.periodNumberingFrom;
      graceInput = s.graceDays;
      graceNow = s.graceDays;
      escalateInput = s.escalateAfter;
      escalateNow = s.escalateAfter;
      maxOpenInput = s.maxOpen;
      maxOpenNow = s.maxOpen;
      reviewSlaInput = s.reviewSla;
      session.reviewSla = s.reviewSla;
      pendingSlaInput = s.pendingSla;
      session.pendingSla = s.pendingSla;
      scoreMidInput = s.scoreMid;
      session.scoreMid = s.scoreMid;
      scoreHighInput = s.scoreHigh;
      session.scoreHigh = s.scoreHigh;
      scoreLogInput = s.scoreLog;
      scoreLogNow = s.scoreLog;
      proofKindsInput = s.proofKinds;
      session.proofKinds = s.proofKinds;
      defaultGradeInput = s.defaultGrade;
      defaultGradeNow = s.defaultGrade;
      entryInput = s.entryDate;
      entryNow = s.entryDate;
      potInput = s.pot;
      potNow = s.pot;
      alertInput = s.alertThreshold;
      alertNow = s.alertThreshold;
      parentInput = s.parent;
      session.parent = s.parent;
      fiscalInput = String(s.fiscalStartMonth);
      session.fiscalStartMonth = s.fiscalStartMonth;
      capInput = s.cap;
      proofThresholdInput = s.proofThreshold;
      noteThresholdInput = s.noteThreshold;
      reviewThresholdInput = s.reviewThreshold;
      roundingInput = s.rounding;
      showPerms(s.permissions);
      for (const a of PERM_ACTIONS) permInput[a] = s.permissions[a] ?? '';
      for (const g of session.grades) gradeTermsInput[g] = s.gradeTerms[g] === undefined ? '' : String(s.gradeTerms[g]);
      for (const g of session.grades) gradeGraceInput[g] = s.gradeGrace?.[g] === undefined ? '' : String(s.gradeGrace[g]);
      for (const g of session.grades) gradeProofInput[g] = settingOn(s.dated, `proof-threshold-${g}`, session.today) ?? '';
      for (const g of session.grades) gradeLimitInput[g] = settingOn(s.dated, `clerk-limit-${g}`, session.today) ?? '';
    } catch {
      loadError = 'Could not load the settings.';
    }
  });

  async function saveLimit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (savingSettings) return; // a second submit before the first has answered
    settingsError = '';
    const text = limitInput.trim();
    const floor = floorInput.trim();
    const terms = termsInput.trim();
    const anyTyped = limitTyped || floorTyped || termsTyped || lateTyped || policyTyped || numberingTyped || graceTyped || escalateTyped || maxOpenTyped || reviewSlaTyped || pendingSlaTyped || scoreMidTyped || scoreHighTyped || scoreLogTyped || proofKindsTyped || defaultGradeTyped || entryTyped || potTyped || alertTyped || parentTyped || fiscalTyped || capTyped
      || proofThresholdTyped || noteThresholdTyped || reviewThresholdTyped || roundingTyped || session.grades.some((g) => gradeTermsTyped[g]) || session.grades.some((g) => gradeGraceTyped[g]) || session.grades.some((g) => gradeProofTyped[g]) || session.grades.some((g) => gradeLimitTyped[g]) || PERM_ACTIONS.some((a) => permTyped[a]);
    const touched = (key: SettingKey): boolean => !anyTyped && lastFocused === key;
    const sendFloor = floorTyped || touched('floor');
    const sendTerms = termsTyped || touched('terms');
    const late = lateInput.trim();
    const sendLate = lateTyped || touched('late');
    const policy = policyInput.trim();
    const sendPolicy = policyTyped || touched('policy');
    const numbering = numberingInput.trim();
    const sendNumbering = numberingTyped || touched('numbering');
    const grace = graceInput.trim();
    const sendGrace = graceTyped || touched('grace');
    const escalate = escalateInput.trim();
    const sendEscalate = escalateTyped || touched('escalate');
    const maxOpen = maxOpenInput.trim();
    const sendMaxOpen = maxOpenTyped || touched('max-open');
    const reviewSla = reviewSlaInput.trim();
    const sendReviewSla = reviewSlaTyped || touched('review-sla');
    const pendingSla = pendingSlaInput.trim();
    const sendPendingSla = pendingSlaTyped || touched('pending-sla');
    const scoreMid = scoreMidInput.trim();
    const sendScoreMid = scoreMidTyped || touched('score-mid');
    const scoreHigh = scoreHighInput.trim();
    const sendScoreHigh = scoreHighTyped || touched('score-high');
    const scoreLog = scoreLogInput.trim();
    const sendScoreLog = scoreLogTyped || touched('score-log');
    const proofKinds = proofKindsInput.split(',').map((k) => k.trim()).join(',');
    const sendProofKinds = proofKindsTyped || touched('proof-kinds');
    const defaultGrade = defaultGradeInput.trim();
    const sendDefaultGrade = defaultGradeTyped || touched('default-grade');
    const entry = entryInput.trim();
    const sendEntry = entryTyped || touched('entry');
    const pot = potInput.trim();
    const sendPot = potTyped || touched('pot');
    const alertThreshold = alertInput.trim();
    const sendAlert = alertTyped || touched('alert-threshold');
    const parent = parentInput.trim();
    const sendParent = parentTyped || touched('parent');
    const fiscal = fiscalInput.trim();
    const sendFiscal = fiscalTyped || touched('fiscal');
    const cap = capInput.trim();
    const sendCap = capTyped || touched('cap');
    const proofThreshold = proofThresholdInput.trim();
    const sendProofThreshold = proofThresholdTyped || touched('proof-threshold');
    const noteThreshold = noteThresholdInput.trim();
    const sendNoteThreshold = noteThresholdTyped || touched('note-threshold');
    const reviewThreshold = reviewThresholdInput.trim();
    const sendReviewThreshold = reviewThresholdTyped || touched('review-threshold');
    const rounding = roundingInput.trim();
    const sendRounding = roundingTyped || touched('rounding');
    const sendGrades = session.grades.filter((g) => gradeTermsTyped[g] || touched(`terms-${g}`));
    const sendGraces = session.grades.filter((g) => gradeGraceTyped[g] || touched(`grace-${g}`));
    const sendGradeProofs = session.grades.filter((g) => gradeProofTyped[g] || touched(`proof-threshold-${g}`));
    const sendGradeLimits = session.grades.filter((g) => gradeLimitTyped[g] || touched(`clerk-limit-${g}`));
    const sendPerms = PERM_ACTIONS.filter((a) => permTyped[a] || touched(`perm-${a}`));
    const sendLimit = limitTyped
      || (!sendFloor && !sendTerms && !sendLate && !sendPolicy && !sendNumbering && !sendGrace && !sendEscalate && !sendMaxOpen && !sendReviewSla && !sendPendingSla && !sendScoreMid && !sendScoreHigh && !sendScoreLog && !sendProofKinds && !sendDefaultGrade && !sendEntry && !sendPot && !sendAlert && !sendParent && !sendFiscal && !sendCap && !sendProofThreshold && !sendNoteThreshold && !sendReviewThreshold && !sendRounding && sendGrades.length === 0
        && sendGraces.length === 0 && sendGradeProofs.length === 0 && sendGradeLimits.length === 0 && sendPerms.length === 0);
    if (sendLimit && text !== '' && !isLimit(text)) {
      settingsError = 'A clerk limit is an amount of 0.00 or more with at most two decimals, or blank.';
      return;
    }
    for (const g of sendGradeLimits) {
      const t = gradeLimitInput[g].trim();
      if (t !== '' && !isLimit(t)) {
        settingsError = `The clerk limit of grade ${g} is an amount of 0.00 or more with at most two decimals, or blank for the sheet's.`;
        return;
      }
    }
    if (sendCap && cap !== '' && !isLimit(cap)) {
      settingsError = 'A cap is an amount of 0.00 or more with at most two decimals, or blank for none.';
      return;
    }
    if (sendProofThreshold && proofThreshold !== '' && !isLimit(proofThreshold)) {
      settingsError = 'A proof threshold is an amount of 0.00 or more with at most two decimals, or blank for none.';
      return;
    }
    for (const g of sendGradeProofs) {
      const t = gradeProofInput[g].trim();
      if (t !== '' && !isLimit(t)) {
        settingsError = `The proof threshold of grade ${g} is an amount of 0.00 or more with at most two decimals, or blank for the sheet's.`;
        return;
      }
    }
    if (sendNoteThreshold && noteThreshold !== '' && !isLimit(noteThreshold)) {
      settingsError = 'A note threshold is an amount of 0.00 or more with at most two decimals, or blank for none.';
      return;
    }
    if (sendReviewThreshold && reviewThreshold !== '' && !isLimit(reviewThreshold)) {
      settingsError = 'A review threshold is an amount of 0.00 or more with at most two decimals, or blank for none.';
      return;
    }
    if (sendRounding && !isRounding(rounding)) {
      settingsError = 'A rounding mode is half-up or half-even, or blank for none.';
      return;
    }
    if (sendFloor && !isLimit(floor)) {
      settingsError = 'A floor is an amount of 0.00 or more with at most two decimals.';
      return;
    }
    if (sendTerms && !isTerms(terms)) {
      settingsError = 'Terms are a whole number of days, 0 or more.';
      return;
    }
    for (const g of sendGrades) {
      const t = gradeTermsInput[g].trim();
      if (t !== '' && !isTerms(t)) {
        settingsError = `Terms of grade ${g} are a whole number of days, 0 or more, or blank for the sheet's terms.`;
        return;
      }
    }
    for (const g of sendGraces) {
      const t = gradeGraceInput[g].trim();
      if (t !== '' && !isTerms(t)) {
        settingsError = `Grace days of grade ${g} are a whole number of days, 0 or more, or blank for none.`;
        return;
      }
    }
    for (const a of sendPerms) {
      if (!isPermRoles(permInput[a])) {
        settingsError = `Who may ${a} is a comma separated list of clerk and steward, or blank for the standing rule.`;
        return;
      }
    }
    if (sendLate && !isPct(late)) {
      settingsError = 'A late percent is 0.00 or more with at most two decimals.';
      return;
    }
    if (sendPolicy && !isPolicyDate(policy)) {
      settingsError = "A policy date is YYYY-MM-DD, or blank for the sheet's today.";
      return;
    }
    if (sendNumbering && !isPolicyDate(numbering)) {
      settingsError = 'Period numbering from is YYYY-MM-DD, or blank for off.';
      return;
    }
    if (sendGrace && grace !== '' && !isTerms(grace)) {
      settingsError = 'Grace days are a whole number of days, 0 or more, or blank for off.';
      return;
    }
    if (sendEscalate && escalate !== '' && !isTerms(escalate)) {
      settingsError = 'The escalation gap is a whole number of days, 0 or more, or blank for off.';
      return;
    }
    if (sendMaxOpen && maxOpen !== '' && !isTerms(maxOpen)) {
      settingsError = 'The maximum of open claims is a whole number, 0 or more, or blank for none.';
      return;
    }
    if (sendReviewSla && reviewSla !== '' && !isTerms(reviewSla)) {
      settingsError = 'The review SLA is a whole number of days, 0 or more, or blank for none.';
      return;
    }
    if (sendPendingSla && pendingSla !== '' && !isTerms(pendingSla)) {
      settingsError = 'The pending SLA is a whole number of days, 0 or more, or blank for none.';
      return;
    }
    if (sendScoreMid && scoreMid !== '' && !isScoreThreshold(scoreMid)) {
      settingsError = 'The mid score threshold is a whole number, or blank for none.';
      return;
    }
    if (sendScoreHigh && scoreHigh !== '' && !isScoreThreshold(scoreHigh)) {
      settingsError = 'The high score threshold is a whole number, or blank for none.';
      return;
    }
    if (sendScoreLog && scoreLog !== '' && scoreLog !== 'on') {
      settingsError = 'The score log is on, or blank for off.';
      return;
    }
    if (sendProofKinds && proofKinds !== '' && !proofKinds.split(',').every((k) => (PROOF_KINDS as readonly string[]).includes(k))) {
      settingsError = 'Proof kinds are a comma separated list of receipt and photo, or blank for none.';
      return;
    }
    if (sendDefaultGrade && defaultGrade !== '' && !session.grades.includes(defaultGrade)) {
      settingsError = "The default grade is one of the sheet's grades, or blank for A.";
      return;
    }
    if (sendEntry && !isPolicyDate(entry)) {
      settingsError = 'An entry date is YYYY-MM-DD, or blank for off.';
      return;
    }
    if (sendPot && pot !== '' && !isLimit(pot)) {
      settingsError = 'A pot is an amount of 0.00 or more with at most two decimals, or blank for none.';
      return;
    }
    if (sendAlert && alertThreshold !== '' && !isLimit(alertThreshold)) {
      settingsError = 'An alert threshold is an amount of 0.00 or more with at most two decimals, or blank for off.';
      return;
    }
    if (sendFiscal && !isMonth(fiscal)) {
      settingsError = 'A fiscal year start month is a whole number from 1 to 12.';
      return;
    }
    const sendKeys: DatedKey[] = [
      ...(sendLimit ? (['clerk-limit'] as const) : []),
      ...sendGradeLimits.map((g) => `clerk-limit-${g}` as const),
      ...(sendFloor ? (['floor'] as const) : []),
      ...(sendTerms ? (['terms'] as const) : []),
      ...sendGrades.map((g) => `terms-${g}` as const),
      ...sendGraces.map((g) => `grace-${g}` as const),
      ...(sendLate ? (['late-pct'] as const) : []),
      ...(sendCap ? (['cap'] as const) : []),
      ...(sendProofThreshold ? (['proof-threshold'] as const) : []),
      ...sendGradeProofs.map((g) => `proof-threshold-${g}` as const),
      ...(sendNoteThreshold ? (['note-threshold'] as const) : []),
      ...(sendReviewThreshold ? (['review-threshold'] as const) : []),
      ...(sendRounding ? (['rounding'] as const) : []),
    ];
    for (const key of sendKeys) {
      if (!isPolicyDate(fromInput[key])) {
        settingsError = "A from-date is YYYY-MM-DD, or blank for the sheet's today.";
        return;
      }
    }
    const from = Object.fromEntries(
      sendKeys.filter((key) => fromInput[key].trim() !== '').map((key) => [key, fromInput[key].trim()]),
    );
    savingSettings = true;
    try {
      const s = await saveSettings(sheetId, {
        ...(sendLimit ? { clerkLimit: text } : {}),
        ...(sendFloor ? { floor } : {}),
        ...(sendTerms ? { terms } : {}),
        ...(sendLate ? { latePct: late } : {}),
        ...(sendPolicy ? { policyDate: policy } : {}),
        ...(sendNumbering ? { periodNumberingFrom: numbering } : {}),
        ...(sendGrace ? { graceDays: grace } : {}),
        ...(sendEscalate ? { escalateAfter: escalate } : {}),
        ...(sendMaxOpen ? { maxOpen } : {}),
        ...(sendReviewSla ? { reviewSla } : {}),
        ...(sendPendingSla ? { pendingSla } : {}),
        ...(sendScoreMid ? { scoreMid } : {}),
        ...(sendScoreHigh ? { scoreHigh } : {}),
        ...(sendScoreLog ? { scoreLog } : {}),
        ...(sendProofKinds ? { proofKinds } : {}),
        ...(sendDefaultGrade ? { defaultGrade } : {}),
        ...(sendEntry ? { entryDate: entry } : {}),
        ...(sendPot ? { pot } : {}),
        ...(sendAlert ? { alertThreshold } : {}),
        ...(sendParent ? { parent } : {}),
        ...(sendFiscal ? { fiscalStartMonth: fiscal } : {}),
        ...(sendCap ? { cap } : {}),
        ...(sendProofThreshold ? { proofThreshold } : {}),
        ...(sendNoteThreshold ? { noteThreshold } : {}),
        ...(sendReviewThreshold ? { reviewThreshold } : {}),
        ...(sendRounding ? { rounding } : {}),
        ...(sendGrades.length > 0
          ? { gradeTerms: Object.fromEntries(sendGrades.map((g) => [g, gradeTermsInput[g].trim()])) }
          : {}),
        ...(sendGraces.length > 0
          ? { gradeGrace: Object.fromEntries(sendGraces.map((g) => [g, gradeGraceInput[g].trim()])) }
          : {}),
        ...(sendGradeProofs.length > 0
          ? { gradeProofThreshold: Object.fromEntries(sendGradeProofs.map((g) => [g, gradeProofInput[g].trim()])) }
          : {}),
        ...(sendGradeLimits.length > 0
          ? { gradeClerkLimit: Object.fromEntries(sendGradeLimits.map((g) => [g, gradeLimitInput[g].trim()])) }
          : {}),
        ...(sendPerms.length > 0
          ? { permissions: Object.fromEntries(sendPerms.map((a) => [a, permInput[a].trim()])) }
          : {}),
        ...(Object.keys(from).length > 0 ? { from } : {}),
      });
      session.dated = s.dated;
      session.policyVersions = s.policyVersions;
      session.policyDate = s.policyDate;
      numberingFrom = s.periodNumberingFrom;
      graceNow = s.graceDays;
      escalateNow = s.escalateAfter;
      maxOpenNow = s.maxOpen;
      session.reviewSla = s.reviewSla;
      session.pendingSla = s.pendingSla;
      session.scoreMid = s.scoreMid;
      session.scoreHigh = s.scoreHigh;
      scoreLogNow = s.scoreLog;
      session.proofKinds = s.proofKinds;
      defaultGradeNow = s.defaultGrade;
      entryNow = s.entryDate;
      potNow = s.pot;
      alertNow = s.alertThreshold;
      session.parent = s.parent;
      session.fiscalStartMonth = s.fiscalStartMonth;
      roles = s.roles;
      showPerms(s.permissions);
      for (const a of sendPerms) permTyped[a] = false;
      for (const key of sendKeys) fromInput[key] = '';
      for (const g of sendGrades) gradeTermsTyped[g] = false;
      for (const g of sendGraces) gradeGraceTyped[g] = false;
      for (const g of sendGradeProofs) gradeProofTyped[g] = false;
      for (const g of sendGradeLimits) gradeLimitTyped[g] = false;
      if (sendLimit) limitTyped = false;
      if (sendFloor) floorTyped = false;
      if (sendTerms) termsTyped = false;
      if (sendLate) lateTyped = false;
      if (sendPolicy) policyTyped = false;
      if (sendNumbering) numberingTyped = false;
      if (sendGrace) graceTyped = false;
      if (sendEscalate) escalateTyped = false;
      if (sendMaxOpen) maxOpenTyped = false;
      if (sendReviewSla) reviewSlaTyped = false;
      if (sendPendingSla) pendingSlaTyped = false;
      if (sendScoreMid) scoreMidTyped = false;
      if (sendScoreHigh) scoreHighTyped = false;
      if (sendScoreLog) scoreLogTyped = false;
      if (sendProofKinds) proofKindsTyped = false;
      if (sendDefaultGrade) defaultGradeTyped = false;
      if (sendEntry) entryTyped = false;
      if (sendPot) potTyped = false;
      if (sendAlert) alertTyped = false;
      if (sendParent) parentTyped = false;
      if (sendFiscal) fiscalTyped = false;
      if (sendCap) capTyped = false;
      if (sendProofThreshold) proofThresholdTyped = false;
      if (sendNoteThreshold) noteThresholdTyped = false;
      if (sendReviewThreshold) reviewThresholdTyped = false;
      if (sendRounding) roundingTyped = false;
    } catch {
      settingsError = 'Could not save the settings.';
    } finally {
      savingSettings = false;
    }
  }

  /** A from-date typed beside a setting: the setting is saved from it, with the value typed or shown. */
  function fromTyped(key: SettingKey): void {
    settingsError = '';
    if (key === 'limit') limitTyped = true;
    else if (key === 'floor') floorTyped = true;
    else if (key === 'terms') termsTyped = true;
    else if (key === 'late') lateTyped = true;
    else if (key === 'cap') capTyped = true;
    else if (key === 'proof-threshold') proofThresholdTyped = true;
    else if (key === 'note-threshold') noteThresholdTyped = true;
    else if (key === 'review-threshold') reviewThresholdTyped = true;
    else if (key === 'rounding') roundingTyped = true;
    else if (key.startsWith('clerk-limit-')) gradeLimitTyped[key.slice(12) as Grade] = true;
    else if (key.startsWith('proof-threshold-')) gradeProofTyped[key.slice(16) as Grade] = true;
    else if (key.startsWith('terms-')) gradeTermsTyped[key.slice(6) as Grade] = true;
    else if (key.startsWith('grace-')) gradeGraceTyped[key.slice(6) as Grade] = true;
  }

  async function submitRole(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (savingRole) return;
    roleError = '';
    const user = roleUser.trim();
    const role = roleName.trim();
    if (user === '' || /\s/.test(user)) {
      roleError = 'Type a user name, without spaces.';
      return;
    }
    if (!isRole(role)) {
      roleError = 'A role is clerk, steward, viewer or restricted.';
      return;
    }
    savingRole = true;
    try {
      const saved = await setRole(sheetId, { user, role });
      const i = roles.findIndex((r) => r.user === saved.user);
      if (i >= 0) roles[i] = saved;
      else roles = [...roles, saved].sort((a, b) => a.user.localeCompare(b.user));
      roleUser = '';
      roleName = '';
    } catch {
      roleError = `Could not set the role of ${user}.`;
    } finally {
      savingRole = false;
    }
  }

  async function submitDelegate(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (savingDelegate) return;
    delegateError = '';
    const user = delegateUser.trim();
    const from = delegateFrom.trim();
    const to = delegateTo.trim();
    if (user === '' || /\s/.test(user)) {
      delegateError = 'Type a user name, without spaces.';
      return;
    }
    if (!/^\d{4}-\d{2}-\d{2}$/.test(to) || (from !== '' && !/^\d{4}-\d{2}-\d{2}$/.test(from))) {
      delegateError = 'Dates are YYYY-MM-DD; the to-date is required.';
      return;
    }
    if (from !== '' && to < from) {
      delegateError = 'The to-date is before the from-date.';
      return;
    }
    savingDelegate = true;
    try {
      const saved = await delegate(sheetId, { user, from, to });
      delegations = [...delegations, saved];
      delegateUser = '';
      delegateFrom = '';
      delegateTo = '';
    } catch {
      delegateError = `Could not delegate the steward role to ${user}.`;
    } finally {
      savingDelegate = false;
    }
  }
</script>

<section data-testid="settings">
  <h3>Settings</h3>
  {#if loadError}
    <p role="alert" data-testid="settings-load-error">{loadError}</p>
  {/if}

  <form data-testid="settings-form" onsubmit={saveLimit}>
    <label>
      Clerk limit
      <input
        data-testid="setting-clerk-limit"
        inputmode="decimal"
        placeholder="no limit"
        bind:value={limitInput}
        onfocus={() => (lastFocused = 'limit')}
        oninput={() => {
          settingsError = '';
          limitTyped = true;
        }}
      />
    </label>
    <label>
      From
      <input
        data-testid="setting-clerk-limit-from"
        placeholder="the sheet's today"
        bind:value={fromInput['clerk-limit']}
        onfocus={() => (lastFocused = 'limit')}
        oninput={() => fromTyped('limit')}
      />
    </label>
    <span>In force: <strong data-testid="setting-clerk-limit-current">{fig(clerkLimit ?? '')}</strong></span>
    {#each session.grades as g (g)}
      <label>
        Clerk limit of grade {g}
        <input
          data-testid="setting-clerk-limit-{g}"
          inputmode="decimal"
          placeholder="the sheet's"
          bind:value={gradeLimitInput[g]}
          onfocus={() => (lastFocused = `clerk-limit-${g}`)}
          oninput={() => {
            settingsError = '';
            gradeLimitTyped[g] = true;
          }}
        />
      </label>
      <label>
        From
        <input
          data-testid="setting-clerk-limit-{g}-from"
          placeholder="the sheet's today"
          bind:value={fromInput[`clerk-limit-${g}`]}
          onfocus={() => (lastFocused = `clerk-limit-${g}`)}
          oninput={() => fromTyped(`clerk-limit-${g}`)}
        />
      </label>
      <span>In force: <strong data-testid="setting-clerk-limit-{g}-current">{fig(gradeClerkLimitNow(g))}</strong></span>
    {/each}
    <label>
      Floor
      <input
        data-testid="setting-floor"
        inputmode="decimal"
        bind:value={floorInput}
        onfocus={() => (lastFocused = 'floor')}
        oninput={() => {
          settingsError = '';
          floorTyped = true;
        }}
      />
    </label>
    <label>
      From
      <input
        data-testid="setting-floor-from"
        placeholder="the sheet's today"
        bind:value={fromInput['floor']}
        onfocus={() => (lastFocused = 'floor')}
        oninput={() => fromTyped('floor')}
      />
    </label>
    <span>In force: <strong data-testid="setting-floor-current">{fig(floorNow)}</strong></span>
    <label>
      Terms (days)
      <input
        data-testid="setting-terms"
        inputmode="numeric"
        bind:value={termsInput}
        onfocus={() => (lastFocused = 'terms')}
        oninput={() => {
          settingsError = '';
          termsTyped = true;
        }}
      />
    </label>
    <label>
      From
      <input
        data-testid="setting-terms-from"
        placeholder="the sheet's today"
        bind:value={fromInput['terms']}
        onfocus={() => (lastFocused = 'terms')}
        oninput={() => fromTyped('terms')}
      />
    </label>
    <span>In force: <strong data-testid="setting-terms-current">{termsNow}</strong></span>
    {#each session.grades as g (g)}
      <label>
        Terms of grade {g} (days)
        <input
          data-testid="setting-terms-{g}"
          inputmode="numeric"
          placeholder="the sheet's terms"
          bind:value={gradeTermsInput[g]}
          onfocus={() => (lastFocused = `terms-${g}`)}
          oninput={() => {
            settingsError = '';
            gradeTermsTyped[g] = true;
          }}
        />
      </label>
      <label>
        From
        <input
          data-testid="setting-terms-{g}-from"
          placeholder="the sheet's today"
          bind:value={fromInput[`terms-${g}`]}
          onfocus={() => (lastFocused = `terms-${g}`)}
          oninput={() => fromTyped(`terms-${g}`)}
        />
      </label>
      <span>In force: <strong data-testid="setting-terms-{g}-current">{gradeTermsNow(g)}</strong></span>
    {/each}
    {#each session.grades as g (g)}
      <label>
        Grace days of grade {g}
        <input
          data-testid="setting-grace-{g}"
          inputmode="numeric"
          placeholder="none"
          bind:value={gradeGraceInput[g]}
          onfocus={() => (lastFocused = `grace-${g}`)}
          oninput={() => {
            settingsError = '';
            gradeGraceTyped[g] = true;
          }}
        />
      </label>
      <label>
        From
        <input
          data-testid="setting-grace-{g}-from"
          placeholder="the sheet's today"
          bind:value={fromInput[`grace-${g}`]}
          onfocus={() => (lastFocused = `grace-${g}`)}
          oninput={() => fromTyped(`grace-${g}`)}
        />
      </label>
      <span>In force: <strong data-testid="setting-grace-{g}-current">{gradeGraceNow(g)}</strong></span>
    {/each}
    <label>
      Late percent
      <input
        data-testid="setting-late-pct"
        inputmode="decimal"
        bind:value={lateInput}
        onfocus={() => (lastFocused = 'late')}
        oninput={() => {
          settingsError = '';
          lateTyped = true;
        }}
      />
    </label>
    <label>
      From
      <input
        data-testid="setting-late-pct-from"
        placeholder="the sheet's today"
        bind:value={fromInput['late-pct']}
        onfocus={() => (lastFocused = 'late')}
        oninput={() => fromTyped('late')}
      />
    </label>
    <span>In force: <strong data-testid="setting-late-pct-current">{fig(latePctNow)}</strong></span>
    <label>
      Policy date
      <input
        data-testid="setting-policy-date"
        placeholder="the sheet's today"
        bind:value={policyInput}
        onfocus={() => (lastFocused = 'policy')}
        oninput={() => {
          settingsError = '';
          policyTyped = true;
        }}
      />
    </label>
    <span>In force: <strong data-testid="setting-policy-date-current">{session.policyDate}</strong></span>
    <label>
      Period numbering from
      <input
        data-testid="setting-period-numbering-from"
        placeholder="off"
        bind:value={numberingInput}
        onfocus={() => (lastFocused = 'numbering')}
        oninput={() => {
          settingsError = '';
          numberingTyped = true;
        }}
      />
    </label>
    <span>In force: <strong data-testid="setting-period-numbering-from-current">{numberingFrom}</strong></span>
    <label>
      Grace days
      <input
        data-testid="setting-grace-days"
        inputmode="numeric"
        placeholder="off"
        bind:value={graceInput}
        onfocus={() => (lastFocused = 'grace')}
        oninput={() => {
          settingsError = '';
          graceTyped = true;
        }}
      />
    </label>
    <span>In force: <strong data-testid="setting-grace-days-current">{graceNow}</strong></span>
    <label>
      Escalate after (days)
      <input
        data-testid="setting-escalate-after"
        inputmode="numeric"
        placeholder="off"
        bind:value={escalateInput}
        onfocus={() => (lastFocused = 'escalate')}
        oninput={() => {
          settingsError = '';
          escalateTyped = true;
        }}
      />
    </label>
    <span>In force: <strong data-testid="setting-escalate-after-current">{escalateNow}</strong></span>
    <label>
      Max open claims per person
      <input
        data-testid="setting-max-open"
        inputmode="numeric"
        placeholder="none"
        bind:value={maxOpenInput}
        onfocus={() => (lastFocused = 'max-open')}
        oninput={() => {
          settingsError = '';
          maxOpenTyped = true;
        }}
      />
    </label>
    <span>In force: <strong data-testid="setting-max-open-current">{maxOpenNow}</strong></span>
    <label>
      Review SLA (days)
      <input
        data-testid="setting-review-sla"
        inputmode="numeric"
        placeholder="none"
        bind:value={reviewSlaInput}
        onfocus={() => (lastFocused = 'review-sla')}
        oninput={() => {
          settingsError = '';
          reviewSlaTyped = true;
        }}
      />
    </label>
    <span>In force: <strong data-testid="setting-review-sla-current">{session.reviewSla}</strong></span>
    <label>
      Pending SLA (days)
      <input
        data-testid="setting-pending-sla"
        inputmode="numeric"
        placeholder="none"
        bind:value={pendingSlaInput}
        onfocus={() => (lastFocused = 'pending-sla')}
        oninput={() => {
          settingsError = '';
          pendingSlaTyped = true;
        }}
      />
    </label>
    <span>In force: <strong data-testid="setting-pending-sla-current">{session.pendingSla}</strong></span>
    <label>
      Score threshold, mid
      <input
        data-testid="setting-score-mid"
        inputmode="numeric"
        placeholder="none"
        bind:value={scoreMidInput}
        onfocus={() => (lastFocused = 'score-mid')}
        oninput={() => {
          settingsError = '';
          scoreMidTyped = true;
        }}
      />
    </label>
    <span>In force: <strong data-testid="setting-score-mid-current">{session.scoreMid}</strong></span>
    <label>
      Score threshold, high
      <input
        data-testid="setting-score-high"
        inputmode="numeric"
        placeholder="none"
        bind:value={scoreHighInput}
        onfocus={() => (lastFocused = 'score-high')}
        oninput={() => {
          settingsError = '';
          scoreHighTyped = true;
        }}
      />
    </label>
    <span>In force: <strong data-testid="setting-score-high-current">{session.scoreHigh}</strong></span>
    <label>
      Score log (on: a SCORE line per person each time today changes)
      <input
        data-testid="setting-score-log"
        placeholder="off"
        bind:value={scoreLogInput}
        onfocus={() => (lastFocused = 'score-log')}
        oninput={() => {
          settingsError = '';
          scoreLogTyped = true;
        }}
      />
    </label>
    <span>In force: <strong data-testid="setting-score-log-current">{scoreLogNow}</strong></span>
    <label>
      Proof kinds (each needed above the proof threshold)
      <input
        data-testid="setting-proof-kinds"
        placeholder="none, e.g. receipt,photo"
        bind:value={proofKindsInput}
        onfocus={() => (lastFocused = 'proof-kinds')}
        oninput={() => {
          settingsError = '';
          proofKindsTyped = true;
        }}
      />
    </label>
    <span>In force: <strong data-testid="setting-proof-kinds-current">{session.proofKinds}</strong></span>
    <label>
      Default grade (for quick-add and import)
      <input
        data-testid="setting-default-grade"
        placeholder="A"
        bind:value={defaultGradeInput}
        onfocus={() => (lastFocused = 'default-grade')}
        oninput={() => {
          settingsError = '';
          defaultGradeTyped = true;
        }}
      />
    </label>
    <span>In force: <strong data-testid="setting-default-grade-current">{defaultGradeNow}</strong></span>
    <label>
      Entry date
      <input
        data-testid="setting-entry-date"
        placeholder="off"
        bind:value={entryInput}
        onfocus={() => (lastFocused = 'entry')}
        oninput={() => {
          settingsError = '';
          entryTyped = true;
        }}
      />
    </label>
    <span>In force: <strong data-testid="setting-entry-date-current">{entryNow}</strong></span>
    <label>
      Pot
      <input
        data-testid="setting-pot"
        inputmode="decimal"
        placeholder="none"
        bind:value={potInput}
        onfocus={() => (lastFocused = 'pot')}
        oninput={() => {
          settingsError = '';
          potTyped = true;
        }}
      />
    </label>
    <span>In force: <strong data-testid="setting-pot-current">{fig(potNow)}</strong></span>
    <label>
      Alert threshold
      <input
        data-testid="setting-alert-threshold"
        inputmode="decimal"
        placeholder="off"
        bind:value={alertInput}
        onfocus={() => (lastFocused = 'alert-threshold')}
        oninput={() => {
          settingsError = '';
          alertTyped = true;
        }}
      />
    </label>
    <span>In force: <strong data-testid="setting-alert-threshold-current">{fig(alertNow)}</strong></span>
    <label>
      Parent sheet
      <input
        data-testid="setting-parent"
        placeholder="none"
        bind:value={parentInput}
        onfocus={() => (lastFocused = 'parent')}
        oninput={() => {
          settingsError = '';
          parentTyped = true;
        }}
      />
    </label>
    <span>In force: <strong data-testid="setting-parent-current">{session.parent}</strong></span>
    <label>
      Fiscal year start month
      <input
        data-testid="setting-fiscal-start-month"
        inputmode="numeric"
        placeholder="1"
        bind:value={fiscalInput}
        onfocus={() => (lastFocused = 'fiscal')}
        oninput={() => {
          settingsError = '';
          fiscalTyped = true;
        }}
      />
    </label>
    <span>In force: <strong data-testid="setting-fiscal-start-month-current">{session.fiscalStartMonth}</strong></span>
    <label>
      Cap
      <input
        data-testid="setting-cap"
        inputmode="decimal"
        placeholder="none"
        bind:value={capInput}
        onfocus={() => (lastFocused = 'cap')}
        oninput={() => {
          settingsError = '';
          capTyped = true;
        }}
      />
    </label>
    <label>
      From
      <input
        data-testid="setting-cap-from"
        placeholder="the sheet's today"
        bind:value={fromInput['cap']}
        onfocus={() => (lastFocused = 'cap')}
        oninput={() => fromTyped('cap')}
      />
    </label>
    <span>In force: <strong data-testid="setting-cap-current">{fig(capNow)}</strong></span>
    <label>
      Proof threshold
      <input
        data-testid="setting-proof-threshold"
        inputmode="decimal"
        placeholder="none"
        bind:value={proofThresholdInput}
        onfocus={() => (lastFocused = 'proof-threshold')}
        oninput={() => {
          settingsError = '';
          proofThresholdTyped = true;
        }}
      />
    </label>
    <label>
      From
      <input
        data-testid="setting-proof-threshold-from"
        placeholder="the sheet's today"
        bind:value={fromInput['proof-threshold']}
        onfocus={() => (lastFocused = 'proof-threshold')}
        oninput={() => fromTyped('proof-threshold')}
      />
    </label>
    <span>In force: <strong data-testid="setting-proof-threshold-current">{fig(proofThresholdNow)}</strong></span>
    {#each session.grades as g (g)}
      <label>
        Proof threshold of grade {g}
        <input
          data-testid="setting-proof-threshold-{g}"
          inputmode="decimal"
          placeholder="the sheet's"
          bind:value={gradeProofInput[g]}
          onfocus={() => (lastFocused = `proof-threshold-${g}`)}
          oninput={() => {
            settingsError = '';
            gradeProofTyped[g] = true;
          }}
        />
      </label>
      <label>
        From
        <input
          data-testid="setting-proof-threshold-{g}-from"
          placeholder="the sheet's today"
          bind:value={fromInput[`proof-threshold-${g}`]}
          onfocus={() => (lastFocused = `proof-threshold-${g}`)}
          oninput={() => fromTyped(`proof-threshold-${g}`)}
        />
      </label>
      <span>In force: <strong data-testid="setting-proof-threshold-{g}-current">{fig(gradeProofThresholdNow(g))}</strong></span>
    {/each}
    <label>
      Note threshold
      <input
        data-testid="setting-note-threshold"
        inputmode="decimal"
        placeholder="none"
        bind:value={noteThresholdInput}
        onfocus={() => (lastFocused = 'note-threshold')}
        oninput={() => {
          settingsError = '';
          noteThresholdTyped = true;
        }}
      />
    </label>
    <label>
      From
      <input
        data-testid="setting-note-threshold-from"
        placeholder="the sheet's today"
        bind:value={fromInput['note-threshold']}
        onfocus={() => (lastFocused = 'note-threshold')}
        oninput={() => fromTyped('note-threshold')}
      />
    </label>
    <span>In force: <strong data-testid="setting-note-threshold-current">{fig(noteThresholdNow)}</strong></span>
    <label>
      Review threshold
      <input
        data-testid="setting-review-threshold"
        inputmode="decimal"
        placeholder="none"
        bind:value={reviewThresholdInput}
        onfocus={() => (lastFocused = 'review-threshold')}
        oninput={() => {
          settingsError = '';
          reviewThresholdTyped = true;
        }}
      />
    </label>
    <label>
      From
      <input
        data-testid="setting-review-threshold-from"
        placeholder="the sheet's today"
        bind:value={fromInput['review-threshold']}
        onfocus={() => (lastFocused = 'review-threshold')}
        oninput={() => fromTyped('review-threshold')}
      />
    </label>
    <span>In force: <strong data-testid="setting-review-threshold-current">{fig(reviewThresholdNow)}</strong></span>
    <label>
      Rounding mode
      <input
        data-testid="setting-rounding"
        placeholder="none (by the policy date)"
        bind:value={roundingInput}
        onfocus={() => (lastFocused = 'rounding')}
        oninput={() => {
          settingsError = '';
          roundingTyped = true;
        }}
      />
    </label>
    <label>
      From
      <input
        data-testid="setting-rounding-from"
        placeholder="the sheet's today"
        bind:value={fromInput['rounding']}
        onfocus={() => (lastFocused = 'rounding')}
        oninput={() => fromTyped('rounding')}
      />
    </label>
    <span>In force: <strong data-testid="setting-rounding-current">{roundingNow}</strong></span>
    <h4>Permissions</h4>
    <p>Who may take each action: a comma separated list of roles; blank keeps the standing rule.</p>
    {#each PERM_ACTIONS as a (a)}
      <label>
        Who may {a}
        <input
          data-testid="setting-perm-{a}"
          placeholder={STANDING[a]}
          bind:value={permInput[a]}
          onfocus={() => (lastFocused = `perm-${a}`)}
          oninput={() => {
            settingsError = '';
            permTyped[a] = true;
          }}
        />
      </label>
      <span>In force: <strong data-testid="setting-perm-{a}-current">{permsNow[a]}</strong></span>
    {/each}
    <button type="submit" data-testid="settings-save" disabled={savingSettings}>Save settings</button>
    {#if settingsError}
      <p role="alert" data-testid="settings-error">{settingsError}</p>
    {/if}
  </form>

  <h4>Roles</h4>
  <p>Anyone not listed is a clerk.</p>
  <form data-testid="role-form" onsubmit={submitRole}>
    <label>
      User
      <input data-testid="role-form-user" bind:value={roleUser} oninput={() => (roleError = '')} />
    </label>
    <label>
      Role
      <input data-testid="role-form-role" list="role-names" bind:value={roleName} oninput={() => (roleError = '')} />
      <datalist id="role-names">
        <option value="clerk"></option>
        <option value="steward"></option>
        <option value="viewer"></option>
        <option value="restricted"></option>
      </datalist>
    </label>
    <button type="submit" data-testid="role-form-submit" disabled={savingRole}>Set role</button>
    {#if roleError}
      <p role="alert" data-testid="role-form-error">{roleError}</p>
    {/if}
  </form>

  <table data-testid="role-list">
    <thead>
      <tr><th>User</th><th>Role</th></tr>
    </thead>
    <tbody>
      {#each roles as r (r.user)}
        <tr data-testid="role-row-{r.user}">
          <td data-testid="role-user">{r.user}</td>
          <td data-testid="role-value">{r.role}</td>
        </tr>
      {/each}
    </tbody>
  </table>

  <h4>Delegations</h4>
  <p>A steward hands the steward role to a user from a from-date to a to-date, inclusive.</p>
  <form data-testid="delegate-form" onsubmit={submitDelegate}>
    <label>
      User
      <input data-testid="delegate-user" bind:value={delegateUser} oninput={() => (delegateError = '')} />
    </label>
    <label>
      From
      <input data-testid="delegate-from" placeholder="YYYY-MM-DD" bind:value={delegateFrom} oninput={() => (delegateError = '')} />
    </label>
    <label>
      To
      <input data-testid="delegate-to" placeholder="YYYY-MM-DD" bind:value={delegateTo} oninput={() => (delegateError = '')} />
    </label>
    <button type="submit" data-testid="delegate-submit" disabled={savingDelegate}>Delegate</button>
    {#if delegateError}
      <p role="alert" data-testid="delegate-error">{delegateError}</p>
    {/if}
  </form>

  <ul data-testid="delegate-list">
    {#each delegations as d, i (i)}
      <li data-testid="delegate-line">{d.by} → {d.user}, {d.from} to {d.to}</li>
    {/each}
  </ul>
</section>
