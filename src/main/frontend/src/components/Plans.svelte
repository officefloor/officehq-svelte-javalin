<script lang="ts" module>
  // A person's plan: an amount every N days, or monthly on a day of the month (exactly one of
  // `every` and `day` is set), from a start date to an end date; `generated` is how many claims it
  // has made so far; `nextDates` are its first five dates after the sheet's today, up to its end, leaving out the
  // dates a pause skips (none while `paused`); `changes` are its amount changes, oldest first, as
  // "<date> amount=<amount>"; `sheet` is the descendant sheet its claims are generated on (null: this sheet).
  export type Plan = { id: number; personId: number; amount: string; start: string; every: number | null; day: number | null; end: string; generated: number; nextDates: string[]; paused: boolean; changes: string[]; sheet: string | null };
</script>

<script lang="ts">
  import { fig, showCents } from '../locale.svelte';
  import { postJson, HttpError } from '../api/http';
  import { AMOUNT } from '../money';

  // One person's plans and the form that adds one; `onadded` hands a new plan to the sheet's list,
  // `onchanged` a paused or resumed one, `onamountchanged` one whose amount changed (its DRAFT claims
  // changed with it).
  let { sheetId, personId, plans, onadded, onchanged, onamountchanged }: { sheetId: string; personId: number; plans: Plan[]; onadded: (p: Plan) => void; onchanged: (p: Plan) => void; onamountchanged: (p: Plan) => void } = $props();

  // Each plan row's own error (a refused pause or resume), keyed by plan id.
  let rowErrors = $state<Record<number, string>>({});
  let busy = new Set<number>();

  async function setPaused(p: Plan, pause: boolean): Promise<void> {
    if (busy.has(p.id)) return;
    busy.add(p.id);
    rowErrors[p.id] = '';
    try {
      const changed = await postJson<Plan>(`/api/sheets/${encodeURIComponent(sheetId)}/plans/${p.id}/${pause ? 'pause' : 'resume'}`, {});
      onchanged(changed);
    } catch (e) {
      if (e instanceof HttpError && e.status === 409) rowErrors[p.id] = pause ? 'The plan is already paused.' : 'The plan is not paused.';
      else if (e instanceof HttpError && e.status === 403) rowErrors[p.id] = 'A viewer can change nothing.';
      else rowErrors[p.id] = pause ? 'The plan could not be paused.' : 'The plan could not be resumed.';
    } finally {
      busy.delete(p.id);
    }
  }

  // Each plan row's new-amount entry, keyed by plan id.
  let newAmounts = $state<Record<number, string>>({});

  async function saveAmount(p: Plan): Promise<void> {
    if (busy.has(p.id)) return;
    rowErrors[p.id] = '';
    const value = (newAmounts[p.id] ?? '').trim();
    if (!AMOUNT.test(value)) {
      rowErrors[p.id] = 'The amount must be a number of 0.00 or more with up to two decimals.';
      return;
    }
    busy.add(p.id);
    try {
      const changed = await postJson<Plan>(`/api/sheets/${encodeURIComponent(sheetId)}/plans/${p.id}/amount`, { amount: value });
      onamountchanged(changed);
      newAmounts[p.id] = '';
    } catch (e) {
      if (e instanceof HttpError && e.status === 400) rowErrors[p.id] = 'The amount must be a number of 0.00 or more with up to two decimals.';
      else if (e instanceof HttpError && e.status === 403) rowErrors[p.id] = 'A viewer can change nothing.';
      else rowErrors[p.id] = 'The amount could not be changed.';
    } finally {
      busy.delete(p.id);
    }
  }

  let amount = $state('');
  let start = $state('');
  let every = $state('');
  let day = $state('');
  let end = $state('');
  let sheet = $state('');
  let error = $state('');
  let saving = false;

  const DATE = /^\d{4}-\d{2}-\d{2}$/;

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return;
    error = '';
    const f = { amount: amount.trim(), start: start.trim(), every: every.trim(), day: day.trim(), end: end.trim(), sheet: sheet.trim() };
    if (!AMOUNT.test(f.amount)) {
      error = 'The amount must be a number of 0.00 or more with up to two decimals.';
      return;
    }
    if (!DATE.test(f.start) || !DATE.test(f.end)) {
      error = 'The start and end must be dates (yyyy-mm-dd).';
      return;
    }
    if ((f.every === '') === (f.day === '')) {
      error = 'Give either every N days or a day of the month.';
      return;
    }
    if (f.every !== '' && (!/^\d+$/.test(f.every) || Number(f.every) < 1)) {
      error = 'Every must be a whole number of days, at least 1.';
      return;
    }
    if (f.day !== '' && (!/^\d{1,2}$/.test(f.day) || Number(f.day) < 1 || Number(f.day) > 31)) {
      error = 'The day of the month must be 1 to 31.';
      return;
    }
    if (f.end < f.start) {
      error = 'The end date is before the start date.';
      return;
    }
    saving = true;
    const path = `/api/sheets/${encodeURIComponent(sheetId)}/people/${personId}/plans`;
    try {
      const added = await postJson<Plan>(path, f);
      onadded(added);
      amount = start = every = day = end = sheet = '';
    } catch (e) {
      if (e instanceof HttpError && e.status === 409) error = 'That sheet is not a descendant of this sheet.';
      else if (e instanceof HttpError && e.status === 422) error = 'The end date is before the start date.';
      else if (e instanceof HttpError && e.status === 400) error = 'The plan is not valid: check the amount, dates and interval or day.';
      else error = 'The plan could not be added.';
    } finally {
      saving = false;
    }
  }
