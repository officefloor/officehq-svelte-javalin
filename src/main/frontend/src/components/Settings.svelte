<script lang="ts">
  import { settings, setRole, saveClerkLimit, ROLES, LIMIT, type Role } from '../settings.svelte';

  let roleUser = $state('');
  let roleValue = $state('');
  let roleError = $state('');
  let limit = $state('');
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
    const value = limit.trim();
    if (value && !LIMIT.test(value)) {
      settingsError = 'The clerk limit must be 0.00 or more, with up to two decimals.';
      return;
    }
    pending.settings = true;
    try {
      await saveClerkLimit(value);
      limit = '';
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
      <input data-testid="setting-clerk-limit" inputmode="decimal" placeholder="no limit" bind:value={limit} />
    </label>
    <span>In force: <strong data-testid="setting-clerk-limit-current">{settings.clerkLimit ?? ''}</strong></span>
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
