<script lang="ts">
  import { settings, setRole, saveSettings, ROLES, LIMIT, DAYS, DATE, type Role } from '../settings.svelte';
  import { PCT } from '../rates.svelte';
  import { GRADES, type Grade } from '../people.svelte';

  let roleUser = $state('');
  let roleValue = $state('');
  let roleError = $state('');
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
  let latePct = $state('');
  let policyDate = $state('');
  let periodNumberingFrom = $state('');
  let touched = $state({ limit: false, floor: false, cap: false, terms: false, latePct: false, policyDate: false, periodNumberingFrom: false });
  $effect(() => {
    const inForce = settings.clerkLimit ?? '';
    if (!touched.limit) limit = inForce;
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
    const inForce = settings.latePct;
    if (!touched.latePct) latePct = inForce;
  });
  $effect(() => {
    const inForce = settings.policyDate;
    if (!touched.policyDate) policyDate = inForce;
  });
  $effect(() => {
    const inForce = settings.periodNumberingFrom;
    if (!touched.periodNumberingFrom) periodNumberingFrom = inForce;
  });
  let settingsError = $state('');
  // A submit still waiting for its answer: a second submit of the same form meanwhile is ignored.
  const pending = { role: false, settings: false };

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
    if (!(ROLES as string[]).includes(role)) {
      roleError = 'The role must be clerk or steward.';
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

  async function submitSettings(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (pending.settings) return;
    settingsError = '';
    const values: { clerkLimit?: string; floor?: string; cap?: string; terms?: string; 'terms-A'?: string; 'terms-B'?: string; 'terms-C'?: string; latePct?: string; policyDate?: string; periodNumberingFrom?: string } = {};
    if (touched.limit) {
      const value = limit.trim();
      if (value && !LIMIT.test(value)) {
        settingsError = 'The clerk limit must be 0.00 or more, with up to two decimals.';
        return;
      }
      values.clerkLimit = value;
    }
    if (touched.floor) {
      const value = floor.trim();
      if (value && !LIMIT.test(value)) {
        settingsError = 'The floor must be 0.00 or more, with up to two decimals.';
        return;
      }
      values.floor = value;
    }
    if (touched.cap) {
      const value = cap.trim();
      if (value && !LIMIT.test(value)) {
        settingsError = 'The cap must be 0.00 or more, with up to two decimals.';
        return;
      }
      values.cap = value;
    }
    if (touched.terms) {
      const value = terms.trim();
      if (value && !DAYS.test(value)) {
        settingsError = 'The terms must be a whole number of days, 0 or more.';
        return;
      }
      values.terms = value;
    }
    for (const g of GRADES) {
      if (!gradeTermsTouched[g]) continue;
      const value = gradeTerms[g].trim();
      if (value && !DAYS.test(value)) {
        settingsError = `The terms of grade ${g} must be a whole number of days, 0 or more.`;
        return;
      }
      values[`terms-${g}`] = value;
    }
    if (touched.latePct) {
      const value = latePct.trim();
      if (value && !PCT.test(value)) {
        settingsError = 'The late percent must be 0.00 or more, with up to two decimals.';
        return;
      }
      values.latePct = value;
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
    pending.settings = true;
    try {
      await saveSettings(values);
      touched = { limit: false, floor: false, cap: false, terms: false, latePct: false, policyDate: false, periodNumberingFrom: false };
      gradeTermsTouched = { A: false, B: false, C: false };
    } catch {
      settingsError = 'Could not save the settings.';
    } finally {
      pending.settings = false;
    }
  }
</script>

<section data-testid="settings">
  <h2>Settings</h2>
  <form data-testid="settings-form" onsubmit={submitSettings} oninput={() => (settingsError = '')}>
    <label>Clerk limit
      <input data-testid="setting-clerk-limit" inputmode="decimal" placeholder="no limit" bind:value={limit}
        onfocus={() => (touched.limit = true)} oninput={() => (touched.limit = true)} />
    </label>
    <span>In force: <strong data-testid="setting-clerk-limit-current">{settings.clerkLimit ?? ''}</strong></span>
    <label>Floor
      <input data-testid="setting-floor" inputmode="decimal" placeholder="1.00" bind:value={floor}
        onfocus={() => (touched.floor = true)} oninput={() => (touched.floor = true)} />
    </label>
    <span>In force: <strong data-testid="setting-floor-current">{settings.floor}</strong></span>
    <label>Cap
      <input data-testid="setting-cap" inputmode="decimal" placeholder="no cap" bind:value={cap}
        onfocus={() => (touched.cap = true)} oninput={() => (touched.cap = true)} />
    </label>
    <span>In force: <strong data-testid="setting-cap-current">{settings.cap ?? ''}</strong></span>
    <label>Terms (days)
      <input data-testid="setting-terms" inputmode="numeric" placeholder="14" bind:value={terms}
        onfocus={() => (touched.terms = true)} oninput={() => (touched.terms = true)} />
    </label>
    <span>In force: <strong data-testid="setting-terms-current">{settings.terms}</strong></span>
    {#each GRADES as g (g)}
      <label>Terms of grade {g} (days)
        <input data-testid="setting-terms-{g}" inputmode="numeric" placeholder="the sheet's terms" bind:value={gradeTerms[g]}
          onfocus={() => (gradeTermsTouched[g] = true)} oninput={() => (gradeTermsTouched[g] = true)} />
      </label>
      <span>Own terms: <strong data-testid="setting-terms-{g}-current">{settings.gradeTerms[g] ?? ''}</strong></span>
    {/each}
    <label>Late percent
      <input data-testid="setting-late-pct" inputmode="decimal" placeholder="0.00" bind:value={latePct}
        onfocus={() => (touched.latePct = true)} oninput={() => (touched.latePct = true)} />
    </label>
    <span>In force: <strong data-testid="setting-late-pct-current">{settings.latePct}</strong></span>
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
    <button type="submit" data-testid="settings-save">Save settings</button>
    {#if settingsError}<p data-testid="settings-error" role="alert">{settingsError}</p>{/if}
  </form>

  <h3>Roles</h3>
  <form data-testid="role-form" onsubmit={submitRole} oninput={() => (roleError = '')}>
    <label>User <input data-testid="role-form-user" bind:value={roleUser} /></label>
    <label>Role <input data-testid="role-form-role" list="role-options" placeholder="clerk or steward" bind:value={roleValue} /></label>
    <datalist id="role-options">
      {#each ROLES as r (r)}<option value={r}></option>{/each}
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
</section>