</script>

<div data-testid="plans">
  <ul>
    {#each plans as p (p.id)}
      <li data-testid="plan-row-{p.id}">
        <span data-testid="plan-amount-shown">{fig(p.amount)}</span>
        {#if p.day !== null}monthly on day <span data-testid="plan-day">{p.day}</span>,{:else}every <span data-testid="plan-every">{p.every}</span> days,{/if}
        <span data-testid="plan-start">{p.start}</span> to <span data-testid="plan-end">{p.end}</span>;
        made <span data-testid="plan-generated">{p.generated}</span>;
        next <span data-testid="plan-next-dates">{p.nextDates.join(', ')}</span>;
        {#if p.sheet}on sheet <span data-testid="plan-sheet">{p.sheet}</span>;{/if}
        paused <span data-testid="plan-paused">{p.paused ? 'yes' : 'no'}</span>
        <button type="button" data-testid="plan-pause" onclick={() => setPaused(p, true)}>Pause</button>
        <button type="button" data-testid="plan-resume" onclick={() => setPaused(p, false)}>Resume</button>
        <input data-testid="plan-amount" aria-label="New plan amount" placeholder="New amount" inputmode="decimal"
          value={newAmounts[p.id] ?? ''} oninput={(e) => { newAmounts[p.id] = e.currentTarget.value; rowErrors[p.id] = ''; }} />
        <button type="button" data-testid="plan-amount-save" onclick={() => saveAmount(p)}>Save amount</button>
        <ul data-testid="plan-changes">
          {#each p.changes as line, i (i)}<li data-testid="plan-change-line">{line}</li>{/each}
        </ul>
        {#if rowErrors[p.id]}<p data-testid="plan-error">{rowErrors[p.id]}</p>{/if}
      </li>
    {/each}
  </ul>
  <form data-testid="plan-form" onsubmit={submit} oninput={() => (error = '')}>
    <input data-testid="plan-form-amount" aria-label="Plan amount" placeholder="Amount" inputmode="decimal" bind:value={amount} />
    <input data-testid="plan-form-start" aria-label="Plan start" placeholder="Start yyyy-mm-dd" bind:value={start} />
    <input data-testid="plan-form-every" aria-label="Plan every N days" placeholder="Every N days" inputmode="numeric" bind:value={every} />
    <input data-testid="plan-form-day" aria-label="Plan day of the month" placeholder="Or day of month 1–31" inputmode="numeric" bind:value={day} />
    <input data-testid="plan-form-end" aria-label="Plan end" placeholder="End yyyy-mm-dd" bind:value={end} />
    <input data-testid="plan-form-sheet" aria-label="Plan descendant sheet" placeholder="Descendant sheet id (optional)" bind:value={sheet} />
    <button type="submit" data-testid="plan-form-submit">Add plan</button>
    {#if error}<p data-testid="plan-error">{error}</p>{/if}
  </form>
</div>
