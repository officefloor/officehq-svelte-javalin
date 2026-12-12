<script lang="ts">
  import { settings, saveSetting, setRole, LIMIT, ROLES } from '../state/settings.svelte';

  let clerkLimit = $state('');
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
    const v = clerkLimit.trim();
    if (!LIMIT.test(v)) {
      settingsError = 'Type a clerk limit of 0.00 or more, with up to two decimals, or leave it blank for no limit.';
      return;
    }
    settingsBusy = true;
    try {
      await saveSetting('clerk-limit', v);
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
        oninput={() => (settingsError = '')}
      />
    </label>
    <span>In force: <strong data-testid="setting-clerk-limit-current">{settings.values['clerk-limit'] ?? ''}</strong></span>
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
