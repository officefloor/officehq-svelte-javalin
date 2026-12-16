<script lang="ts">
  import { delegations, delegate, activeOn } from '../delegations.svelte';
  import { session } from '../session.svelte';

  let { sheet }: { sheet: string } = $props();

  let user = $state('');
  let from = $state('');
  let to = $state('');
  let error = $state('');
  let saving = $state(false);

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second submit before the first has answered
    error = '';
    saving = true;
    try {
      await delegate(sheet, { user, from, to });
      user = '';
      from = '';
      to = '';
    } catch (e) {
      error = (e as Error).message;
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="delegations">
  <h3>Delegations of the steward role</h3>
  <form data-testid="delegate-form" onsubmit={submit}>
    <label>User <input data-testid="delegate-user" bind:value={user} oninput={() => (error = '')} /></label>
    <label>From <input data-testid="delegate-from" placeholder="blank: the sheet's today" bind:value={from} oninput={() => (error = '')} /></label>
    <label>To <input data-testid="delegate-to" placeholder="blank: the sheet's today" bind:value={to} oninput={() => (error = '')} /></label>
    <button type="submit" data-testid="delegate-submit" disabled={saving}>Delegate</button>
    {#if error}<p role="alert" data-testid="delegate-error">{error}</p>{/if}
  </form>
  <ul data-testid="delegate-list">
    {#each delegations.list as d (d.id)}
      <li data-testid="delegate-line">
        <span data-testid="delegate-line-user">{d.user}</span> acts as a steward for
        <span data-testid="delegate-line-by">{d.by}</span> from
        <span data-testid="delegate-line-from">{d.from}</span> to
        <span data-testid="delegate-line-to">{d.to}</span>{activeOn(d, session.today) ? ' (in force today)' : ''}
      </li>
    {/each}
  </ul>
</section>
