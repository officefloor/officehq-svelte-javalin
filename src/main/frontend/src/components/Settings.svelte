<script lang="ts">
  import { figure } from '../state/locale.svelte';
  import { settings, policyVersion, saveSetting, setRole, delegate, settingNow, FROM, LIMIT, FLOOR, TERMS, LATE_PCT, POLICY_DATE, PERIOD_NUMBERING_FROM, ENTRY_DATE, GRACE_DAYS, ESCALATE_AFTER, REVIEW_SLA, PENDING_SLA, SCORE_THRESHOLD, MAX_OPEN, FISCAL_START_MONTH, POT, PROOF_KINDS_LIST, ALERT_THRESHOLD, CAP, PROOF_THRESHOLD, NOTE_THRESHOLD, REVIEW_THRESHOLD, ROUNDING, GRADE_TERMS, GRADE_GRACE, GRADE_PROOF_THRESHOLD, ROLES, PERM_ACTIONS, validRoles } from '../state/settings.svelte';
  import { GRADES, type Grade } from '../state/people.svelte';
  import { reloadInherited } from '../state/rates.svelte';
  import { HttpError } from '../api/http';
  import PolicyViewer from './PolicyViewer.svelte';

  let clerkLimit = $state('');
  let floor = $state('');
  let terms = $state('');
  let latePct = $state('');
  let policyDate = $state('');
  let periodNumberingFrom = $state('');
  let entryDate = $state('');
  let graceDays = $state('');
  let escalateAfter = $state('');
  let reviewSla = $state('');
  let pendingSla = $state('');
  let scoreMid = $state('');
  let maxOpen = $state('');
  let scoreLog = $state('');
  let scoreHigh = $state('');
  let fiscalStart = $state('');
  let pot = $state('');
  let proofKinds = $state('');
  let defaultGrade = $state('');
  let alertThreshold = $state('');
  let parent = $state('');
  let cap = $state('');
  let proofThreshold = $state('');
  let noteThreshold = $state('');
  let reviewThreshold = $state('');
  let rounding = $state('');
  // Each grade's own terms (blank: the sheet's terms).
  let gradeTerms = $state<Record<Grade, string>>({ A: '', B: '', C: '' });
  const gradeTermsChanged: Record<Grade, boolean> = { A: false, B: false, C: false };
  // Each grade's grace days (blank: none).
  let gradeGrace = $state<Record<Grade, string>>({ A: '', B: '', C: '' });
  const gradeGraceChanged: Record<Grade, boolean> = { A: false, B: false, C: false };
  // Each grade's own proof threshold (blank: the sheet's).
  let gradeProof = $state<Record<Grade, string>>({ A: '', B: '', C: '' });
  const gradeProofChanged: Record<Grade, boolean> = { A: false, B: false, C: false };
  // Each grade's own clerk limit (blank: the sheet's).
  let gradeLimit = $state<Record<Grade, string>>({ A: '', B: '', C: '' });
  const gradeLimitChanged: Record<Grade, boolean> = { A: false, B: false, C: false };
  // The fields typed in since the last save: only those are saved.
  let changed = { clerkLimit: false, floor: false, terms: false, latePct: false, policyDate: false, periodNumberingFrom: false, entryDate: false, graceDays: false, escalateAfter: false, reviewSla: false, pendingSla: false, maxOpen: false, scoreMid: false, scoreHigh: false, scoreLog: false, fiscalStart: false, pot: false, proofKinds: false, defaultGrade: false, alertThreshold: false, parent: false, cap: false, proofThreshold: false, noteThreshold: false, reviewThreshold: false, rounding: false };
  // The from-date typed for each dated key (blank: the sheet's today).
  let froms = $state<Record<string, string>>({});
  // Each action's permission entry (blank: the standing rule), and whether it was typed in.
  let perms = $state<Record<string, string>>({});
  const permsChanged: Record<string, boolean> = {};
  let settingsError = $state('');
  let user = $state('');
  let role = $state('');
  let roleError = $state('');
  // A submit waiting for its answer, per form: another submit meanwhile is ignored.
  let settingsBusy = false;
  let roleBusy = false;
  let delegateUser = $state('');
  let delegateFrom = $state('');
  let delegateTo = $state('');
  let delegateError = $state('');
  let delegateBusy = false;

  const sortedRoles = $derived([...settings.roles].sort((a, b) => a.user.localeCompare(b.user)));

  async function submitSettings(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (settingsBusy) return;
    settingsError = '';
    const limit = clerkLimit.trim();
    const f = floor.trim();
    const t = terms.trim();
    const lp = latePct.trim();
    const pd = policyDate.trim();
    const pn = periodNumberingFrom.trim();
    const ed = entryDate.trim();
    const gd = graceDays.trim();
    const ea = escalateAfter.trim();
    const rs = reviewSla.trim();
    const ps = pendingSla.trim();
    const sm = scoreMid.trim();
    const mo = maxOpen.trim();
    const sh = scoreHigh.trim();
    const sl = scoreLog.trim();
    const fs = fiscalStart.trim();
    const pt0 = pot.trim();
    const pk = proofKinds.trim();
    const dg = defaultGrade.trim();
    const at = alertThreshold.trim();
    const par = parent.trim();
    const cp = cap.trim();
    const pt = proofThreshold.trim();
    const nt = noteThreshold.trim();
    const rt = reviewThreshold.trim();
    const rm = rounding.trim();
    if (changed.clerkLimit && !LIMIT.test(limit)) {
      settingsError = 'Type a clerk limit of 0.00 or more, with up to two decimals, or leave it blank for no limit.';
      return;
    }
    for (const g of GRADES) {
      if (gradeLimitChanged[g] && !LIMIT.test(gradeLimit[g].trim())) {
        settingsError = `Type a grade ${g} clerk limit of 0.00 or more, with up to two decimals, or leave it blank for the sheet's.`;
        return;
      }
    }
    if (changed.floor && !FLOOR.test(f)) {
      settingsError = 'Type a floor of 0.00 or more, with up to two decimals.';
      return;
    }
    if (changed.terms && !TERMS.test(t)) {
      settingsError = 'Type terms of 0 or more whole days.';
      return;
    }
    if (changed.latePct && !LATE_PCT.test(lp)) {
      settingsError = 'Type a late percent of 0.00 or more, with up to two decimals.';
      return;
    }
    if (changed.policyDate && !POLICY_DATE.test(pd)) {
      settingsError = 'Type a policy date as yyyy-mm-dd, or leave it blank for the sheet\'s today.';
      return;
    }
    if (changed.periodNumberingFrom && !PERIOD_NUMBERING_FROM.test(pn)) {
      settingsError = 'Type a period numbering date as yyyy-mm-dd, or leave it blank to number claims across the sheet.';
      return;
    }
    if (changed.entryDate && !ENTRY_DATE.test(ed)) {
      settingsError = 'Type an entry date as yyyy-mm-dd, or leave it blank to date new claims the sheet\'s today.';
      return;
    }
    if (changed.graceDays && !GRACE_DAYS.test(gd)) {
      settingsError = 'Type grace days as 0 or more whole days, or leave it blank to close periods only by hand.';
      return;
    }
    if (changed.escalateAfter && !ESCALATE_AFTER.test(ea)) {
      settingsError = 'Type an escalation gap as 0 or more whole days, or leave it blank for off.';
      return;
    }
    if (changed.reviewSla && !REVIEW_SLA.test(rs)) {
      settingsError = 'Type a review SLA as 0 or more whole days, or leave it blank for none.';
      return;
    }
    if (changed.pendingSla && !PENDING_SLA.test(ps)) {
      settingsError = 'Type a pending SLA as 0 or more whole days, or leave it blank for none.';
      return;
    }
    if (changed.maxOpen && !MAX_OPEN.test(mo)) {
      settingsError = 'Type the maximum of open claims as 0 or more, or leave it blank for none.';
      return;
    }
    if (changed.scoreMid && !SCORE_THRESHOLD.test(sm)) {
      settingsError = 'Type the mid score threshold as a whole number, or leave it blank for none.';
      return;
    }
    if (changed.scoreHigh && !SCORE_THRESHOLD.test(sh)) {
      settingsError = 'Type the high score threshold as a whole number, or leave it blank for none.';
      return;
    }
    if (changed.scoreLog && sl !== '' && sl !== 'on') {
      settingsError = 'Type on for the score log, or leave it blank for off.';
      return;
    }
    if (changed.fiscalStart && !FISCAL_START_MONTH.test(fs)) {
      settingsError = 'Type the fiscal year start month as a month number, 1 to 12.';
      return;
    }
    if (changed.pot && !POT.test(pt0)) {
      settingsError = 'Type a pot of 0.00 or more, with up to two decimals, or leave it blank for none.';
      return;
    }
    if (changed.proofKinds && !PROOF_KINDS_LIST.test(pk)) {
      settingsError = 'Type the proof kinds as a comma separated list of receipt and photo, or leave it blank for none.';
      return;
    }
    if (changed.defaultGrade && dg !== '' && !(GRADES as readonly string[]).includes(dg)) {
      settingsError = `Type a default grade of ${GRADES.join(', ')}, or leave it blank for A.`;
      return;
    }
    if (changed.alertThreshold && !ALERT_THRESHOLD.test(at)) {
      settingsError = 'Type an alert threshold of 0.00 or more, with up to two decimals, or leave it blank for off.';
      return;
    }
    if (changed.cap && !CAP.test(cp)) {
      settingsError = 'Type a cap of 0.00 or more, with up to two decimals, or leave it blank for no cap.';
      return;
    }
    if (changed.proofThreshold && !PROOF_THRESHOLD.test(pt)) {
      settingsError = 'Type a proof threshold of 0.00 or more, with up to two decimals, or leave it blank for none.';
      return;
    }
    if (changed.noteThreshold && !NOTE_THRESHOLD.test(nt)) {
      settingsError = 'Type a note threshold of 0.00 or more, with up to two decimals, or leave it blank for none.';
      return;
    }
    if (changed.reviewThreshold && !REVIEW_THRESHOLD.test(rt)) {
      settingsError = 'Type a review threshold of 0.00 or more, with up to two decimals, or leave it blank for none.';
      return;
    }
    if (changed.rounding && !ROUNDING.test(rm)) {
      settingsError = 'Type a rounding mode of half-up or half-even, or leave it blank for none.';
      return;
    }
    for (const g of GRADES) {
      if (gradeTermsChanged[g] && !GRADE_TERMS.test(gradeTerms[g].trim())) {
        settingsError = `Type grade ${g}'s terms as 0 or more whole days, or leave it blank for the sheet's terms.`;
        return;
      }
      if (gradeGraceChanged[g] && !GRADE_GRACE.test(gradeGrace[g].trim())) {
        settingsError = `Type grade ${g}'s grace as 0 or more whole days, or leave it blank for none.`;
        return;
      }
      if (gradeProofChanged[g] && !GRADE_PROOF_THRESHOLD.test(gradeProof[g].trim())) {
        settingsError = `Type grade ${g}'s proof threshold of 0.00 or more, with up to two decimals, or leave it blank for the sheet's.`;
        return;
      }
    }
    for (const a of PERM_ACTIONS) {
      if (permsChanged[a] && !validRoles(perms[a] ?? '')) {
        settingsError = `Type the roles that may ${a} as clerk and steward, comma separated, or leave it blank for the standing rule.`;
        return;
      }
    }
    const pending: Record<string, boolean> = {
      'clerk-limit': changed.clerkLimit,
      floor: changed.floor,
      terms: changed.terms,
      'late-pct': changed.latePct,
      cap: changed.cap,
      'proof-threshold': changed.proofThreshold,
      'note-threshold': changed.noteThreshold,
      'review-threshold': changed.reviewThreshold,
      rounding: changed.rounding,
    };
    for (const g of GRADES) {
      pending[`terms-${g}`] = gradeTermsChanged[g];
      pending[`grace-${g}`] = gradeGraceChanged[g];
      pending[`proof-threshold-${g}`] = gradeProofChanged[g];
      pending[`clerk-limit-${g}`] = gradeLimitChanged[g];
    }
    for (const [key, on] of Object.entries(pending)) {
      if (on && !FROM.test((froms[key] ?? '').trim())) {
        settingsError = 'Type a from-date as yyyy-mm-dd, or leave it blank for the sheet\'s today.';
        return;
      }
    }
    const from = (key: string) => (froms[key] ?? '').trim();
    settingsBusy = true;
    try {
      if (changed.clerkLimit) {
        await saveSetting('clerk-limit', limit, from('clerk-limit'));
        froms['clerk-limit'] = '';
        changed.clerkLimit = false;
      }
      for (const g of GRADES) {
        if (gradeLimitChanged[g]) {
          await saveSetting(`clerk-limit-${g}`, gradeLimit[g].trim(), from(`clerk-limit-${g}`));
          froms[`clerk-limit-${g}`] = '';
          gradeLimitChanged[g] = false;
        }
      }
      if (changed.floor) {
        await saveSetting('floor', f, from('floor'));
        froms['floor'] = '';
        changed.floor = false;
      }
      if (changed.terms) {
        await saveSetting('terms', t, from('terms'));
        froms['terms'] = '';
        changed.terms = false;
      }
      for (const g of GRADES) {
        if (gradeTermsChanged[g]) {
          await saveSetting(`terms-${g}`, gradeTerms[g].trim(), from(`terms-${g}`));
          froms[`terms-${g}`] = '';
          gradeTermsChanged[g] = false;
        }
      }
      for (const g of GRADES) {
        if (gradeGraceChanged[g]) {
          await saveSetting(`grace-${g}`, gradeGrace[g].trim(), from(`grace-${g}`));
          froms[`grace-${g}`] = '';
          gradeGraceChanged[g] = false;
        }
      }
      if (changed.latePct) {
        await saveSetting('late-pct', lp, from('late-pct'));
        froms['late-pct'] = '';
        changed.latePct = false;
      }
      if (changed.policyDate) {
        await saveSetting('policy-date', pd);
        changed.policyDate = false;
      }
      if (changed.periodNumberingFrom) {
        await saveSetting('period-numbering-from', pn);
        changed.periodNumberingFrom = false;
      }
      if (changed.entryDate) {
        await saveSetting('entry-date', ed);
        changed.entryDate = false;
      }
      if (changed.graceDays) {
        await saveSetting('grace-days', gd);
        changed.graceDays = false;
      }
      if (changed.escalateAfter) {
        await saveSetting('escalate-after', ea);
        changed.escalateAfter = false;
      }
      if (changed.reviewSla) {
        await saveSetting('review-sla', rs);
        changed.reviewSla = false;
      }
      if (changed.pendingSla) {
        await saveSetting('pending-sla', ps);
        changed.pendingSla = false;
      }
      if (changed.maxOpen) {
        await saveSetting('max-open', mo);
        changed.maxOpen = false;
      }
      if (changed.scoreMid) {
        await saveSetting('score-mid', sm);
        changed.scoreMid = false;
      }
      if (changed.scoreHigh) {
        await saveSetting('score-high', sh);
        changed.scoreHigh = false;
      }
      if (changed.scoreLog) {
        await saveSetting('score-log', sl);
        changed.scoreLog = false;
      }
      if (changed.fiscalStart) {
        await saveSetting('fiscal-start-month', fs);
        changed.fiscalStart = false;
      }
      if (changed.pot) {
        await saveSetting('pot', pt0);
        changed.pot = false;
      }
      if (changed.proofKinds) {
        await saveSetting('proof-kinds', pk);
        changed.proofKinds = false;
      }
      if (changed.defaultGrade) {
        await saveSetting('default-grade', dg);
        changed.defaultGrade = false;
      }
      if (changed.alertThreshold) {
        await saveSetting('alert-threshold', at);
        changed.alertThreshold = false;
      }
      if (changed.parent) {
        await saveSetting('parent', par);
        changed.parent = false;
        await reloadInherited();
      }
      if (changed.cap) {
        await saveSetting('cap', cp, from('cap'));
        froms['cap'] = '';
        changed.cap = false;
      }
      if (changed.proofThreshold) {
        await saveSetting('proof-threshold', pt, from('proof-threshold'));
        froms['proof-threshold'] = '';
        changed.proofThreshold = false;
      }
      for (const g of GRADES) {
        if (gradeProofChanged[g]) {
          await saveSetting(`proof-threshold-${g}`, gradeProof[g].trim(), from(`proof-threshold-${g}`));
          froms[`proof-threshold-${g}`] = '';
          gradeProofChanged[g] = false;
        }
      }
      if (changed.noteThreshold) {
        await saveSetting('note-threshold', nt, from('note-threshold'));
        froms['note-threshold'] = '';
        changed.noteThreshold = false;
      }
      if (changed.reviewThreshold) {
        await saveSetting('review-threshold', rt, from('review-threshold'));
        froms['review-threshold'] = '';
        changed.reviewThreshold = false;
      }
      if (changed.rounding) {
        await saveSetting('rounding', rm, from('rounding'));
        froms['rounding'] = '';
        changed.rounding = false;
      }
      for (const a of PERM_ACTIONS) {
        if (permsChanged[a]) {
          await saveSetting(`perm-${a}`, (perms[a] ?? '').trim());
          permsChanged[a] = false;
        }
      }
    } catch (e) {
      const title = e instanceof HttpError ? (e.body as { title?: string } | null)?.title : undefined;
      settingsError = title ? `Could not save the settings: ${title}.` : 'Could not save the settings.';
    } finally {
      settingsBusy = false;
    }
  }

  async function submitRole(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (roleBusy) return;
    roleError = '';
    const u = user.trim();
    const r = role.trim();
    if (!u) {
      roleError = 'Type a user name.';
      return;
    }
    if (!(ROLES as string[]).includes(r)) {
      roleError = `The role must be ${ROLES.slice(0, -1).join(', ')} or ${ROLES[ROLES.length - 1]}.`;
      return;
    }
    roleBusy = true;
    try {
      await setRole(u, r);
      user = '';
      role = '';
    } catch {
      roleError = 'Could not set the role.';
    } finally {
      roleBusy = false;
    }
  }

  async function submitDelegate(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (delegateBusy) return;
    delegateError = '';
    const u = delegateUser.trim();
    const f = delegateFrom.trim();
    const t = delegateTo.trim();
    if (!u) {
      delegateError = 'Type a user name.';
      return;
    }
    if (!FROM.test(f) || !FROM.test(t)) {
      delegateError = 'Type the dates as yyyy-mm-dd, or leave them blank.';
      return;
    }
    if (f && t && t < f) {
      delegateError = 'The to-date cannot be before the from-date.';
      return;
    }
    delegateBusy = true;
    try {
      await delegate(u, f, t);
      delegateUser = '';
      delegateFrom = '';
      delegateTo = '';
    } catch {
      delegateError = 'Could not delegate: only a steward can delegate the steward role, for a to-date on or after the from-date.';
    } finally {
      delegateBusy = false;
    }
  }
