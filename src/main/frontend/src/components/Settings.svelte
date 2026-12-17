<script lang="ts">
  import { fig } from '../locale.svelte';
  import { settings, saveSettings, setRole, termsOn, ownTermsOn, valueOn, floorOn, latePctOn, sheetTermsOn,
    clerkLimitOn, capOn, policyVersion, loadPolicyLines, type PolicyLine, roundingOn, graceOn, proofThresholdOn, ownProofThresholdOn, ownClerkLimitOn, noteThresholdOn, reviewThresholdOn, PERMISSION_ACTIONS, DEFAULT_PERMISSIONS, type DatedKey, type PermissionAction } from '../settings.svelte';
  import { BASE_GRADES as GRADES, type Grade } from '../people.svelte';
  import { session } from '../session.svelte';
  import { loadInheritedRates } from '../rates.svelte';
  import { csvValue, downloadCsv } from '../csv';

  let { sheet }: { sheet: string } = $props();

  // The policy versions, shown when asked for (re-read from the store each time).
  let policyLines = $state<PolicyLine[] | null>(null);
  let policyError = $state('');
  async function showPolicy() {
    policyLines = null;
    policyError = '';
    try {
      policyLines = await loadPolicyLines(sheet);
    } catch (e) {
      policyError = e instanceof Error ? e.message : String(e);
    }
  }

  // Download the policy versions, re-read from the store: a line per version, oldest first, with
  // its claims' count and the due-total of those that count.
  let exportPolicyError = $state('');
  async function exportPolicy() {
    exportPolicyError = '';
    try {
      const lines = ['version,from,key,value,claims,due-total'];
      for (const l of await loadPolicyLines(sheet)) {
        lines.push([String(l.version), l.from, l.key, l.value, String(l.claims), l.dueTotal].map(csvValue).join(','));
      }
      downloadCsv(lines, `policy-${sheet}.csv`);
    } catch (e) {
      exportPolicyError = e instanceof Error ? e.message : String(e);
    }
  }

  // The fields start at the values in force on the sheet's today when the sheet is loaded (the
  // form is made afresh for each sheet loaded). Only the fields typed into since the last save are
  // sent; a key pressed counts as typing, so clearing an already blank field still saves it. Each
  // dated setting has its own from-date (blank: the sheet's today).
  let limit = $state(clerkLimitOn(session.today));
  let limitChanged = $state(false);
  // Each grade's own clerk limit; blank: the grade uses the sheet's.
  let gradeLimit = $state<Record<Grade, string>>({ A: ownClerkLimitOn('A', session.today), B: ownClerkLimitOn('B', session.today), C: ownClerkLimitOn('C', session.today) });
  let gradeLimitChanged = $state<Record<Grade, boolean>>({ A: false, B: false, C: false });
  let floor = $state(floorOn(session.today));
  let floorChanged = $state(false);
  let terms = $state(String(sheetTermsOn(session.today)));
  let termsChanged = $state(false);
  // Each grade's own terms; blank: the grade uses the sheet's terms.
  const ownTerms = (g: Grade): string => valueOn(`terms-${g}`, session.today);
  let gradeTerms = $state<Record<Grade, string>>({ A: ownTerms('A'), B: ownTerms('B'), C: ownTerms('C') });
  let gradeTermsChanged = $state<Record<Grade, boolean>>({ A: false, B: false, C: false });
  // Each grade's grace days; blank: none.
  const ownGrace = (g: Grade): string => valueOn(`grace-${g}`, session.today);
  let gradeGrace = $state<Record<Grade, string>>({ A: ownGrace('A'), B: ownGrace('B'), C: ownGrace('C') });
  let gradeGraceChanged = $state<Record<Grade, boolean>>({ A: false, B: false, C: false });
  let gradeProof = $state<Record<Grade, string>>({ A: ownProofThresholdOn('A', session.today), B: ownProofThresholdOn('B', session.today), C: ownProofThresholdOn('C', session.today) });
  let gradeProofChanged = $state<Record<Grade, boolean>>({ A: false, B: false, C: false });
  let latePct = $state(latePctOn(session.today));
  let latePctChanged = $state(false);
  let policyDate = $state(settings.policyDate);
  let policyDateChanged = $state(false);
  let numberingFrom = $state(settings.periodNumberingFrom);
  let numberingFromChanged = $state(false);
  let entryDate = $state(settings.entryDate);
  let entryDateChanged = $state(false);
  let graceDays = $state(settings.graceDays);
  let graceDaysChanged = $state(false);
  let fiscalStartMonth = $state(String(settings.fiscalStartMonth));
  let fiscalStartMonthChanged = $state(false);
  let pot = $state(settings.pot);
  let potChanged = $state(false);
  let alertThreshold = $state(settings.alertThreshold);
  let alertThresholdChanged = $state(false);
  let escalateAfter = $state(settings.escalateAfter);
  let escalateAfterChanged = $state(false);
  let scoreMid = $state(settings.scoreMid);
  let scoreMidChanged = $state(false);
  let scoreHigh = $state(settings.scoreHigh);
  let scoreHighChanged = $state(false);
  let scoreLog = $state(settings.scoreLog);
  let scoreLogChanged = $state(false);
  let maxOpen = $state(settings.maxOpen);
  let maxOpenChanged = $state(false);
  let reviewSla = $state(settings.reviewSla);
  let reviewSlaChanged = $state(false);
  let pendingSla = $state(settings.pendingSla);
  let pendingSlaChanged = $state(false);
  let proofKinds = $state(settings.proofKinds);
  let proofKindsChanged = $state(false);
  let defaultGrade = $state(settings.defaultGrade);
  let defaultGradeChanged = $state(false);
  let parent = $state(settings.parent);
  let parentChanged = $state(false);
  let cap = $state(capOn(session.today));
  let capChanged = $state(false);
  let rounding = $state(roundingOn(session.today));
  let roundingChanged = $state(false);
  let proofThreshold = $state(proofThresholdOn(session.today));
  let proofThresholdChanged = $state(false);
  let noteThreshold = $state(noteThresholdOn(session.today));
  let noteThresholdChanged = $state(false);
  let reviewThreshold = $state(reviewThresholdOn(session.today));
  let reviewThresholdChanged = $state(false);
  const noChanges = (): Record<PermissionAction, boolean> =>
    ({ open: false, settle: false, void: false, reassign: false, close: false, reopen: false });
  let perms = $state<Record<PermissionAction, string>>({ ...settings.permissions });
  let permsChanged = $state<Record<PermissionAction, boolean>>(noChanges());
  const noFroms = (): Record<DatedKey, string> =>
    ({ 'clerk-limit': '', floor: '', terms: '', 'terms-A': '', 'terms-B': '', 'terms-C': '', 'late-pct': '', cap: '', 'proof-threshold': '', 'note-threshold': '', 'grace-A': '', 'grace-B': '', 'grace-C': '', 'proof-threshold-A': '', 'proof-threshold-B': '', 'proof-threshold-C': '', rounding: '', 'review-threshold': '', 'clerk-limit-A': '', 'clerk-limit-B': '', 'clerk-limit-C': '' });
  let froms = $state<Record<DatedKey, string>>(noFroms());
  let error = $state('');
  let saving = $state(false);

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second submit before the first has answered
    error = '';
    saving = true;
    try {
      await saveSettings(sheet, {
        clerkLimit: limitChanged ? limit : undefined,
        gradeClerkLimit: Object.fromEntries(GRADES.map((g) => [g, gradeLimitChanged[g] ? gradeLimit[g] : undefined])),
        floor: floorChanged && floor.trim() !== '' ? floor : undefined,
        terms: termsChanged && terms.trim() !== '' ? terms : undefined,
        policyDate: policyDateChanged ? policyDate : undefined,
        periodNumberingFrom: numberingFromChanged ? numberingFrom : undefined,
        gradeTerms: Object.fromEntries(GRADES.map((g) => [g, gradeTermsChanged[g] ? gradeTerms[g] : undefined])),
        gradeGrace: Object.fromEntries(GRADES.map((g) => [g, gradeGraceChanged[g] ? gradeGrace[g] : undefined])),
        gradeProofThreshold: Object.fromEntries(GRADES.map((g) => [g, gradeProofChanged[g] ? gradeProof[g] : undefined])),
        cap: capChanged ? cap : undefined,
        rounding: roundingChanged ? rounding : undefined,
        graceDays: graceDaysChanged ? graceDays : undefined,
        pot: potChanged ? pot : undefined,
        alertThreshold: alertThresholdChanged ? alertThreshold : undefined,
        escalateAfter: escalateAfterChanged ? escalateAfter : undefined,
        scoreMid: scoreMidChanged ? scoreMid : undefined,
        scoreHigh: scoreHighChanged ? scoreHigh : undefined,
        scoreLog: scoreLogChanged ? scoreLog : undefined,
        maxOpen: maxOpenChanged ? maxOpen : undefined,
        reviewSla: reviewSlaChanged ? reviewSla : undefined,
        pendingSla: pendingSlaChanged ? pendingSla : undefined,
        proofKinds: proofKindsChanged ? proofKinds : undefined,
        defaultGrade: defaultGradeChanged ? defaultGrade : undefined,
        fiscalStartMonth: fiscalStartMonthChanged ? fiscalStartMonth : undefined,
        parent: parentChanged ? parent : undefined,
        entryDate: entryDateChanged ? entryDate : undefined,
        proofThreshold: proofThresholdChanged ? proofThreshold : undefined,
        noteThreshold: noteThresholdChanged ? noteThreshold : undefined,
        reviewThreshold: reviewThresholdChanged ? reviewThreshold : undefined,
        permissions: Object.fromEntries(PERMISSION_ACTIONS.map((a) => [a, permsChanged[a] ? perms[a] : undefined])),
        latePct: latePctChanged && latePct.trim() !== '' ? latePct : undefined,
      }, froms);
      latePctChanged = false;
      capChanged = false;
      roundingChanged = false;
      graceDaysChanged = false;
      if (parentChanged) {
        session.parent = settings.parent;
        await loadInheritedRates(sheet);
      }
      potChanged = false;
      alertThresholdChanged = false;
      escalateAfterChanged = false;
      scoreMidChanged = false;
      scoreHighChanged = false;
      scoreLogChanged = false;
      maxOpenChanged = false;
      reviewSlaChanged = false;
      pendingSlaChanged = false;
      proofKindsChanged = false;
      defaultGradeChanged = false;
      fiscalStartMonthChanged = false;
      parentChanged = false;
      entryDateChanged = false;
      proofThresholdChanged = false;
      noteThresholdChanged = false;
      reviewThresholdChanged = false;
      policyDateChanged = false;
      numberingFromChanged = false;
      limitChanged = false;
      floorChanged = false;
      termsChanged = false;
      gradeTermsChanged = { A: false, B: false, C: false };
      gradeGraceChanged = { A: false, B: false, C: false };
      gradeProofChanged = { A: false, B: false, C: false };
      gradeLimitChanged = { A: false, B: false, C: false };
      permsChanged = noChanges();
      froms = noFroms();
    } catch (e) {
      error = (e as Error).message;
    } finally {
      saving = false;
    }
  }

  let roleUser = $state('');
  let roleValue = $state('');
  let roleError = $state('');
  let savingRole = $state(false);

  async function submitRole(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (savingRole) return;
    roleError = '';
    savingRole = true;
    try {
      await setRole(sheet, roleUser, roleValue);
      roleUser = '';
      roleValue = '';
    } catch (e) {
      roleError = (e as Error).message;
    } finally {
      savingRole = false;
    }
  }
