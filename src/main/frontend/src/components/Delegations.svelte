<script lang="ts" module>
  /** A steward's delegation of the steward role to a user, from-date to to-date inclusive. */
  export type Delegation = { id: number; user: string; from: string; to: string; steward: string };
</script>

<script lang="ts">
  import { getJson, postJson } from '../api/http';

  let { sheet }: { sheet: string } = $props();

  let delegations = $state<Delegation[]>([]);
  let user = $state('');
  let from = $state('');
  let to = $state('');
  let error = $state('');
  let saving = $state(false);

  const url = $derived(`/api/sheets/${encodeURIComponent(sheet)}/delegations`);

  $effect(() => {
    const at = url;
    getJson<Delegation[]>(at)
      .then((loaded) => {
        if (at === url) delegations = loaded;
      })
      .catch(() => (error = 'The delegations could not be loaded.'));
  });

  async function delegate(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return;
    error = '';
    const name = user.trim();
    if (!name) {
      error = 'Type a user name.';
      return;
    }
    const f = from.trim();
    const t = to.trim();
    if (f && t && t < f) {
      error = 'The to-date is before the from-date.';
      return;
    }
    saving = true;
    try {
      delegations = await postJson<Delegation[]>(url, { user: name, from: f, to: t });
    } catch {
      error = 'The steward role could not be delegated: only a steward may, for a to-date on or after the from-date.';
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="delegations">
  <h4>Delegations</h4>
  <form data-testid="delegate-form" onsubmit={delegate} oninput={() => (error = '')}>
    <label>User <input data-testid="delegate-user" bind:value={user} /></label>
    <label>From <input data-testid="delegate-from" placeholder="blank: today" bind:value={from} /></label>
    <label>To <input data-testid="delegate-to" placeholder="blank: the from-date" bind:value={to} /></label>
    <button type="submit" data-testid="delegate-submit" disabled={saving}>Delegate the steward role</button>
    {#if error}<p data-testid="delegate-error" role="alert">{error}</p>{/if}
  </form>
  <ul data-testid="delegate-lines">
    {#each delegations as d (d.id)}
      <li data-testid="delegate-line">
        <span data-testid="delegate-line-user">{d.user}</span> acts as a steward for
        <span data-testid="delegate-line-steward">{d.steward}</span> from
        <span data-testid="delegate-line-from">{d.from}</span> to <span data-testid="delegate-line-to">{d.to}</span>
      </li>
    {/each}
  </ul>
</section>