</script>

<section data-testid="settings">
  <h2>Settings</h2>
  <p>Policy version <strong data-testid="policy-version">{policyVersion()}</strong></p>
  <PolicyViewer />

  <form data-testid="settings-form" onsubmit={submitSettings}>
    <label>
      Clerk limit
      <input
        data-testid="setting-clerk-limit"
        inputmode="decimal"
        placeholder="no limit"
        bind:value={clerkLimit}
        oninput={() => {
          settingsError = '';
          changed.clerkLimit = true;
        }}
        onkeydown={(e) => {
          // Clearing the field, even one already blank, sets no limit: no input event fires then.
          if (e.key === 'Delete' || e.key === 'Backspace') {
            settingsError = '';
            changed.clerkLimit = true;
          }
        }}
      />
    </label>
    <label>
      From
      <input
        type="date"
        data-testid="setting-clerk-limit-from"
        bind:value={froms['clerk-limit']}
        oninput={() => {
          settingsError = '';
          changed.clerkLimit = true;
        }}
      />
    </label>
    <span>In force: <strong data-testid="setting-clerk-limit-current">{figure(settingNow('clerk-limit'))}</strong></span>
    {#each GRADES as g (g)}
      <label>
        Grade {g} clerk limit
        <input
          data-testid="setting-clerk-limit-{g}"
          inputmode="decimal"
          placeholder="the sheet's"
          bind:value={gradeLimit[g]}
          oninput={() => {
            settingsError = '';
            gradeLimitChanged[g] = true;
          }}
          onkeydown={(e) => {
            // Clearing the field, even one already blank, falls back to the sheet's: no input event fires then.
            if (e.key === 'Delete' || e.key === 'Backspace') {
              settingsError = '';
              gradeLimitChanged[g] = true;
            }
          }}
        />
      </label>
      <label>
        From
        <input
          type="date"
          data-testid="setting-clerk-limit-{g}-from"
          bind:value={froms[`clerk-limit-${g}`]}
          oninput={() => {
            settingsError = '';
            gradeLimitChanged[g] = true;
          }}
        />
      </label>
      <span>In force: <strong data-testid="setting-clerk-limit-{g}-current">{settingNow(`clerk-limit-${g}`)}</strong></span>
    {/each}
    <label>
      Floor
      <input
        data-testid="setting-floor"
        inputmode="decimal"
        bind:value={floor}
        oninput={() => {
          settingsError = '';
          changed.floor = true;
        }}
      />
    </label>
    <label>
      From
      <input
        type="date"
        data-testid="setting-floor-from"
        bind:value={froms['floor']}
        oninput={() => {
          settingsError = '';
          changed.floor = true;
        }}
      />
    </label>
    <span>In force: <strong data-testid="setting-floor-current">{figure(settingNow('floor'))}</strong></span>
    <label>
      Terms (days)
      <input
        data-testid="setting-terms"
        inputmode="numeric"
        bind:value={terms}
        oninput={() => {
          settingsError = '';
          changed.terms = true;
        }}
      />
    </label>
    <label>
      From
      <input
        type="date"
        data-testid="setting-terms-from"
        bind:value={froms['terms']}
        oninput={() => {
          settingsError = '';
          changed.terms = true;
        }}
      />
    </label>
    <span>In force: <strong data-testid="setting-terms-current">{figure(settingNow('terms'))}</strong></span>
    {#each GRADES as g (g)}
      <label>
        Grade {g} terms (days)
        <input
          data-testid="setting-terms-{g}"
          inputmode="numeric"
          placeholder="sheet's terms"
          bind:value={gradeTerms[g]}
          oninput={() => {
            settingsError = '';
            gradeTermsChanged[g] = true;
          }}
          onkeydown={(e) => {
            // Clearing the field, even one already blank, sets the sheet's terms: no input event fires then.
            if (e.key === 'Delete' || e.key === 'Backspace') {
              settingsError = '';
              gradeTermsChanged[g] = true;
            }
          }}
        />
      </label>
      <label>
        From
        <input
          type="date"
          data-testid="setting-terms-{g}-from"
          bind:value={froms[`terms-${g}`]}
          oninput={() => {
            settingsError = '';
            gradeTermsChanged[g] = true;
          }}
        />
      </label>
      <span>In force: <strong data-testid="setting-terms-{g}-current">{settingNow(`terms-${g}`)}</strong></span>
    {/each}
    {#each GRADES as g (g)}
      <label>
        Grade {g} grace (days)
        <input
          data-testid="setting-grace-{g}"
          inputmode="numeric"
          placeholder="none"
          bind:value={gradeGrace[g]}
          oninput={() => {
            settingsError = '';
            gradeGraceChanged[g] = true;
          }}
          onkeydown={(e) => {
            // Clearing the field, even one already blank, sets no grace: no input event fires then.
            if (e.key === 'Delete' || e.key === 'Backspace') {
              settingsError = '';
              gradeGraceChanged[g] = true;
            }
          }}
        />
      </label>
      <label>
        From
        <input
          type="date"
          data-testid="setting-grace-{g}-from"
          bind:value={froms[`grace-${g}`]}
          oninput={() => {
            settingsError = '';
            gradeGraceChanged[g] = true;
          }}
        />
      </label>
      <span>In force: <strong data-testid="setting-grace-{g}-current">{settingNow(`grace-${g}`)}</strong></span>
    {/each}
    <label>
      Late percent
      <input
        data-testid="setting-late-pct"
        inputmode="decimal"
        bind:value={latePct}
        oninput={() => {
          settingsError = '';
          changed.latePct = true;
        }}
      />
    </label>
    <label>
      From
      <input
        type="date"
        data-testid="setting-late-pct-from"
        bind:value={froms['late-pct']}
        oninput={() => {
          settingsError = '';
          changed.latePct = true;
        }}
      />
    </label>
    <span>In force: <strong data-testid="setting-late-pct-current">{figure(settingNow('late-pct'))}</strong></span>
    <label>
      Policy date
      <input
        data-testid="setting-policy-date"
        placeholder="today"
        bind:value={policyDate}
        oninput={() => {
          settingsError = '';
          changed.policyDate = true;
        }}
        onkeydown={(e) => {
          // Clearing the field, even one already blank, sets the sheet's today: no input event fires then.
          if (e.key === 'Delete' || e.key === 'Backspace') {
            settingsError = '';
            changed.policyDate = true;
          }
        }}
      />
    </label>
    <span>In force: <strong data-testid="setting-policy-date-current">{figure(settings.values['policy-date'] ?? '')}</strong></span>
    <label>
      Period numbering from
      <input
        data-testid="setting-period-numbering-from"
        placeholder="off"
        bind:value={periodNumberingFrom}
        oninput={() => {
          settingsError = '';
          changed.periodNumberingFrom = true;
        }}
        onkeydown={(e) => {
          // Clearing the field, even one already blank, turns it off: no input event fires then.
          if (e.key === 'Delete' || e.key === 'Backspace') {
            settingsError = '';
            changed.periodNumberingFrom = true;
          }
        }}
      />
    </label>
    <span>In force: <strong data-testid="setting-period-numbering-from-current">{figure(settings.values['period-numbering-from'] ?? '')}</strong></span>
    <label>
      Entry date
      <input
        data-testid="setting-entry-date"
        placeholder="off"
        bind:value={entryDate}
        oninput={() => {
          settingsError = '';
          changed.entryDate = true;
        }}
        onkeydown={(e) => {
          // Clearing the field, even one already blank, turns it off: no input event fires then.
          if (e.key === 'Delete' || e.key === 'Backspace') {
            settingsError = '';
            changed.entryDate = true;
          }
        }}
      />
    </label>
    <span>In force: <strong data-testid="setting-entry-date-current">{figure(settings.values['entry-date'] ?? '')}</strong></span>
    <label>
      Grace days
      <input
        data-testid="setting-grace-days"
        inputmode="numeric"
        placeholder="off"
        bind:value={graceDays}
        oninput={() => {
          settingsError = '';
          changed.graceDays = true;
        }}
        onkeydown={(e) => {
          // Clearing the field, even one already blank, turns it off: no input event fires then.
          if (e.key === 'Delete' || e.key === 'Backspace') {
            settingsError = '';
            changed.graceDays = true;
          }
        }}
      />
    </label>
    <span>In force: <strong data-testid="setting-grace-days-current">{figure(settings.values['grace-days'] ?? '')}</strong></span>
    <label>
      Escalate after (days)
      <input
        data-testid="setting-escalate-after"
        inputmode="numeric"
        placeholder="off"
        bind:value={escalateAfter}
        oninput={() => {
          settingsError = '';
          changed.escalateAfter = true;
        }}
        onkeydown={(e) => {
          // Clearing the field, even one already blank, turns it off: no input event fires then.
          if (e.key === 'Delete' || e.key === 'Backspace') {
            settingsError = '';
            changed.escalateAfter = true;
          }
        }}
      />
    </label>
    <span>In force: <strong data-testid="setting-escalate-after-current">{figure(settings.values['escalate-after'] ?? '')}</strong></span>
    <label>
      Review SLA (days)
      <input
        data-testid="setting-review-sla"
        inputmode="numeric"
        placeholder="none"
        bind:value={reviewSla}
        oninput={() => {
          settingsError = '';
          changed.reviewSla = true;
        }}
        onkeydown={(e) => {
          // Clearing the field, even one already blank, sets none: no input event fires then.
          if (e.key === 'Delete' || e.key === 'Backspace') {
            settingsError = '';
            changed.reviewSla = true;
          }
        }}
      />
    </label>
    <span>In force: <strong data-testid="setting-review-sla-current">{figure(settings.values['review-sla'] ?? '')}</strong></span>
    <label>
      Pending SLA (days)
      <input
        data-testid="setting-pending-sla"
        inputmode="numeric"
        placeholder="none"
        bind:value={pendingSla}
        oninput={() => {
          settingsError = '';
          changed.pendingSla = true;
        }}
        onkeydown={(e) => {
          // Clearing the field, even one already blank, sets none: no input event fires then.
          if (e.key === 'Delete' || e.key === 'Backspace') {
            settingsError = '';
            changed.pendingSla = true;
          }
        }}
      />
    </label>
    <span>In force: <strong data-testid="setting-pending-sla-current">{figure(settings.values['pending-sla'] ?? '')}</strong></span>
    <label>
      Most open claims per person
      <input
        data-testid="setting-max-open"
        inputmode="numeric"
        placeholder="none"
        bind:value={maxOpen}
        oninput={() => {
          settingsError = '';
          changed.maxOpen = true;
        }}
        onkeydown={(e) => {
          // Clearing the field, even one already blank, sets none: no input event fires then.
          if (e.key === 'Delete' || e.key === 'Backspace') {
            settingsError = '';
            changed.maxOpen = true;
          }
        }}
      />
    </label>
    <span>In force: <strong data-testid="setting-max-open-current">{settings.values['max-open'] ?? ''}</strong></span>
    <label>
      Score threshold, mid
      <input
        data-testid="setting-score-mid"
        inputmode="numeric"
        placeholder="none"
        bind:value={scoreMid}
        oninput={() => {
          settingsError = '';
          changed.scoreMid = true;
        }}
        onkeydown={(e) => {
          // Clearing the field, even one already blank, sets none: no input event fires then.
          if (e.key === 'Delete' || e.key === 'Backspace') {
            settingsError = '';
            changed.scoreMid = true;
          }
        }}
      />
    </label>
    <span>In force: <strong data-testid="setting-score-mid-current">{settings.values['score-mid'] ?? ''}</strong></span>
    <label>
      Score threshold, high
      <input
        data-testid="setting-score-high"
        inputmode="numeric"
        placeholder="none"
        bind:value={scoreHigh}
        oninput={() => {
          settingsError = '';
          changed.scoreHigh = true;
        }}
        onkeydown={(e) => {
          // Clearing the field, even one already blank, sets none: no input event fires then.
          if (e.key === 'Delete' || e.key === 'Backspace') {
            settingsError = '';
            changed.scoreHigh = true;
          }
        }}
      />
    </label>
    <span>In force: <strong data-testid="setting-score-high-current">{settings.values['score-high'] ?? ''}</strong></span>
    <label>
      Score log
      <input
        data-testid="setting-score-log"
        placeholder="off"
        bind:value={scoreLog}
        oninput={() => {
          settingsError = '';
          changed.scoreLog = true;
        }}
        onkeydown={(e) => {
          // Clearing the field, even one already blank, turns it off: no input event fires then.
          if (e.key === 'Delete' || e.key === 'Backspace') {
            settingsError = '';
            changed.scoreLog = true;
          }
        }}
      />
    </label>
    <span>In force: <strong data-testid="setting-score-log-current">{settings.values['score-log'] ?? ''}</strong></span>
    <label>
      Fiscal year start month
      <input
        data-testid="setting-fiscal-start-month"
        inputmode="numeric"
        placeholder="1"
        bind:value={fiscalStart}
        oninput={() => {
          settingsError = '';
          changed.fiscalStart = true;
        }}
      />
    </label>
    <span>In force: <strong data-testid="setting-fiscal-start-month-current">{figure(settings.values['fiscal-start-month'] ?? '1')}</strong></span>
    <label>
      Pot
      <input
        data-testid="setting-pot"
        inputmode="decimal"
        placeholder="none"
        bind:value={pot}
        oninput={() => {
          settingsError = '';
          changed.pot = true;
        }}
        onkeydown={(e) => {
          // Clearing the field, even one already blank, sets none: no input event fires then.
          if (e.key === 'Delete' || e.key === 'Backspace') {
            settingsError = '';
            changed.pot = true;
          }
        }}
      />
    </label>
    <span>In force: <strong data-testid="setting-pot-current">{figure(settings.values['pot'] ?? '')}</strong></span>
    <label>
      Proof kinds
      <input
        data-testid="setting-proof-kinds"
        placeholder="none (e.g. receipt,photo)"
        bind:value={proofKinds}
        oninput={() => {
          settingsError = '';
          changed.proofKinds = true;
        }}
        onkeydown={(e) => {
          // Clearing the field, even one already blank, sets none: no input event fires then.
          if (e.key === 'Delete' || e.key === 'Backspace') {
            settingsError = '';
            changed.proofKinds = true;
          }
        }}
      />
    </label>
    <span>In force: <strong data-testid="setting-proof-kinds-current">{settings.values['proof-kinds'] ?? ''}</strong></span>
    <label>
      Default grade
      <input
        data-testid="setting-default-grade"
        placeholder="A"
        bind:value={defaultGrade}
        oninput={() => {
          settingsError = '';
          changed.defaultGrade = true;
        }}
        onkeydown={(e) => {
          // Clearing the field, even one already blank, sets A: no input event fires then.
          if (e.key === 'Delete' || e.key === 'Backspace') {
            settingsError = '';
            changed.defaultGrade = true;
          }
        }}
      />
    </label>
    <span>In force: <strong data-testid="setting-default-grade-current">{settings.values['default-grade'] ?? ''}</strong></span>
    <label>
      Alert threshold
      <input
        data-testid="setting-alert-threshold"
        inputmode="decimal"
        placeholder="off"
        bind:value={alertThreshold}
        oninput={() => {
          settingsError = '';
          changed.alertThreshold = true;
        }}
        onkeydown={(e) => {
          // Clearing the field, even one already blank, turns it off: no input event fires then.
          if (e.key === 'Delete' || e.key === 'Backspace') {
            settingsError = '';
            changed.alertThreshold = true;
          }
        }}
      />
    </label>
    <span>In force: <strong data-testid="setting-alert-threshold-current">{figure(settings.values['alert-threshold'] ?? '')}</strong></span>
    <label>
      Parent sheet
      <input
        data-testid="setting-parent"
        placeholder="none"
        bind:value={parent}
        oninput={() => {
          settingsError = '';
          changed.parent = true;
        }}
        onkeydown={(e) => {
          // Clearing the field, even one already blank, sets no parent: no input event fires then.
          if (e.key === 'Delete' || e.key === 'Backspace') {
            settingsError = '';
            changed.parent = true;
          }
        }}
      />
    </label>
    <span>In force: <strong data-testid="setting-parent-current">{figure(settings.values['parent'] ?? '')}</strong></span>
    <label>
      Cap
      <input
        data-testid="setting-cap"
        inputmode="decimal"
        placeholder="no cap"
        bind:value={cap}
        oninput={() => {
          settingsError = '';
          changed.cap = true;
        }}
        onkeydown={(e) => {
          // Clearing the field, even one already blank, sets no cap: no input event fires then.
          if (e.key === 'Delete' || e.key === 'Backspace') {
            settingsError = '';
            changed.cap = true;
          }
        }}
      />
    </label>
    <label>
      From
      <input
        type="date"
        data-testid="setting-cap-from"
        bind:value={froms['cap']}
        oninput={() => {
          settingsError = '';
          changed.cap = true;
        }}
      />
    </label>
    <span>In force: <strong data-testid="setting-cap-current">{figure(settingNow('cap'))}</strong></span>
    <label>
      Proof threshold
      <input
        data-testid="setting-proof-threshold"
        inputmode="decimal"
        placeholder="none"
        bind:value={proofThreshold}
        oninput={() => {
          settingsError = '';
          changed.proofThreshold = true;
        }}
        onkeydown={(e) => {
          // Clearing the field, even one already blank, sets no threshold: no input event fires then.
          if (e.key === 'Delete' || e.key === 'Backspace') {
            settingsError = '';
            changed.proofThreshold = true;
          }
        }}
      />
    </label>
    <label>
      From
      <input
        type="date"
        data-testid="setting-proof-threshold-from"
        bind:value={froms['proof-threshold']}
        oninput={() => {
          settingsError = '';
          changed.proofThreshold = true;
        }}
      />
    </label>
    <span>In force: <strong data-testid="setting-proof-threshold-current">{figure(settingNow('proof-threshold'))}</strong></span>
    {#each GRADES as g (g)}
      <label>
        Grade {g} proof threshold
        <input
          data-testid="setting-proof-threshold-{g}"
          inputmode="decimal"
          placeholder="the sheet's"
          bind:value={gradeProof[g]}
          oninput={() => {
            settingsError = '';
            gradeProofChanged[g] = true;
          }}
          onkeydown={(e) => {
            // Clearing the field, even one already blank, falls back to the sheet's: no input event fires then.
            if (e.key === 'Delete' || e.key === 'Backspace') {
              settingsError = '';
              gradeProofChanged[g] = true;
            }
          }}
        />
      </label>
      <label>
        From
        <input
          type="date"
          data-testid="setting-proof-threshold-{g}-from"
          bind:value={froms[`proof-threshold-${g}`]}
          oninput={() => {
            settingsError = '';
            gradeProofChanged[g] = true;
          }}
        />
      </label>
      <span>In force: <strong data-testid="setting-proof-threshold-{g}-current">{settingNow(`proof-threshold-${g}`)}</strong></span>
    {/each}
    <label>
      Note threshold
      <input
        data-testid="setting-note-threshold"
        inputmode="decimal"
        placeholder="none"
        bind:value={noteThreshold}
        oninput={() => {
          settingsError = '';
          changed.noteThreshold = true;
        }}
        onkeydown={(e) => {
          // Clearing the field, even one already blank, sets no threshold: no input event fires then.
          if (e.key === 'Delete' || e.key === 'Backspace') {
            settingsError = '';
            changed.noteThreshold = true;
          }
        }}
      />
    </label>
    <label>
      From
      <input
        type="date"
        data-testid="setting-note-threshold-from"
        bind:value={froms['note-threshold']}
        oninput={() => {
          settingsError = '';
          changed.noteThreshold = true;
        }}
      />
    </label>
    <span>In force: <strong data-testid="setting-note-threshold-current">{figure(settingNow('note-threshold'))}</strong></span>
    <label>
      Review threshold
      <input
        data-testid="setting-review-threshold"
        inputmode="decimal"
        placeholder="none"
        bind:value={reviewThreshold}
        oninput={() => {
          settingsError = '';
          changed.reviewThreshold = true;
        }}
        onkeydown={(e) => {
          // Clearing the field, even one already blank, sets no threshold: no input event fires then.
          if (e.key === 'Delete' || e.key === 'Backspace') {
            settingsError = '';
            changed.reviewThreshold = true;
          }
        }}
      />
    </label>
    <label>
      From
      <input
        type="date"
        data-testid="setting-review-threshold-from"
        bind:value={froms['review-threshold']}
        oninput={() => {
          settingsError = '';
          changed.reviewThreshold = true;
        }}
      />
    </label>
    <span>In force: <strong data-testid="setting-review-threshold-current">{figure(settingNow('review-threshold'))}</strong></span>
    <label>
      Rounding mode
      <input
        data-testid="setting-rounding"
        placeholder="none"
        bind:value={rounding}
        oninput={() => {
          settingsError = '';
          changed.rounding = true;
        }}
        onkeydown={(e) => {
          // Clearing the field, even one already blank, sets no mode: no input event fires then.
          if (e.key === 'Delete' || e.key === 'Backspace') {
            settingsError = '';
            changed.rounding = true;
          }
        }}
      />
    </label>
    <label>
      From
      <input
        type="date"
        data-testid="setting-rounding-from"
        bind:value={froms['rounding']}
        oninput={() => {
          settingsError = '';
          changed.rounding = true;
        }}
      />
    </label>
    <span>In force: <strong data-testid="setting-rounding-current">{figure(settingNow('rounding'))}</strong></span>
    {#each PERM_ACTIONS as a (a)}
      <label>
        Who may {a === 'today' ? "change today" : a}
        <input
          data-testid="setting-perm-{a}"
          placeholder="standing rule"
          bind:value={perms[a]}
          oninput={() => {
            settingsError = '';
            permsChanged[a] = true;
          }}
          onkeydown={(e) => {
            // Clearing the field, even one already blank, restores the standing rule: no input event fires then.
            if (e.key === 'Delete' || e.key === 'Backspace') {
              settingsError = '';
              permsChanged[a] = true;
            }
          }}
        />
      </label>
      <span>In force: <strong data-testid="setting-perm-{a}-current">{settings.values[`perm-${a}`] ?? ''}</strong></span>
    {/each}
    <button type="submit" data-testid="settings-save">Save settings</button>
    {#if settingsError}<p data-testid="settings-error" role="alert">{settingsError}</p>{/if}
  </form>

  <h3>Roles</h3>
  <form data-testid="role-form" onsubmit={submitRole}>
    <label>
      User
      <input data-testid="role-form-user" bind:value={user} oninput={() => (roleError = '')} />
    </label>
    <label>
      Role
      <input
        data-testid="role-form-role"
        list="role-options"
        placeholder="clerk or steward"
        bind:value={role}
        oninput={() => (roleError = '')}
      />
      <datalist id="role-options">
        {#each ROLES as r (r)}<option value={r}></option>{/each}
      </datalist>
    </label>
    <button type="submit" data-testid="role-form-submit">Set role</button>
    {#if roleError}<p data-testid="role-form-error" role="alert">{roleError}</p>{/if}
  </form>

  <p>Anyone not listed is a clerk.</p>
  <table data-testid="role-list">
    <thead><tr><th>User</th><th>Role</th></tr></thead>
    <tbody>
      {#each sortedRoles as r (r.user)}
        <tr data-testid="role-row-{r.user}">
          <td data-testid="role-user">{r.user}</td>
          <td data-testid="role-value">{r.role}</td>
        </tr>
      {/each}
    </tbody>
  </table>

  <h3>Delegations</h3>
  <form data-testid="delegate-form" onsubmit={submitDelegate}>
    <label>
      User
      <input data-testid="delegate-user" bind:value={delegateUser} oninput={() => (delegateError = '')} />
    </label>
    <label>
      From
      <input data-testid="delegate-from" placeholder="yyyy-mm-dd (blank: today)" bind:value={delegateFrom} oninput={() => (delegateError = '')} />
    </label>
    <label>
      To
      <input data-testid="delegate-to" placeholder="yyyy-mm-dd" bind:value={delegateTo} oninput={() => (delegateError = '')} />
    </label>
    <button type="submit" data-testid="delegate-submit">Delegate steward role</button>
    {#if delegateError}<p data-testid="delegate-error" role="alert">{delegateError}</p>{/if}
  </form>
  <ul data-testid="delegate-list">
    {#each settings.delegations as d (d.id)}
      <li data-testid="delegate-line">{d.user} acts as steward for {d.by} from {d.from} to {d.to}</li>
    {/each}
  </ul>
</section>
