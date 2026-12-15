<script lang="ts">
  import { settings, setRole, setClerkLimit, setFloor, setCap, setTerms, setLatePct, setPolicyDate, setPeriodNumberingFrom, setGradeTerms, ROLES, LIMIT, DAYS, POLICY_DATE, type Role } from '../settings.svelte';
  import { GRADES } from '../people.svelte';

  let limit = $state('');
  let floor = $state('');
  let cap = $state('');
  let terms = $state('');
  let latePct = $state('');
  let policyDate = $state('');
  let periodNumberingFrom = $state('');
  // Each grade's own terms as typed; blank means the grade uses the sheet's terms.
  let gradeTerms = $state<Record<string, string>>({});
  const gradeEdited: Record<string, boolean> = {};
  $effect(() => {
    for (const g of GRADES) {
      const current = settings.gradeTerms[g] ?? '';
      if (!gradeEdited[g]) gradeTerms[g] = current;
    }
  });
  // The settings typed into since the last save: only these are saved, so saving one leaves the other as it is.
  const edited = { limit: false, floor: false, cap: false, terms: false, latePct: false, policyDate: false, periodNumberingFrom: false };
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
    const current = settings.policyDate;
    if (!edited.policyDate) policyDate = current;
  });
  $effect(() => {
    const current = settings.periodNumberingFrom;
    if (!edited.periodNumberingFrom) periodNumberingFrom = current;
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
  const busy = { settings: false, role: false };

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
    for (const g of GRADES) {
      if (gradeEdited[g] && (gradeTerms[g] ?? '').trim() !== '' && !DAYS.test((gradeTerms[g] ?? '').trim())) {
        settingsError = `Type grade ${g}'s terms as a whole number of days, 0 or more, or leave it blank for the sheet's terms.`;
        return;
      }
    }
    busy.settings = true;
    try {
      if (edited.limit) {
        await setClerkLimit(value);
        edited.limit = false;
      }
      if (edited.floor) {
        await setFloor(floorValue);
        edited.floor = false;
      }
      if (edited.cap) {
        await setCap(capValue);
        edited.cap = false;
      }
      if (edited.terms) {
        await setTerms(termsValue);
        edited.terms = false;
      }
      for (const g of GRADES) {
        if (gradeEdited[g]) {
          await setGradeTerms(g, (gradeTerms[g] ?? '').trim());
          gradeEdited[g] = false;
        }
      }
      if (edited.latePct) {
        await setLatePct(latePctValue);
        edited.latePct = false;
      }
      if (edited.policyDate) {
        await setPolicyDate(policyDateValue);
        edited.policyDate = false;
      }
      if (edited.periodNumberingFrom) {
        await setPeriodNumberingFrom(periodNumberingFromValue);
        edited.periodNumberingFrom = false;
      }
    } catch {
      settingsError = 'The settings could not be saved.';
    } finally {
      busy.settings = false;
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
</script>

<section data-testid="settings">
  <h2>Settings</h2>
  <form data-testid="settings-form" onsubmit={saveSettings}>
    <label>
      Clerk limit
      <input data-testid="setting-clerk-limit" inputmode="decimal" bind:value={limit} oninput={() => ((settingsError = ''), (edited.limit = true))} onkeydown={editKey('limit')} />
    </label>
    <label>
      Floor
      <input data-testid="setting-floor" inputmode="decimal" bind:value={floor} oninput={() => ((settingsError = ''), (edited.floor = true))} onkeydown={editKey('floor')} />
    </label>
    <label>
      Cap
      <input data-testid="setting-cap" inputmode="decimal" placeholder="blank: none" bind:value={cap} oninput={() => ((settingsError = ''), (edited.cap = true))} onkeydown={editKey('cap')} />
    </label>
    <label>
      Terms (days)
      <input data-testid="setting-terms" inputmode="numeric" bind:value={terms} oninput={() => ((settingsError = ''), (edited.terms = true))} onkeydown={editKey('terms')} />
    </label>
    {#each GRADES as g (g)}
      <label>
        Terms for grade {g} (days)
        <input data-testid="setting-terms-{g}" inputmode="numeric" placeholder="blank: the sheet's terms" bind:value={gradeTerms[g]}
          oninput={() => ((settingsError = ''), (gradeEdited[g] = true))}
          onkeydown={(event) => { if (event.key === 'Delete' || event.key === 'Backspace' || event.key.length === 1) { settingsError = ''; gradeEdited[g] = true; } }} />
      </label>
    {/each}
    <label>
      Late percent
      <input data-testid="setting-late-pct" inputmode="decimal" bind:value={latePct} oninput={() => ((settingsError = ''), (edited.latePct = true))} onkeydown={editKey('latePct')} />
    </label>
    <label>
      Policy date
      <input data-testid="setting-policy-date" placeholder="YYYY-MM-DD (blank: today)" bind:value={policyDate} oninput={() => ((settingsError = ''), (edited.policyDate = true))} onkeydown={editKey('policyDate')} />
    </label>
    <label>
      Period numbering from
      <input data-testid="setting-period-numbering-from" placeholder="YYYY-MM-DD (blank: off)" bind:value={periodNumberingFrom} oninput={() => ((settingsError = ''), (edited.periodNumberingFrom = true))} onkeydown={editKey('periodNumberingFrom')} />
    </label>
    <button type="submit" data-testid="settings-save">Save settings</button>
    {#if settingsError}<p data-testid="settings-error" role="alert">{settingsError}</p>{/if}
  </form>
  <p>Clerk limit in force: <strong data-testid="setting-clerk-limit-current">{settings.clerkLimit ?? ''}</strong></p>
  <p>Floor in force: <strong data-testid="setting-floor-current">{settings.floor}</strong></p>
  <p>Cap in force: <strong data-testid="setting-cap-current">{settings.cap ?? ''}</strong>{#if settings.cap === null} (none){/if}</p>
  <p>A person's due-total is at most the cap; what their figures add up to above it shows as their excess.</p>
  <p>Terms in force: <strong data-testid="setting-terms-current">{settings.terms}</strong> days</p>
  {#each GRADES as g (g)}
    <p>Grade {g} terms: <strong data-testid="setting-terms-{g}-current">{settings.gradeTerms[g] ?? ''}</strong>{#if settings.gradeTerms[g] === undefined} (the sheet's terms){/if}</p>
  {/each}
  <p>A claim's due-by is fixed when it is created: its date plus the terms of its person's grade on that date.</p>
  <p>Late percent in force: <strong data-testid="setting-late-pct-current">{settings.latePct}</strong></p>
  <p>Policy date: <strong data-testid="setting-policy-date-current">{settings.policyDate}</strong>{#if settings.policyDate === ''} (the sheet's today){/if}</p>
  <p>A claim dated before the policy date rounds half up; on or after it, half to even.</p>
  <p>Period numbering from: <strong data-testid="setting-period-numbering-from-current">{settings.periodNumberingFrom}</strong>{#if settings.periodNumberingFrom === ''} (off){/if}</p>
  <p>From that date on, a claim opened is numbered within its period (P1-1, P1-2, …; X-1 for a claim in no period).</p>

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
</section>
