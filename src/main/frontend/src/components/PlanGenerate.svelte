<script lang="ts">
  import { generatePlans } from '../plans.svelte';

  let { sheet }: { sheet: string } = $props();

  // How many claims the last press made, cleared while the next one runs.
  let made = $state<number | null>(null);
  let error = $state('');
  let generating = $state(false);

  async function generate(): Promise<void> {
    if (generating) return; // the last press has not answered yet
    made = null;
    error = '';
    generating = true;
    try {
      made = await generatePlans(sheet);
    } catch (e) {
      error = (e as Error).message;
    } finally {
      generating = false;
    }
  }
</script>

<div>
  <button type="button" data-testid="plan-generate" disabled={generating} onclick={generate}>Generate plan claims</button>
  {#if made !== null}<span>made <span data-testid="plan-generated-count">{made}</span></span>{/if}
  {#if error}<p role="alert" data-testid="plan-generate-error">{error}</p>{/if}
</div>
