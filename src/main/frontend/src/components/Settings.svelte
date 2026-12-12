<script lang="ts">
  import { settings, saveSetting, setRole, LIMIT, FLOOR, TERMS, LATE_PCT, POLICY_DATE, PERIOD_NUMBERING_FROM, ROLES } from '../state/settings.svelte';

  let clerkLimit = $state('');
  let floor = $state('');
  let terms = $state('');
  let latePct = $state('');
  let policyDate = $state('');
  let periodNumberingFrom = $state('');
  // The fields typed in since the last save: only those are saved.
  let changed = { clerkLimit: false, floor: false, terms: false, latePct: false, policyDate: false, periodNumberingFrom: false };
  let settingsError = $state('');
  let user = $state('');
  let role = $state('');
  let roleError = $state('');
  // A submit waiting for its answer, per form: another submit meanwhile is ignored.
  let settingsBusy = false;
  let roleBusy = false;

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
    if (changed.clerkLimit && !LIMIT.test(limit)) {
      settingsError = 'Type a clerk limit of 0.00 or more, with up to two decimals, or leave it blank for no limit.';
      return;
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
    settingsBusy = true;
    try {
      if (changed.clerkLimit) {
        await saveSetting('clerk-limit', limit);
        changed.clerkLimit = false;
      }
      if (changed.floor) {
        await saveSetting('floor', f);
        changed.floor = false;
      }
      if (changed.terms) {
        await saveSetting('terms', t);
        changed.terms = false;
      }
      if (changed.latePct) {
        await saveSetting('late-pct', lp);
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
    } catch {
      settingsError = 'Could not save the settings.';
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
      roleError = `The role must be ${ROLES.join(' or ')}.`;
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
</script>

<section data-testid="settings">
  <h2>Settings</h2>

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
    <span>In force: <strong data-testid="setting-clerk-limit-current">{settings.values['clerk-limit'] ?? ''}</strong></span>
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
    <span>In force: <strong data-testid="setting-floor-current">{settings.values['floor'] ?? ''}</strong></span>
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
    <span>In force: <strong data-testid="setting-terms-current">{settings.values['terms'] ?? ''}</strong></span>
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
    <span>In force: <strong data-testid="setting-late-pct-current">{settings.values['late-pct'] ?? ''}</strong></span>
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
    <span>In force: <strong data-testid="setting-policy-date-current">{settings.values['policy-date'] ?? ''}</strong></span>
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
    <span>In force: <strong data-testid="setting-period-numbering-from-current">{settings.values['period-numbering-from'] ?? ''}</strong></span>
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
</section>
