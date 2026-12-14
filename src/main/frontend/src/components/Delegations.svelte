<script lang="ts">
  import { delegations, delegate } from '../delegations.svelte';

  let { sheet }: { sheet: string } = $props();

  const DATE = /^\d{4}-\d{2}-\d{2}$/;

  let user = $state('');
  let from = $state('');
  let to = $state('');
  let error = $state('');
  let saving = $state(false);

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return;
    error = '';
    const name = user.trim();
    const f = from.trim();
    const t = to.trim();
    if (name === '') {
      error = 'Type the user name to delegate the steward role to.';
      return;
    }
    if ((f !== '' && !DATE.test(f)) || !DATE.test(t)) {
      error = 'The dates are yyyy-mm-dd; the to-date is required.';
      return;
    }
    if (f !== '' && t < f) {
      error = 'The to-date cannot be before the from-date.';
      return;
    }
    saving = true;
    try {
      await delegate(sheet, name, f, t);
      user = '';
      from = '';
      to = '';
    } catch {
      error = 'Could not delegate: only a steward can, for a valid range.';
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="delegations">
  <h3>Delegations</h3>
  <p>A steward lends the steward role to a user from one date to another, inclusive, by the sheet's today.</p>
  <ul data-testid="delegations-list">
    {#each delegations.list as d (d.id)}
      <li data-testid="delegate-line">
        <span data-testid="delegate-line-user">{d.user}</span> acts for
        <span data-testid="delegate-line-by">{d.by}</span> from
        <span data-testid="delegate-line-from">{d.from}</span> to
        <span data-testid="delegate-line-to">{d.to}</span>
      </li>
    {/each}
  </ul>
  <form data-testid="delegate-form" onsubmit={submit}>
    <label>
      User
      <input data-testid="delegate-user" bind:value={user} oninput={() => (error = '')} />
    </label>
    <label>
      From
      <input data-testid="delegate-from" placeholder="yyyy-mm-dd (today)" bind:value={from} oninput={() => (error = '')} />
    </label>
    <label>
      To
      <input data-testid="delegate-to" placeholder="yyyy-mm-dd" bind:value={to} oninput={() => (error = '')} />
    </label>
    <button type="submit" data-testid="delegate-submit" disabled={saving}>Delegate</button>
    {#if error}<p data-testid="delegate-error" role="alert">{error}</p>{/if}
  </form>
</section>
