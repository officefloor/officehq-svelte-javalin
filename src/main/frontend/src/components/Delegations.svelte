<script lang="ts">
  import { session } from '../state/session.svelte';
  import { DATE } from '../api/rates';
  import { delegate, getDelegations, type Delegation } from '../api/delegations';

  const sheet = session.sheet;

  let delegations = $state<Delegation[]>([]);
  let user = $state('');
  let from = $state('');
  let to = $state('');
  let error = $state('');
  let saving = $state(false);

  $effect(() => {
    getDelegations(sheet).then((d) => (delegations = d)).catch(() => (error = 'Could not load the delegations.'));
  });

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return;
    error = '';
    const name = user.trim();
    const f = from.trim() || session.today;
    const t = to.trim() || session.today;
    if (!name || /\s/.test(name)) {
      error = 'Type a user name, without spaces.';
      return;
    }
    if (!DATE.test(f) || !DATE.test(t)) {
      error = 'The dates must be YYYY-MM-DD.';
      return;
    }
    if (t < f) {
      error = 'The to-date cannot be before the from-date.';
      return;
    }
    saving = true;
    try {
      delegations = await delegate(sheet, { user: name, from: f, to: t });
      user = '';
      from = '';
      to = '';
    } catch {
      error = `Could not delegate the steward role to ${name}: only a steward can.`;
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="delegations">
  <h3>Delegations of the steward role</h3>
  <ul data-testid="delegate-list">
    {#each delegations as d (d.id)}
      <li data-testid="delegate-line">{d.user} acts as a steward for {d.by}, {d.from} to {d.to}</li>
    {/each}
  </ul>
  <form data-testid="delegate-form" onsubmit={submit} oninput={() => (error = '')}>
    <label>
      User
      <input data-testid="delegate-user" bind:value={user} />
    </label>
    <label>
      From (blank: the sheet's today)
      <input data-testid="delegate-from" placeholder="YYYY-MM-DD" bind:value={from} />
    </label>
    <label>
      To (blank: the sheet's today)
      <input data-testid="delegate-to" placeholder="YYYY-MM-DD" bind:value={to} />
    </label>
    <button type="submit" data-testid="delegate-submit" disabled={saving}>Delegate</button>
    {#if error}<p data-testid="delegate-error" role="alert">{error}</p>{/if}
  </form>
</section>
