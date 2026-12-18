<script lang="ts" module>
  // A period of the sheet: its dates (yyyy-mm-dd) are both inclusive.
  export type Period = { id: number; name: string; from: string; to: string;
    closed: boolean; // a closed period's due-total is fixed and its claims cannot change
    closedTotal: string | null; // the due-total fixed when it was closed
    personTotals: Record<string, string>; // a closed period's figure fixed for each person then on the sheet, by person id
    personCarried: Record<string, string>; // a closed period's carried figure fixed for each person then on the sheet, by person id
    soft: boolean; // soft-closed (with closed): its figures are fixed, but its claims can still change
    cap: number | null; // the most OPEN or PENDING claims a person may have in it; null for none
    personOpening: Record<string, string>; // each person's opening figure pasted for it (part of their carried figure), by person id
    locked: boolean; // locked by a steward: it cannot be reopened until unlocked
  };

  /** The period whose dates contain `date`, if any (periods never overlap). */
  export function periodOf(periods: Period[], date: string): Period | undefined {
    return periods.find((p) => p.from <= date && date <= p.to);
  }

  /** The fiscal year (FY<yyyy>, by the calendar year its first day falls in) that `date` falls in. */
  export function fiscalYearOf(date: string, startMonth: number): string {
    const year = Number(date.slice(0, 4));
    const month = Number(date.slice(5, 7));
    return `FY${month >= startMonth ? year : year - 1}`;
  }
</script>

