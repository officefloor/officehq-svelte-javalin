<script lang="ts">
  import { prefs, saveLocale, LOCALES, type Locale } from '../locale.svelte';

  let choice = $state<Locale>(prefs.locale);
  let error = $state('');
  let saving = $state(false);

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return;
    error = '';
    saving = true;
    try {
      await saveLocale(choice);
    } catch {
      error = 'Could not save that locale.';
    } finally {
      saving = false;
    }
  }
</script>

<form data-testid="user-locale-form" onsubmit={submit}>
  Locale <strong data-testid="user-locale-current">{prefs.locale}</strong>
  <label>
    Show figures as
    <select data-testid="user-locale" bind:value={choice} onchange={() => (error = '')}>
      {#each LOCALES as l (l)}<option value={l}>{l}</option>{/each}
    </select>
  </label>
  <button type="submit" data-testid="user-locale-save" disabled={saving}>Save locale</button>
  {#if error}<p data-testid="user-locale-error" role="alert">{error}</p>{/if}
</form>
