<script lang="ts">
  import { getJson, postJson, HttpError } from '../api/http';

  // The sheet's holidays: a claim's due-by is moved past them; adding one re-fixes the due-by of claims not settled or void. `loaded`
  // changes on every sheet load, so the list is re-read then.
  let { sheetId, loaded }: { sheetId: string; loaded: number } = $props();

  let holidays = $state<string[]>([]);
  let dateInput = $state('');
  let error = $state('');
  let saving = $state(false);

  const base = $derived(`/api/sheets/${encodeURIComponent(sheetId)}`);
  const DATE = /^\d{4}-\d{2}-\d{2}$/;

  $effect(() => {
    const path = base;
    void loaded;
    let current = true;
    holidays = [];
    error = '';
    getJson<string[]>(`${path}/holidays`)
      .then((list) => {
        if (current) holidays = list;
      })
      .catch(() => {
        if (current) error = 'The holidays could not be loaded.';
      });
    return () => {
      current = false;
    };
  });

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return;
    error = '';
    const date = dateInput.trim();
    if (!DATE.test(date)) {
      error = 'Type the holiday as yyyy-mm-dd.';
      return;
    }
    if (holidays.includes(date)) {
      error = 'That date is already a holiday.';
      return;
    }
    const path = base;
    saving = true;
    try {
      const saved = await postJson<{ date: string }>(`${path}/holidays`, { date });
      if (path === base) {
        holidays = [...holidays, saved.date].sort();
        dateInput = '';
      }
    } catch (e) {
      if (path === base) {
        error =
          e instanceof HttpError && e.status === 409
            ? 'That date is already a holiday.'
            : 'The holiday could not be added.';
      }
    } finally {
      saving = false;
    }
  }

  const clear = () => (error = '');
</script>

<section data-testid="holidays">
  <h3>Holidays</h3>
  <form data-testid="holiday-form" onsubmit={submit}>
    <label>
      Date
      <input data-testid="holiday-date" placeholder="yyyy-mm-dd" bind:value={dateInput} oninput={clear} />
    </label>
    <button type="submit" data-testid="holiday-add" disabled={saving}>Add holiday</button>
    {#if error}<p data-testid="holiday-error">{error}</p>{/if}
  </form>
  <ul data-testid="holiday-list">
    {#each holidays as h (h)}
      <li data-testid="holiday-row-{h}">{h}</li>
    {/each}
  </ul>
</section>
