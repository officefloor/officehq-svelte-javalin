<script lang="ts">
  import { settings, setRole, setClerkLimit, ROLES, LIMIT, type Role } from '../settings.svelte';

  let limit = $state('');
  let settingsError = $state('');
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
    if (value !== '' && !LIMIT.test(value)) {
      settingsError = 'Type a clerk limit of 0.00 or more, with up to two decimals, or leave it blank.';
      return;
    }
    busy.settings = true;
    try {
      await setClerkLimit(value);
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
      <input data-testid="setting-clerk-limit" inputmode="decimal" bind:value={limit} oninput={() => (settingsError = '')} />
    </label>
    <button type="submit" data-testid="settings-save">Save settings</button>
    {#if settingsError}<p data-testid="settings-error" role="alert">{settingsError}</p>{/if}
  </form>
  <p>Clerk limit in force: <strong data-testid="setting-clerk-limit-current">{settings.clerkLimit ?? ''}</strong></p>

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