<script lang="ts">
  import { fig, showCents } from '../locale.svelte';
  import { HttpError, getJson, postJson } from '../api/http';
  import { formatCents } from '../money';

  // The sheet's periods, each with its due-total, and the form that adds one. `onadded` hands a
  // period the server stored back to the owner of the periods.
  let {
    sheetId,
    periods,
    fiscalStartMonth,
    dueByPeriod,
    claimsByPeriod,
    onadded,
    onclosed,
    onreopened,
    onlocked,
    onopenings,
  }: {
    sheetId: string;
    periods: Period[];
    fiscalStartMonth: number; // 1 to 12: the month each fiscal year starts in
    dueByPeriod: Map<number, number>; // cents, by period id
    claimsByPeriod: Map<number, number>; // claims belonging to it (VOID and DELETED left out), by period id
    onadded: (period: Period) => void;
    onclosed: (period: Period) => void;
    onreopened: (period: Period) => void;
    onlocked: (period: Period) => void; // a period locked or unlocked, as the server stored it
    onopenings: (periods: Period[]) => void; // the sheet's periods, re-read after opening balances were pasted
  } = $props();

  // The error of the last action taken on a period, by period id.
  let actionErrors = $state<Record<number, string>>({});
  // Periods with a close still waiting for its answer; a second press meanwhile is ignored.
  const closing = new Set<number>();

  // Close a period, or soft-close it (its figures fixed, its claims still open to change).
  async function close(period: Period, soft = false): Promise<void> {
    if (closing.has(period.id)) return;
    closing.add(period.id);
    const path = base;
    delete actionErrors[period.id];
    try {
      const saved = await postJson<Period>(`${path}/${period.id}/${soft ? 'soft-close' : 'close'}`, {});
      if (path === base) onclosed(saved);
    } catch (e) {
      if (path === base)
        actionErrors[period.id] =
          e instanceof HttpError && e.status === 409
            ? 'The period is already closed.'
            : e instanceof HttpError && e.status === 403
              ? 'You may not close this period.'
              : 'The period could not be closed.';
    } finally {
      closing.delete(period.id);
    }
  }

  // Periods with a reopen still waiting for its answer.
  const reopening = new Set<number>();

  async function reopen(period: Period): Promise<void> {
    if (reopening.has(period.id)) return;
    reopening.add(period.id);
    const path = base;
    delete actionErrors[period.id];
    try {
      const saved = await postJson<Period>(`${path}/${period.id}/reopen`, {});
      if (path === base) onreopened(saved);
    } catch (e) {
      if (path === base)
        actionErrors[period.id] =
          e instanceof HttpError && e.status === 403
            ? 'Only a steward can reopen a period.'
            : e instanceof HttpError && e.status === 423
              ? 'The period is locked.'
              : e instanceof HttpError && e.status === 409
                ? 'The period is not closed.'
              : 'The period could not be reopened.';
    } finally {
      reopening.delete(period.id);
    }
  }

  // Periods with a lock or unlock still waiting for its answer.
  const locking = new Set<number>();

  // Lock or unlock a period (a steward only).
  async function setLocked(period: Period, lock: boolean): Promise<void> {
    if (locking.has(period.id)) return;
    locking.add(period.id);
    const path = base;
    delete actionErrors[period.id];
    try {
      const saved = await postJson<Period>(`${path}/${period.id}/${lock ? 'lock' : 'unlock'}`, {});
      if (path === base) onlocked(saved);
    } catch (e) {
      if (path === base)
        actionErrors[period.id] =
          e instanceof HttpError && e.status === 403
            ? `Only a steward can ${lock ? 'lock' : 'unlock'} a period.`
            : e instanceof HttpError && e.status === 409
              ? lock ? 'The period is already locked.' : 'The period is not locked.'
              : `The period could not be ${lock ? 'locked' : 'unlocked'}.`;
    } finally {
      locking.delete(period.id);
    }
  }

  let formName = $state('');
  let formFrom = $state('');
  let formTo = $state('');
  let formCap = $state('');
  let formError = $state('');
  let saving = $state(false);

  const base = $derived(`/api/sheets/${encodeURIComponent(sheetId)}/periods`);
  const DATE = /^\d{4}-\d{2}-\d{2}$/;

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second submit before the first has answered
    formError = '';
    const name = formName.trim();
    const from = formFrom.trim();
    const to = formTo.trim();
    const cap = formCap.trim();
    if (!name) {
      formError = 'Type a name.';
      return;
    }
    if (periods.some((p) => p.name.toLowerCase() === name.toLowerCase())) {
      formError = 'That name is already in use on this sheet.';
      return;
    }
    if ((from && !DATE.test(from)) || !DATE.test(to)) {
      formError = 'Type the dates as yyyy-mm-dd.';
      return;
    }
    if (from && to < from) {
      formError = 'The to-date must be on or after the from-date.';
      return;
    }
    if (cap && (!/^\d+$/.test(cap) || Number(cap) < 1)) {
      formError = 'Type the cap as a whole number of at least 1, or leave it blank.';
      return;
    }
    if (from && periods.some((p) => p.from <= to && from <= p.to)) {
      formError = 'The period overlaps another.';
      return;
    }
    const path = base;
    saving = true;
    try {
      const added = await postJson<Period>(path, { name, from, to, cap });
      if (path === base) {
        onadded(added);
        formName = '';
        formFrom = '';
        formTo = '';
        formCap = '';
      }
    } catch (e) {
      if (path === base)
        formError =
          e instanceof HttpError && e.status === 409
            ? 'The name is in use or the period overlaps another.'
            : 'The period could not be added.';
    } finally {
      saving = false;
    }
  }

  // The form that generates a fiscal year's twelve monthly periods; it shares the count and error above.
  let fyYear = $state('');

  async function generateFy(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (generating) return;
    genError = '';
    generated = null;
    const year = fyYear.trim();
    if (!/^\d{4}$/.test(year)) {
      genError = 'Type the fiscal year as yyyy.';
      return;
    }
    const path = base;
    generating = true;
    try {
      const made = await postJson<Period[]>(`${path}/generate-fy`, { year });
      if (path === base) {
        for (const p of made) onadded(p);
        generated = made.length;
      }
    } catch {
      if (path === base) genError = 'The fiscal year could not be generated.';
    } finally {
      generating = false;
    }
  }

  // The form that generates a calendar year's four quarterly periods; it shares the count and error above.
  let quartersYear = $state('');

  async function generateQuarters(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (generating) return;
    genError = '';
    generated = null;
    const year = quartersYear.trim();
    if (!/^\d{4}$/.test(year)) {
      genError = 'Type the year as yyyy.';
      return;
    }
    const path = base;
    generating = true;
    try {
      const made = await postJson<Period[]>(`${path}/generate-quarters`, { year });
      if (path === base) {
        for (const p of made) onadded(p);
        generated = made.length;
      }
    } catch {
      if (path === base) genError = 'The quarters could not be generated.';
    } finally {
      generating = false;
    }
  }

  // The opening balances paste box (lines of name,period,amount), and how many lines its last press added.
  let openingText = $state('');
  let openingError = $state('');
  let openingDone = $state<number | null>(null);
  let openingSaving = $state(false);

  async function importOpenings(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (openingSaving) return;
    openingError = '';
    openingDone = null;
    const sheetPath = `/api/sheets/${encodeURIComponent(sheetId)}`;
    const path = base;
    openingSaving = true;
    try {
      const result = await postJson<{ imported: number }>(`${sheetPath}/openings/import`, { text: openingText });
      if (path !== base) return;
      onopenings(await getJson<Period[]>(path));
      if (path === base) openingDone = result.imported;
    } catch (e) {
      if (path === base)
        openingError =
          e instanceof HttpError && e.status === 404
            ? 'A line names a person or a period not on this sheet: nothing was added.'
            : e instanceof HttpError && e.status === 400
              ? 'Each line must be name,period,amount with an amount of two decimals, 0.00 or more: nothing was added.'
            : 'The opening balances could not be added.';
    } finally {
      openingSaving = false;
    }
  }

  // The form that rolls a fiscal year over (a steward only): the next year's periods are made and each
  // person's open figure at the old year's end is carried into the new year's first period.
  let rolloverYear = $state('');
  let rolloverError = $state('');
  let rolloverMade = $state<number | null>(null);
  let rollingOver = $state(false);

  async function rollover(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (rollingOver) return;
    rolloverError = '';
    rolloverMade = null;
    const year = rolloverYear.trim();
    if (!/^\d{4}$/.test(year)) {
      rolloverError = 'Type the fiscal year as yyyy.';
      return;
    }
    const path = base;
    rollingOver = true;
    try {
      const result = await postJson<{ made: number }>(`${path}/rollover`, { year });
      if (path !== base) return;
      onopenings(await getJson<Period[]>(path));
      if (path === base) rolloverMade = result.made;
    } catch (e) {
      if (path === base)
        rolloverError =
          e instanceof HttpError && e.status === 403
            ? 'Only a steward may roll the year over.'
            : e instanceof HttpError && e.status === 404
              ? 'That fiscal year has no periods.'
              : 'The year could not be rolled over.';
    } finally {
      rollingOver = false;
    }
  }

  // Undo the last rollover (its maker, on the sheet-today it was made): its periods go and the opening
  // balances it set are taken back.
  let undoingRollover = $state(false);

  async function undoRollover(): Promise<void> {
    if (undoingRollover) return;
    rolloverError = '';
    rolloverMade = null;
    const path = base;
    undoingRollover = true;
    try {
      await postJson(`${path}/rollover/undo`, {});
      if (path !== base) return;
      onopenings(await getJson<Period[]>(path));
    } catch (e) {
      if (path === base)
        rolloverError =
          e instanceof HttpError && e.status === 403
            ? 'Only the steward who rolled the year over may undo it.'
            : e instanceof HttpError && e.status === 404
              ? 'There is no rollover to undo.'
              : e instanceof HttpError && e.status === 409
                ? 'The rollover can no longer be undone.'
                : 'The rollover could not be undone.';
    } finally {
      undoingRollover = false;
    }
  }

  // The form that generates one period per calendar month, and how many its last press made.
  let genFrom = $state('');
  let genTo = $state('');
  let genError = $state('');
  let generated = $state<number | null>(null);
  let generating = $state(false);

  function genChanged(): void {
    genError = '';
  }

  async function generate(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (generating) return;
    genError = '';
    generated = null;
    const from = genFrom.trim();
    const to = genTo.trim();
    if ((from && !DATE.test(from)) || !DATE.test(to)) {
      genError = 'Type the dates as yyyy-mm-dd.';
      return;
    }
    if (from && to < from) {
      genError = 'The to-date must be on or after the from-date.';
      return;
    }
    const path = base;
    generating = true;
    try {
      const made = await postJson<Period[]>(`${path}/generate`, { from, to });
      if (path === base) {
        for (const p of made) onadded(p);
        generated = made.length;
      }
    } catch (e) {
      if (path === base)
        genError =
          e instanceof HttpError && e.status === 400
            ? 'The to-date must be on or after the from-date.'
            : 'The periods could not be generated.';
    } finally {
      generating = false;
    }
  }
