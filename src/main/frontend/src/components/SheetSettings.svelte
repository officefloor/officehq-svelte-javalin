<script lang="ts">
  import { session } from '../session.svelte';
  import { people, type Grade, type Settings } from '../people.svelte';
  import { postJson } from '../api/http';

  const LIMIT = /^\d{1,12}(\.\d{1,2})?$/;
  const ROLES = ['clerk', 'steward'];

  let clerkLimit = $state('');
  let floor = $state('');
  let cap = $state('');
  let capTouched = $state(false);
  // The settings typed into since the last save: only those are saved.
  let limitTouched = $state(false);
  let floorTouched = $state(false);
  let terms = $state('');
  let termsTouched = $state(false);
  // Each grade's own terms as typed; blank clears them (the grade then uses the sheet's terms).
  const GRADES: Grade[] = ['A', 'B', 'C'];
  let gradeTerms = $state<Record<Grade, string>>({ A: '', B: '', C: '' });
  let gradeTouched = $state<Record<Grade, boolean>>({ A: false, B: false, C: false });
  let latePct = $state('');
  let lateTouched = $state(false);
  let policyDate = $state('');
  let policyTouched = $state(false);
  let numberingFrom = $state('');
  let numberingTouched = $state(false);
  // The date setting last focused since the last save, even without a keystroke (blanking an
  // already blank field types nothing): with nothing typed into, that is the one saved.
  let lastFocused = $state<'policy' | 'numbering' | 'cap' | null>(null);
  let settingsError = $state('');
  let savingSettings = $state(false);

  let roleUser = $state('');
  let roleValue = $state('');
  let roleError = $state('');
  let savingRole = $state(false);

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
    const anyGradeTouched = GRADES.some((g) => gradeTouched[g]);
    const othersTouched = limitTouched || floorTouched || termsTouched || lateTouched || anyGradeTouched;
    // The cap is saved when typed into, or when it was the field last focused while no other
    // setting was typed into (blanking an already blank field types nothing).
    const capChanged = capTouched || (!othersTouched && !policyTouched && !numberingTouched && lastFocused === 'cap');
    // The period numbering from date is saved likewise: when typed into, or when it differs from
    // the one saved while no other setting was typed into.
    const numberingChanged = numberingTouched
      || (!othersTouched && !capChanged && !policyTouched && lastFocused !== 'policy'
        && (lastFocused === 'numbering' || numbering !== people.settings.periodNumberingFrom));
    const policyChanged = policyTouched
      || (!othersTouched && !capChanged && !numberingTouched && lastFocused !== 'numbering'
        && (lastFocused === 'policy' || policy !== people.settings.policyDate));
    const both = !othersTouched && !capChanged && !policyChanged && !numberingChanged;
    const body: { clerkLimit?: string; floor?: string; terms?: string; latePct?: string; policyDate?: string; periodNumberingFrom?: string; cap?: string; gradeTerms?: Partial<Record<Grade, string>> } = {};
    if (limitTouched || both) {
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
    savingSettings = true;
    try {
      people.settings = await postJson<Settings>(`${base()}/settings`, body);
      limitTouched = false;
      floorTouched = false;
      termsTouched = false;
      gradeTouched = { A: false, B: false, C: false };
      lateTouched = false;
      capTouched = false;
      policyTouched = false;
      numberingTouched = false;
      lastFocused = null;
    } catch {
      settingsError = 'The settings could not be saved.';
    } finally {
      savingSettings = false;
    }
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
    if (!ROLES.includes(role)) {
      roleError = 'The role must be clerk or steward.';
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
</script>

<section data-testid="settings">
  <h2>Settings</h2>
  <form data-testid="settings-form" onsubmit={saveSettings}>
    <p>Clerk limit <strong data-testid="setting-clerk-limit-current">{people.settings.clerkLimit ?? ''}</strong></p>
    <label>
      Clerk limit (blank for no limit)
      <input data-testid="setting-clerk-limit" bind:value={clerkLimit}
        oninput={() => { settingsError = ''; limitTouched = true; }} />
    </label>
    <p>Floor <strong data-testid="setting-floor-current">{people.settings.floor}</strong></p>
    <label>
      Floor (the least a claim's live due can be)
      <input data-testid="setting-floor" bind:value={floor}
        oninput={() => { settingsError = ''; floorTouched = true; }} />
    </label>
    <p>Terms (days) <strong data-testid="setting-terms-current">{people.settings.terms}</strong></p>
    <label>
      Terms (days a claim is due within)
      <input data-testid="setting-terms" bind:value={terms}
        oninput={() => { settingsError = ''; termsTouched = true; }} />
    </label>
    {#each GRADES as g (g)}
      <p>Terms of grade {g} (days) <strong data-testid="setting-terms-{g}-current">{people.settings.gradeTerms[g] ?? ''}</strong>
        {#if people.settings.gradeTerms[g] === undefined}(uses the sheet's terms){/if}</p>
      <label>
        Terms of grade {g} (blank for the sheet's terms)
        <input data-testid="setting-terms-{g}" bind:value={gradeTerms[g]}
          oninput={() => { settingsError = ''; gradeTouched[g] = true; }} />
      </label>
    {/each}
    <p>Late percent <strong data-testid="setting-late-pct-current">{people.settings.latePct}</strong></p>
    <label>
      Late percent (of an overdue claim's figure, for every full 30 days overdue)
      <input data-testid="setting-late-pct" bind:value={latePct}
        oninput={() => { settingsError = ''; lateTouched = true; }} />
    </label>
    <p>Cap <strong data-testid="setting-cap-current">{people.settings.cap ?? ''}</strong></p>
    <label>
      Cap (the most a person's due-total can be; blank for no cap)
      <input data-testid="setting-cap" bind:value={cap}
        onfocus={() => (lastFocused = 'cap')}
        oninput={() => { settingsError = ''; capTouched = true; }} />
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
      Period numbering from (claims opened on or after it are numbered within their period; blank for off)
      <input data-testid="setting-period-numbering-from" bind:value={numberingFrom}
        onfocus={() => (lastFocused = 'numbering')}
        oninput={() => { settingsError = ''; numberingTouched = true; }} />
    </label>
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
          <td data-testid="role-value">{r.role}</td>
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
      <datalist id="role-options">{#each ROLES as r (r)}<option value={r}></option>{/each}</datalist>
    </label>
    <button type="submit" data-testid="role-form-submit" disabled={savingRole}>Set role</button>
    {#if roleError}<p data-testid="role-form-error">{roleError}</p>{/if}
  </form>
</section>
