<script lang="ts">
  import { session } from '../state/session.svelte';
  import { LIMIT, ROLES, getSettings, saveSettings, setRole, type Settings } from '../api/settings';

  const sheet = session.sheet;

  let settings = $state<Settings>({ clerkLimit: null, roles: [] });

  let clerkLimit = $state('');
  let settingsError = $state('');
  let savingSettings = $state(false);

  let roleUser = $state('');
  let roleValue = $state('');
  let roleError = $state('');
  let savingRole = $state(false);

  $effect(() => {
    getSettings(sheet).then((s) => (settings = s)).catch(() => (settingsError = 'Could not load the settings.'));
  });

  async function submitSettings(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (savingSettings) return;
    settingsError = '';
    const wanted = clerkLimit.trim();
    if (wanted && !LIMIT.test(wanted)) {
      settingsError = 'Type the clerk limit as an amount of 0.00 or more, with up to two decimals, or leave it blank.';
      return;
    }
    savingSettings = true;
    try {
      settings = await saveSettings(sheet, wanted);
      clerkLimit = '';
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
    const role = roleValue.trim();
    if (!user || /\s/.test(user)) {
      roleError = 'Type a user name, without spaces.';
      return;
    }
    if (!(ROLES as string[]).includes(role)) {
      roleError = 'The role must be clerk or steward.';
      return;
    }
    savingRole = true;
    try {
      settings = await setRole(sheet, user, role);
      roleUser = '';
      roleValue = '';
    } catch {
      roleError = `Could not set the role for ${user}.`;
    } finally {
      savingRole = false;
    }
  }
</script>

<section data-testid="settings">
  <h2>Settings</h2>
  <form data-testid="settings-form" onsubmit={submitSettings} oninput={() => (settingsError = '')}>
    <p>Clerk limit in force: <span data-testid="setting-clerk-limit-current">{settings.clerkLimit ?? ''}</span></p>
    <label>
      Clerk limit (blank: no limit)
      <input data-testid="setting-clerk-limit" inputmode="decimal" bind:value={clerkLimit} />
    </label>
    <button type="submit" data-testid="settings-save" disabled={savingSettings}>Save settings</button>
    {#if settingsError}<p data-testid="settings-error" role="alert">{settingsError}</p>{/if}
  </form>

  <h3>Roles</h3>
  <p>Any name not listed is a clerk.</p>
  <ul data-testid="roles-list">
    {#each settings.roles as r (r.user)}
      <li data-testid="role-row-{r.user}">
        <span data-testid="role-user">{r.user}</span>: <span data-testid="role-value">{r.role}</span>
      </li>
    {/each}
  </ul>
  <form data-testid="role-form" onsubmit={submitRole} oninput={() => (roleError = '')}>
    <label>
      User
      <input data-testid="role-form-user" bind:value={roleUser} />
    </label>
    <label>
      Role
      <input data-testid="role-form-role" list="role-options" bind:value={roleValue} />
      <datalist id="role-options">
        {#each ROLES as r (r)}<option value={r}></option>{/each}
      </datalist>
    </label>
    <button type="submit" data-testid="role-form-submit" disabled={savingRole}>Set role</button>
    {#if roleError}<p data-testid="role-form-error" role="alert">{roleError}</p>{/if}
  </form>
</section>