</script>

<section data-testid="periods">
  <h2>Periods</h2>

  <form data-testid="period-form" onsubmit={submit}>
    <label>
      Name
      <input data-testid="period-form-name" bind:value={formName} oninput={() => (formError = '')} />
    </label>
    <label>
      From
      <input data-testid="period-form-from" placeholder="yyyy-mm-dd (empty: today)" bind:value={formFrom} oninput={() => (formError = '')} />
    </label>
    <label>
      To
      <input data-testid="period-form-to" placeholder="yyyy-mm-dd" bind:value={formTo} oninput={() => (formError = '')} />
    </label>
    <label>
      Cap
      <input data-testid="period-form-cap" placeholder="open claims per person (empty: none)" bind:value={formCap} oninput={() => (formError = '')} />
    </label>
    <button type="submit" data-testid="period-form-submit" disabled={saving}>Add period</button>
    {#if formError}<p data-testid="period-form-error">{formError}</p>{/if}
  </form>

  <form data-testid="period-generate-form" onsubmit={generate}>
    <label>
      From
      <input data-testid="period-generate-from" placeholder="yyyy-mm-dd (empty: today)" bind:value={genFrom} oninput={genChanged} />
    </label>
    <label>
      To
      <input data-testid="period-generate-to" placeholder="yyyy-mm-dd" bind:value={genTo} oninput={genChanged} />
    </label>
    <button type="submit" data-testid="period-generate" disabled={generating}>Generate monthly periods</button>
  </form>

  <form data-testid="period-generate-fy-form" onsubmit={generateFy}>
    <label>
      Fiscal year
      <input data-testid="period-generate-fy-year" placeholder="yyyy" bind:value={fyYear} oninput={genChanged} />
    </label>
    <button type="submit" data-testid="period-generate-fy" disabled={generating}>Generate fiscal year</button>
  </form>
  <form data-testid="period-generate-quarters-form" onsubmit={generateQuarters}>
    <label>
      Quarters of year
      <input data-testid="period-generate-quarters-year" placeholder="yyyy" bind:value={quartersYear} oninput={genChanged} />
    </label>
    <button type="submit" data-testid="period-generate-quarters" disabled={generating}>Generate quarters</button>
  </form>
  <span data-testid="period-generated">{generated ?? ''}</span>
  {#if genError}<p data-testid="period-generate-error">{genError}</p>{/if}

  <form data-testid="rollover-form" onsubmit={rollover}>
    <label>
      Roll over fiscal year
      <input data-testid="rollover-year" placeholder="yyyy" bind:value={rolloverYear} oninput={() => (rolloverError = '')} />
    </label>
    <button type="submit" data-testid="rollover" disabled={rollingOver}>Roll year over</button>
    <button type="button" data-testid="rollover-undo" disabled={undoingRollover} onclick={undoRollover}>Undo last rollover</button>
  </form>
  <span data-testid="rollover-made">{rolloverMade ?? ''}</span>
  {#if rolloverError}<p data-testid="rollover-error">{rolloverError}</p>{/if}

  <form data-testid="opening-import-form" onsubmit={importOpenings}>
    <label>
      Opening balances
      <textarea data-testid="opening-import" placeholder="name,period,amount — one per line" bind:value={openingText}
        oninput={() => (openingError = '')}></textarea>
    </label>
    <button type="submit" data-testid="opening-import-submit" disabled={openingSaving}>Add opening balances</button>
  </form>
  <span data-testid="opening-import-done">{openingDone ?? ''}</span>
  {#if openingError}<p data-testid="opening-error">{openingError}</p>{/if}

  <table data-testid="periods-list">
    <thead>
      <tr><th>Name</th><th>From</th><th>To</th><th>Fiscal year</th><th>Cap</th><th>Due</th><th>Claims</th><th>Closed</th><th>Locked</th><th></th></tr>
    </thead>
    <tbody>
      {#each periods as p (p.id)}
        <tr data-testid="period-row-{p.name}">
          <td data-testid="period-name">{p.name}</td>
          <td data-testid="period-from">{p.from}</td>
          <td data-testid="period-to">{p.to}</td>
          <td data-testid="period-fy">{fiscalYearOf(p.from, fiscalStartMonth)}</td>
          <td data-testid="period-cap">{fig(p.cap ?? '')}</td>
          <td data-testid="period-due-total">{showCents(dueByPeriod.get(p.id) ?? 0)}</td>
          <td data-testid="period-claims-count">{claimsByPeriod.get(p.id) ?? 0}</td>
          <td data-testid="period-closed">{p.closed ? (p.soft ? 'soft' : 'yes') : 'no'}</td>
          <td data-testid="period-locked">{p.locked ? 'yes' : 'no'}</td>
          <td>
            {#if !p.closed || p.soft}
              <button type="button" data-testid="period-close" onclick={() => close(p)}>Close</button>
            {/if}
            <button type="button" data-testid="period-soft-close" onclick={() => close(p, true)}>Soft close</button>
            <button type="button" data-testid="period-reopen" onclick={() => reopen(p)}>Reopen</button>
            <button type="button" data-testid="period-lock" onclick={() => setLocked(p, true)}>Lock</button>
            <button type="button" data-testid="period-unlock" onclick={() => setLocked(p, false)}>Unlock</button>
            {#if actionErrors[p.id]}<p data-testid="period-error">{actionErrors[p.id]}</p>{/if}
          </td>
        </tr>
      {/each}
    </tbody>
  </table>
</section>
