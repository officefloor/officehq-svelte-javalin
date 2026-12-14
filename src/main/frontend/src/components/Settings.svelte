<script lang="ts">
  import { DEFAULT_FLOOR, DEFAULT_LATE_PCT, DEFAULT_TERMS, GRADE_TERMS_KEYS, saveSetting, settings, validSetting, type SettingKey } from '../settings.svelte';

  let { sheet }: { sheet: string } = $props();

  // Each field starts at the value in force; saving writes only the fields typed into since.
  let inputs = $state<Record<SettingKey, string>>({ 'clerk-limit': '', floor: DEFAULT_FLOOR, terms: DEFAULT_TERMS, 'terms-A': '', 'terms-B': '', 'terms-C': '', 'late-pct': DEFAULT_LATE_PCT, 'policy-date': '', 'period-numbering-from': '', cap: '' });
  let edited = $state<Record<SettingKey, boolean>>({ 'clerk-limit': false, floor: false, terms: false, 'terms-A': false, 'terms-B': false, 'terms-C': false, 'late-pct': false, 'policy-date': false, 'period-numbering-from': false, cap: false });
  let error = $state('');
  let saving = $state(false);

  const MESSAGES: Record<SettingKey, string> = {
    'clerk-limit': 'A clerk limit is an amount 0.00 or more with up to two decimals, or blank for no limit.',
    floor: 'A floor is an amount 0.00 or more with up to two decimals.',
    terms: 'Terms are a whole number of days, 0 or more.',
    'terms-A': 'Grade A terms are a whole number of days, 0 or more, or blank for the sheet\'s terms.',
    'terms-B': 'Grade B terms are a whole number of days, 0 or more, or blank for the sheet\'s terms.',
    'terms-C': 'Grade C terms are a whole number of days, 0 or more, or blank for the sheet\'s terms.',
    'late-pct': 'A late percent is a percent 0.00 or more with up to two decimals.',
    'policy-date': 'A policy date is a date yyyy-mm-dd, or blank for the sheet\'s today.',
    'period-numbering-from': 'Period numbering from is a date yyyy-mm-dd, or blank for off.',
    cap: 'A cap is an amount 0.00 or more with up to two decimals, or blank for no cap.',
  };

  const DEFAULTS: Record<SettingKey, string> = {
    'clerk-limit': '',
    floor: DEFAULT_FLOOR,
    terms: DEFAULT_TERMS,
    'terms-A': '',
    'terms-B': '',
    'terms-C': '',
    'late-pct': DEFAULT_LATE_PCT,
    'policy-date': '',
    'period-numbering-from': '',
    cap: '',
  };

  /** Show the values in force (on load, and after each save). */
  $effect(() => {
    inputs = {
      'clerk-limit': settings.values['clerk-limit'] ?? '',
      floor: settings.values.floor ?? DEFAULT_FLOOR,
      terms: settings.values.terms ?? DEFAULT_TERMS,
      'terms-A': settings.values['terms-A'] ?? '',
      'terms-B': settings.values['terms-B'] ?? '',
      'terms-C': settings.values['terms-C'] ?? '',
      'late-pct': settings.values['late-pct'] ?? DEFAULT_LATE_PCT,
      'policy-date': settings.values['policy-date'] ?? '',
      'period-numbering-from': settings.values['period-numbering-from'] ?? '',
      cap: settings.values.cap ?? '',
    };
    edited = { 'clerk-limit': false, floor: false, terms: false, 'terms-A': false, 'terms-B': false, 'terms-C': false, 'late-pct': false, 'policy-date': false, 'period-numbering-from': false, cap: false };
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
    const bad = keys.find((k, i) => !validSetting(k, values[i]));
    if (bad) {
      error = MESSAGES[bad];
      return;
    }
    saving = true;
    try {
      for (const [i, k] of keys.entries()) {
        await saveSetting(sheet, k, values[i]);
        edited[k] = false;
        inputs[k] = settings.values[k] ?? DEFAULTS[k];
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
  <form data-testid="settings-form" onsubmit={submit}>
    <label>
      Clerk limit
      <span data-testid="setting-clerk-limit-current">{settings.values['clerk-limit'] ?? ''}</span>
      <input data-testid="setting-clerk-limit" inputmode="decimal" placeholder="blank: no limit"
        bind:value={inputs['clerk-limit']} oninput={() => typed('clerk-limit')} onkeydown={(e) => erasing(e, 'clerk-limit')} />
    </label>
    <label>
      Floor
      <span data-testid="setting-floor-current">{settings.values.floor ?? DEFAULT_FLOOR}</span>
      <input data-testid="setting-floor" inputmode="decimal" bind:value={inputs.floor} oninput={() => typed('floor')} onkeydown={(e) => erasing(e, 'floor')} />
    </label>
    <label>
      Terms (days)
      <span data-testid="setting-terms-current">{settings.values.terms ?? DEFAULT_TERMS}</span>
      <input data-testid="setting-terms" inputmode="numeric" bind:value={inputs.terms} oninput={() => typed('terms')} onkeydown={(e) => erasing(e, 'terms')} />
    </label>
    {#each GRADE_TERMS_KEYS as key (key)}
      <label>
        Grade {key.slice('terms-'.length)} terms (days)
        <span data-testid="setting-{key}-current">{settings.values[key] ?? ''}</span>
        <input data-testid="setting-{key}" inputmode="numeric" placeholder="blank: the sheet's terms"
          bind:value={inputs[key]} oninput={() => typed(key)} onkeydown={(e) => erasing(e, key)} />
      </label>
    {/each}
    <label>
      Late percent (per 30 days overdue)
      <span data-testid="setting-late-pct-current">{settings.values['late-pct'] ?? DEFAULT_LATE_PCT}</span>
      <input data-testid="setting-late-pct" inputmode="decimal" bind:value={inputs['late-pct']}
        oninput={() => typed('late-pct')} onkeydown={(e) => erasing(e, 'late-pct')} />
    </label>
    <label>
      Policy date (before it rounds half up, on or after half to even)
      <span data-testid="setting-policy-date-current">{settings.values['policy-date'] ?? ''}</span>
      <input data-testid="setting-policy-date" placeholder="blank: the sheet's today" bind:value={inputs['policy-date']}
        oninput={() => typed('policy-date')} onkeydown={(e) => erasing(e, 'policy-date')} />
    </label>
    <label>
      Period numbering from (from then, claims opened are numbered within their period)
      <span data-testid="setting-period-numbering-from-current">{settings.values['period-numbering-from'] ?? ''}</span>
      <input data-testid="setting-period-numbering-from" placeholder="blank: off" bind:value={inputs['period-numbering-from']}
        oninput={() => typed('period-numbering-from')} onkeydown={(e) => erasing(e, 'period-numbering-from')} />
    </label>
    <label>
      Cap (the most a person's due-total can be)
      <span data-testid="setting-cap-current">{settings.values.cap ?? ''}</span>
      <input data-testid="setting-cap" inputmode="decimal" placeholder="blank: no cap" bind:value={inputs.cap}
        oninput={() => typed('cap')} onkeydown={(e) => erasing(e, 'cap')} />
    </label>
    <button type="submit" data-testid="settings-save" disabled={saving}>Save settings</button>
    {#if error}<p data-testid="settings-error" role="alert">{error}</p>{/if}
  </form>
</section>
