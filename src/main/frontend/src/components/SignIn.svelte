<script lang="ts">
  import { signIn } from '../state/session.svelte';

  let name = $state('');
  let error = $state('');

  function submit(event: SubmitEvent): void {
    event.preventDefault();
    if (!name.trim()) {
      error = 'Type a name to sign in.';
      return;
    }
    error = '';
    signIn(name);
  }
</script>

<form data-testid="signin-form" onsubmit={submit}>
  <label>
    Name
    <input data-testid="signin-name" bind:value={name} oninput={() => (error = '')} />
  </label>
  <button type="submit" data-testid="signin-submit">Sign in</button>
  {#if error}<p data-testid="signin-error" role="alert">{error}</p>{/if}
</form>
