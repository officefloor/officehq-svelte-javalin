<script lang="ts">
  import { getJson, postJson } from '../api/http';

  // A steward delegates the steward role to a user for a from-date to a to-date, inclusive, by the
  // sheet's today. `loaded` changes on every sheet load, so the delegations are re-read then.
  let { sheetId, loaded }: { sheetId: string; loaded: number } = $props();

  type Delegation = { id: number; user: string; from: string; to: string; by: string };

  let delegations = $state<Delegation[]>([]);
  let userInput = $state('');
  let fromInput = $state('');
  let toInput = $state('');
  let error = $state('');
  let saving = $state(false);

  const base = $derived(`/api/sheets/${encodeURIComponent(sheetId)}`);
  const DATE = /^\d{4}-\d{2}-\d{2}$/;

  $effect(() => {
    const path = base;
    void loaded;
    let current = true;
    delegations = [];
    error = '';
    getJson<Delegation[]>(`${path}/delegations`)
      .then((list) => {
        if (current) delegations = list;
      })
      .catch(() => {
        if (current) error = 'The delegations could not be loaded.';
      });
    return () => {
      current = false;
    };
  });

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return;
    error = '';
    const user = userInput.trim();
    const from = fromInput.trim();
    const to = toInput.trim();
    if (!user) {
      error = 'Type a user name.';
      return;
    }
    if ((from && !DATE.test(from)) || (to && !DATE.test(to))) {
      error = 'Type the dates as yyyy-mm-dd.';
      return;
    }
    if (from && to && to < from) {
      error = 'The to-date must not be before the from-date.';
      return;
    }
    const path = base;
    saving = true;
    try {
      const saved = await postJson<Delegation>(`${path}/delegations`, { user, from, to });
      if (path === base) {
        delegations = [...delegations, saved];
        userInput = '';
        fromInput = '';
        toInput = '';
      }
    } catch {
      if (path === base) error = 'The steward role could not be delegated: only a steward can delegate it.';
    } finally {
      saving = false;
    }
  }

  const clear = () => (error = '');
</script>

<section data-testid="delegations">
  <h3>Delegations</h3>
  <form data-testid="delegate-form" onsubmit={submit}>
    <label>
      User
      <input data-testid="delegate-user" bind:value={userInput} oninput={clear} />
    </label>
    <label>
      From
      <input data-testid="delegate-from" placeholder="yyyy-mm-dd" bind:value={fromInput} oninput={clear} />
    </label>
    <label>
      To
      <input data-testid="delegate-to" placeholder="yyyy-mm-dd" bind:value={toInput} oninput={clear} />
    </label>
    <button type="submit" data-testid="delegate-submit" disabled={saving}>Delegate steward role</button>
    {#if error}<p data-testid="delegate-error">{error}</p>{/if}
  </form>
  <ul data-testid="delegate-lines">
    {#each delegations as d (d.id)}
      <li data-testid="delegate-line">{d.user} acts as steward for {d.by} from {d.from} to {d.to}</li>
    {/each}
  </ul>
</section>
