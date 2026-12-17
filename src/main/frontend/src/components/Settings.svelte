<script lang="ts">
  import { getJson, postJson } from '../api/http';

  // The sheet's settings (the clerk limit, the floor and the terms) and the roles assigned to user names. A
  // name with no role listed is a clerk. `loaded` changes on every sheet load, so the settings are
  // re-read. `floor` is bound by the owner: the least a claim's live due may be. `terms` is bound
  // too: the days after a claim's date by which it is due.
  let {
    sheetId,
    loaded,
    floor = $bindable('1.00'),
    terms = $bindable(14),
  }: { sheetId: string; loaded: number; floor?: string; terms?: number } = $props();

  type Role = { user: string; role: string };
  type Settings = { clerkLimit: string | null; floor: string; terms: number; roles: Role[] };

  const ROLES = ['clerk', 'steward'];
  const LIMIT = /^\d{1,12}(\.\d{1,2})?$/;
  const DAYS = /^\d{1,5}$/;

  let clerkLimit = $state<string | null>(null);
  let roles = $state<Role[]>([]);
  // The inputs show the values in force once loaded; saving sends each setting that was typed in
  // or that differs from the value in force.
  let limitInput = $state('');
  let limitTouched = false;
  let floorInput = $state('');
  let floorTouched = false;
  let termsInput = $state('');
  let termsTouched = false;
  let settingsError = $state('');
  let settingsSaving = $state(false);
  let roleUser = $state('');
  let roleValue = $state('');
  let roleError = $state('');
  let roleSaving = $state(false);

  const base = $derived(`/api/sheets/${encodeURIComponent(sheetId)}`);

  $effect(() => {
    const path = base;
    void loaded;
    let current = true;
    clerkLimit = null;
    roles = [];
    limitInput = '';
    floorInput = '';
    limitTouched = false;
    floorTouched = false;
    termsInput = '';
    termsTouched = false;
    settingsError = '';
    roleError = '';
    getJson<Settings>(`${path}/settings`)
      .then((s) => {
        if (current) {
          clerkLimit = s.clerkLimit;
          floor = s.floor;
          terms = s.terms;
          roles = s.roles;
          if (!limitTouched) limitInput = s.clerkLimit ?? '';
          if (!floorTouched) floorInput = s.floor;
          if (!termsTouched) termsInput = String(s.terms);
        }
      })
      .catch(() => {
        if (current) settingsError = 'The settings could not be loaded.';
      });
    return () => {
      current = false;
    };
  });

  async function saveSettings(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (settingsSaving) return;
    settingsError = '';
    const limit = limitInput.trim();
    const floorValue = floorInput.trim();
    if (limit !== '' && !LIMIT.test(limit)) {
      settingsError = 'Type the clerk limit as a number with up to two decimals, or leave it blank for no limit.';
      return;
    }
    if (!LIMIT.test(floorValue) && (floorTouched || floorValue !== '')) {
      settingsError = 'Type the floor as a number with up to two decimals.';
      return;
    }
    const termsValue = termsInput.trim();
    if (!DAYS.test(termsValue) && (termsTouched || termsValue !== '')) {
      settingsError = 'Type the terms as a whole number of days.';
      return;
    }
    const changes: { key: string; value: string }[] = [];
    if (limitTouched || limit !== (clerkLimit ?? '')) changes.push({ key: 'clerk-limit', value: limit });
    if (floorValue !== '' && (floorTouched || floorValue !== floor)) changes.push({ key: 'floor', value: floorValue });
    if (termsValue !== '' && (termsTouched || Number(termsValue) !== terms)) changes.push({ key: 'terms', value: termsValue });
    const path = base;
    settingsSaving = true;
    try {
      for (const change of changes) {
        const saved = await postJson<{ key: string; value: string }>(`${path}/settings`, change);
        if (path !== base) return;
        if (saved.key === 'clerk-limit') {
          clerkLimit = saved.value === '' ? null : saved.value;
          limitTouched = false;
        } else if (saved.key === 'terms') {
          terms = Number(saved.value);
          termsInput = saved.value;
          termsTouched = false;
        } else {
          floor = saved.value;
          floorInput = saved.value;
          floorTouched = false;
        }
      }
    } catch {
      if (path === base) settingsError = 'The settings could not be saved.';
    } finally {
      settingsSaving = false;
    }
  }

  async function saveRole(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (roleSaving) return;
    roleError = '';
    const user = roleUser.trim();
    const role = roleValue.trim().toLowerCase();
    if (!user) {
      roleError = 'Type a user name.';
      return;
    }
    if (!ROLES.includes(role)) {
      roleError = 'A role is clerk or steward.';
      return;
    }
    const path = base;
    roleSaving = true;
    try {
      const saved = await postJson<Role>(`${path}/roles`, { user, role });
      if (path === base) {
        roles = [...roles.filter((r) => r.user !== saved.user), saved].sort((a, b) => a.user.localeCompare(b.user));
        roleUser = '';
        roleValue = '';
      }
    } catch {
      if (path === base) roleError = 'The role could not be set.';
    } finally {
      roleSaving = false;
    }
  }
</script>

<section data-testid="settings">
  <h2>Settings</h2>

  <form data-testid="settings-form" onsubmit={saveSettings}>
    <label>
      Clerk limit
      <input
        data-testid="setting-clerk-limit"
        inputmode="decimal"
        placeholder="blank: no limit"
        bind:value={limitInput}
        oninput={() => {
          settingsError = '';
          limitTouched = true;
        }}
      />
    </label>
    <span>Now: <strong data-testid="setting-clerk-limit-current">{clerkLimit ?? ''}</strong>{clerkLimit === null ? 'no limit' : ''}</span>
    <label>
      Floor
      <input
        data-testid="setting-floor"
        inputmode="decimal"
        placeholder="least live due"
        bind:value={floorInput}
        oninput={() => {
          settingsError = '';
          floorTouched = true;
        }}
      />
    </label>
    <span>Now: <strong data-testid="setting-floor-current">{floor}</strong></span>
    <label>
      Terms (days)
      <input
        data-testid="setting-terms"
        inputmode="numeric"
        placeholder="days to pay"
        bind:value={termsInput}
        oninput={() => {
          settingsError = '';
          termsTouched = true;
        }}
      />
    </label>
    <span>Now: <strong data-testid="setting-terms-current">{terms}</strong></span>
    <button type="submit" data-testid="settings-save" disabled={settingsSaving}>Save settings</button>
    {#if settingsError}<p data-testid="settings-error">{settingsError}</p>{/if}
  </form>

  <h3>Roles</h3>
  <form data-testid="role-form" onsubmit={saveRole}>
    <label>
      User
      <input data-testid="role-form-user" bind:value={roleUser} oninput={() => (roleError = '')} />
    </label>
    <label>
      Role
      <input data-testid="role-form-role" list="role-options" placeholder="clerk or steward" bind:value={roleValue} oninput={() => (roleError = '')} />
      <datalist id="role-options">
        {#each ROLES as r (r)}<option value={r}></option>{/each}
      </datalist>
    </label>
    <button type="submit" data-testid="role-form-submit" disabled={roleSaving}>Set role</button>
    {#if roleError}<p data-testid="role-form-error">{roleError}</p>{/if}
  </form>

  <p>Anyone not listed is a clerk.</p>
  <ul data-testid="role-rows">
    {#each roles as r (r.user)}
      <li data-testid="role-row-{r.user}"><span>{r.user}</span>: <span data-testid="role-value">{r.role}</span></li>
    {/each}
  </ul>
</section>
