<script lang="ts">
  import { onMount } from 'svelte';
  import { getSettings, isLimit, isRole, saveSettings, setRole, type Role } from '../api/settings';

  // The sheet's settings: the clerk limit, and the role each user name has (clerk unless set).
  // The parent re-mounts this for every sheet load, so they are re-read from the store each time.
  let { sheetId }: { sheetId: string } = $props();

  let clerkLimit = $state<string | null>(null);
  let roles = $state<Role[]>([]);
  let loadError = $state('');

  let limitInput = $state('');
  let settingsError = $state('');
  let savingSettings = $state(false);

  let roleUser = $state('');
  let roleName = $state('');
  let roleError = $state('');
  let savingRole = $state(false);

  onMount(async () => {
    try {
      const s = await getSettings(sheetId);
      clerkLimit = s.clerkLimit;
      roles = s.roles;
      limitInput = s.clerkLimit ?? '';
    } catch {
      loadError = 'Could not load the settings.';
    }
  });

  async function saveLimit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (savingSettings) return; // a second submit before the first has answered
    settingsError = '';
    const text = limitInput.trim();
    if (text !== '' && !isLimit(text)) {
      settingsError = 'A clerk limit is an amount of 0.00 or more with at most two decimals, or blank.';
      return;
    }
    savingSettings = true;
    try {
      const s = await saveSettings(sheetId, { clerkLimit: text });
      clerkLimit = s.clerkLimit;
      roles = s.roles;
    } catch {
      settingsError = 'Could not save the settings.';
    } finally {
      savingSettings = false;
    }
  }

  async function submitRole(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (savingRole) return;
    roleError = '';
    const user = roleUser.trim();
    const role = roleName.trim();
    if (user === '' || /\s/.test(user)) {
      roleError = 'Type a user name, without spaces.';
      return;
    }
    if (!isRole(role)) {
      roleError = 'A role is clerk or steward.';
      return;
    }
    savingRole = true;
    try {
      const saved = await setRole(sheetId, { user, role });
      const i = roles.findIndex((r) => r.user === saved.user);
      if (i >= 0) roles[i] = saved;
      else roles = [...roles, saved].sort((a, b) => a.user.localeCompare(b.user));
      roleUser = '';
      roleName = '';
    } catch {
      roleError = `Could not set the role of ${user}.`;
    } finally {
      savingRole = false;
    }
  }
</script>

<section data-testid="settings">
  <h3>Settings</h3>
  {#if loadError}
    <p role="alert" data-testid="settings-load-error">{loadError}</p>
  {/if}

  <form data-testid="settings-form" onsubmit={saveLimit}>
    <label>
      Clerk limit
      <input
        data-testid="setting-clerk-limit"
        inputmode="decimal"
        placeholder="no limit"
        bind:value={limitInput}
        oninput={() => (settingsError = '')}
      />
    </label>
    <span>In force: <strong data-testid="setting-clerk-limit-current">{clerkLimit ?? ''}</strong></span>
    <button type="submit" data-testid="settings-save" disabled={savingSettings}>Save settings</button>
    {#if settingsError}
      <p role="alert" data-testid="settings-error">{settingsError}</p>
    {/if}
  </form>

  <h4>Roles</h4>
  <p>Anyone not listed is a clerk.</p>
  <form data-testid="role-form" onsubmit={submitRole}>
    <label>
      User
      <input data-testid="role-form-user" bind:value={roleUser} oninput={() => (roleError = '')} />
    </label>
    <label>
      Role
      <input data-testid="role-form-role" list="role-names" bind:value={roleName} oninput={() => (roleError = '')} />
      <datalist id="role-names">
        <option value="clerk"></option>
        <option value="steward"></option>
      </datalist>
    </label>
    <button type="submit" data-testid="role-form-submit" disabled={savingRole}>Set role</button>
    {#if roleError}
      <p role="alert" data-testid="role-form-error">{roleError}</p>
    {/if}
  </form>

  <table data-testid="role-list">
    <thead>
      <tr><th>User</th><th>Role</th></tr>
    </thead>
    <tbody>
      {#each roles as r (r.user)}
        <tr data-testid="role-row-{r.user}">
          <td data-testid="role-user">{r.user}</td>
          <td data-testid="role-value">{r.role}</td>
        </tr>
      {/each}
    </tbody>
  </table>
</section>
