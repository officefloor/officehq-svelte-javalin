<script lang="ts">
  import { generatePlans } from '../plans.svelte';

  let { sheet }: { sheet: string } = $props();

  let made = $state('');
  let error = $state('');
  let running = $state(false);

  async function generate(): Promise<void> {
    if (running) return;
    error = '';
    made = '';
    running = true;
    try {
      made = String(await generatePlans(sheet));
    } catch {
      error = 'Could not generate the plans\' claims.';
    } finally {
      running = false;
    }
  }
</script>

<div data-testid="plan-generate-panel">
  <button type="button" data-testid="plan-generate" disabled={running} onclick={generate}>Generate plan claims</button>
  <span>Made <strong data-testid="plan-generated-count">{made}</strong></span>
  {#if error}<p data-testid="plan-generate-error" role="alert">{error}</p>{/if}
</div>
