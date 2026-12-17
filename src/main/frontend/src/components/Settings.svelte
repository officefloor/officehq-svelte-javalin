<script lang="ts">
  import { getJson, postJson } from '../api/http';

  // The sheet's settings (the clerk limit) and the roles assigned to user names. A name with no
  // role listed is a clerk. `loaded` changes on every sheet load, so the settings are re-read.
  let { sheetId, loaded }: { sheetId: string; loaded: number } = $props();

  type Role = { user: string; role: string };
  type Settings = { clerkLimit: string | null; roles: Role[] };

  const ROLES = ['clerk', 'steward'];
  const LIMIT = /^\d{1,12}(\.\d{1,2})?$/;

  let clerkLimit = $state<string | null>(null);
  let roles = $state<Role[]>([]);
  let limitInput = $state('');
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
    settingsError = '';
    roleError = '';
    getJson<Settings>(`${path}/settings`)
      .then((s) => {
        if (current) {
          clerkLimit = s.clerkLimit;
          roles = s.roles;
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
    const value = limitInput.trim();
    if (value !== '' && !LIMIT.test(value)) {
      settingsError = 'Type the clerk limit as a number with up to two decimals, or leave it blank for no limit.';
      return;
    }
    const path = base;
    settingsSaving = true;
    try {
      const saved = await postJson<{ key: string; value: string }>(`${path}/settings`, { key: 'clerk-limit', value });
      if (path === base) clerkLimit = saved.value === '' ? null : saved.value;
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
        oninput={() => (settingsError = '')}
      />
    </label>
    <span>Now: <strong data-testid="setting-clerk-limit-current">{clerkLimit ?? ''}</strong>{clerkLimit === null ? 'no limit' : ''}</span>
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
