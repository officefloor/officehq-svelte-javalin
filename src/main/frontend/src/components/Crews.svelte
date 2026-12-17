<script lang="ts">
  import { crews, addCrew } from '../crews.svelte';
  import { people } from '../people.svelte';
  import CrewRow from './CrewRow.svelte';

  let { sheet }: { sheet: string } = $props();

  let name = $state('');
  let lead = $state('');
  let error = $state('');
  let saving = $state(false);

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second submit before the first has answered
    error = '';
    saving = true;
    try {
      await addCrew(sheet, name, lead === '' ? null : Number(lead));
      name = '';
      lead = '';
    } catch (e) {
      error = (e as Error).message;
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="crews">
  <h3>Crews</h3>
  <form data-testid="crew-form" onsubmit={submit}>
    <label>Name <input data-testid="crew-form-name" bind:value={name} oninput={() => (error = '')} /></label>
    <label>
      Lead
      <select data-testid="crew-form-lead" bind:value={lead} onchange={() => (error = '')}>
        <option value="">Choose…</option>
        {#each people.list as p (p.id)}
          <option value={String(p.id)}>{p.name}</option>
        {/each}
      </select>
    </label>
    <button type="submit" data-testid="crew-form-submit" disabled={saving}>Add crew</button>
    {#if error}<p role="alert" data-testid="crew-form-error">{error}</p>{/if}
  </form>
  <ul data-testid="crew-list">
    {#each crews.list as crew (crew.id)}
      <CrewRow {sheet} {crew} />
    {/each}
  </ul>
</section>