</script>

<section data-testid="settings">
  <h2>Settings</h2>
  <form data-testid="settings-form" onsubmit={submit}>
    <label>
      Clerk limit
      <input data-testid="setting-clerk-limit" inputmode="decimal" placeholder="blank: no limit" bind:value={limit} oninput={() => { error = ''; limitChanged = true; }} onkeydown={() => { error = ''; limitChanged = true; }} />
    </label>
    <label>
      from
      <input data-testid="setting-clerk-limit-from" placeholder="blank: the sheet's today" bind:value={froms['clerk-limit']} oninput={() => (error = '')} />
    </label>
    {#each GRADES as g (g)}
      <label>
        Clerk limit for grade {g}
        <input data-testid="setting-clerk-limit-{g}" inputmode="decimal" placeholder="blank: the sheet's" bind:value={gradeLimit[g]} oninput={() => { error = ''; gradeLimitChanged[g] = true; }} onkeydown={() => { error = ''; gradeLimitChanged[g] = true; }} />
      </label>
      <label>
        from
        <input data-testid="setting-clerk-limit-{g}-from" placeholder="blank: the sheet's today" bind:value={froms[`clerk-limit-${g}`]} oninput={() => (error = '')} />
      </label>
    {/each}
    <label>
      Floor
      <input data-testid="setting-floor" inputmode="decimal" placeholder="least live due" bind:value={floor} oninput={() => { error = ''; floorChanged = true; }} onkeydown={() => { error = ''; floorChanged = true; }} />
    </label>
    <label>
      from
      <input data-testid="setting-floor-from" placeholder="blank: the sheet's today" bind:value={froms['floor']} oninput={() => (error = '')} />
    </label>
    <label>
      Terms (days)
      <input data-testid="setting-terms" inputmode="numeric" placeholder="business days to due-by" bind:value={terms} oninput={() => { error = ''; termsChanged = true; }} onkeydown={() => { error = ''; termsChanged = true; }} />
    </label>
    <label>
      from
      <input data-testid="setting-terms-from" placeholder="blank: the sheet's today" bind:value={froms['terms']} oninput={() => (error = '')} />
    </label>
    {#each GRADES as g (g)}
      <label>
        Terms for grade {g} (days)
        <input data-testid="setting-terms-{g}" inputmode="numeric" placeholder="blank: the sheet's terms" bind:value={gradeTerms[g]} oninput={() => { error = ''; gradeTermsChanged[g] = true; }} onkeydown={() => { error = ''; gradeTermsChanged[g] = true; }} />
      </label>
      <label>
        from
        <input data-testid="setting-terms-{g}-from" placeholder="blank: the sheet's today" bind:value={froms[`terms-${g}`]} oninput={() => (error = '')} />
      </label>
    {/each}
    {#each GRADES as g (g)}
      <label>
        Grace for grade {g} (days)
        <input data-testid="setting-grace-{g}" inputmode="numeric" placeholder="blank: none" bind:value={gradeGrace[g]} oninput={() => { error = ''; gradeGraceChanged[g] = true; }} onkeydown={() => { error = ''; gradeGraceChanged[g] = true; }} />
      </label>
      <label>
        from
        <input data-testid="setting-grace-{g}-from" placeholder="blank: the sheet's today" bind:value={froms[`grace-${g}`]} oninput={() => (error = '')} />
      </label>
    {/each}
    <label>
      Late percent
      <input data-testid="setting-late-pct" inputmode="decimal" placeholder="per 30 days overdue" bind:value={latePct} oninput={() => { error = ''; latePctChanged = true; }} onkeydown={() => { error = ''; latePctChanged = true; }} />
    </label>
    <label>
      from
      <input data-testid="setting-late-pct-from" placeholder="blank: the sheet's today" bind:value={froms['late-pct']} oninput={() => (error = '')} />
    </label>
    <label>
      Policy date
      <input data-testid="setting-policy-date" placeholder="blank: the sheet's today" bind:value={policyDate} oninput={() => { error = ''; policyDateChanged = true; }} onkeydown={() => { error = ''; policyDateChanged = true; }} />
    </label>
    <label>
      Period numbering from
      <input data-testid="setting-period-numbering-from" placeholder="blank: off" bind:value={numberingFrom} oninput={() => { error = ''; numberingFromChanged = true; }} onkeydown={() => { error = ''; numberingFromChanged = true; }} />
    </label>
    <label>
      Entry date
      <input data-testid="setting-entry-date" placeholder="blank: off" bind:value={entryDate} oninput={() => { error = ''; entryDateChanged = true; }} onkeydown={() => { error = ''; entryDateChanged = true; }} />
    </label>
    <label>
      Grace days
      <input data-testid="setting-grace-days" inputmode="numeric" placeholder="blank: off" bind:value={graceDays} oninput={() => { error = ''; graceDaysChanged = true; }} onkeydown={() => { error = ''; graceDaysChanged = true; }} />
    </label>
    <label>
      Fiscal year start month
      <input data-testid="setting-fiscal-start-month" inputmode="numeric" placeholder="1 to 12" bind:value={fiscalStartMonth} oninput={() => { error = ''; fiscalStartMonthChanged = true; }} onkeydown={() => { error = ''; fiscalStartMonthChanged = true; }} />
    </label>
    <label>
      Pot
      <input data-testid="setting-pot" inputmode="decimal" placeholder="blank: none" bind:value={pot} oninput={() => { error = ''; potChanged = true; }} onkeydown={() => { error = ''; potChanged = true; }} />
    </label>
    <label>
      Alert threshold
      <input data-testid="setting-alert-threshold" inputmode="decimal" placeholder="blank: off" bind:value={alertThreshold} oninput={() => { error = ''; alertThresholdChanged = true; }} onkeydown={() => { error = ''; alertThresholdChanged = true; }} />
    </label>
    <label>
      Escalate after (days)
      <input data-testid="setting-escalate-after" inputmode="numeric" placeholder="blank: off" bind:value={escalateAfter} oninput={() => { error = ''; escalateAfterChanged = true; }} onkeydown={() => { error = ''; escalateAfterChanged = true; }} />
    </label>
    <label>
      Score mid threshold
      <input data-testid="setting-score-mid" inputmode="numeric" placeholder="blank: none" bind:value={scoreMid} oninput={() => { error = ''; scoreMidChanged = true; }} onkeydown={() => { error = ''; scoreMidChanged = true; }} />
    </label>
    <label>
      Score high threshold
      <input data-testid="setting-score-high" inputmode="numeric" placeholder="blank: none" bind:value={scoreHigh} oninput={() => { error = ''; scoreHighChanged = true; }} onkeydown={() => { error = ''; scoreHighChanged = true; }} />
    </label>
    <label>
      Max open claims per person
      <input data-testid="setting-max-open" inputmode="numeric" placeholder="blank: none" bind:value={maxOpen} oninput={() => { error = ''; maxOpenChanged = true; }} onkeydown={() => { error = ''; maxOpenChanged = true; }} />
    </label>
    <label>
      Score log
      <input data-testid="setting-score-log" placeholder="on, or blank: off" bind:value={scoreLog} oninput={() => { error = ''; scoreLogChanged = true; }} onkeydown={() => { error = ''; scoreLogChanged = true; }} />
    </label>
    <label>
      Review SLA (days)
      <input data-testid="setting-review-sla" inputmode="numeric" placeholder="blank: none" bind:value={reviewSla} oninput={() => { error = ''; reviewSlaChanged = true; }} onkeydown={() => { error = ''; reviewSlaChanged = true; }} />
    </label>
    <label>
      Pending SLA (days)
      <input data-testid="setting-pending-sla" inputmode="numeric" placeholder="blank: none" bind:value={pendingSla} oninput={() => { error = ''; pendingSlaChanged = true; }} onkeydown={() => { error = ''; pendingSlaChanged = true; }} />
    </label>
    <label>
      Proof kinds
      <input data-testid="setting-proof-kinds" placeholder="blank: none (e.g. receipt,photo)" bind:value={proofKinds} oninput={() => { error = ''; proofKindsChanged = true; }} onkeydown={() => { error = ''; proofKindsChanged = true; }} />
    </label>
    <label>
      Default grade
      <input data-testid="setting-default-grade" placeholder="blank: A" bind:value={defaultGrade} oninput={() => { error = ''; defaultGradeChanged = true; }} onkeydown={() => { error = ''; defaultGradeChanged = true; }} />
    </label>
    <label>
      Parent sheet
      <input data-testid="setting-parent" placeholder="blank: none" bind:value={parent} oninput={() => { error = ''; parentChanged = true; }} onkeydown={() => { error = ''; parentChanged = true; }} />
    </label>
    <label>
      Cap
      <input data-testid="setting-cap" inputmode="decimal" placeholder="blank: none" bind:value={cap} oninput={() => { error = ''; capChanged = true; }} onkeydown={() => { error = ''; capChanged = true; }} />
    </label>
    <label>
      from
      <input data-testid="setting-cap-from" placeholder="blank: the sheet's today" bind:value={froms['cap']} oninput={() => (error = '')} />
    </label>
    <label>
      Rounding mode
      <input data-testid="setting-rounding" placeholder="half-up, half-even, blank: none" bind:value={rounding} oninput={() => { error = ''; roundingChanged = true; }} onkeydown={() => { error = ''; roundingChanged = true; }} />
    </label>
    <label>
      from
      <input data-testid="setting-rounding-from" placeholder="blank: the sheet's today" bind:value={froms['rounding']} oninput={() => (error = '')} />
    </label>
    <label>
      Proof threshold
      <input data-testid="setting-proof-threshold" inputmode="decimal" placeholder="blank: none" bind:value={proofThreshold} oninput={() => { error = ''; proofThresholdChanged = true; }} onkeydown={() => { error = ''; proofThresholdChanged = true; }} />
    </label>
    <label>
      from
      <input data-testid="setting-proof-threshold-from" placeholder="blank: the sheet's today" bind:value={froms['proof-threshold']} oninput={() => (error = '')} />
    </label>
    {#each GRADES as g (g)}
      <label>
        Proof threshold for grade {g}
        <input data-testid="setting-proof-threshold-{g}" inputmode="decimal" placeholder="blank: the sheet's" bind:value={gradeProof[g]} oninput={() => { error = ''; gradeProofChanged[g] = true; }} onkeydown={() => { error = ''; gradeProofChanged[g] = true; }} />
      </label>
      <label>
        from
        <input data-testid="setting-proof-threshold-{g}-from" placeholder="blank: the sheet's today" bind:value={froms[`proof-threshold-${g}`]} oninput={() => (error = '')} />
      </label>
    {/each}
    <label>
      Note threshold
      <input data-testid="setting-note-threshold" inputmode="decimal" placeholder="blank: none" bind:value={noteThreshold} oninput={() => { error = ''; noteThresholdChanged = true; }} onkeydown={() => { error = ''; noteThresholdChanged = true; }} />
    </label>
    <label>
      from
      <input data-testid="setting-note-threshold-from" placeholder="blank: the sheet's today" bind:value={froms['note-threshold']} oninput={() => (error = '')} />
    </label>
    <label>
      Review threshold
      <input data-testid="setting-review-threshold" inputmode="decimal" placeholder="blank: none" bind:value={reviewThreshold} oninput={() => { error = ''; reviewThresholdChanged = true; }} onkeydown={() => { error = ''; reviewThresholdChanged = true; }} />
    </label>
    <label>
      from
      <input data-testid="setting-review-threshold-from" placeholder="blank: the sheet's today" bind:value={froms['review-threshold']} oninput={() => (error = '')} />
    </label>
    <fieldset>
      <legend>Permissions (roles that may, comma separated; blank: the standing rule)</legend>
      {#each PERMISSION_ACTIONS as a (a)}
        <label>
          {a}
          <input data-testid="setting-perm-{a}" placeholder="blank: {DEFAULT_PERMISSIONS[a]}" bind:value={perms[a]} oninput={() => { error = ''; permsChanged[a] = true; }} onkeydown={() => { error = ''; permsChanged[a] = true; }} />
        </label>
      {/each}
    </fieldset>
    <button type="submit" data-testid="settings-save" disabled={saving}>Save</button>
    {#if error}<p role="alert" data-testid="settings-error">{error}</p>{/if}
  </form>
  <p>Clerk limit in force: <span data-testid="setting-clerk-limit-current">{fig(clerkLimitOn(session.today))}</span></p>
  {#each GRADES as g (g)}
    <p>Clerk limit in force for grade {g}: <span data-testid="setting-clerk-limit-{g}-current">{fig(ownClerkLimitOn(g, session.today))}</span> (blank: the sheet's)</p>
  {/each}
  <p>Floor in force: <span data-testid="setting-floor-current">{fig(floorOn(session.today))}</span></p>
  <p>Terms in force: <span data-testid="setting-terms-current">{fig(sheetTermsOn(session.today))}</span> business days</p>
  {#each GRADES as g (g)}
    <p>Terms in force for grade {g}: <span data-testid="setting-terms-{g}-current">{fig(termsOn(g, session.today))}</span> business days{ownTermsOn(g, session.today) === undefined ? " (the sheet's)" : ''}</p>
  {/each}
  {#each GRADES as g (g)}
    <p>Grace in force for grade {g}: <span data-testid="setting-grace-{g}-current">{fig(graceOn(g, session.today) ?? '')}</span> days (blank: none; a claim is overdue only once its due-by plus them is past)</p>
  {/each}
  <p>Late percent in force: <span data-testid="setting-late-pct-current">{fig(latePctOn(session.today))}</span>% per 30 days overdue</p>
  <p>Policy date in force: <span data-testid="setting-policy-date-current">{settings.policyDate}</span> (blank: the sheet's today; a claim dated before it rounds half up, on or after it half to even)</p>

  <p>Period numbering from: <span data-testid="setting-period-numbering-from-current">{settings.periodNumberingFrom}</span> (blank: off; on or after it, a claim opened is numbered within its period, or X-n in no period)</p>

  <p>Grace days: <span data-testid="setting-grace-days-current">{fig(settings.graceDays)}</span> (blank: off; when today is changed, an open period whose to-date plus them is before the new today is closed)</p>

  <p>Fiscal year start month: <span data-testid="setting-fiscal-start-month-current">{fig(settings.fiscalStartMonth)}</span> (1 to 12; a fiscal year is named FY&lt;yyyy&gt; by the calendar year its first day falls in)</p>

  <p>Pot: <span data-testid="setting-pot-current">{fig(settings.pot)}</span> (blank: none; each member of a balanced pool is shown a cut of it)</p>
  <p>Alert threshold: <span data-testid="setting-alert-threshold-current">{fig(settings.alertThreshold)}</span> (blank: off; a person whose due-total goes above it is alerted in the audit)</p>

  <p>Review SLA: <span data-testid="setting-review-sla-current">{fig(settings.reviewSla)}</span> (blank: none; a claim in review whose review day plus that many days is before today is review-late)</p>
  <p>Pending SLA: <span data-testid="setting-pending-sla-current">{fig(settings.pendingSla)}</span> (blank: none; a pending claim whose pending day plus that many days is before today is pending-late)</p>
  <p>Proof kinds: <span data-testid="setting-proof-kinds-current">{settings.proofKinds}</span> (blank: none; a claim due above the proof threshold needs a proof of each kind listed to be settled or approved)</p>
  <p>Default grade: <span data-testid="setting-default-grade-current">{settings.defaultGrade}</span> (blank: A; the quick-add bar gives a new person it, and an import line with a blank grade takes it)</p>
  <p>Escalate after: <span data-testid="setting-escalate-after-current">{fig(settings.escalateAfter)}</span> (blank: off; reminding a claim whose previous reminder was at least that many days before today escalates it, once per claim)</p>
  <p>Score thresholds: mid <span data-testid="setting-score-mid-current">{fig(settings.scoreMid)}</span>, high <span data-testid="setting-score-high-current">{fig(settings.scoreHigh)}</span> (blank: none; while both are set each person shows a band: HIGH at or above the high one, MID at or above the mid one, else LOW)</p>
  <p>Max open claims per person: <span data-testid="setting-max-open-current">{fig(settings.maxOpen)}</span> (blank: none; opening a claim is refused while its person already has that many open or pending claims)</p>
  <p>Score log: <span data-testid="setting-score-log-current">{settings.scoreLog}</span> (on: changing the sheet's today writes each person's score on the day being left to the audit; blank: off)</p>

  <p>Parent sheet: <span data-testid="setting-parent-current">{settings.parent}</span> (blank: none; a grade with no rate in force takes the parent's, up to three levels up)</p>

  <p>Entry date: <span data-testid="setting-entry-date-current">{settings.entryDate}</span> (blank: off; while set, a new claim with no date takes it in place of the sheet's today)</p>

  <p>Rounding mode in force: <span data-testid="setting-rounding-current">{fig(roundingOn(session.today))}</span> (blank: none; a claim dated with one in force rounds by it, else by the policy date)</p>

  <p>Policy version: <span data-testid="policy-version">{policyVersion()}</span> (every change to the rounding mode, floor, cap, terms, late percent or clerk limit is a new version)</p>
  <p><button type="button" data-testid="policy-show" onclick={showPolicy}>Show policy versions</button>
    <button type="button" data-testid="export-policy" onclick={exportPolicy}>Export policy CSV</button></p>
  {#if exportPolicyError}<p class="error" data-testid="export-policy-error">{exportPolicyError}</p>{/if}
  {#if policyError}<p class="error" data-testid="policy-error">{policyError}</p>{/if}
  {#if policyLines}
    <ul>
      {#each policyLines as l (l.version)}
        <li data-testid="policy-line">{l.version} {l.from || 'start'} {l.key}={l.value} {l.claims}</li>
      {/each}
    </ul>
  {/if}

  <p>Cap in force: <span data-testid="setting-cap-current">{fig(capOn(session.today))}</span> (blank: none; a person's due-total is at most the cap in force on the date of their latest claim that counts)</p>

  <p>Proof threshold in force: <span data-testid="setting-proof-threshold-current">{fig(proofThresholdOn(session.today))}</span> (blank: none; a claim due above it needs a proof to be settled or approved)</p>
  {#each GRADES as g (g)}
    <p>Proof threshold in force for grade {g}: <span data-testid="setting-proof-threshold-{g}-current">{fig(ownProofThresholdOn(g, session.today))}</span> (blank: the sheet's)</p>
  {/each}

  <p>Note threshold in force: <span data-testid="setting-note-threshold-current">{fig(noteThresholdOn(session.today))}</span> (blank: none; a claim due above it needs a note to be opened)</p>

  <p>Review threshold in force: <span data-testid="setting-review-threshold-current">{fig(reviewThresholdOn(session.today))}</span> (blank: none; a claim due above it goes to review when opened, for a steward to review)</p>

  <h3>Permissions in force</h3>
  {#each PERMISSION_ACTIONS as a (a)}
    <p>{a}: <span data-testid="setting-perm-{a}-current">{settings.permissions[a]}</span>{settings.permissions[a] === '' ? ` (blank: ${DEFAULT_PERMISSIONS[a]})` : ''}</p>
  {/each}

  <h3>Roles</h3>
  <form data-testid="role-form" onsubmit={submitRole}>
    <label>User <input data-testid="role-form-user" bind:value={roleUser} oninput={() => (roleError = '')} /></label>
    <label>
      Role
      <input data-testid="role-form-role" list="role-options" placeholder="clerk, steward, viewer or restricted" bind:value={roleValue} oninput={() => (roleError = '')} />
      <datalist id="role-options"><option value="clerk"></option><option value="steward"></option><option value="viewer"></option><option value="restricted"></option></datalist>
    </label>
    <button type="submit" data-testid="role-form-submit" disabled={savingRole}>Set role</button>
    {#if roleError}<p role="alert" data-testid="role-form-error">{roleError}</p>{/if}
  </form>
  <ul data-testid="role-list">
    {#each settings.roles as r (r.user)}
      <li data-testid="role-row-{r.user}"><span data-testid="role-user">{r.user}</span>: <span data-testid="role-value">{r.role}</span></li>
    {/each}
  </ul>
  <p>Anyone not listed is a clerk.</p>
</section>
