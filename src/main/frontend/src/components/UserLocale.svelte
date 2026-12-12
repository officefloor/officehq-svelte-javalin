<script lang="ts">
  import { locale, LOCALES, saveLocale, type Locale } from '../state/locale.svelte';

  let choice = $state<Locale>(locale.value);
  let error = $state('');
  let busy = false;

  // A new sign-in brings that user's locale: the select starts from it.
  $effect(() => {
    choice = locale.value;
  });

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (busy) return;
    error = '';
    busy = true;
    try {
      await saveLocale(choice);
    } catch {
      error = 'Could not save the locale.';
    } finally {
      busy = false;
    }
  }
</script>

<form data-testid="user-locale-form" onsubmit={submit}>
  <p>Locale: <strong data-testid="user-locale-current">{locale.value}</strong></p>
  <label>
    Show figures as
    <select data-testid="user-locale" bind:value={choice} onchange={() => (error = '')}>
      {#each LOCALES as l (l)}
        <option value={l}>{l}</option>
      {/each}
    </select>
  </label>
  <button type="submit" data-testid="user-locale-save">Save locale</button>
  {#if error}<p data-testid="user-locale-error" role="alert">{error}</p>{/if}
</form>
