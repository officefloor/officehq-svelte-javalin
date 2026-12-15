<script lang="ts">
  import { fig } from '../locale.svelte';
  import { downloadCsv } from '../csv';
  import { claims, counts, money } from '../claims.svelte';
  import { people } from '../people.svelte';
  import { claimDueCents } from '../rates.svelte';
  import { PERM_KEYS, STANDING_PERMS, DEFAULT_FLOOR, DEFAULT_LATE_PCT, DEFAULT_TERMS, DEFAULT_FISCAL_START_MONTH, GRADE_TERMS_KEYS, GRADE_GRACE_KEYS, GRADE_PROOF_THRESHOLD_KEYS, GRADE_CLERK_LIMIT_KEYS, current, isDated, loadPolicyLines, policyVersion, saveSetting, validFrom, validSetting, type DatedKey, type SettingKey } from '../settings.svelte';

  let { sheet }: { sheet: string } = $props();

  // Each field starts at the value in force on the sheet's today; saving writes only the keys whose
  // value or from-date was typed into since. A dated key's from-date starts blank (the sheet's today).
  let inputs = $state<Record<SettingKey, string>>({ 'clerk-limit': '', floor: DEFAULT_FLOOR, terms: DEFAULT_TERMS, 'terms-A': '', 'terms-B': '', 'terms-C': '', 'grace-A': '', 'grace-B': '', 'grace-C': '', 'late-pct': DEFAULT_LATE_PCT, 'policy-date': '', rounding: '', 'period-numbering-from': '', 'entry-date': '', 'grace-days': '', 'escalate-after': '', 'review-sla': '', 'pending-sla': '', 'max-open': '', 'score-mid': '', 'score-high': '', 'score-log': '', 'fiscal-start-month': DEFAULT_FISCAL_START_MONTH, cap: '', 'proof-threshold': '', 'proof-threshold-A': '', 'proof-threshold-B': '', 'proof-threshold-C': '', 'clerk-limit-A': '', 'clerk-limit-B': '', 'clerk-limit-C': '', 'note-threshold': '', 'review-threshold': '', pot: '', 'alert-threshold': '', 'proof-kinds': '', 'default-grade': '', parent: '', 'perm-open': '', 'perm-settle': '', 'perm-void': '', 'perm-reassign': '', 'perm-close': '', 'perm-reopen': '', 'perm-today': '' });
  let froms = $state<Record<DatedKey, string>>({ 'clerk-limit': '', floor: '', terms: '', 'terms-A': '', 'terms-B': '', 'terms-C': '', 'grace-A': '', 'grace-B': '', 'grace-C': '', 'late-pct': '', cap: '', 'proof-threshold': '', 'proof-threshold-A': '', 'proof-threshold-B': '', 'proof-threshold-C': '', 'clerk-limit-A': '', 'clerk-limit-B': '', 'clerk-limit-C': '', 'note-threshold': '', 'review-threshold': '', rounding: '' });
  let edited = $state<Record<SettingKey, boolean>>({ 'clerk-limit': false, floor: false, terms: false, 'terms-A': false, 'terms-B': false, 'terms-C': false, 'grace-A': false, 'grace-B': false, 'grace-C': false, 'late-pct': false, 'policy-date': false, rounding: false, 'period-numbering-from': false, 'entry-date': false, 'grace-days': false, 'escalate-after': false, 'review-sla': false, 'pending-sla': false, 'max-open': false, 'score-mid': false, 'score-high': false, 'score-log': false, 'fiscal-start-month': false, cap: false, 'proof-threshold': false, 'proof-threshold-A': false, 'proof-threshold-B': false, 'proof-threshold-C': false, 'clerk-limit-A': false, 'clerk-limit-B': false, 'clerk-limit-C': false, 'note-threshold': false, 'review-threshold': false, pot: false, 'alert-threshold': false, 'proof-kinds': false, 'default-grade': false, parent: false, 'perm-open': false, 'perm-settle': false, 'perm-void': false, 'perm-reassign': false, 'perm-close': false, 'perm-reopen': false, 'perm-today': false });
  let error = $state('');
  let saving = $state(false);
  // The policy viewer: hidden until shown, then each version as the store holds it at that press.
  let policyLines = $state<string[] | null>(null);

  async function showPolicy() {
    const forSheet = sheet;
    policyLines = null;
    const lines = await loadPolicyLines(forSheet);
    if (forSheet === sheet) {
      policyLines = lines.map((l) => `${l.version} ${l.from ?? 'start'} ${l.key}=${l.value ?? ''} ${l.claims}`);
    }
  }

  /** Download the policy versions, oldest first, as the store holds them now: each with how many
   *  claims it is the policy version of and the due of those that count, added up (n/a as 0.00). */
  async function exportPolicy() {
    const forSheet = sheet;
    const lines = await loadPolicyLines(forSheet);
    if (forSheet !== sheet) return;
    const versionOn = (date: string) => lines.filter((l) => l.from === null || l.from <= date).length;
    const due = new Map<number, number>();
    for (const c of claims.list) {
      if (!counts(c)) continue;
      const p = people.list.find((x) => x.id === c.personId);
      const v = versionOn(c.date);
      due.set(v, (due.get(v) ?? 0) + ((p === undefined ? null : claimDueCents(c, p.grades)) ?? 0));
    }
    downloadCsv([['version', 'from', 'key', 'value', 'claims', 'due-total'],
      ...lines.map((l) => [String(l.version), l.from ?? '', l.key, l.value ?? '', String(l.claims), money(due.get(l.version) ?? 0)])],
      `policy-${forSheet}.csv`);
  }

  const MESSAGES: Record<SettingKey, string> = {
    'clerk-limit': 'A clerk limit is an amount 0.00 or more with up to two decimals, or blank for no limit.',
    ...Object.fromEntries(GRADE_CLERK_LIMIT_KEYS.map((k) => [k, `Grade ${k.slice('clerk-limit-'.length)} clerk limit is an amount 0.00 or more with up to two decimals, or blank for the sheet's.`])) as Record<(typeof GRADE_CLERK_LIMIT_KEYS)[number], string>,
    floor: 'A floor is an amount 0.00 or more with up to two decimals.',
    terms: 'Terms are a whole number of days, 0 or more.',
    'terms-A': 'Grade A terms are a whole number of days, 0 or more, or blank for the sheet\'s terms.',
    'terms-B': 'Grade B terms are a whole number of days, 0 or more, or blank for the sheet\'s terms.',
    'terms-C': 'Grade C terms are a whole number of days, 0 or more, or blank for the sheet\'s terms.',
    ...Object.fromEntries(GRADE_GRACE_KEYS.map((k) => [k, `Grade ${k.slice('grace-'.length)} grace is a whole number of days, 0 or more, or blank for none.`])) as Record<(typeof GRADE_GRACE_KEYS)[number], string>,
    'late-pct': 'A late percent is a percent 0.00 or more with up to two decimals.',
    'policy-date': 'A policy date is a date yyyy-mm-dd, or blank for the sheet\'s today.',
    rounding: 'A rounding mode is half-up or half-even, or blank for none (the policy date decides).',
    'period-numbering-from': 'Period numbering from is a date yyyy-mm-dd, or blank for off.',
    'entry-date': 'An entry date is a date yyyy-mm-dd, or blank for off.',
    'grace-days': 'Grace days are a whole number of days, 0 or more, or blank for off.',
    'escalate-after': 'An escalation gap is a whole number of days, 0 or more, or blank for off.',
    'review-sla': 'A review SLA is a whole number of days, 0 or more, or blank for none.',
    'pending-sla': 'A pending SLA is a whole number of days, 0 or more, or blank for none.',
    'max-open': 'A maximum of open claims is a whole number, 0 or more, or blank for none.',
    'score-mid': 'A mid score threshold is a whole number, or blank for none.',
    'score-high': 'A high score threshold is a whole number, or blank for none.',
    'score-log': 'The score log is on, or blank for off.',
    'fiscal-start-month': 'A fiscal year start month is a whole number 1 to 12.',
    cap: 'A cap is an amount 0.00 or more with up to two decimals, or blank for no cap.',
    'proof-threshold': 'A proof threshold is an amount 0.00 or more with up to two decimals, or blank for none.',
    ...Object.fromEntries(GRADE_PROOF_THRESHOLD_KEYS.map((k) => [k, `Grade ${k.slice('proof-threshold-'.length)} proof threshold is an amount 0.00 or more with up to two decimals, or blank for the sheet's.`])) as Record<(typeof GRADE_PROOF_THRESHOLD_KEYS)[number], string>,
    'note-threshold': 'A note threshold is an amount 0.00 or more with up to two decimals, or blank for none.',
    'review-threshold': 'A review threshold is an amount 0.00 or more with up to two decimals, or blank for none.',
    pot: 'A pot is an amount 0.00 or more with up to two decimals, or blank for none.',
    'proof-kinds': 'Proof kinds are a comma separated list of receipt and photo, or blank for none.',
    'alert-threshold': 'An alert threshold is an amount 0.00 or more with up to two decimals, or blank for off.',
    'default-grade': 'A default grade is A, B or C, or blank for A.',
    parent: 'A parent is the id of a sheet, or blank for none.',
    ...Object.fromEntries(PERM_KEYS.map((k) => [k, `The roles for ${k.slice('perm-'.length)} are a comma separated list of clerk and steward, or blank for the standing rule.`])) as Record<(typeof PERM_KEYS)[number], string>,
  };

  const DEFAULTS: Record<SettingKey, string> = {
    'clerk-limit': '',
    floor: DEFAULT_FLOOR,
    terms: DEFAULT_TERMS,
    'terms-A': '',
    'terms-B': '',
    'terms-C': '',
    'grace-A': '',
    'grace-B': '',
    'grace-C': '',
    'late-pct': DEFAULT_LATE_PCT,
    'policy-date': '',
    rounding: '',
    'period-numbering-from': '',
    'entry-date': '',
    'grace-days': '',
    'escalate-after': '', 'review-sla': '', 'pending-sla': '', 'max-open': '',
    'score-mid': '', 'score-high': '', 'score-log': '',
    'fiscal-start-month': DEFAULT_FISCAL_START_MONTH,
    cap: '',
    'proof-threshold': '',
    'proof-threshold-A': '',
    'proof-threshold-B': '',
    'proof-threshold-C': '',
    'clerk-limit-A': '', 'clerk-limit-B': '', 'clerk-limit-C': '',
    'note-threshold': '', 'review-threshold': '',
    pot: '',
    'alert-threshold': '',
    'proof-kinds': '',
    'default-grade': '',
    parent: '',
    'perm-open': '', 'perm-settle': '', 'perm-void': '', 'perm-reassign': '', 'perm-close': '', 'perm-reopen': '', 'perm-today': '',
  };

  /** What a field shows for a key: the value in force, or its starting text. */
  function shownValue(key: SettingKey): string {
    return current(key) ?? DEFAULTS[key];
  }

  /** Show the values in force (on load, after each save, and when the sheet's today moves). */
  $effect(() => {
    const next = {} as Record<SettingKey, string>;
    for (const k of Object.keys(DEFAULTS) as SettingKey[]) next[k] = shownValue(k);
    inputs = next;
    froms = { 'clerk-limit': '', floor: '', terms: '', 'terms-A': '', 'terms-B': '', 'terms-C': '', 'grace-A': '', 'grace-B': '', 'grace-C': '', 'late-pct': '', cap: '', 'proof-threshold': '', 'proof-threshold-A': '', 'proof-threshold-B': '', 'proof-threshold-C': '', 'clerk-limit-A': '', 'clerk-limit-B': '', 'clerk-limit-C': '', 'note-threshold': '', 'review-threshold': '', rounding: '' };
    edited = { 'clerk-limit': false, floor: false, terms: false, 'terms-A': false, 'terms-B': false, 'terms-C': false, 'grace-A': false, 'grace-B': false, 'grace-C': false, 'late-pct': false, 'policy-date': false, rounding: false, 'period-numbering-from': false, 'entry-date': false, 'grace-days': false, 'escalate-after': false, 'review-sla': false, 'pending-sla': false, 'max-open': false, 'score-mid': false, 'score-high': false, 'score-log': false, 'fiscal-start-month': false, cap: false, 'proof-threshold': false, 'proof-threshold-A': false, 'proof-threshold-B': false, 'proof-threshold-C': false, 'clerk-limit-A': false, 'clerk-limit-B': false, 'clerk-limit-C': false, 'note-threshold': false, 'review-threshold': false, pot: false, 'alert-threshold': false, 'proof-kinds': false, 'default-grade': false, parent: false, 'perm-open': false, 'perm-settle': false, 'perm-void': false, 'perm-reassign': false, 'perm-close': false, 'perm-reopen': false, 'perm-today': false };
  });

  function typed(key: SettingKey): void {
    edited[key] = true;
    error = '';
  }

  /** Deleting in a field (even an empty one, which fires no input) counts as typing into it. */
  function erasing(event: KeyboardEvent, key: SettingKey): void {
    if (event.key === 'Delete' || event.key === 'Backspace') typed(key);
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return;
    error = '';
    const keys = (Object.keys(edited) as SettingKey[]).filter((k) => edited[k]);
    const values = keys.map((k) => inputs[k].trim());
    const fromOf = (k: SettingKey): string => (isDated(k) ? froms[k].trim() : '');
    const bad = keys.find((k, i) => !validSetting(k, values[i]));
    if (bad) {
      error = MESSAGES[bad];
      return;
    }
    if (keys.some((k) => !validFrom(fromOf(k)))) {
      error = 'A from-date is a date yyyy-mm-dd, or blank for the sheet\'s today.';
      return;
    }
    saving = true;
    try {
      for (const [i, k] of keys.entries()) {
        await saveSetting(sheet, k, values[i], fromOf(k));
        edited[k] = false;
        inputs[k] = shownValue(k);
        if (isDated(k)) froms[k] = '';
      }
    } catch {
      error = 'Could not save the settings.';
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="settings">
  <h3>Settings</h3>
  <p>Policy version <span data-testid="policy-version">{policyVersion()}</span>
    <button type="button" data-testid="policy-show" onclick={showPolicy}>Show versions</button>
    <button type="button" data-testid="export-policy" onclick={exportPolicy}>Export versions CSV</button></p>
  {#if policyLines !== null}
    <ul data-testid="policy-lines">
      {#each policyLines as line, i (i)}
        <li data-testid="policy-line">{line}</li>
      {/each}
    </ul>
  {/if}
  <form data-testid="settings-form" onsubmit={submit}>
    <label>
      Clerk limit
      <span data-testid="setting-clerk-limit-current">{fig(current('clerk-limit') ?? '')}</span>
      <input data-testid="setting-clerk-limit" inputmode="decimal" placeholder="blank: no limit"
        bind:value={inputs['clerk-limit']} oninput={() => typed('clerk-limit')} onkeydown={(e) => erasing(e, 'clerk-limit')} />
      <input data-testid="setting-clerk-limit-from" placeholder="from: the sheet's today" bind:value={froms['clerk-limit']}
        oninput={() => typed('clerk-limit')} onkeydown={(e) => erasing(e, 'clerk-limit')} />
    </label>
    {#each GRADE_CLERK_LIMIT_KEYS as key (key)}
      <label>
        Grade {key.slice('clerk-limit-'.length)} clerk limit
        <span data-testid="setting-{key}-current">{fig(current(key) ?? '')}</span>
        <input data-testid="setting-{key}" inputmode="decimal" placeholder="blank: the sheet's"
          bind:value={inputs[key]} oninput={() => typed(key)} onkeydown={(e) => erasing(e, key)} />
        <input data-testid="setting-{key}-from" placeholder="from: the sheet's today" bind:value={froms[key]}
          oninput={() => typed(key)} onkeydown={(e) => erasing(e, key)} />
      </label>
    {/each}
    <label>
      Floor
      <span data-testid="setting-floor-current">{fig(current('floor') ?? '')}</span>
      <input data-testid="setting-floor" inputmode="decimal" bind:value={inputs.floor} oninput={() => typed('floor')} onkeydown={(e) => erasing(e, 'floor')} />
      <input data-testid="setting-floor-from" placeholder="from: the sheet's today" bind:value={froms.floor}
        oninput={() => typed('floor')} onkeydown={(e) => erasing(e, 'floor')} />
    </label>
    <label>
      Terms (days)
      <span data-testid="setting-terms-current">{fig(current('terms') ?? '')}</span>
      <input data-testid="setting-terms" inputmode="numeric" bind:value={inputs.terms} oninput={() => typed('terms')} onkeydown={(e) => erasing(e, 'terms')} />
      <input data-testid="setting-terms-from" placeholder="from: the sheet's today" bind:value={froms.terms}
        oninput={() => typed('terms')} onkeydown={(e) => erasing(e, 'terms')} />
    </label>
    {#each GRADE_TERMS_KEYS as key (key)}
      <label>
        Grade {key.slice('terms-'.length)} terms (days)
        <span data-testid="setting-{key}-current">{fig(current(key) ?? '')}</span>
        <input data-testid="setting-{key}" inputmode="numeric" placeholder="blank: the sheet's terms"
          bind:value={inputs[key]} oninput={() => typed(key)} onkeydown={(e) => erasing(e, key)} />
        <input data-testid="setting-{key}-from" placeholder="from: the sheet's today" bind:value={froms[key]}
          oninput={() => typed(key)} onkeydown={(e) => erasing(e, key)} />
      </label>
    {/each}
    {#each GRADE_GRACE_KEYS as key (key)}
      <label>
        Grade {key.slice('grace-'.length)} grace (days past due-by)
        <span data-testid="setting-{key}-current">{fig(current(key) ?? '')}</span>
        <input data-testid="setting-{key}" inputmode="numeric" placeholder="blank: none"
          bind:value={inputs[key]} oninput={() => typed(key)} onkeydown={(e) => erasing(e, key)} />
        <input data-testid="setting-{key}-from" placeholder="from: the sheet's today" bind:value={froms[key]}
          oninput={() => typed(key)} onkeydown={(e) => erasing(e, key)} />
      </label>
    {/each}
    <label>
      Late percent (per 30 days overdue)
      <span data-testid="setting-late-pct-current">{fig(current('late-pct') ?? '')}</span>
      <input data-testid="setting-late-pct" inputmode="decimal" bind:value={inputs['late-pct']}
        oninput={() => typed('late-pct')} onkeydown={(e) => erasing(e, 'late-pct')} />
      <input data-testid="setting-late-pct-from" placeholder="from: the sheet's today" bind:value={froms['late-pct']}
        oninput={() => typed('late-pct')} onkeydown={(e) => erasing(e, 'late-pct')} />
    </label>
    <label>
      Policy date (before it rounds half up, on or after half to even)
      <span data-testid="setting-policy-date-current">{fig(current('policy-date') ?? '')}</span>
      <input data-testid="setting-policy-date" placeholder="blank: the sheet's today" bind:value={inputs['policy-date']}
        oninput={() => typed('policy-date')} onkeydown={(e) => erasing(e, 'policy-date')} />
    </label>
    <label>
      Rounding mode (half-up or half-even; where one is in force on a claim's date, it rounds by it)
      <span data-testid="setting-rounding-current">{fig(current('rounding') ?? '')}</span>
      <input data-testid="setting-rounding" placeholder="blank: none (the policy date decides)" bind:value={inputs.rounding}
        oninput={() => typed('rounding')} onkeydown={(e) => erasing(e, 'rounding')} />
      <input data-testid="setting-rounding-from" placeholder="from: the sheet's today" bind:value={froms.rounding}
        oninput={() => typed('rounding')} onkeydown={(e) => erasing(e, 'rounding')} />
    </label>
    <label>
      Period numbering from (from then, claims opened are numbered within their period)
      <span data-testid="setting-period-numbering-from-current">{fig(current('period-numbering-from') ?? '')}</span>
      <input data-testid="setting-period-numbering-from" placeholder="blank: off" bind:value={inputs['period-numbering-from']}
        oninput={() => typed('period-numbering-from')} onkeydown={(e) => erasing(e, 'period-numbering-from')} />
    </label>
    <label>
      Entry date (while set, the date of a new claim left blank)
      <span data-testid="setting-entry-date-current">{fig(current('entry-date') ?? '')}</span>
      <input data-testid="setting-entry-date" placeholder="blank: off" bind:value={inputs['entry-date']}
        oninput={() => typed('entry-date')} onkeydown={(e) => erasing(e, 'entry-date')} />
    </label>
    <label>
      Grace days (an open period is closed once its to-date plus these days is before the sheet's today)
      <span data-testid="setting-grace-days-current">{fig(current('grace-days') ?? '')}</span>
      <input data-testid="setting-grace-days" inputmode="numeric" placeholder="blank: off" bind:value={inputs['grace-days']}
        oninput={() => typed('grace-days')} onkeydown={(e) => erasing(e, 'grace-days')} />
    </label>
    <label>
      Escalate after (a reminder this many days or more after the previous one escalates the claim, once)
      <span data-testid="setting-escalate-after-current">{fig(current('escalate-after') ?? '')}</span>
      <input data-testid="setting-escalate-after" inputmode="numeric" placeholder="blank: off" bind:value={inputs['escalate-after']}
        oninput={() => typed('escalate-after')} onkeydown={(e) => erasing(e, 'escalate-after')} />
    </label>
    <label>
      Review SLA (a REVIEW claim is late once its review day plus these days is before the sheet's today)
      <span data-testid="setting-review-sla-current">{fig(current('review-sla') ?? '')}</span>
      <input data-testid="setting-review-sla" inputmode="numeric" placeholder="blank: none" bind:value={inputs['review-sla']}
        oninput={() => typed('review-sla')} onkeydown={(e) => erasing(e, 'review-sla')} />
    </label>
    <label>
      Pending SLA (a PENDING claim is late once its pending day plus these days is before the sheet's today)
      <span data-testid="setting-pending-sla-current">{fig(current('pending-sla') ?? '')}</span>
      <input data-testid="setting-pending-sla" inputmode="numeric" placeholder="blank: none" bind:value={inputs['pending-sla']}
        oninput={() => typed('pending-sla')} onkeydown={(e) => erasing(e, 'pending-sla')} />
    </label>
    <label>
      Maximum open claims per person (opening a claim is refused once its person has this many OPEN or PENDING)
      <span data-testid="setting-max-open-current">{fig(current('max-open') ?? '')}</span>
      <input data-testid="setting-max-open" inputmode="numeric" placeholder="blank: none" bind:value={inputs['max-open']}
        oninput={() => typed('max-open')} onkeydown={(e) => erasing(e, 'max-open')} />
    </label>
    <label>
      Mid score threshold (with both thresholds set, a person at or above it is MID)
      <span data-testid="setting-score-mid-current">{fig(current('score-mid') ?? '')}</span>
      <input data-testid="setting-score-mid" inputmode="numeric" placeholder="blank: none" bind:value={inputs['score-mid']}
        oninput={() => typed('score-mid')} onkeydown={(e) => erasing(e, 'score-mid')} />
    </label>
    <label>
      High score threshold (with both thresholds set, a person at or above it is HIGH)
      <span data-testid="setting-score-high-current">{fig(current('score-high') ?? '')}</span>
      <input data-testid="setting-score-high" inputmode="numeric" placeholder="blank: none" bind:value={inputs['score-high']}
        oninput={() => typed('score-high')} onkeydown={(e) => erasing(e, 'score-high')} />
    </label>
    <label>
      Score log (while on, changing the sheet's today logs each person's score)
      <span data-testid="setting-score-log-current">{current('score-log') ?? ''}</span>
      <input data-testid="setting-score-log" placeholder="on, or blank: off" bind:value={inputs['score-log']}
        oninput={() => typed('score-log')} onkeydown={(e) => erasing(e, 'score-log')} />
    </label>
    <label>
      Fiscal year start month (1 to 12)
      <span data-testid="setting-fiscal-start-month-current">{fig(current('fiscal-start-month') ?? DEFAULT_FISCAL_START_MONTH)}</span>
      <input data-testid="setting-fiscal-start-month" inputmode="numeric" bind:value={inputs['fiscal-start-month']}
        oninput={() => typed('fiscal-start-month')} onkeydown={(e) => erasing(e, 'fiscal-start-month')} />
    </label>
    <label>
      Cap (the most a person's due-total can be)
      <span data-testid="setting-cap-current">{fig(current('cap') ?? '')}</span>
      <input data-testid="setting-cap" inputmode="decimal" placeholder="blank: no cap" bind:value={inputs.cap}
        oninput={() => typed('cap')} onkeydown={(e) => erasing(e, 'cap')} />
      <input data-testid="setting-cap-from" placeholder="from: the sheet's today" bind:value={froms.cap}
        oninput={() => typed('cap')} onkeydown={(e) => erasing(e, 'cap')} />
    </label>
    <label>
      Proof threshold (above it, a claim needs a proof to be settled)
      <span data-testid="setting-proof-threshold-current">{fig(current('proof-threshold') ?? '')}</span>
      <input data-testid="setting-proof-threshold" inputmode="decimal" placeholder="blank: none" bind:value={inputs['proof-threshold']}
        oninput={() => typed('proof-threshold')} onkeydown={(e) => erasing(e, 'proof-threshold')} />
      <input data-testid="setting-proof-threshold-from" placeholder="from: the sheet's today" bind:value={froms['proof-threshold']}
        oninput={() => typed('proof-threshold')} onkeydown={(e) => erasing(e, 'proof-threshold')} />
    </label>
    {#each GRADE_PROOF_THRESHOLD_KEYS as key (key)}
      <label>
        Grade {key.slice('proof-threshold-'.length)} proof threshold
        <span data-testid="setting-{key}-current">{fig(current(key) ?? '')}</span>
        <input data-testid="setting-{key}" inputmode="decimal" placeholder="blank: the sheet's"
          bind:value={inputs[key]} oninput={() => typed(key)} onkeydown={(e) => erasing(e, key)} />
        <input data-testid="setting-{key}-from" placeholder="from: the sheet's today" bind:value={froms[key]}
          oninput={() => typed(key)} onkeydown={(e) => erasing(e, key)} />
      </label>
    {/each}
    <label>
      Note threshold (above it, a claim needs a note to be opened)
      <span data-testid="setting-note-threshold-current">{fig(current('note-threshold') ?? '')}</span>
      <input data-testid="setting-note-threshold" inputmode="decimal" placeholder="blank: none" bind:value={inputs['note-threshold']}
        oninput={() => typed('note-threshold')} onkeydown={(e) => erasing(e, 'note-threshold')} />
      <input data-testid="setting-note-threshold-from" placeholder="from: the sheet's today" bind:value={froms['note-threshold']}
        oninput={() => typed('note-threshold')} onkeydown={(e) => erasing(e, 'note-threshold')} />
    </label>
    <label>
      Review threshold (above it, an opened claim waits for a steward's review)
      <span data-testid="setting-review-threshold-current">{fig(current('review-threshold') ?? '')}</span>
      <input data-testid="setting-review-threshold" inputmode="decimal" placeholder="blank: none" bind:value={inputs['review-threshold']}
        oninput={() => typed('review-threshold')} onkeydown={(e) => erasing(e, 'review-threshold')} />
      <input data-testid="setting-review-threshold-from" placeholder="from: the sheet's today" bind:value={froms['review-threshold']}
        oninput={() => typed('review-threshold')} onkeydown={(e) => erasing(e, 'review-threshold')} />
    </label>
    <label>
      Pot (shared out among a balanced pool's members)
      <span data-testid="setting-pot-current">{fig(current('pot') ?? '')}</span>
      <input data-testid="setting-pot" inputmode="decimal" placeholder="blank: none" bind:value={inputs.pot}
        oninput={() => typed('pot')} onkeydown={(e) => erasing(e, 'pot')} />
    </label>
    <label>
      Alert threshold (a person whose due-total goes above it is alerted)
      <span data-testid="setting-alert-threshold-current">{fig(current('alert-threshold') ?? '')}</span>
      <input data-testid="setting-alert-threshold" inputmode="decimal" placeholder="blank: off" bind:value={inputs['alert-threshold']}
        oninput={() => typed('alert-threshold')} onkeydown={(e) => erasing(e, 'alert-threshold')} />
    </label>
    <label>
      Proof kinds (above the proof threshold, a claim needs a proof of each to be settled; comma separated)
      <span data-testid="setting-proof-kinds-current">{fig(current('proof-kinds') ?? '')}</span>
      <input data-testid="setting-proof-kinds" placeholder="blank: none" bind:value={inputs['proof-kinds']}
        oninput={() => typed('proof-kinds')} onkeydown={(e) => erasing(e, 'proof-kinds')} />
    </label>
    <label>
      Default grade (a person the quick-add bar adds, or an import line with no grade, gets it)
      <span data-testid="setting-default-grade-current">{current('default-grade') ?? ''}</span>
      <input data-testid="setting-default-grade" placeholder="blank: A" bind:value={inputs['default-grade']}
        oninput={() => typed('default-grade')} onkeydown={(e) => erasing(e, 'default-grade')} />
    </label>
    <label>
      Parent sheet (its rates fill in where this sheet has none)
      <span data-testid="setting-parent-current">{fig(current('parent') ?? '')}</span>
      <input data-testid="setting-parent" placeholder="blank: none" bind:value={inputs.parent}
        oninput={() => typed('parent')} onkeydown={(e) => erasing(e, 'parent')} />
    </label>
    <fieldset>
      <legend>Permissions (the roles that may take each action, comma separated)</legend>
      {#each PERM_KEYS as key (key)}
        <label>
          {key.slice('perm-'.length)}
          <span data-testid="setting-{key}-current">{fig(current(key) ?? '')}</span>
          <input data-testid="setting-{key}" placeholder="blank: {STANDING_PERMS[key]}"
            bind:value={inputs[key]} oninput={() => typed(key)} onkeydown={(e) => erasing(e, key)} />
        </label>
      {/each}
    </fieldset>
    <button type="submit" data-testid="settings-save" disabled={saving}>Save settings</button>
    {#if error}<p data-testid="settings-error" role="alert">{error}</p>{/if}
  </form>
</section>
