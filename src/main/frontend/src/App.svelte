<script lang="ts">
  import type { Component } from 'svelte';
  import { router, navigate } from './router.svelte';
  import Home from './pages/Home.svelte';
  import Header from './components/Header.svelte';

  // The route table: path -> page component.
  const routes: Record<string, Component> = {
    '/': Home,
  };

  const Page = $derived(routes[router.path] ?? Home);

  function go(event: MouseEvent, path: string): void {
    event.preventDefault();
    navigate(path);
  }
</script>

<div data-testid="app-root">
  <Header />
  <nav data-testid="app-nav">
    <a href="/" data-testid="nav-home" onclick={(e) => go(e, '/')}>Home</a>
  </nav>
  <main data-testid="app-home">
    <Page />
  </main>
</div>
