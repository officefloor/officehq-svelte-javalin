<script lang="ts">
  import { getJson, postJson } from '../api/http';

  let {
    sheet,
    onadded,
  }: {
    sheet: string;
    /** Told once a holiday is added: the due-by of the sheet's claims may have been re-fixed. */
    onadded?: () => void;
  } = $props();

  /** The sheet's holidays (YYYY-MM-DD), earliest first. */
  let holidays = $state<string[]>([]);
  let date = $state('');
  let error = $state('');
  let saving = $state(false);

  const url = $derived(`/api/sheets/${encodeURIComponent(sheet)}/holidays`);

  $effect(() => {
    const at = url;
    getJson<string[]>(at)
      .then((loaded) => {
        if (at === url) holidays = loaded;
      })
      .catch(() => (error = 'The holidays could not be loaded.'));
  });

  async function add(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return;
    error = '';
    const d = date.trim();
    if (!/^\d{4}-\d{2}-\d{2}$/.test(d)) {
      error = 'Type a date as YYYY-MM-DD.';
      return;
    }
    if (holidays.includes(d)) {
      error = 'That date is already a holiday.';
      return;
    }
    saving = true;
    try {
      holidays = await postJson<string[]>(url, { date: d });
      onadded?.();
    } catch {
      error = 'The holiday could not be added: it must be a date not already on the list.';
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="holidays">
  <h4>Holidays</h4>
  <form data-testid="holiday-form" onsubmit={add} oninput={() => (error = '')}>
    <label>Date <input data-testid="holiday-date" placeholder="YYYY-MM-DD" bind:value={date} /></label>
    <button type="submit" data-testid="holiday-add" disabled={saving}>Add holiday</button>
    {#if error}<p data-testid="holiday-error" role="alert">{error}</p>{/if}
  </form>
  <ul data-testid="holiday-list">
    {#each holidays as h (h)}
      <li data-testid={`holiday-row-${h}`}>{h}</li>
    {/each}
  </ul>
</section>
