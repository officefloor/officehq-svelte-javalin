<script lang="ts">
  import { roles, setRole, validRole } from '../roles.svelte';

  let { sheet }: { sheet: string } = $props();

  let user = $state('');
  let role = $state('');
  let error = $state('');
  let saving = $state(false);

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return;
    error = '';
    const name = user.trim();
    const r = role.trim();
    if (name === '') {
      error = 'Type the user name to assign a role to.';
      return;
    }
    if (!validRole(r)) {
      error = 'A role is clerk, steward, viewer or restricted.';
      return;
    }
    saving = true;
    try {
      await setRole(sheet, name, r);
      user = '';
      role = '';
    } catch {
      error = 'Could not set that role.';
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="roles">
  <h3>Roles</h3>
  <p>Any name without a role here is a clerk. A viewer sees everything and changes nothing. A restricted user sees on the people list only their own person and the people of their crews.</p>
  <table data-testid="roles-list">
    <thead>
      <tr><th>User</th><th>Role</th></tr>
    </thead>
    <tbody>
      {#each roles.list as r (r.user)}
        <tr data-testid="role-row-{r.user}">
          <td data-testid="role-user">{r.user}</td>
          <td data-testid="role-value">{r.role}</td>
        </tr>
      {/each}
    </tbody>
  </table>
  <form data-testid="role-form" onsubmit={submit}>
    <label>
      User
      <input data-testid="role-form-user" bind:value={user} oninput={() => (error = '')} />
    </label>
    <label>
      Role
      <input data-testid="role-form-role" list="role-names" placeholder="clerk, steward, viewer or restricted" bind:value={role}
        oninput={() => (error = '')} />
      <datalist id="role-names"><option value="clerk"></option><option value="steward"></option><option value="viewer"></option><option value="restricted"></option></datalist>
    </label>
    <button type="submit" data-testid="role-form-submit" disabled={saving}>Set role</button>
    {#if error}<p data-testid="role-form-error" role="alert">{error}</p>{/if}
  </form>
</section>
